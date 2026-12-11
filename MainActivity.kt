package com.jara.assistant

import android.Manifest
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.AlarmClock
import android.provider.MediaStore
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch
import java.util.Locale

class MainActivity : ComponentActivity(), TextToSpeech.OnInitListener {
    private var tts: TextToSpeech? = null
    private var avatarWebView: WebView? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private val jaraBrain = JaraBrain()

    private var isListeningState = mutableStateOf(false)
    private var isSpeakingState = mutableStateOf(false)
    private var statusMessageState = mutableStateOf("JARA तैयार है • अनुमति मोड सक्रिय")
    private var onSpeechRecognizedCallback: ((String) -> Unit)? = null

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val micOk = results[Manifest.permission.RECORD_AUDIO] == true
        if (micOk) {
            startVoiceListening()
        } else {
            Toast.makeText(this, "माइक्रोफ़ोन अनुमति नहीं मिली", Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tts = TextToSpeech(this, this)
        setupSpeechRecognizer()

        val prefs = getSharedPreferences("jara_secure_prefs", Context.MODE_PRIVATE)

        setContent {
            val scope = rememberCoroutineScope()
            var groqKey by remember { mutableStateOf(prefs.getString("groq_key", "").orEmpty()) }
            var fishKey by remember { mutableStateOf(prefs.getString("fish_key", "").orEmpty()) }
            var fishVoiceId by remember { mutableStateOf(prefs.getString("fish_voice_id", "").orEmpty()) }
            var savedReminders by remember { mutableStateOf(prefs.getString("saved_reminders", "आज का कोई विशेष रिमाइंडर नहीं").orEmpty()) }

            var userInput by remember { mutableStateOf("") }
            var jaraReply by remember { mutableStateOf("नमस्ते! मैं JARA AI हूँ। बताइए, मैं आपकी क्या मदद करूँ?") }
            var isLoading by remember { mutableStateOf(false) }
            var showSettings by remember { mutableStateOf(false) }

            var confirmTitle by remember { mutableStateOf("अनुमति की पुष्टि") }
            var confirmDescription by remember { mutableStateOf("") }
            var pendingAction by remember { mutableStateOf<(() -> Unit)?>(null) }

            val isListening by isListeningState
            val isSpeaking by isSpeakingState
            val statusMessage by statusMessageState

            fun respondWithVoice(text: String) {
                jaraReply = text
                scope.launch {
                    jaraBrain.speakWithFishAudio(
                        context = this@MainActivity,
                        text = text,
                        fishApiKey = fishKey,
                        referenceId = fishVoiceId,
                        onStart = {
                            isSpeakingState.value = true
                            avatarWebView?.evaluateJavascript("window.JARA_AVATAR?.startLipSync()", null)
                        },
                        onComplete = {
                            isSpeakingState.value = false
                            avatarWebView?.evaluateJavascript("window.JARA_AVATAR?.stopLipSync()", null)
                        },
                        onFallbackTts = { fallbackText ->
                            speakSystemTts(fallbackText)
                        }
                    )
                }
            }

            fun executeAction(action: JaraActionResult) {
                when (action.intent) {
                    "open_camera" -> openCamera()
                    "open_app" -> openAppByNameOrPicker(action.target)
                    "web_search" -> searchWeb(action.query.ifBlank { userInput })
                    "set_reminder" -> {
                        val mins = action.time.filter(Char::isDigit).toIntOrNull() ?: 10
                        val label = action.label.ifBlank { action.query.ifBlank { "JARA Reminder" } }
                        scheduleReminder(label, mins)
                        savedReminders = "$label ($mins मिनट बाद)"
                        prefs.edit().putString("saved_reminders", savedReminders).apply()
                    }
                    "list_reminders" -> {
                        respondWithVoice("आपका रिमाइंडर: $savedReminders")
                    }
                    "set_alarm" -> {
                        openClockAlarm(action.label.ifBlank { "JARA Alarm" })
                    }
                    "screen_action" -> {
                        Toast.makeText(this@MainActivity, "स्क्रीन एक्शन के लिए पहले Accessibility अनुमति आवश्यक है।", Toast.LENGTH_LONG).show()
                    }
                }
            }

            fun processUserPrompt(promptText: String) {
                if (promptText.isBlank()) return
                userInput = promptText
                isLoading = true
                statusMessageState.value = "JARA सोच रही है..."

                scope.launch {
                    val result = jaraBrain.askGroq(promptText, groqKey)
                    isLoading = false
                    statusMessageState.value = "JARA तैयार है • अनुमति मोड सक्रिय"
                    respondWithVoice(result.spokenReply)

                    if (result.intent != "chat_only") {
                        if (result.requiresConfirmation) {
                            confirmTitle = "JARA अनुमति अनुरोध"
                            confirmDescription = when (result.intent) {
                                "open_camera" -> "क्या JARA अभी फोन का Camera खोले?"
                                "open_app" -> "क्या JARA '${result.target.ifBlank { "ऐप" }}' खोले?"
                                "web_search" -> "क्या JARA इंटरनेट पर '${result.query.ifBlank { promptText }}' खोजे?"
                                "set_reminder" -> "क्या JARA '${result.label.ifBlank { "रिमाइंडर" }}' सेट करे?"
                                "set_alarm" -> "क्या JARA अलार्म सेट करने के लिए Clock खोले?"
                                "screen_action" -> "यह स्क्रीन/ऐप एक्शन आपकी अनुमति चाहता है। आगे बढ़ें?"
                                else -> "क्या JARA यह काम अभी करे?"
                            }
                            pendingAction = { executeAction(result) }
                        } else {
                            executeAction(result)
                        }
                    }
                }
            }

            LaunchedEffect(Unit) {
                onSpeechRecognizedCallback = { recognizedText ->
                    processUserPrompt(recognizedText)
                }
            }

            JaraFuturisticUI(
                isListening = isListening,
                isSpeaking = isSpeaking,
                isLoading = isLoading,
                statusMessage = statusMessage,
                userInput = userInput,
                onUserInputChange = { userInput = it },
                jaraReply = jaraReply,
                onAvatarReady = { web -> avatarWebView = web },
                onStartListening = { checkMicPermissionAndListen() },
                onStopListening = { stopVoiceListening() },
                onSendPrompt = { processUserPrompt(userInput) },
                onQuickCamera = {
                    confirmTitle = "कैमरा अनुमति"
                    confirmDescription = "क्या JARA अभी Camera खोले?"
                    pendingAction = { openCamera() }
                },
                onQuickApps = {
                    confirmTitle = "ऐप खोलने की अनुमति"
                    confirmDescription = "क्या JARA फोन के ऐप्स की सूची दिखाए?"
                    pendingAction = { showAppPickerAndLaunch() }
                },
                onQuickReminder = {
                    respondWithVoice("आपका रिमाइंडर: $savedReminders")
                },
                onOpenSettings = { showSettings = true }
            )

            if (pendingAction != null) {
                AlertDialog(
                    onDismissRequest = { pendingAction = null },
                    backgroundColor = Color(0xFF161936),
                    title = { Text(confirmTitle, color = Color(0xFF60A5FA), fontWeight = FontWeight.Bold) },
                    text = { Text(confirmDescription, color = Color.White) },
                    confirmButton = {
                        TextButton(onClick = {
                            pendingAction?.invoke()
                            pendingAction = null
                        }) { Text("हाँ, अनुमति दें", color = Color(0xFFA78BFA), fontWeight = FontWeight.Bold) }
                    },
                    dismissButton = {
                        TextButton(onClick = { pendingAction = null }) {
                            Text("रद्द करें", color = Color.LightGray)
                        }
                    }
                )
            }

            if (showSettings) {
                AlertDialog(
                    onDismissRequest = { showSettings = false },
                    backgroundColor = Color(0xFF161936),
                    title = { Text("JARA API & Voice Settings", color = Color(0xFFA78BFA), fontWeight = FontWeight.Bold) },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("API Keys केवल आपके फोन की लोकल सुरक्षित मेमोरी में सेव होंगी।", color = Color.LightGray, fontSize = 12.sp)
                            OutlinedTextField(
                                value = groqKey,
                                onValueChange = { groqKey = it },
                                label = { Text("Groq API Key (gsk_...)", color = Color(0xFF93C5FD)) },
                                singleLine = true,
                                colors = TextFieldDefaults.outlinedTextFieldColors(textColor = Color.White)
                            )
                            OutlinedTextField(
                                value = fishKey,
                                onValueChange = { fishKey = it },
                                label = { Text("Fish Audio API Key (वैकल्पिक)", color = Color(0xFF93C5FD)) },
                                singleLine = true,
                                colors = TextFieldDefaults.outlinedTextFieldColors(textColor = Color.White)
                            )
                            OutlinedTextField(
                                value = fishVoiceId,
                                onValueChange = { fishVoiceId = it },
                                label = { Text("Fish Voice Reference ID", color = Color(0xFF93C5FD)) },
                                singleLine = true,
                                colors = TextFieldDefaults.outlinedTextFieldColors(textColor = Color.White)
                            )
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            prefs.edit()
                                .putString("groq_key", groqKey.trim())
                                .putString("fish_key", fishKey.trim())
                                .putString("fish_voice_id", fishVoiceId.trim())
                                .apply()
                            showSettings = false
                            Toast.makeText(this@MainActivity, "Settings सुरक्षित रूप से सेव हो गईं", Toast.LENGTH_SHORT).show()
                        }) { Text("सेव करें", color = Color(0xFF60A5FA), fontWeight = FontWeight.Bold) }
                    },
                    dismissButton = {
                        TextButton(onClick = { showSettings = false }) {
                            Text("बंद करें", color = Color.LightGray)
                        }
                    }
                )
            }
        }
    }

    private fun setupSpeechRecognizer() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) return
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
            setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    isListeningState.value = true
                    statusMessageState.value = "🎙 JARA सुन रही है... बोलिए"
                }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    isListeningState.value = false
                    statusMessageState.value = "आवाज़ प्रोसेस हो रही है..."
                }
                override fun onError(error: Int) {
                    isListeningState.value = false
                    statusMessageState.value = "सुनना रुका • दोबारा Mic दबाएँ"
                }
                override fun onResults(results: Bundle?) {
                    isListeningState.value = false
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val text = matches?.firstOrNull().orEmpty()
                    if (text.isNotBlank()) {
                        onSpeechRecognizedCallback?.invoke(text)
                    }
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
        }
    }

    private fun checkMicPermissionAndListen() {
        val permissions = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        val missing = permissions.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            startVoiceListening()
        } else {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    private fun startVoiceListening() {
        val serviceIntent = Intent(this, JaraVoiceService::class.java)
        ContextCompat.startForegroundService(this, serviceIntent)

        val recognizerIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "hi-IN")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        }
        speechRecognizer?.startListening(recognizerIntent)
    }

    private fun stopVoiceListening() {
        speechRecognizer?.stopListening()
        isListeningState.value = false
        stopService(Intent(this, JaraVoiceService::class.java))
        statusMessageState.value = "🔇 Listening बंद है"
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale("hi", "IN")
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    runOnUiThread {
                        isSpeakingState.value = true
                        avatarWebView?.evaluateJavascript("window.JARA_AVATAR?.startLipSync()", null)
                    }
                }
                override fun onDone(utteranceId: String?) {
                    runOnUiThread {
                        isSpeakingState.value = false
                        avatarWebView?.evaluateJavascript("window.JARA_AVATAR?.stopLipSync()", null)
                    }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    runOnUiThread {
                        isSpeakingState.value = false
                        avatarWebView?.evaluateJavascript("window.JARA_AVATAR?.stopLipSync()", null)
                    }
                }
            })
        }
    }

    private fun speakSystemTts(text: String) {
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jara-utterance")
    }

    private fun openAppByNameOrPicker(appName: String) {
        if (appName.isNotBlank()) {
            val apps = packageManager.getInstalledApplications(PackageManager.GET_META_DATA)
            val match = apps.firstOrNull {
                packageManager.getApplicationLabel(it).toString().contains(appName, ignoreCase = true) &&
                    packageManager.getLaunchIntentForPackage(it.packageName) != null
            }
            if (match != null) {
                packageManager.getLaunchIntentForPackage(match.packageName)?.let {
                    startActivity(it)
                    return
                }
            }
        }
        showAppPickerAndLaunch()
    }

    private fun showAppPickerAndLaunch() {
        val apps = packageManager.getInstalledApplications(PackageManager.GET_META_DATA)
            .filter { packageManager.getLaunchIntentForPackage(it.packageName) != null }
            .sortedBy { packageManager.getApplicationLabel(it).toString().lowercase() }
        val labels = apps.take(80).map { packageManager.getApplicationLabel(it).toString() }.toTypedArray()
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("कौन-सा ऐप खोलना है?")
            .setItems(labels) { _, which ->
                val target = apps[which]
                packageManager.getLaunchIntentForPackage(target.packageName)?.let { startActivity(it) }
            }.setNegativeButton("रद्द", null).show()
    }

    private fun scheduleReminder(title: String, minutes: Int) {
        val alarmManager = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(this, ReminderReceiver::class.java).putExtra("title", title)
        val pending = PendingIntent.getBroadcast(
            this, (System.currentTimeMillis() % Int.MAX_VALUE).toInt(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val at = System.currentTimeMillis() + minutes.coerceAtLeast(1) * 60_000L
        if (Build.VERSION.SDK_INT >= 31 && !alarmManager.canScheduleExactAlarms()) {
            alarmManager.set(AlarmManager.RTC_WAKEUP, at, pending)
        } else {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
        }
        Toast.makeText(this, "रिमाइंडर सेट: $title", Toast.LENGTH_SHORT).show()
    }

    private fun openClockAlarm(label: String) {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
        }
        if (intent.resolveActivity(packageManager) != null) startActivity(intent)
        else Toast.makeText(this, "Clock ऐप उपलब्ध नहीं है", Toast.LENGTH_SHORT).show()
    }

    private fun searchWeb(query: String) {
        if (query.isBlank()) return
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=" + Uri.encode(query))))
    }

    private fun openCamera() {
        val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
        if (intent.resolveActivity(packageManager) != null) startActivity(intent)
        else Toast.makeText(this, "कैमरा ऐप उपलब्ध नहीं है", Toast.LENGTH_SHORT).show()
    }

    override fun onDestroy() {
        speechRecognizer?.destroy()
        tts?.stop()
        tts?.shutdown()
        tts = null
        super.onDestroy()
    }
}

@Composable
private fun JaraFuturisticUI(
    isListening: Boolean,
    isSpeaking: Boolean,
    isLoading: Boolean,
    statusMessage: String,
    userInput: String,
    onUserInputChange: (String) -> Unit,
    jaraReply: String,
    onAvatarReady: (WebView) -> Unit,
    onStartListening: () -> Unit,
    onStopListening: () -> Unit,
    onSendPrompt: () -> Unit,
    onQuickCamera: () -> Unit,
    onQuickApps: () -> Unit,
    onQuickReminder: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val futuristicGradient = Brush.verticalGradient(
        colors = listOf(Color(0xFF0A0B1A), Color(0xFF14183A), Color(0xFF1E1344))
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(futuristicGradient)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Top Header + API Settings
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("JARA AI", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                Text("Personal Futuristic Assistant", color = Color(0xFF93C5FD), fontSize = 12.sp)
            }
            OutlinedButton(
                onClick = onOpenSettings,
                border = BorderStroke(1.dp, Color(0xFF8B5CF6)),
                colors = ButtonDefaults.outlinedButtonColors(backgroundColor = Color(0x228B5CF6))
            ) {
                Text("⚙ API Keys", color = Color(0xFFC4B5FD), fontSize = 12.sp)
            }
        }

        // Mic Active / Listening Status Pill
        Surface(
            shape = CircleShape,
            color = if (isListening) Color(0x333B82F6) else Color(0x228B5CF6),
            border = BorderStroke(1.dp, if (isListening) Color(0xFF38BDF8) else Color(0xFF7C3AED))
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(if (isListening) Color(0xFF38BDF8) else if (isSpeaking) Color(0xFFA855F7) else Color(0xFF64748B))
                )
                Text(statusMessage, color = Color.White, fontSize = 12.sp)
            }
        }

        // 3D Female Avatar Card
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(250.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(Color(0x220F172A))
                .border(1.5.dp, Brush.horizontalGradient(listOf(Color(0xFF3B82F6), Color(0xFF8B5CF6))), RoundedCornerShape(20.dp))
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { context ->
                    WebView(context).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = false
                        webViewClient = WebViewClient()
                        setBackgroundColor(android.graphics.Color.TRANSPARENT)
                        loadUrl("file:///android_asset/jara-avatar.html")
                        onAvatarReady(this)
                    }
                },
                update = { onAvatarReady(it) }
            )
        }

        // JARA Reply Card
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = Color(0x331E293B),
            border = BorderStroke(1.dp, Color(0x448B5CF6))
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Text("JARA:", color = Color(0xFF38BDF8), fontWeight = FontWeight.Bold, fontSize = 12.sp)
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = if (isLoading) "सोच रही हूँ..." else jaraReply,
                    color = Color.White,
                    fontSize = 15.sp
                )
            }
        }

        // Voice Control Row (Start Mic + Stop Listening)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Button(
                onClick = onStartListening,
                modifier = Modifier.weight(1f).height(48.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(backgroundColor = Color(0xFF3B82F6))
            ) {
                Text(if (isListening) "🎙 सुन रही है..." else "🎙 बोलें (Mic)", color = Color.White, fontWeight = FontWeight.Bold)
            }
            OutlinedButton(
                onClick = onStopListening,
                modifier = Modifier.weight(1f).height(48.dp),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, Color(0xFFA855F7)),
                colors = ButtonDefaults.outlinedButtonColors(backgroundColor = Color(0x22A855F7))
            ) {
                Text("⏹ Listening बंद करें", color = Color(0xFFE9D5FF))
            }
        }

        // Chat / Command Input Box
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = userInput,
                onValueChange = onUserInputChange,
                placeholder = { Text("Hindi, English या Hinglish में लिखें...", color = Color(0xFF94A3B8), fontSize = 13.sp) },
                modifier = Modifier.weight(1f),
                colors = TextFieldDefaults.outlinedTextFieldColors(
                    textColor = Color.White,
                    focusedBorderColor = Color(0xFF38BDF8),
                    unfocusedBorderColor = Color(0xFF6366F1)
                )
            )
            Button(
                onClick = onSendPrompt,
                modifier = Modifier.height(54.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(backgroundColor = Color(0xFF7C3AED))
            ) {
                Text("भेजें", color = Color.White, fontWeight = FontWeight.Bold)
            }
        }

        // Quick Permission-Protected Actions
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = onQuickCamera,
                modifier = Modifier.weight(1f),
                border = BorderStroke(1.dp, Color(0xFF3B82F6))
            ) { Text("📷 Camera", color = Color(0xFF93C5FD), fontSize = 12.sp) }

            OutlinedButton(
                onClick = onQuickApps,
                modifier = Modifier.weight(1f),
                border = BorderStroke(1.dp, Color(0xFF8B5CF6))
            ) { Text("📱 Apps", color = Color(0xFFC4B5FD), fontSize = 12.sp) }

            OutlinedButton(
                onClick = onQuickReminder,
                modifier = Modifier.weight(1f),
                border = BorderStroke(1.dp, Color(0xFF38BDF8))
            ) { Text("⏰ Reminder", color = Color(0xFFBAE6FD), fontSize = 12.sp) }
        }
    }
}
