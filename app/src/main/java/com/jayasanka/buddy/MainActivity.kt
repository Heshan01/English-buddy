package com.jayasanka.buddy

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.*
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import java.util.Locale

class MainActivity : ComponentActivity() {
    private lateinit var store: Store
    private lateinit var tts: TextToSpeech
    private var recognizer: SpeechRecognizer? = null
    private val history = mutableStateListOf<Msg>()
    private var status by mutableStateOf("Tap and speak")
    private var screen by mutableStateOf("chat")
    private var busy by mutableStateOf(false)
    private var handsFree by mutableStateOf(false)
    private var lang = "en-US"

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) listen(lang) else status = "Microphone permission one"
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        store = Store(this)
        history.addAll(store.history())
        if (store.key.isEmpty()) screen = "key"
        tts = TextToSpeech(this) {}
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) { runOnUiThread { status = "Tap and speak" } }
            override fun onDone(id: String?) {
                runOnUiThread {
                    status = "Tap and speak"
                    if (handsFree && screen == "chat") listen(lang)
                }
            }
        })
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) {
                    Box(Modifier.safeDrawingPadding().padding(16.dp)) {
                        when (screen) {
                            "key" -> KeyScreen()
                            "settings" -> SettingsScreen()
                            else -> ChatScreen()
                        }
                    }
                }
            }
        }
    }

    private fun listen(language: String) {
        lang = language
        if (busy) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            permission.launch(Manifest.permission.RECORD_AUDIO); return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { status = "Google speech services install karanna"; return }
        tts.stop()
        recognizer?.destroy()
        recognizer = SpeechRecognizer.createSpeechRecognizer(this).also { r ->
            r.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(p: Bundle?) { status = "Listening..." }
                override fun onResults(res: Bundle?) {
                    val text = res?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                    if (text.isNullOrBlank()) status = "Tap and speak" else send(text)
                }
                override fun onError(e: Int) { status = "Ahune na (code $e). Aye tap karanna" }
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(v: Float) {}
                override fun onBufferReceived(b: ByteArray?) {}
                override fun onEndOfSpeech() { status = "..." }
                override fun onPartialResults(p: Bundle?) {}
                override fun onEvent(t: Int, p: Bundle?) {}
            })
            r.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language))
        }
    }

    private fun send(text: String) {
        history.add(Msg("user", text))
        store.saveHistory(history)
        busy = true
        status = "Thinking..."
        lifecycleScope.launch {
            try {
                val past = history.toList()
                val raw = withContext(Dispatchers.IO) { askGemini(store.key, store.model, store.memories(), past) }
                val reply = applyMemory(raw)
                history.add(Msg("model", reply))
                store.saveHistory(history)
                speak(reply)
            } catch (e: Exception) {
                status = e.message ?: "Network error"
            } finally {
                busy = false
            }
        }
    }

    private fun applyMemory(raw: String): String {
        val tag = Regex("\\[(MEMORY|FORGET):\\s*(.*?)\\]")
        val list = store.memories().toMutableList()
        tag.findAll(raw).forEach {
            val (type, fact) = it.destructured
            if (type == "FORGET") list.remove(fact) else if (fact !in list) list.add(fact)
        }
        store.saveMemories(list)
        return raw.replace(tag, "").trim().ifEmpty { "Okay." }
    }

    private fun speak(text: String) {
        status = "Speaking..."
        val sinhala = text.any { it in '\u0D80'..'\u0DFF' }
        tts.language = if (sinhala) Locale("si", "LK") else Locale.US
        tts.setSpeechRate(store.rate)
        tts.speak(text.replace("*", ""), TextToSpeech.QUEUE_FLUSH, null, "reply")
    }

    private fun stopAll() {
        handsFree = false
        recognizer?.cancel()
        tts.stop()
        if (!busy) status = "Tap and speak"
    }

    @Composable
    private fun ChatScreen() {
        val list = rememberLazyListState()
        LaunchedEffect(history.size) { if (history.isNotEmpty()) list.animateScrollToItem(history.lastIndex) }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Hi Jayasanka", fontSize = 22.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = { stopAll(); screen = "settings" }) { Text("Settings") }
            }
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list) {
                items(history) { m ->
                    Card(onClick = { if (m.role == "model") speak(m.text) }, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Column(Modifier.padding(12.dp)) {
                            Text(if (m.role == "user") "You" else "Buddy", color = MaterialTheme.colorScheme.primary)
                            Text(m.text)
                        }
                    }
                }
            }
            Text(status, Modifier.padding(8.dp))
            Button(onClick = { listen("en-US") }, enabled = !busy, shape = CircleShape, modifier = Modifier.size(120.dp)) {
                Text("SPEAK", fontSize = 18.sp)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { listen("si-LK") }, enabled = !busy) { Text("සිංහලෙන්") }
                TextButton(onClick = { stopAll() }) { Text("Stop") }
                Text("Auto ")
                Switch(checked = handsFree, onCheckedChange = { handsFree = it })
            }
        }
    }

    @Composable
    private fun KeyScreen() {
        var key by remember { mutableStateOf("") }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Gemini API key eka danna", fontSize = 22.sp)
            OutlinedTextField(key, { key = it }, Modifier.fillMaxWidth(), visualTransformation = PasswordVisualTransformation(), singleLine = true)
            Button(onClick = { store.key = key; screen = "chat" }, enabled = key.isNotBlank()) { Text("Save") }
            Text("aistudio.google.com walin key ekak ganna puluwan.")
        }
    }

    @Composable
    private fun SettingsScreen() {
        var key by remember { mutableStateOf(store.key) }
        var model by remember { mutableStateOf(store.model) }
        var rate by remember { mutableFloatStateOf(store.rate) }
        var memories by remember { mutableStateOf(store.memories()) }
        fun back() {
            if (key.isNotBlank()) store.key = key
            if (model.isNotBlank()) store.model = model
            store.rate = rate
            screen = "chat"
        }
        BackHandler { back() }
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = { back() }) { Text("Save & Back") }
            OutlinedTextField(key, { key = it }, Modifier.fillMaxWidth(), label = { Text("API key") }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
            OutlinedTextField(model, { model = it }, Modifier.fillMaxWidth(), label = { Text("Model") }, singleLine = true)
            Text("Katha karana wegaya: ${"%.1f".format(rate)}")
            Slider(rate, { rate = it }, valueRange = 0.5f..1.5f)
            Text("Memory", fontSize = 20.sp)
            Text("Nama: Jayasanka Isuru (permanent)")
            memories.forEach { m ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(m, Modifier.weight(1f))
                    TextButton(onClick = { memories = memories - m; store.saveMemories(memories) }) { Text("Delete") }
                }
            }
            OutlinedButton(onClick = { history.clear(); store.saveHistory(history) }) { Text("History clear karanna") }
        }
    }

    override fun onStop() { super.onStop(); stopAll() }
    override fun onDestroy() { recognizer?.destroy(); tts.shutdown(); super.onDestroy() }
}
