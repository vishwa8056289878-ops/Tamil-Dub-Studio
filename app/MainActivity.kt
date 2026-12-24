package com.vishwa.tamildub

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import com.chaquo.python.Python
import com.vishwa.tamildub.bridge.StudioJsBridge
import com.vishwa.tamildub.model.AppSettings
import com.vishwa.tamildub.model.DubSegment
import com.vishwa.tamildub.nativebridge.*
import com.vishwa.tamildub.service.DubForegroundService
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.FileReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : ComponentActivity() {

    private companion object {
        const val MASTER_RATE = 16000 // Matches Vosk natively; 3 hr mono 16-bit WAV = ~345 MB on disk
        const val PREFS_NAME = "tamildub_offline_v2"
    }

    private val executor = PipelineExecutor()
    private val cancelFlag = AtomicBoolean(false)
    private lateinit var ttsBridge: AndroidTtsBridge
    private var mediaPlayer: MediaPlayer? = null
    private var studioWebView: WebView? = null

    private lateinit var srcWav16k: File
    private lateinit var segmentsJsonl: File
    private lateinit var dubOutWav: File

    private var sourceName: String = "movie"
    private var totalMovieMs: Long = 0L
    private var speakerMapJson: JSONObject = JSONObject()
    private val voiceOverrides: MutableMap<String, String> = mutableMapOf()
    private var savedLocationText: String = ""

    private var settingsState = mutableStateOf(AppSettings())
    private var statusBanner = mutableStateOf("Ready (Pure Offline Full Movie)")
    private var busyState = mutableStateOf(false)
    private var hasLoadedAudio = mutableStateOf(false)
    private var hasSegments = mutableStateOf(false)
    private var hasDubOutput = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settingsState.value = loadSettings()
        ttsBridge = AndroidTtsBridge(this)

        srcWav16k = File(cacheDir, "movie_src_16k.wav")
        segmentsJsonl = File(filesDir, "movie_segments.jsonl")
        dubOutWav = File(cacheDir, "movie_dub_out_16k.wav")

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    background = Color(0xFF0D111C),
                    surface = Color(0xFF141B2D),
                    primary = Color(0xFF00F5FF),
                    secondary = Color(0xFFFF00E5),
                    onBackground = Color(0xFFEAF2FF),
                    onSurface = Color(0xFFEAF2FF)
                )
            ) {
                DubStudioScreen()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshReadinessAsync()
    }

    override fun onDestroy() {
        cancelFlag.set(true)
        DubForegroundService.stop(this)
        stopPlayback()
        ttsBridge.shutdown()
        executor.shutdown()
        studioWebView?.destroy()
        studioWebView = null
        super.onDestroy()
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Composable
    private fun DubStudioScreen() {
        var showSettings by remember { mutableStateOf(false) }
        val isBusy by busyState
        val status by statusBanner
        val audioReady by hasLoadedAudio
        val segsReady by hasSegments
        val canPlayDub by hasDubOutput

        val mediaPicker = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument()
        ) { uri: Uri? ->
            if (uri != null) handleMediaUpload(uri)
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFF0D111C))
        ) {
            // Top bar
            Surface(color = Color(0xFF101627), shadowElevation = 4.dp) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Tamil Dub Studio Offline",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF00F5FF)
                        )
                        Text(
                            text = status,
                            fontSize = 11.sp,
                            color = Color(0xFF9EB4D1),
                            maxLines = 1
                        )
                    }
                    if (isBusy) {
                        IconButton(onClick = { cancelFlag.set(true) }) {
                            Icon(Icons.Rounded.Cancel, "Cancel", tint = Color(0xFFFF5C5C))
                        }
                    }
                    IconButton(onClick = { showSettings = true }) {
                        Icon(Icons.Rounded.Settings, "Settings", tint = Color(0xFFFF00E5))
                    }
                }
            }

            // Primary action buttons
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { mediaPicker.launch(arrayOf("audio/*", "video/*")) },
                    enabled = !isBusy,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF1A2540),
                        contentColor = Color(0xFF00F5FF)
                    ),
                    border = BorderStroke(1.dp, Color(0xFF00F5FF).copy(alpha = 0.5f)),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 10.dp)
                ) {
                    Icon(Icons.Rounded.AudioFile, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Upload", fontSize = 12.sp)
                }

                Button(
                    onClick = { runFullOfflineTranslate() },
                    enabled = !isBusy && audioReady,
                    modifier = Modifier.weight(1.1f),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF00F5FF),
                        contentColor = Color(0xFF090D16)
                    ),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 10.dp)
                ) {
                    Icon(Icons.Rounded.Translate, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Translate", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }

                Button(
                    onClick = { runStreamingMovieDub() },
                    enabled = !isBusy && segsReady,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFFFF00E5),
                        contentColor = Color.White
                    ),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 10.dp)
                ) {
                    Icon(Icons.Rounded.GraphicEq, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Dub", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }

            // Embedded JS Cinema Studio
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            webViewClient = object : WebViewClient() {
                                override fun onPageFinished(view: WebView?, url: String?) {
                                    refreshReadinessAsync()
                                }
                            }
                            webChromeClient = WebChromeClient()
                            setBackgroundColor(0xFF0D111C.toInt())
                            addJavascriptInterface(
                                StudioJsBridge(
                                    onVoiceOverrideChanged = { spk, vid ->
                                        voiceOverrides[spk] = vid
                                        recastJsonlVoices(spk, vid)
                                    },
                                    onPreviewVoiceRequested = { vid ->
                                        previewCinemaVoice(vid)
                                    },
                                    onRenderRequested = {
                                        if (!busyState.value && hasSegments.value) runStreamingMovieDub()
                                    }
                                ),
                                "AndroidStudioBridge"
                            )
                            loadUrl("file:///android_asset/studio/index.html")
                            studioWebView = this
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }

            // Bottom playback & share bar
            Surface(color = Color(0xFF101627), shadowElevation = 6.dp) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = { if (srcWav16k.exists()) playFile(srcWav16k, "Playing original audio") },
                        enabled = audioReady && !isBusy,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(6.dp)
                    ) {
                        Icon(Icons.Rounded.PlayArrow, null, Modifier.size(16.dp))
                        Text("Original", fontSize = 11.sp)
                    }

                    Button(
                        onClick = { if (dubOutWav.exists()) playFile(dubOutWav, "Playing Tamil dub") },
                        enabled = canPlayDub && !isBusy,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF1E3B3E),
                            contentColor = Color(0xFF38EF7D)
                        ),
                        contentPadding = PaddingValues(6.dp)
                    ) {
                        Icon(Icons.Rounded.PlayArrow, null, Modifier.size(16.dp))
                        Text("Play Dub", fontSize = 11.sp)
                    }

                    IconButton(onClick = { stopPlayback() }) {
                        Icon(Icons.Rounded.Stop, "Stop", tint = Color(0xFFFF4D4D))
                    }

                    IconButton(onClick = { shareDubbedAudio() }, enabled = canPlayDub) {
                        Icon(Icons.Rounded.Share, "Share", tint = Color(0xFF00F5FF))
                    }
                }
            }
        }

        if (showSettings) {
            SettingsDialog(
                initial = settingsState.value,
                onDismiss = { showSettings = false },
                onSave = { updated ->
                    settingsState.value = updated
                    saveSettings(updated)
                    showSettings = false
                    jsLog("Settings saved (TTS=${updated.ttsProvider}, Duck=${updated.bgDuckPercent}%).")
                }
            )
        }
    }

    @Composable
    private fun SettingsDialog(
        initial: AppSettings,
        onDismiss: () -> Unit,
        onSave: (AppSettings) -> Unit
    ) {
        var ttsProvider by remember { mutableStateOf(initial.ttsProvider) }
        var duckPct by remember { mutableStateOf(initial.bgDuckPercent.toString()) }
        var serverUrl by remember { mutableStateOf(initial.serverUrl) }
        var sarvamKey by remember { mutableStateOf(initial.sarvamApiKey) }
        var sarvamSpeaker by remember { mutableStateOf(initial.sarvamSpeaker) }
        var geminiKey by remember { mutableStateOf(initial.geminiApiKey) }
        var geminiTtsModel by remember { mutableStateOf(initial.geminiTtsModel) }

        AlertDialog(
            onDismissRequest = onDismiss,
            containerColor = Color(0xFF141B2D),
            title = { Text("Offline Setup & Settings", color = Color(0xFF00F5FF)) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 440.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        "One-time offline setup (~70 MB total, then works in Airplane Mode):",
                        fontSize = 11.sp,
                        color = Color(0xFF9EB4D1)
                    )
                    Button(
                        onClick = {
                            onDismiss()
                            downloadOfflinePacks()
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF00F5FF),
                            contentColor = Color(0xFF090D16)
                        )
                    ) {
                        Text("Download Offline Models (Vosk + ML Kit)", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(
                            onClick = {
                                onDismiss()
                                testTamilTts()
                            },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(6.dp)
                        ) {
                            Text("Test Tamil TTS", fontSize = 11.sp)
                        }
                        OutlinedButton(
                            onClick = { openTtsSettings() },
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(6.dp)
                        ) {
                            Text("TTS Settings", fontSize = 11.sp)
                        }
                    }

                    OutlinedButton(
                        onClick = { launchInstallTtsData() },
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(6.dp)
                    ) {
                        Text("Open Google Tamil Voice Installer", fontSize = 11.sp)
                    }

                    HorizontalDivider(color = Color.White.copy(alpha = 0.1f))
                    Text("TTS Provider: android (offline) | server | sarvam | gemini_tts", fontSize = 11.sp, color = Color(0xFF9EB4D1))
                    OutlinedTextField(value = ttsProvider, onValueChange = { ttsProvider = it.trim().lowercase() }, label = { Text("TTS Provider") }, singleLine = true)
                    OutlinedTextField(
                        value = duckPct,
                        onValueChange = { duckPct = it.filter(Char::isDigit) },
                        label = { Text("Background Duck Volume (%)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true
                    )

                    HorizontalDivider(color = Color.White.copy(alpha = 0.1f))
                    Text("Optional Online TTS Fallback (leave blank for pure offline):", fontSize = 11.sp, color = Color(0xFF9EB4D1))
                    OutlinedTextField(value = serverUrl, onValueChange = { serverUrl = it.trim() }, label = { Text("Server URL") }, singleLine = true)
                    OutlinedTextField(
                        value = sarvamKey,
                        onValueChange = { sarvamKey = it },
                        label = { Text("Sarvam API Key") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true
                    )
                    OutlinedTextField(value = sarvamSpeaker, onValueChange = { sarvamSpeaker = it.trim() }, label = { Text("Sarvam Speaker") }, singleLine = true)
                    OutlinedTextField(
                        value = geminiKey,
                        onValueChange = { geminiKey = it },
                        label = { Text("Gemini API Key") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true
                    )
                    OutlinedTextField(value = geminiTtsModel, onValueChange = { geminiTtsModel = it.trim() }, label = { Text("Gemini TTS Model ID") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val duck = (duckPct.toIntOrNull() ?: 18).coerceIn(0, 80)
                    onSave(
                        AppSettings(
                            ttsProvider = ttsProvider.ifBlank { "android" },
                            serverUrl = serverUrl,
                            sarvamApiKey = sarvamKey,
                            sarvamSpeaker = sarvamSpeaker.ifBlank { "anushka" },
                            geminiApiKey = geminiKey,
                            geminiTtsModel = geminiTtsModel,
                            bgDuckPercent = duck
                        )
                    )
                }) { Text("Save", color = Color(0xFF00F5FF)) }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) { Text("Close", color = Color(0xFF9EB4D1)) }
            }
        )
    }

    private fun refreshReadinessAsync() {
        executor.runAsync {
            val voskOk = OfflineModelManager.isVoskReady(this)
            val mlkitOk = OfflineModelManager.isMlKitTamilReady()
            val ttsOk = ttsBridge.ensureInitialized()
            val diag = ttsBridge.diagnostics
            executor.postUi {
                jsEval("window.TamilDubUI.setReadiness($voskOk, $mlkitOk, $ttsOk);")
                if (!ttsOk) jsLog("TTS check: $diag")
            }
        }
    }

    private fun downloadOfflinePacks() {
        setBusy(true, "Downloading offline models...")
        jsProgress(5)
        executor.runAsync {
            try {
                OfflineModelManager.downloadAllOfflineModels(this) { msg, pct ->
                    executor.postUi {
                        statusBanner.value = msg
                        jsStatus(msg)
                        jsProgress(pct)
                        if (pct == 56 || pct == 100 || pct == 5 || pct == 65) jsLog(msg)
                    }
                }
                refreshReadinessAsync()
                executor.postUi {
                    setBusy(false, "Offline models ready!")
                }
            } catch (e: Exception) {
                executor.postUi {
                    setBusy(false, "Download failed")
                    jsStatus("Model download error: ${e.message}")
                    jsLog("ERROR download: ${e.message}")
                }
            }
        }
    }

    private fun testTamilTts() {
        executor.runAsync {
            val f = File(cacheDir, "tts_test.wav")
            val errBuf = arrayOf("")
            val ok = ttsBridge.synthesizeToWav(
                "வணக்கம்! தமிழ் ஆஃப்லைன் குரல் சரியாக வேலை செய்கிறது.",
                1.0f, 1.0f, f, errBuf
            )
            executor.postUi {
                if (ok) {
                    jsLog("TTS TEST PASSED: ${ttsBridge.diagnostics}")
                    playFile(f, "Playing Tamil TTS test")
                } else {
                    jsLog("TTS TEST FAILED: ${errBuf[0]}")
                    jsStatus(errBuf[0])
                }
            }
        }
    }

    private fun openTtsSettings() {
        try {
            startActivity(Intent("com.android.settings.TTS_SETTINGS"))
        } catch (e: Exception) {
            try { startActivity(Intent(Settings.ACTION_SETTINGS)) } catch (_: Exception) {}
        }
    }

    private fun launchInstallTtsData() {
        try {
            val intent = Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).apply {
                setPackage(AndroidTtsBridge.GOOGLE_TTS_PKG)
            }
            startActivity(intent)
        } catch (e: Exception) {
            openTtsSettings()
        }
    }

    private fun handleMediaUpload(uri: Uri) {
        stopPlayback()
        cancelFlag.set(false)
        setBusy(true, "Streaming full audio track to disk...")
        DubForegroundService.update(this, "Extracting audio track from media...")
        jsProgress(2)
        jsStatus("Decoding full movie audio straight to disk (no 360s limit)...")

        executor.runAsync {
            try {
                val display = queryDisplayName(uri) ?: "movie"
                sourceName = display.substringBeforeLast(".").replace(Regex("[^a-zA-Z0-9_-]"), "_")

                val freeMb = cacheDir.usableSpace / (1024L * 1024L)
                if (freeMb < 900L) {
                    executor.postUi { jsLog("WARN: Low free space (${freeMb} MB). A 3-hr movie needs ~1.2 GB free.") }
                }

                val durMs = AudioDecoderBridge.decodeToMonoWavFile(
                    this, uri, srcWav16k, MASTER_RATE, cancelFlag
                ) { pct, procMs, totMs ->
                    val label = "Extracting ${fmtMs(procMs)}" + if (totMs > 0) " / ${fmtMs(totMs)}" else ""
                    DubForegroundService.update(this, label)
                    executor.postUi {
                        statusBanner.value = label
                        jsProgress(pct)
                    }
                }
                totalMovieMs = durMs

                val peaks = StreamingWavIO.Reader(srcWav16k, MASTER_RATE).use { it.computeOverviewPeaks(90) }
                val peaksJson = JSONArray().apply { peaks.forEach { put(it.toDouble()) } }.toString()

                executor.postUi {
                    hasLoadedAudio.value = true
                    hasSegments.value = false
                    hasDubOutput.value = false
                    DubForegroundService.stop(this)
                    setBusy(false, "Loaded ${fmtMs(durMs)} full audio")
                    jsMeta("${display.take(18)} • ${fmtMs(durMs)}")
                    jsStatus("Full audio ready (${fmtMs(durMs)}). Tap Translate to run pure offline STT + EN→TA.")
                    jsProgress(100)
                    jsLog("Decoded full track: $display (${fmtMs(durMs)}, ${srcWav16k.length() / (1024 * 1024)} MB WAV).")
                    jsEval("window.TamilDubUI.setWaveform($peaksJson);")
                    jsEval("window.TamilDubUI.setDubData([], {});")
                }
            } catch (e: Exception) {
                DubForegroundService.stop(this)
                executor.postUi {
                    setBusy(false, "Decode error")
                    jsStatus("Decode failed: ${e.message}")
                    jsLog("ERROR decode: ${e.message}")
                }
            }
        }
    }

    private fun runFullOfflineTranslate() {
        if (!srcWav16k.exists()) return
        cancelFlag.set(false)
        setBusy(true, "Offline STT + EN→TA...")
        DubForegroundService.update(this, "Transcribing & translating movie offline...")
        jsProgress(1)
        jsStatus("Running pure offline Vosk STT -> C DSP Pitch -> ML Kit EN→TA...")

        executor.runAsync {
            try {
                if (!OfflineModelManager.isVoskReady(this) || !OfflineModelManager.isMlKitTamilReady()) {
                    throw IllegalStateException("Download Offline Models first (Settings -> Download Offline Models).")
                }
                val overridesStr = JSONObject(voiceOverrides as Map<*, *>).toString()
                val res = OfflineDubEngine.transcribeAndTranslateMovie(
                    this, srcWav16k, segmentsJsonl, overridesStr, cancelFlag
                ) { pct, procMs, totMs, lines, _ ->
                    val lbl = "Offline ${fmtMs(procMs)} / ${fmtMs(totMs)} • $lines lines"
                    DubForegroundService.update(this, lbl)
                    executor.postUi {
                        statusBanner.value = lbl
                        jsProgress(pct)
                    }
                }
                speakerMapJson = JSONObject(res.speakerMapJson)
                val previewArr = loadPreviewSegments(segmentsJsonl, 100)

                DubForegroundService.stop(this)
                executor.postUi {
                    hasSegments.value = res.lineCount > 0
                    setBusy(false, "${res.lineCount} lines, ${res.speakerCount} speakers")
                    jsProgress(100)
                    jsStatus("Done! ${res.lineCount} Tamil lines saved to disk across ${res.speakerCount} speakers. Tap Dub to render full movie.")
                    jsLog("OFFLINE TRANSLATE COMPLETE: ${res.lineCount} lines, ${res.speakerCount} speakers.")
                    jsEval("window.TamilDubUI.setDubData($previewArr, $speakerMapJson);")
                }
            } catch (e: Exception) {
                DubForegroundService.stop(this)
                executor.postUi {
                    setBusy(false, "Translate failed")
                    jsStatus("Offline translate error: ${e.message}")
                    jsLog("ERROR translate: ${e.message}")
                }
            }
        }
    }

    private fun recastJsonlVoices(speaker: String, voiceId: String) {
        if (!segmentsJsonl.exists()) return
        executor.runAsync {
            try {
                val py = Python.getInstance().getModule("dub_engine")
                val tmpOut = File(filesDir, "movie_segments_recast.jsonl")
                val ovStr = JSONObject(voiceOverrides as Map<*, *>).toString()
                val resStr = py.callAttr(
                    "recast_jsonl_voices",
                    segmentsJsonl.absolutePath,
                    tmpOut.absolutePath,
                    speakerMapJson.toString(),
                    ovStr
                ).toString()
                val res = JSONObject(resStr)
                if (res.optBoolean("ok", false)) {
                    if (tmpOut.exists()) {
                        segmentsJsonl.delete()
                        tmpOut.renameTo(segmentsJsonl)
                    }
                    speakerMapJson = res.optJSONObject("speaker_map") ?: speakerMapJson
                    val previewArr = loadPreviewSegments(segmentsJsonl, 100)
                    executor.postUi {
                        jsLog("Locked $speaker -> $voiceId across entire movie.")
                        jsEval("window.TamilDubUI.setDubData($previewArr, $speakerMapJson);")
                    }
                }
            } catch (e: Exception) {
                executor.postUi { jsLog("Recast error: ${e.message}") }
            }
        }
    }

    private fun previewCinemaVoice(voiceId: String) {
        if (busyState.value) return
        val sampleText = "வணக்கம், இது புதிய சினிமா குரல் மாதிரி."
        executor.runAsync {
            val tmpRaw = File(cacheDir, "prev_raw.wav")
            val tmpFx = File(cacheDir, "prev_fx.wav")
            val errBuf = arrayOf("")
            val ok = ttsBridge.synthesizeToWav(sampleText, 1.0f, 0.96f, tmpRaw, errBuf)
            if (!ok) {
                executor.postUi { jsLog("Preview failed: ${errBuf[0]}") }
                return@runAsync
            }
            try {
                val raw = AudioDecoderBridge.decodeFileToMonoPcm(tmpRaw, MASTER_RATE, 20)
                val fx = NativeAudioDsp.applyCinemaVoiceFx(raw, MASTER_RATE, 0.90f, 4.0f, 2.0f, 1.15f, 0.08f, 1.1f)
                val norm = NativeAudioDsp.normalizeAndLimit(fx, 0.90f)
                WavAudioWriter.writeMono16BitWav(tmpFx, norm, MASTER_RATE)
                executor.postUi { playFile(tmpFx, "Previewing $voiceId") }
            } catch (e: Exception) {
                executor.postUi { jsLog("Preview error: ${e.message}") }
            }
        }
    }

    private fun runStreamingMovieDub() {
        if (!srcWav16k.exists() || !segmentsJsonl.exists()) return
        val cfg = settingsState.value
        cancelFlag.set(false)
        setBusy(true, "Dubbing full movie...")
        DubForegroundService.update(this, "Synthesizing & mixing Tamil cinema dub...")
        jsProgress(1)
        jsStatus("Streaming full-movie Tamil TTS + C DSP cinema FX + background ducking...")

        executor.runAsync {
            try {
                val duckFactor = (cfg.bgDuckPercent / 100.0f).coerceIn(0.0f, 0.8f)
                val engine = Python.getInstance().getModule("dub_engine")
                val tmpDir = File(cacheDir, "dub_tmp")

                val lineSynthesizer = StreamingMovieMixer.LineSynthesizer { seg, outFile, errOut ->
                    val text = seg.tamilText.ifBlank { seg.originalText }
                    var remoteOk = false
                    if (cfg.ttsProvider != "android") {
                        val rStr = engine.callAttr(
                            "synthesize_tts",
                            cfg.ttsProvider,
                            text,
                            seg.voiceId,
                            seg.ttsGender,
                            seg.ttsRate,
                            seg.ttsPitch,
                            outFile.absolutePath,
                            cfg.serverUrl,
                            cfg.sarvamApiKey,
                            cfg.sarvamSpeaker,
                            cfg.geminiApiKey,
                            cfg.geminiTtsModel
                        ).toString()
                        val r = JSONObject(rStr)
                        remoteOk = r.optBoolean("ok", false) && outFile.exists() && outFile.length() > 44
                    }
                    if (remoteOk) {
                        true
                    } else {
                        ttsBridge.synthesizeToWav(text, seg.ttsPitch, seg.ttsRate, outFile, errOut)
                    }
                }

                val rendered = StreamingMovieMixer.mixMovieFromJsonl(
                    srcWav16k,
                    segmentsJsonl,
                    dubOutWav,
                    tmpDir,
                    MASTER_RATE,
                    duckFactor,
                    lineSynthesizer,
                    cancelFlag
                ) { pct, _, mixedMs, totMs, note ->
                    val lbl = "Dubbing ${fmtMs(mixedMs)} / ${fmtMs(totMs)} • $note"
                    DubForegroundService.update(this, lbl)
                    executor.postUi {
                        statusBanner.value = lbl
                        jsProgress(pct)
                    }
                }

                val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                val outName = "${sourceName}_tamil_dub_${stamp}.wav"
                val savedPath = AudioFileSaver.saveWavToMusic(this, dubOutWav, outName)
                savedLocationText = savedPath

                DubForegroundService.stop(this)
                executor.postUi {
                    hasDubOutput.value = true
                    setBusy(false, "Saved: $savedPath")
                    jsProgress(100)
                    jsStatus("Full movie dub saved ($rendered lines) -> $savedPath")
                    jsLog("MASTER MOVIE SAVED -> $savedPath")
                }
            } catch (e: Exception) {
                DubForegroundService.stop(this)
                executor.postUi {
                    setBusy(false, "Dub failed")
                    jsStatus("Dub error: ${e.message}")
                    jsLog("ERROR dub: ${e.message}")
                }
            }
        }
    }

    private fun loadPreviewSegments(jsonl: File, maxLines: Int): JSONArray {
        val arr = JSONArray()
        if (!jsonl.exists()) return arr
        try {
            BufferedReader(FileReader(jsonl)).use { br ->
                var count = 0
                while (count < maxLines) {
                    val line = br.readLine() ?: break
                    val t = line.trim()
                    if (t.isEmpty()) continue
                    arr.put(JSONObject(t))
                    count++
                }
            }
        } catch (_: Exception) {}
        return arr
    }

    private fun setBusy(busy: Boolean, banner: String) {
        busyState.value = busy
        statusBanner.value = banner
        if (busy) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun playFile(file: File, banner: String) {
        stopPlayback()
        try {
            mediaPlayer = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setOnCompletionListener {
                    statusBanner.value = if (savedLocationText.isNotEmpty()) "Saved: $savedLocationText" else "Playback finished"
                }
                prepare()
                start()
            }
            statusBanner.value = banner
        } catch (e: Exception) {
            jsLog("Playback error: ${e.message}")
        }
    }

    private fun stopPlayback() {
        mediaPlayer?.let {
            try { it.stop() } catch (_: Exception) {}
            try { it.release() } catch (_: Exception) {}
        }
        mediaPlayer = null
    }

    private fun shareDubbedAudio() {
        if (!dubOutWav.exists()) return
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", dubOutWav)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "audio/wav"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "Share Tamil Dub Audio"))
    }

    private fun fmtMs(ms: Long): String {
        val s = (ms / 1000L).coerceAtLeast(0L)
        val h = s / 3600L
        val m = (s % 3600L) / 60L
        val r = s % 60L
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, r)
        else String.format(Locale.US, "%d:%02d", m, r)
    }

    private fun jsMeta(msg: String) = jsEval("window.TamilDubUI.setMeta(${JSONObject.quote(msg)});")
    private fun jsStatus(msg: String) = jsEval("window.TamilDubUI.setStatus(${JSONObject.quote(msg)});")
    private fun jsProgress(pct: Int) = jsEval("window.TamilDubUI.setProgress($pct);")
    private fun jsLog(msg: String) = jsEval("window.TamilDubUI.appendLog(${JSONObject.quote(msg)});")

    private fun jsEval(script: String) {
        studioWebView?.post { studioWebView?.evaluateJavascript(script, null) }
    }

    private fun queryDisplayName(uri: Uri): String? {
        contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) return cursor.getString(idx)
        }
        return null
    }

    private fun loadSettings(): AppSettings {
        val p = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return AppSettings(
            ttsProvider = p.getString("tts_provider", "android") ?: "android",
            serverUrl = p.getString("server_url", "http://192.168.1.10:8000") ?: "",
            sarvamApiKey = p.getString("sarvam_key", "") ?: "",
            sarvamSpeaker = p.getString("sarvam_speaker", "anushka") ?: "anushka",
            geminiApiKey = p.getString("gemini_key", "") ?: "",
            geminiTtsModel = p.getString("gemini_tts_model", "") ?: "",
            bgDuckPercent = p.getInt("duck_pct", 18)
        )
    }

    private fun saveSettings(s: AppSettings) {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString("tts_provider", s.ttsProvider)
            .putString("server_url", s.serverUrl)
            .putString("sarvam_key", s.sarvamApiKey)
            .putString("sarvam_speaker", s.sarvamSpeaker)
            .putString("gemini_key", s.geminiApiKey)
            .putString("gemini_tts_model", s.geminiTtsModel)
            .putInt("duck_pct", s.bgDuckPercent)
            .apply()
    }
}
