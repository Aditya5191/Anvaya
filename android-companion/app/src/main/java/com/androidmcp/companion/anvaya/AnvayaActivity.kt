package com.androidmcp.companion.anvaya

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.androidmcp.companion.anvaya.agent.AnvayaAgent
import com.androidmcp.companion.anvaya.agent.LlmClient
import com.androidmcp.companion.anvaya.context.MemoryStore
import com.androidmcp.companion.anvaya.onboarding.OnboardingFlow
import com.androidmcp.companion.anvaya.service.AnvayaVoiceService
import com.androidmcp.companion.anvaya.voice.TtsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AnvayaActivity : AppCompatActivity() {

    private lateinit var prefs: SharedPreferences
    private lateinit var memoryStore: MemoryStore
    private lateinit var ttsManager: TtsManager
    private lateinit var llmClient: LlmClient
    private lateinit var agent: AnvayaAgent

    private lateinit var chatLog: LinearLayout
    private lateinit var chatScroll: ScrollView
    private lateinit var inputField: EditText
    private lateinit var sendButton: ImageButton
    private lateinit var statusText: TextView
    private lateinit var statusDot: View
    private lateinit var thinkingBar: LinearLayout

    private var ttsEnabled = true
    private var onboardingFlow: OnboardingFlow? = null
    private var isProcessing = false

    private val autoSendHandler = Handler(Looper.getMainLooper())
    private var autoSendRunnable: Runnable? = null
    private val autoSendDelay = 2500L // 2.5s after typing stops (longer for voice input)

    private var voiceService: AnvayaVoiceService? = null
    private var serviceBound = false

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val localBinder = binder as AnvayaVoiceService.LocalBinder
            voiceService = localBinder.service
            serviceBound = true
            voiceService?.onStateChanged = { state ->
                runOnUiThread { updateStatusFromServiceState(state) }
            }
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            voiceService = null
            serviceBound = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("anvaya_settings", Context.MODE_PRIVATE)

        memoryStore = MemoryStore(this)
        ttsManager = TtsManager(this)
        ttsManager.init()

        initLlmClient()

        agent = AnvayaAgent(
            context = this,
            llmClient = llmClient,
            memoryStore = memoryStore,
            onSpeak = { text -> if (ttsEnabled) ttsManager.speak(text) },
            onStatus = { status -> runOnUiThread { updateStatus(status) } },
        )

        buildUi()
        requestPermissions()
        checkOnboarding()
    }

    private val setupPromptsShown = mutableSetOf<String>()

    override fun onStart() {
        super.onStart()
        // Flags 0: attach only if the service is already running (it starts after onboarding).
        bindService(Intent(this, AnvayaVoiceService::class.java), serviceConnection, 0)
    }

    override fun onResume() {
        super.onResume()
        if (onboardingFlow == null) ensureSetupPermissions()
    }

    override fun onStop() {
        try { unbindService(serviceConnection) } catch (_: IllegalArgumentException) {}
        serviceBound = false
        voiceService = null
        super.onStop()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (onboardingFlow == null) startVoiceService()
    }

    private fun ensureSetupPermissions() {
        val name = prefs.getString("agent_name", "Anvaya") ?: "Anvaya"
        when {
            !Settings.canDrawOverlays(this) && setupPromptsShown.add("overlay") ->
                AlertDialog.Builder(this)
                    .setTitle("Talk to $name from anywhere")
                    .setMessage("Allow \"Display over other apps\" so $name can pop up when you hold the power button, even while you're in another app.")
                    .setPositiveButton("Allow") { _, _ ->
                        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                    }
                    .setNegativeButton("Later", null)
                    .show()
            !isAccessibilityEnabled() && setupPromptsShown.add("accessibility") ->
                AlertDialog.Builder(this)
                    .setTitle("Let $name control your phone")
                    .setMessage("To open apps, read the screen and tap buttons for you (like sending a WhatsApp message), turn on the \"Android MCP Accessibility Bridge\" service.")
                    .setPositiveButton("Open settings") { _, _ ->
                        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                    }
                    .setNegativeButton("Later", null)
                    .show()
        }
    }

    private fun isAccessibilityEnabled(): Boolean {
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
        return enabled.contains("$packageName/")
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("activated", false)) {
            inputField.requestFocus()
            showKeyboard()
        }
    }

    private fun initLlmClient() {
        val serverUrl = prefs.getString("llm_server_url", "http://192.168.1.100:9099") ?: "http://192.168.1.100:9099"
        val apiKey = prefs.getString("llm_api_key", "") ?: ""
        val model = prefs.getString("llm_model", "gpt-4o") ?: "gpt-4o"
        llmClient = LlmClient(baseUrl = serverUrl, apiKey = apiKey, model = model)
    }

    private fun requestPermissions() {
        val needed = mutableListOf<String>()
        listOf(
            Manifest.permission.POST_NOTIFICATIONS,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.READ_CALENDAR,
            Manifest.permission.WRITE_CALENDAR,
        ).filterTo(needed) {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (needed.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, needed.toTypedArray(), 100)
        }
    }

    // --- UI ---

    private fun buildUi() {
        val dm = resources.displayMetrics.density
        fun dp(v: Int) = (v * dm).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0D0D0D"))
        }

        // Top bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(20), dp(16), dp(20), dp(8))
            gravity = Gravity.CENTER_VERTICAL
        }

        val title = TextView(this).apply {
            text = "Anvaya"
            setTextColor(Color.WHITE)
            textSize = 24f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        statusDot = View(this).apply {
            val size = dp(10)
            layoutParams = LinearLayout.LayoutParams(size, size).apply { marginEnd = dp(12) }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#4CAF50"))
            }
        }

        val ttsBtn = TextView(this).apply {
            text = "TTS"
            setTextColor(Color.parseColor("#4CAF50"))
            textSize = 13f
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                setStroke(dp(1), Color.parseColor("#4CAF50"))
                cornerRadius = dp(16).toFloat()
            }
            setOnClickListener {
                ttsEnabled = !ttsEnabled
                setTextColor(Color.parseColor(if (ttsEnabled) "#4CAF50" else "#666666"))
                (background as GradientDrawable).setStroke(dp(1), Color.parseColor(if (ttsEnabled) "#4CAF50" else "#666666"))
                if (!ttsEnabled) ttsManager.stop()
            }
            contentDescription = "Toggle text to speech"
        }

        val settingsBtn = TextView(this).apply {
            text = "⚙"
            textSize = 22f
            setTextColor(Color.parseColor("#888888"))
            setPadding(dp(12), dp(4), dp(4), dp(4))
            setOnClickListener { showSettingsDialog() }
            contentDescription = "Open settings"
        }

        topBar.addView(title)
        topBar.addView(statusDot)
        topBar.addView(ttsBtn)
        topBar.addView(settingsBtn)

        // Status bar with thinking animation
        thinkingBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(20), dp(4), dp(20), dp(4))
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        statusText = TextView(this).apply {
            setTextColor(Color.parseColor("#9E9E9E"))
            textSize = 13f
        }
        thinkingBar.addView(statusText)

        // Chat area
        chatScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
            isFillViewport = true
            isVerticalScrollBarEnabled = false
        }
        chatLog = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        chatScroll.addView(chatLog)

        // Input row
        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12), dp(8), dp(12), dp(20))
            gravity = Gravity.CENTER_VERTICAL
        }

        val inputBg = GradientDrawable().apply {
            setColor(Color.parseColor("#1A1A1A"))
            cornerRadius = dp(24).toFloat()
        }

        inputField = EditText(this).apply {
            hint = "Speak or type..."
            setHintTextColor(Color.parseColor("#555555"))
            setTextColor(Color.WHITE)
            textSize = 16f
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEND
            background = inputBg
            setPadding(dp(20), dp(14), dp(20), dp(14))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
            minHeight = dp(48)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = "Message input. Use Wispr Flow or type your message."
            setOnEditorActionListener { _, actionId, event ->
                if (actionId == EditorInfo.IME_ACTION_SEND ||
                    (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)) {
                    onSend()
                    true
                } else false
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    scheduleAutoSend()
                }
            })
        }

        val sendBg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#1A73E8"))
        }

        sendButton = ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_media_play)
            background = sendBg
            val size = dp(48)
            layoutParams = LinearLayout.LayoutParams(size, size)
            contentDescription = "Send message"
            setOnClickListener { onSend() }
        }

        inputRow.addView(inputField)
        inputRow.addView(sendButton)

        root.addView(topBar)
        root.addView(thinkingBar)
        root.addView(chatScroll)
        root.addView(inputRow)

        setContentView(root)
    }

    // --- Auto-send (after Wispr Flow stops typing) ---

    private var lastTextLength = 0

    private fun scheduleAutoSend() {
        autoSendRunnable?.let { autoSendHandler.removeCallbacks(it) }
        val text = inputField.text.toString().trim()
        if (text.isEmpty() || isProcessing) {
            lastTextLength = 0
            return
        }

        // Only auto-send if the text length has stabilized (voice input done)
        val currentLen = text.length
        autoSendRunnable = Runnable {
            val nowText = inputField.text.toString().trim()
            if (nowText.isNotEmpty() && !isProcessing && nowText.length == currentLen) {
                onSend()
            }
        }
        autoSendHandler.postDelayed(autoSendRunnable!!, autoSendDelay)
        lastTextLength = currentLen
    }

    // --- Send ---

    private fun onSend() {
        autoSendRunnable?.let { autoSendHandler.removeCallbacks(it) }
        val text = inputField.text.toString().trim()
        if (text.isEmpty() || isProcessing) return
        inputField.setText("")
        isProcessing = true
        setInputEnabled(false)

        // If in onboarding, handle locally
        val flow = onboardingFlow
        if (flow != null && !flow.isComplete()) {
            addChatBubble(text, isUser = true)
            val response = flow.processAnswer(text)
            if (response != null) {
                addChatBubble(response, isUser = false)
                if (ttsEnabled) ttsManager.speak(response)
            }
            if (flow.isComplete()) {
                onboardingFlow = null
                prefs.edit().putString("agent_name", flow.getAgentName()).apply()
                startVoiceService()
                inputField.postDelayed({ ensureSetupPermissions() }, 4000)
            }
            isProcessing = false
            setInputEnabled(true)
            return
        }

        addChatBubble(text, isUser = true)
        showThinking(true)

        lifecycleScope.launch {
            val response = try {
                agent.processUserMessage(text)
            } catch (e: Exception) {
                "Sorry, something went wrong: ${e.message}"
            }
            showThinking(false)
            addChatBubble(response, isUser = false)
            if (ttsEnabled) ttsManager.speak(response)
            isProcessing = false
            setInputEnabled(true)
        }
    }

    // --- Chat bubbles ---

    private fun addChatBubble(text: String, isUser: Boolean) {
        runOnUiThread {
            val dm = resources.displayMetrics.density
            fun dp(v: Int) = (v * dm).toInt()

            val bubbleBg = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(Color.parseColor(if (isUser) "#1A73E8" else "#1E1E1E"))
            }

            val bubble = TextView(this).apply {
                this.text = text
                textSize = 15f
                setTextColor(Color.WHITE)
                setPadding(dp(14), dp(10), dp(14), dp(10))
                background = bubbleBg
                val params = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    topMargin = dp(4)
                    bottomMargin = dp(4)
                    marginStart = if (isUser) dp(60) else 0
                    marginEnd = if (isUser) 0 else dp(60)
                    gravity = if (isUser) Gravity.END else Gravity.START
                }
                layoutParams = params
                contentDescription = "${if (isUser) "You" else "Anvaya"}: $text"
            }
            chatLog.addView(bubble)
            chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
        }
    }

    // --- Thinking animation ---

    private var thinkingAnimator: ValueAnimator? = null
    private var thinkingDots: List<View>? = null
    private var dotPulse: ObjectAnimator? = null

    private fun showThinking(show: Boolean) {
        runOnUiThread {
            if (show) {
                thinkingBar.visibility = View.VISIBLE
                statusText.text = "Thinking"

                if (thinkingDots == null) {
                    val dm = resources.displayMetrics.density
                    val dots = (0..2).map { i ->
                        View(this).apply {
                            val size = (6 * dm).toInt()
                            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                                marginStart = (4 * dm).toInt()
                            }
                            background = GradientDrawable().apply {
                                shape = GradientDrawable.OVAL
                                setColor(Color.parseColor("#9E9E9E"))
                            }
                            alpha = 0.3f
                        }
                    }
                    dots.forEach { thinkingBar.addView(it) }
                    thinkingDots = dots
                }

                thinkingAnimator?.cancel()
                thinkingAnimator = ValueAnimator.ofInt(0, 3).apply {
                    duration = 1200
                    repeatCount = ValueAnimator.INFINITE
                    addUpdateListener { anim ->
                        val active = anim.animatedValue as Int
                        thinkingDots?.forEachIndexed { i, dot ->
                            dot.alpha = if (i == active % 3) 1.0f else 0.3f
                        }
                    }
                    start()
                }

                dotPulse?.cancel()
                dotPulse = ObjectAnimator.ofFloat(statusDot, "alpha", 1f, 0.3f, 1f).apply {
                    duration = 1000
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = AccelerateDecelerateInterpolator()
                    start()
                }
            } else {
                thinkingAnimator?.cancel()
                dotPulse?.cancel()
                dotPulse = null
                thinkingBar.visibility = View.GONE
                thinkingDots?.forEach { thinkingBar.removeView(it) }
                thinkingDots = null
                statusDot.alpha = 1f
            }
        }
    }

    private fun updateStatus(status: String) {
        if (status.isEmpty()) {
            showThinking(false)
        } else {
            thinkingBar.visibility = View.VISIBLE
            statusText.text = status
        }
    }

    private fun updateStatusFromServiceState(state: AnvayaVoiceService.State) {
        val dot = statusDot.background as? GradientDrawable ?: return
        when (state) {
            AnvayaVoiceService.State.IDLE -> {
                dot.setColor(Color.parseColor("#4CAF50"))
            }
            AnvayaVoiceService.State.ACTIVATED -> {
                dot.setColor(Color.parseColor("#FF9800"))
            }
            AnvayaVoiceService.State.THINKING -> {
                dot.setColor(Color.parseColor("#2196F3"))
            }
        }
    }

    private fun setInputEnabled(enabled: Boolean) {
        runOnUiThread {
            inputField.isEnabled = enabled
            sendButton.isEnabled = enabled
            sendButton.alpha = if (enabled) 1f else 0.5f
        }
    }

    private fun showKeyboard() {
        inputField.postDelayed({
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.showSoftInput(inputField, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }, 300)
    }

    // --- Onboarding ---

    private fun checkOnboarding() {
        val profile = memoryStore.getUserProfile()
        if (profile == null || !profile.onboardingComplete) {
            onboardingFlow = OnboardingFlow(memoryStore)
            val firstQ = onboardingFlow!!.getCurrentQuestion()
            addChatBubble(firstQ, isUser = false)
            if (ttsEnabled) ttsManager.speak(firstQ)
        } else {
            val name = profile.name ?: "there"
            val greeting = "Hi $name! How can I help?"
            addChatBubble(greeting, isUser = false)
            if (ttsEnabled) ttsManager.speak(greeting)
            startVoiceService()
        }
    }

    private fun startVoiceService() {
        AnvayaVoiceService.start(this)
    }

    // --- Settings ---

    private fun showSettingsDialog() {
        val dm = resources.displayMetrics.density
        fun dp(v: Int) = (v * dm).toInt()

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(16), dp(24), dp(8))
        }

        fun label(text: String) = TextView(this).apply {
            this.text = text
            setTextColor(Color.parseColor("#BBBBBB"))
            textSize = 12f
            setPadding(0, dp(12), 0, dp(4))
        }

        fun field(prefKey: String, default: String) = EditText(this).apply {
            setText(prefs.getString(prefKey, default))
            setTextColor(Color.WHITE)
            textSize = 14f
            setBackgroundColor(Color.parseColor("#1A1A1A"))
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }

        val urlInput = field("llm_server_url", "http://192.168.1.100:9099")
        val keyInput = field("llm_api_key", "").apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val modelInput = field("llm_model", "gpt-4o")
        val agentNameInput = field("agent_name", "anvaya")

        layout.addView(label("LLM Server URL"))
        layout.addView(urlInput)
        layout.addView(label("API Key (optional)"))
        layout.addView(keyInput)
        layout.addView(label("Model"))
        layout.addView(modelInput)
        layout.addView(label("Assistant name"))
        layout.addView(agentNameInput)

        val voiceBtn = Button(this).apply {
            text = "Choose voice"
            contentDescription = "Choose how the assistant sounds"
            setOnClickListener { showVoicePicker() }
        }
        layout.addView(voiceBtn)

        val clearBtn = Button(this).apply {
            text = "Clear All Memory"
            setOnClickListener {
                memoryStore.clearAllMemory()
                agent.clearSession()
                Toast.makeText(this@AnvayaActivity, "Memory cleared", Toast.LENGTH_SHORT).show()
            }
        }
        layout.addView(clearBtn)

        AlertDialog.Builder(this, com.google.android.material.R.style.ThemeOverlay_Material3_MaterialAlertDialog)
            .setTitle("Settings")
            .setView(layout)
            .setPositiveButton("Save") { _, _ ->
                val url = urlInput.text.toString().trim()
                val key = keyInput.text.toString().trim()
                val model = modelInput.text.toString().trim()
                val agentName = agentNameInput.text.toString().trim()
                prefs.edit()
                    .putString("llm_server_url", url)
                    .putString("llm_api_key", key)
                    .putString("llm_model", model)
                    .putString("agent_name", agentName)
                    .apply()
                llmClient = LlmClient(baseUrl = url, apiKey = key, model = model)
                agent = AnvayaAgent(
                    context = this,
                    llmClient = llmClient,
                    memoryStore = memoryStore,
                    onSpeak = { text -> if (ttsEnabled) ttsManager.speak(text) },
                    onStatus = { status -> runOnUiThread { updateStatus(status) } },
                )
                voiceService?.reloadSettings()
                Toast.makeText(this, "Settings saved", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showVoicePicker() {
        val voices = ttsManager.voiceOptions()
        val agentName = prefs.getString("agent_name", "Anvaya") ?: "Anvaya"
        val current = ttsManager.currentVoiceId()
        var chosen = voices.indexOfFirst { it.id == current }.coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("Choose a voice (tap to hear)")
            .setSingleChoiceItems(voices.map { it.label }.toTypedArray(), chosen) { _, which ->
                chosen = which
                ttsManager.preview(voices[which], agentName)
            }
            .setPositiveButton("Use this voice") { _, _ ->
                ttsManager.stop()
                ttsManager.setVoice(voices[chosen].id)
                voiceService?.reloadSettings()
                Toast.makeText(this, "Voice saved", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel") { _, _ ->
                ttsManager.stop()
                ttsManager.applySavedVoice()
            }
            .show()
    }

    override fun onDestroy() {
        autoSendRunnable?.let { autoSendHandler.removeCallbacks(it) }
        ttsManager.shutdown()
        llmClient.close()
        super.onDestroy()
    }
}
