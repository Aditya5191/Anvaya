package com.androidmcp.companion

import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.androidmcp.companion.models.UserInterventionResponse
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.atomic.AtomicReference

/**
 * Prompts the user to complete a protected/inaccessible step (CAPTCHA, OTP, biometric, review)
 * and explicitly hand control back to the MCP server.
 */
class InterventionActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val reason = intent.getStringExtra(EXTRA_REASON) ?: "Manual intervention requested"
        val instructions = intent.getStringExtra(EXTRA_INSTRUCTIONS) ?: "Complete the step on your phone, then tap Done."

        val pad = (24 * resources.displayMetrics.density).toInt()
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        val heading = TextView(this).apply {
            text = "User Intervention Required"
            textSize = 20f
        }
        val reasonTv = TextView(this).apply {
            text = "Reason: $reason"
            textSize = 15f
            setPadding(0, 16, 0, 8)
        }
        val instrTv = TextView(this).apply {
            text = instructions
            textSize = 14f
            setPadding(0, 8, 0, 24)
        }
        val btnDone = Button(this).apply {
            text = "Done — Hand Back Control"
            setOnClickListener {
                completeAndFinish(
                    UserInterventionResponse(
                        ok = true,
                        status = "completed",
                        completed = true,
                        message = "User completed manual intervention and handed control back.",
                    )
                )
            }
        }
        val btnCancel = Button(this).apply {
            text = "Cancel Task"
            setOnClickListener {
                completeAndFinish(
                    UserInterventionResponse(
                        ok = false,
                        status = "cancelled",
                        completed = false,
                        message = "User cancelled intervention.",
                    )
                )
            }
        }

        listOf(heading, reasonTv, instrTv, btnDone, btnCancel).forEach { layout.addView(it) }
        setContentView(layout)
        setFinishOnTouchOutside(false)
    }

    private fun completeAndFinish(response: UserInterventionResponse) {
        pendingIntervention.getAndSet(null)?.complete(response)
        finish()
    }

    override fun onDestroy() {
        pendingIntervention.getAndSet(null)?.complete(
            UserInterventionResponse(
                ok = false,
                status = "dismissed",
                completed = false,
                message = "Intervention dialog was dismissed.",
            )
        )
        super.onDestroy()
    }

    companion object {
        const val EXTRA_REASON = "reason"
        const val EXTRA_INSTRUCTIONS = "instructions"
        val pendingIntervention = AtomicReference<CompletableDeferred<UserInterventionResponse>?>(null)
    }
}
