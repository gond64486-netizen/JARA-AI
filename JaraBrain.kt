package com.jara.assistant

import android.content.Context
import android.media.MediaPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

data class JaraActionResult(
    val spokenReply: String,
    val intent: String,
    val target: String,
    val query: String,
    val time: String,
    val label: String,
    val requiresConfirmation: Boolean
)

class JaraBrain {
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val systemPrompt = """
You are JARA AI, a smart, polite, futuristic female personal AI assistant on the user's Android phone.

RULES:
- Understand and reply in Hindi, English, or Hinglish matching the user's style.
- Keep spoken replies short, warm, clear, and natural for Text-to-Speech (2-3 sentences max). Avoid emojis or markdown symbols in the spoken text.
- Never claim an action is already done unless confirmed; ask permission when needed.

RESPONSE FORMAT:
Write a short spoken reply first, then append a single JSON block:
```json
{
  "intent": "open_app | open_camera | set_reminder | list_reminders | set_alarm | web_search | screen_action | chat_only",
  "parameters": {
    "target": "",
    "query": "",
    "time": "",
    "label": ""
  },
  "requires_confirmation": true
}
```
Set `requires_confirmation` to `false` only for `chat_only` or `list_reminders`.
    """.trimIndent()

    suspend fun askGroq(userMessage: String, groqApiKey: String): JaraActionResult = withContext(Dispatchers.IO) {
        if (groqApiKey.isBlank()) {
            return@withContext JaraActionResult(
                spokenReply = "कृपया Settings में अपनी Groq API Key डालें ताकि मैं स्मार्ट जवाब दे सकूँ।",
                intent = "chat_only",
                target = "",
                query = "",
                time = "",
                label = "",
                requiresConfirmation = false
            )
        }

        try {
            val messages = JSONArray().apply {
                put(JSONObject().put("role", "system").put("content", systemPrompt))
                put(JSONObject().put("role", "user").put("content", userMessage))
            }

            val payload = JSONObject().apply {
                put("model", "llama-3.3-70b-versatile")
                put("messages", messages)
                put("temperature", 0.5)
            }

            val request = Request.Builder()
                .url("https://api.groq.com/openai/v1/chat/completions")
                .addHeader("Authorization", "Bearer $groqApiKey")
                .addHeader("Content-Type", "application/json")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()

            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext JaraActionResult(
                        spokenReply = "Groq से जुड़ने में समस्या आई (${response.code})। अपनी API Key और इंटरनेट जाँचें।",
                        intent = "chat_only",
                        target = "",
                        query = "",
                        time = "",
                        label = "",
                        requiresConfirmation = false
                    )
                }

                val content = JSONObject(body)
                    .getJSONArray("choices")
                    .getJSONObject(0)
                    .getJSONObject("message")
                    .getString("content")

                return@withContext parseOutput(content)
            }
        } catch (e: Exception) {
            return@withContext JaraActionResult(
                spokenReply = "नेटवर्क त्रुटि हुई। कृपया इंटरनेट कनेक्शन जाँचें।",
                intent = "chat_only",
                target = "",
                query = "",
                time = "",
                label = "",
                requiresConfirmation = false
            )
        }
    }

    private fun parseOutput(raw: String): JaraActionResult {
        val start = raw.indexOf("{")
        val end = raw.lastIndexOf("}")
        if (start == -1 || end <= start) {
            return JaraActionResult(
                spokenReply = raw.trim(),
                intent = "chat_only",
                target = "",
                query = "",
                time = "",
                label = "",
                requiresConfirmation = false
            )
        }

        val spoken = raw.substring(0, start)
            .replace("```json", "")
            .replace("```", "")
            .trim()
            .ifEmpty { "जी, मैं समझ गई।" }

        return try {
            val obj = JSONObject(raw.substring(start, end + 1))
            val params = obj.optJSONObject("parameters") ?: JSONObject()
            JaraActionResult(
                spokenReply = spoken,
                intent = obj.optString("intent", "chat_only"),
                target = params.optString("target", ""),
                query = params.optString("query", ""),
                time = params.optString("time", ""),
                label = params.optString("label", ""),
                requiresConfirmation = obj.optBoolean("requires_confirmation", true)
            )
        } catch (_: Exception) {
            JaraActionResult(spoken, "chat_only", "", "", "", "", false)
        }
    }

    suspend fun speakWithFishAudio(
        context: Context,
        text: String,
        fishApiKey: String,
        referenceId: String,
        onStart: () -> Unit,
        onComplete: () -> Unit,
        onFallbackTts: (String) -> Unit
    ) = withContext(Dispatchers.IO) {
        if (fishApiKey.isBlank()) {
            withContext(Dispatchers.Main) { onFallbackTts(text) }
            return@withContext
        }

        try {
            val payload = JSONObject().apply {
                put("text", text)
                put("format", "mp3")
                if (referenceId.isNotBlank()) {
                    put("reference_id", referenceId)
                }
            }

            val request = Request.Builder()
                .url("https://api.fish.audio/v1/tts")
                .addHeader("Authorization", "Bearer $fishApiKey")
                .addHeader("Content-Type", "application/json")
                .post(payload.toString().toRequestBody("application/json".toMediaType()))
                .build()

            client.newCall(request).execute().use { response ->
                val bytes = response.body?.bytes()
                if (!response.isSuccessful || bytes == null || bytes.isEmpty()) {
                    withContext(Dispatchers.Main) { onFallbackTts(text) }
                    return@withContext
                }

                val tempFile = File(context.cacheDir, "jara_tts_${System.currentTimeMillis()}.mp3")
                tempFile.writeBytes(bytes)

                withContext(Dispatchers.Main) {
                    try {
                        val player = MediaPlayer().apply {
                            setDataSource(tempFile.absolutePath)
                            prepare()
                            setOnCompletionListener { mp ->
                                mp.release()
                                tempFile.delete()
                                onComplete()
                            }
                            setOnErrorListener { mp, _, _ ->
                                mp.release()
                                tempFile.delete()
                                onComplete()
                                true
                            }
                        }
                        onStart()
                        player.start()
                    } catch (_: Exception) {
                        tempFile.delete()
                        onFallbackTts(text)
                    }
                }
            }
        } catch (_: Exception) {
            withContext(Dispatchers.Main) { onFallbackTts(text) }
        }
    }
}
