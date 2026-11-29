package com.androidmcp.companion

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.androidmcp.companion.policy.CompanionPolicyStore
import com.androidmcp.companion.server.LocalMcpBridgeServer
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Keeps the local MCP bridge alive (either 127.0.0.1 for ADB or 0.0.0.0 for Wi-Fi with pairing token).
 */
class McpForegroundService : Service() {
    private var server: LocalMcpBridgeServer? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val policy = CompanionPolicyStore(this)
        val wifiMode = policy.isWifiModeEnabled()
        val bindHost = if (wifiMode) "0.0.0.0" else "127.0.0.1"
        if (wifiMode) {
            policy.getOrCreatePairingToken()
        }
        startForeground(NOTIFICATION_ID, buildNotification(wifiMode))
        server = LocalMcpBridgeServer(
            context = this,
            host = bindHost,
            port = 8765,
            requireToken = wifiMode,
        ).also { it.start() }
        running.set(true)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        running.set(false)
        server?.stop()
        server = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Android MCP Bridge",
                NotificationManager.IMPORTANCE_LOW,
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(wifiMode: Boolean): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val ip = getDeviceIpv4(this) ?: "<phone-ip>"
        val text = if (wifiMode) {
            "Wi-Fi MCP active on $ip:8765 (token auth)"
        } else {
            "Listening on 127.0.0.1:8765 (ADB forward)"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Android MCP Companion")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "android_mcp_bridge"
        private const val NOTIFICATION_ID = 1001
        const val ACTION_STOP = "com.androidmcp.companion.STOP"
        private val running = AtomicBoolean(false)

        fun isRunning(): Boolean = running.get()

        fun start(context: Context) {
            val intent = Intent(context, McpForegroundService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, McpForegroundService::class.java))
        }

        fun restart(context: Context) {
            stop(context)
            start(context)
        }

        fun getDeviceIpv4(context: Context): String? {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val active = cm?.activeNetwork
            val props = if (active != null) cm.getLinkProperties(active) else null
            props?.linkAddresses?.forEach { la ->
                val addr = la.address
                if (addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress) {
                    return addr.hostAddress
                }
            }
            return runCatching {
                NetworkInterface.getNetworkInterfaces().toList()
                    .asSequence()
                    .filter { it.isUp && !it.isLoopback }
                    .flatMap { it.inetAddresses.toList().asSequence() }
                    .filterIsInstance<Inet4Address>()
                    .firstOrNull { !it.isLoopbackAddress && it.isSiteLocalAddress }
                    ?.hostAddress
            }.getOrNull()
        }
    }
}
