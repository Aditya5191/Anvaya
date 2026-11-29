package com.androidmcp.companion

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.androidmcp.companion.accessibility.McpAccessibilityService
import com.androidmcp.companion.notifications.McpNotificationListenerService
import com.androidmcp.companion.policy.CompanionPolicyStore

/**
 * Setup and status dashboard for permissions, ADB/Wi-Fi bridge mode, and pairing token.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView
    private lateinit var btnToggleWifi: Button
    private lateinit var policy: CompanionPolicyStore

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            refreshStatus()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        policy = CompanionPolicyStore(this)

        val root = ScrollView(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (24 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad * 2, pad, pad)
        }

        val title = TextView(this).apply {
            text = "Android MCP Companion"
            textSize = 22f
        }
        statusText = TextView(this).apply {
            textSize = 14f
            setPadding(0, 24, 0, 24)
        }

        val btnStartBridge = Button(this).apply {
            text = "Start Bridge"
            setOnClickListener {
                McpForegroundService.start(this@MainActivity)
                window.decorView.postDelayed({ refreshStatus() }, 350)
            }
        }
        val btnStopBridge = Button(this).apply {
            text = "Stop Bridge"
            setOnClickListener {
                McpForegroundService.stop(this@MainActivity)
                window.decorView.postDelayed({ refreshStatus() }, 350)
            }
        }
        btnToggleWifi = Button(this).apply {
            setOnClickListener {
                val next = !policy.isWifiModeEnabled()
                policy.setWifiModeEnabled(next)
                if (McpForegroundService.isRunning()) {
                    McpForegroundService.restart(this@MainActivity)
                }
                window.decorView.postDelayed({ refreshStatus() }, 400)
            }
        }
        val btnCopyToken = Button(this).apply {
            text = "Copy Wi-Fi Pairing Token"
            setOnClickListener {
                val token = policy.getOrCreatePairingToken()
                copyToClipboard("android-mcp-token", token)
                Toast.makeText(this@MainActivity, "Copied pairing token", Toast.LENGTH_SHORT).show()
            }
        }
        val btnRegenToken = Button(this).apply {
            text = "Regenerate Pairing Token"
            setOnClickListener {
                policy.regeneratePairingToken()
                refreshStatus()
                Toast.makeText(this@MainActivity, "Generated new pairing token", Toast.LENGTH_SHORT).show()
            }
        }
        val btnAccessibility = Button(this).apply {
            text = "Enable Accessibility Service"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }
        val btnNotifications = Button(this).apply {
            text = "Enable Notification Listener"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }
        val btnPermissions = Button(this).apply {
            text = "Grant Runtime Permissions"
            setOnClickListener {
                val perms = buildList {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        add(Manifest.permission.POST_NOTIFICATIONS)
                    }
                    add(Manifest.permission.READ_CONTACTS)
                    add(Manifest.permission.READ_CALENDAR)
                    add(Manifest.permission.WRITE_CALENDAR)
                }
                permissionLauncher.launch(perms.toTypedArray())
            }
        }

        listOf(
            title,
            statusText,
            btnStartBridge,
            btnStopBridge,
            btnToggleWifi,
            btnCopyToken,
            btnRegenToken,
            btnAccessibility,
            btnNotifications,
            btnPermissions,
        ).forEach { container.addView(it) }

        root.addView(container)
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun refreshStatus() {
        val wifiMode = policy.isWifiModeEnabled()
        val ip = McpForegroundService.getDeviceIpv4(this) ?: "<unavailable>"
        val token = policy.getOrCreatePairingToken()

        val bridge = when {
            !McpForegroundService.isRunning() -> "STOPPED"
            wifiMode -> "RUNNING Wi-Fi ($ip:8765)"
            else -> "RUNNING USB (127.0.0.1:8765)"
        }
        val a11y = if (McpAccessibilityService.isEnabled()) "ENABLED" else "DISABLED"
        val notif = if (McpNotificationListenerService.isConnected()) "ENABLED" else "DISABLED"
        val contacts = permLabel(isPermGranted(Manifest.permission.READ_CONTACTS))
        val calendar = permLabel(
            isPermGranted(Manifest.permission.READ_CALENDAR) &&
                isPermGranted(Manifest.permission.WRITE_CALENDAR)
        )

        btnToggleWifi.text = if (wifiMode) {
            "Switch to USB Mode (ADB 127.0.0.1)"
        } else {
            "Switch to Wi-Fi Mode (No USB)"
        }

        statusText.text = buildString {
            appendLine("Bridge Server: $bridge")
            appendLine("Transport Mode: ${if (wifiMode) "Wi-Fi (Token Auth)" else "USB ADB Forward"}")
            appendLine("Phone Wi-Fi IP: $ip")
            appendLine("Pairing Token: $token")
            appendLine("Accessibility Service: $a11y")
            appendLine("Notification Listener: $notif")
            appendLine("Contacts Permission: $contacts")
            appendLine("Calendar Permission: $calendar")
            appendLine()
            if (wifiMode) {
                append("Claude env: ANDROID_MCP_MODE=wifi, ANDROID_MCP_HOST=$ip")
            } else {
                append("On PC run: adb forward tcp:8765 tcp:8765")
            }
        }
    }

    private fun copyToClipboard(label: String, text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    private fun isPermGranted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun permLabel(granted: Boolean): String = if (granted) "GRANTED" else "DENIED"
}
