package com.androidmcp.companion.anvaya.service

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.IBinder
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import androidx.core.app.NotificationCompat
import com.androidmcp.companion.anvaya.AnvayaActivity
import com.androidmcp.companion.anvaya.agent.AnvayaAgent
import com.androidmcp.companion.anvaya.agent.LlmClient
import com.androidmcp.companion.anvaya.context.MemoryStore
import com.androidmcp.companion.anvaya.voice.TtsManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Hosts the floating assistant panel. Opened by the phone's assistant gesture (Anvaya is the
 * default digital assistant), the notification's Talk button, or the app itself.
 */
class AnvayaVoiceService : Service() {

    companion object {
        const val CHANNEL_ID = "anvaya_voice"
        const val NOTIFICATION_ID = 2001
        const val ACTION_ACTIVATE = "com.androidmcp.companion.anvaya.ACTIVATE"
        const val ACTION_TRIGGER = "com.androidmcp.companion.anvaya.TRIGGER"
        const val ACTION_STOP = "com.androidmcp.companion.anvaya.STOP_SERVICE"
        private const val UNLOCK_WAIT_MS = 20_000L

        fun start(context: Context) {
            context.startForegroundService(Intent(context, AnvayaVoiceService::class.java))
        }
    }

    enum class State { IDLE, ACTIVATED, THINKING }

    inner class LocalBinder : Binder() {
        val service get() = this@AnvayaVoiceService
    }

    private val binder = LocalBinder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val prefs by lazy { getSharedPreferences("anvaya_settings", Context.MODE_PRIVATE) }

    private var overlay: AssistantOverlay? = null
    private var memoryStore: MemoryStore? = null
    private var tts: TtsManager? = null
    private var llmClient: LlmClient? = null
    private var agent: AnvayaAgent? = null

    private var state = State.IDLE
    var onStateChanged: ((State) -> Unit)? = null

    private var pendingUntil = 0L

    private val agentName get() = (prefs.getString("agent_name", "Anvaya") ?: "Anvaya").ifBlank { "Anvaya" }

    private val unlockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (SystemClock.elapsedRealtime() < pendingUntil) {
                pendingUntil = 0L
                activate()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        try {
            startForeground(
                NOTIFICATION_ID,
                buildNotification(idleText()),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } catch (_: Exception) {
            stopSelf()
            return
        }
        tts = TtsManager(this).also { it.init() }
        memoryStore = MemoryStore(this)
        registerReceiver(unlockReceiver, IntentFilter(Intent.ACTION_USER_PRESENT))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_ACTIVATE -> activate()
            ACTION_TRIGGER -> onTrigger()
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        try { unregisterReceiver(unlockReceiver) } catch (_: Exception) {}
        overlay?.dismiss()
        tts?.shutdown()
        llmClient?.close()
        scope.cancel()
        super.onDestroy()
    }

    fun reloadSettings() {
        llmClient?.close()
        llmClient = null
        agent = null
        tts?.applySavedVoice()
        if (state == State.IDLE) updateNotification(idleText())
    }

    fun getState(): State = state

    private fun idleText() = "Hold the power button to talk to $agentName"

    private fun onTrigger() {
        buzz()
        val locked = getSystemService(KeyguardManager::class.java).isKeyguardLocked
        if (locked) {
            // Controlling apps needs an unlocked phone; open the panel as soon as the user unlocks.
            pendingUntil = SystemClock.elapsedRealtime() + UNLOCK_WAIT_MS
            updateNotification("Unlock to talk to $agentName")
        } else {
            activate()
        }
    }

    fun activate() {
        if (state == State.ACTIVATED || state == State.THINKING) return
        setState(State.ACTIVATED)
        updateNotification("$agentName is listening…")

        if (Settings.canDrawOverlays(this)) {
            val o = overlay ?: AssistantOverlay(
                this, agentName,
                onSubmit = ::handleQuery,
                onDismiss = ::onOverlayDismissed,
            ).also { overlay = it }
            o.show()
        } else {
            try {
                startActivity(
                    Intent(this, AnvayaActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        .putExtra("activated", true),
                )
            } catch (_: Exception) {}
            setState(State.IDLE)
            updateNotification(idleText())
        }
    }

    private fun handleQuery(text: String) {
        setState(State.THINKING)
        updateNotification("Thinking…")
        overlay?.setThinking()
        scope.launch {
            val reply = try {
                ensureAgent().processUserMessage(text)
            } catch (e: Exception) {
                "Sorry, something went wrong: ${e.message}"
            }
            overlay?.showResponse(reply)
            speak(reply)
            setState(State.ACTIVATED)
            updateNotification("$agentName is listening…")
        }
    }

    private fun onOverlayDismissed() {
        overlay = null
        setState(State.IDLE)
        updateNotification(idleText())
    }

    private fun ensureAgent(): AnvayaAgent {
        agent?.let { return it }
        val client = LlmClient(
            baseUrl = prefs.getString("llm_server_url", "http://192.168.1.100:9099") ?: "",
            apiKey = prefs.getString("llm_api_key", "") ?: "",
            model = prefs.getString("llm_model", "gpt-4o") ?: "gpt-4o",
        )
        llmClient = client
        val store = memoryStore ?: MemoryStore(this).also { memoryStore = it }
        return AnvayaAgent(
            context = this,
            llmClient = client,
            memoryStore = store,
            onSpeak = {},
            onStatus = { status -> scope.launch { overlay?.setStatus(status) } },
        ).also { agent = it }
    }

    private fun speak(text: String) {
        val pace = memoryStore?.getUserProfile()?.speechPace
        tts?.setRate(when (pace) { "slow" -> 0.8f; "fast" -> 1.25f; else -> 1.0f })
        tts?.speak(text)
    }

    private fun buzz() {
        try {
            getSystemService(Vibrator::class.java)
                ?.vibrate(VibrationEffect.createOneShot(40, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {}
    }

    private fun setState(newState: State) {
        state = newState
        onStateChanged?.invoke(newState)
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID, "Anvaya Assistant", NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Keeps Anvaya ready to open from the assistant gesture"
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val activateIntent = PendingIntent.getService(
            this, 2,
            Intent(this, AnvayaVoiceService::class.java).apply { action = ACTION_ACTIVATE },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, AnvayaVoiceService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(agentName)
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(activateIntent)
            .addAction(android.R.drawable.ic_btn_speak_now, "Talk", activateIntent)
            .addAction(android.R.drawable.ic_delete, "Stop", stopIntent)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun updateNotification(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(text))
    }
}
