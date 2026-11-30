package com.androidmcp.companion.anvaya.service

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/** Floating "island" panel shown over other apps when the wake word is heard. */
class AssistantOverlay(
    context: Context,
    private val agentName: String,
    private val onSubmit: (String) -> Unit,
    private val onDismiss: () -> Unit,
) {
    private val ctx = ContextThemeWrapper(context, android.R.style.Theme_DeviceDefault)
    private val wm = context.getSystemService(WindowManager::class.java)
    private val imm = context.getSystemService(InputMethodManager::class.java)
    private val handler = Handler(Looper.getMainLooper())

    private var panel: LinearLayout? = null
    private lateinit var params: WindowManager.LayoutParams
    private lateinit var dot: View
    private lateinit var statusText: TextView
    private lateinit var replyText: TextView
    private lateinit var input: EditText

    private var pulse: ObjectAnimator? = null
    private var dotsAnim: ValueAnimator? = null
    private var thinkingLabel = "Thinking"
    private var busy = false

    private val autoSendDelayMs = 2500L
    private val idleDismissMs = 25_000L
    private val autoSend = Runnable { submitIfStable() }
    private val idleDismiss = Runnable { if (!busy) dismiss() }
    private var pendingLength = -1

    val isShowing get() = panel != null

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()

    fun show() {
        if (panel == null) build()
        setListening()
    }

    private fun build() {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(14))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F5000000"))
                cornerRadius = dp(28).toFloat()
            }
            elevation = dp(8).toFloat()
        }

        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        dot = View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(12), dp(12)).apply { marginEnd = dp(10) }
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL }
        }
        statusText = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val close = TextView(ctx).apply {
            text = "✕"
            setTextColor(Color.parseColor("#9E9E9E"))
            textSize = 18f
            setPadding(dp(14), dp(4), dp(4), dp(4))
            contentDescription = "Close assistant"
            setOnClickListener { dismiss() }
        }
        header.addView(dot)
        header.addView(statusText)
        header.addView(close)

        replyText = TextView(ctx).apply {
            setTextColor(Color.parseColor("#E0E0E0"))
            textSize = 15f
            setPadding(0, dp(10), 0, 0)
            maxLines = 8
            visibility = View.GONE
        }

        input = EditText(ctx).apply {
            hint = "Speak or type…"
            setHintTextColor(Color.parseColor("#777777"))
            setTextColor(Color.WHITE)
            textSize = 16f
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#1F1F1F"))
                cornerRadius = dp(20).toFloat()
            }
            setPadding(dp(16), dp(12), dp(16), dp(12))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(12) }
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEND
            contentDescription = "Tell $agentName what to do"
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) { submit(); true } else false
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) = scheduleAutoSend()
            })
        }

        root.addView(header)
        root.addView(replyText)
        root.addView(input)

        params = WindowManager.LayoutParams(
            ctx.resources.displayMetrics.widthPixels - dp(24),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(32)
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        }

        root.scaleX = 0.4f
        root.scaleY = 0.4f
        root.alpha = 0f
        wm.addView(root, params)
        root.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(220).start()
        panel = root
    }

    fun setListening() {
        val root = panel ?: return
        busy = false
        stopDots()
        statusText.text = "$agentName is listening"
        setDot("#FF9800", pulsing = true)
        setInteractive(true)
        input.visibility = View.VISIBLE
        input.isEnabled = true
        input.requestFocus()
        root.postDelayed({ imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT) }, 250)
        resetIdleTimer()
    }

    fun setThinking() {
        if (panel == null) return
        busy = true
        handler.removeCallbacks(idleDismiss)
        handler.removeCallbacks(autoSend)
        imm.hideSoftInputFromWindow(input.windowToken, 0)
        input.visibility = View.GONE
        replyText.visibility = View.GONE
        thinkingLabel = "Thinking"
        setDot("#2196F3", pulsing = true)
        startDots()
        // Let the phone's own app keep focus and touches while tools run.
        setInteractive(false)
    }

    fun setStatus(status: String) {
        if (!busy || status.isBlank()) return
        thinkingLabel = when {
            status.startsWith("Running: ") -> "Working: " + status.removePrefix("Running: ").replace('_', ' ')
            status.startsWith("Executing") -> "Working"
            else -> "Thinking"
        }
    }

    fun showResponse(text: String) {
        if (panel == null) return
        stopDots()
        replyText.text = text
        replyText.visibility = View.VISIBLE
        statusText.text = agentName
        setDot("#4CAF50", pulsing = false)
        busy = false
        setInteractive(true)
        input.setText("")
        input.visibility = View.VISIBLE
        input.isEnabled = true
        input.requestFocus()
        resetIdleTimer()
    }

    fun dismiss() {
        val root = panel ?: return
        panel = null
        handler.removeCallbacksAndMessages(null)
        stopDots()
        pulse?.cancel()
        try { imm.hideSoftInputFromWindow(input.windowToken, 0) } catch (_: Exception) {}
        try { wm.removeView(root) } catch (_: Exception) {}
        onDismiss()
    }

    private fun submit() {
        val text = input.text.toString().trim()
        if (text.isEmpty() || busy) return
        handler.removeCallbacks(autoSend)
        input.setText("")
        onSubmit(text)
    }

    private fun scheduleAutoSend() {
        handler.removeCallbacks(autoSend)
        if (busy || panel == null) return
        val len = input.text.toString().trim().length
        if (len == 0) return
        resetIdleTimer()
        pendingLength = len
        handler.postDelayed(autoSend, autoSendDelayMs)
    }

    private fun submitIfStable() {
        if (input.text.toString().trim().length == pendingLength) submit()
    }

    private fun resetIdleTimer() {
        handler.removeCallbacks(idleDismiss)
        handler.postDelayed(idleDismiss, idleDismissMs)
    }

    private fun setInteractive(interactive: Boolean) {
        val root = panel ?: return
        params.flags = if (interactive) {
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        params.width = if (interactive) {
            ctx.resources.displayMetrics.widthPixels - dp(24)
        } else {
            WindowManager.LayoutParams.WRAP_CONTENT
        }
        try { wm.updateViewLayout(root, params) } catch (_: Exception) {}
    }

    private fun setDot(color: String, pulsing: Boolean) {
        (dot.background as GradientDrawable).setColor(Color.parseColor(color))
        pulse?.cancel()
        dot.alpha = 1f
        if (pulsing) {
            pulse = ObjectAnimator.ofFloat(dot, "alpha", 1f, 0.25f, 1f).apply {
                duration = 900
                repeatCount = ValueAnimator.INFINITE
                start()
            }
        }
    }

    private fun startDots() {
        stopDots()
        dotsAnim = ValueAnimator.ofInt(0, 4).apply {
            duration = 1200
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { statusText.text = thinkingLabel + ".".repeat(it.animatedValue as Int % 4) }
            start()
        }
    }

    private fun stopDots() {
        dotsAnim?.cancel()
        dotsAnim = null
    }
}
