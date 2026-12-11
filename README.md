# JARA AI — Android v0.2 (Groq + Fish Audio + Futuristic 3D Avatar + GitHub Actions)

## क्या नया जोड़ा गया है?
1. **Groq AI Brain (`JaraBrain.kt`)**: Hindi, English और Hinglish में बातचीत + JSON Intent Detection (`open_camera`, `open_app`, `web_search`, `set_reminder`, `list_reminders`, `set_alarm`)।
2. **Fish Audio TTS + Fallback Voice**: Fish Audio API Key डालने पर प्राकृतिक आवाज़ में जवाब (और key न होने पर Android Hindi TTS से आवाज़)।
3. **3D Female Avatar (`jara-avatar.html`)**: नीली-बैंगनी futuristic glow, आँखों का झपकना (blink), सिर की हल्की हलचल, और बोलते समय Lip Sync।
4. **Permission-First Security**: Mic चालू होने पर स्पष्ट indicator, Listening बंद करने का बटन, हर महत्वपूर्ण काम से पहले अनुमति dialog, और API keys के लिए इन-ऐप सुरक्षित Settings।
5. **GitHub Actions Workflow (`.github/workflows/build-apk.yml`)**: बिना Windows/PC के सीधे GitHub पर Debug APK build करने के लिए तैयार।

## मोबाइल से APK कैसे बनाएँ?
1. इस ZIP को extract करें।
2. सारी फ़ाइलें अपनी GitHub Private Repository में अपलोड करें।
3. GitHub के **Actions** टैब में जाकर **Build JARA AI Debug APK** चलाएँ।
4. Build पूरा होने पर **Artifacts** से `jara-ai-debug-apk` डाउनलोड करके इंस्टॉल करें।
