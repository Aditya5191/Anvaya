package com.androidmcp.companion.anvaya.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Speaks replies with Sarvam Bulbul voices (fetched as MP3 through the PC proxy, which holds the
 * API key) and falls back to the phone's own Google TTS voices when Sarvam is unavailable.
 */
class TtsManager(private val appContext: Context) {
    companion object {
        private const val GOOGLE_TTS = "com.google.android.tts"
        const val PREF_VOICE = "tts_voice"
        private const val SARVAM_PREFIX = "sarvam:"
        const val DEFAULT_VOICE = "${SARVAM_PREFIX}simran_en_sales"
        private val DEVANAGARI = Regex("[\\u0900-\\u097F]")

        private val SARVAM_SPEAKERS = listOf(
            "simran_en_sales" to "Simran · female",
            "aparna_hi_customer" to "Aparna · female, Hindi-English",
            "aarti_hi_customer" to "Aarti · female, Hindi-English",
            "sunny_en_social" to "Sunny · male",
            "rohan_en_recovery" to "Rohan · male",
            "shubh_hi_customer" to "Shubh · male, Hindi-English",
        )
    }

    data class VoiceOption(val id: String, val label: String)

    private var tts: TextToSpeech? = null
    private val ready = AtomicBoolean(false)
    private val utteranceCounter = AtomicInteger(0)
    private var speechRate = 1.0f
    private val prefs = appContext.getSharedPreferences("anvaya_settings", Context.MODE_PRIVATE)
    private var englishVoice: Voice? = null
    private var hindiVoice: Voice? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var speakJob: Job? = null
    private var player: MediaPlayer? = null

    private val selectedId get() = prefs.getString(PREF_VOICE, null) ?: DEFAULT_VOICE

    fun init(onReady: () -> Unit = {}) {
        val listener = TextToSpeech.OnInitListener { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.setSpeechRate(speechRate)
                applySavedVoice()
                ready.set(true)
                onReady()
            }
        }
        // Google's engine ships the natural en-IN / hi-IN voices; the OEM default engine often doesn't.
        tts = if (isInstalled(GOOGLE_TTS)) {
            TextToSpeech(appContext.applicationContext, listener, GOOGLE_TTS)
        } else {
            TextToSpeech(appContext.applicationContext, listener)
        }
    }

    private fun isInstalled(pkg: String) = try {
        appContext.packageManager.getPackageInfo(pkg, 0)
        true
    } catch (_: Exception) {
        false
    }

    // --- Phone (Google TTS) voices, used directly or as the offline fallback ---

    private fun installedVoices(): List<Voice> =
        tts?.voices.orEmpty().filter { TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features }

    private fun bestVoice(voices: List<Voice>, language: String): Voice? =
        voices.filter { it.locale.language == language && it.locale.country == "IN" }
            .maxWithOrNull(compareBy<Voice>({ it.quality }, { it.isNetworkConnectionRequired }))

    fun applySavedVoice() {
        val engine = tts ?: return
        val voices = installedVoices()
        val saved = selectedId
        englishVoice = voices.firstOrNull { it.name == saved && it.locale.language == "en" } ?: bestVoice(voices, "en")
        hindiVoice = voices.firstOrNull { it.name == saved && it.locale.language == "hi" } ?: bestVoice(voices, "hi")
        val primary = voices.firstOrNull { it.name == saved } ?: englishVoice
        if (primary != null) engine.voice = primary else engine.language = Locale("en", "IN")
    }

    private fun describe(v: Voice): String {
        val lang = if (v.locale.language == "hi") "Hindi" else "Indian English"
        val code = Regex("-x-([a-z]{3})").find(v.name)?.groupValues?.get(1)?.uppercase() ?: v.name
        val quality = when {
            v.quality >= Voice.QUALITY_VERY_HIGH -> "HD"
            v.quality >= Voice.QUALITY_HIGH -> "High"
            else -> "Standard"
        }
        val net = if (v.isNetworkConnectionRequired) "online" else "offline"
        return "Phone · $lang $code · $quality, $net"
    }

    /** Sarvam voices first (most natural), then the phone's Indian English / Hindi voices. */
    fun voiceOptions(): List<VoiceOption> {
        val sarvam = SARVAM_SPEAKERS.map { (id, label) -> VoiceOption(SARVAM_PREFIX + id, "Sarvam · $label") }
        val phone = installedVoices()
            .filter { it.locale.country == "IN" && it.locale.language in setOf("en", "hi") }
            .sortedWith(compareBy<Voice>({ it.locale.language != "en" }, { -it.quality }, { it.name }))
            .map { VoiceOption(it.name, describe(it)) }
        return sarvam + phone
    }

    fun currentVoiceId(): String = selectedId

    fun setVoice(id: String) {
        prefs.edit().putString(PREF_VOICE, id).apply()
        applySavedVoice()
    }

    fun preview(option: VoiceOption, agentName: String) {
        val sample = "Hi! I'm $agentName. Shall I message Rochelle or check your calendar?"
        if (option.id.startsWith(SARVAM_PREFIX)) {
            speakSarvam(sample, option.id.removePrefix(SARVAM_PREFIX))
        } else {
            stop()
            installedVoices().firstOrNull { it.name == option.id }?.let { tts?.voice = it }
            tts?.speak(sample, TextToSpeech.QUEUE_FLUSH, null, "preview")
        }
    }

    // --- Speaking ---

    fun speak(text: String) {
        val id = selectedId
        if (id.startsWith(SARVAM_PREFIX)) speakSarvam(text, id.removePrefix(SARVAM_PREFIX)) else speakLocal(text)
    }

    private fun speakLocal(text: String) {
        if (!ready.get()) return
        val engine = tts ?: return
        val target = if (DEVANAGARI.containsMatchIn(text) && hindiVoice != null) hindiVoice else englishVoice
        if (target != null && engine.voice?.name != target.name) engine.voice = target
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "utt_${utteranceCounter.incrementAndGet()}")
    }

    private fun speakSarvam(text: String, speaker: String) {
        stop()
        speakJob = scope.launch {
            val audio = try {
                fetchSarvam(text, speaker)
            } catch (_: Exception) {
                null
            }
            withContext(Dispatchers.Main) {
                if (audio == null) speakLocal(text) else play(audio)
            }
        }
    }

    private fun fetchSarvam(text: String, speaker: String): ByteArray {
        val base = (prefs.getString("llm_server_url", "") ?: "").trimEnd('/')
        val conn = URL("$base/v1/tts").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.connectTimeout = 4000
            conn.readTimeout = 20000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            val body = JSONObject()
                .put("text", text.take(2400))
                .put("speaker", speaker)
                .put("language_code", if (DEVANAGARI.containsMatchIn(text)) "hi-IN" else "en-IN")
                .put("pace", speechRate.toDouble())
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            if (conn.responseCode != 200) throw IllegalStateException("TTS HTTP ${conn.responseCode}")
            return conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    private fun play(audio: ByteArray) {
        val file = File(appContext.cacheDir, "tts_${utteranceCounter.incrementAndGet()}.mp3")
        file.writeBytes(audio)
        player = MediaPlayer().apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            setDataSource(file.absolutePath)
            setOnCompletionListener {
                it.release()
                if (player === it) player = null
                file.delete()
            }
            prepare()
            start()
        }
    }

    fun stop() {
        speakJob?.cancel()
        speakJob = null
        player?.let {
            try { it.stop() } catch (_: Exception) {}
            it.release()
        }
        player = null
        tts?.stop()
    }

    fun setRate(rate: Float) {
        speechRate = rate.coerceIn(0.5f, 2.0f)
        tts?.setSpeechRate(speechRate)
    }

    fun shutdown() {
        stop()
        scope.cancel()
        tts?.shutdown()
        tts = null
        ready.set(false)
    }
}
