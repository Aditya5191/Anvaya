package com.androidmcp.companion.policy

import android.content.Context
import android.content.SharedPreferences
import java.security.SecureRandom

/**
 * On-device policy and transport settings store (blocked packages, notification allowlists, Wi-Fi pairing token).
 */
class CompanionPolicyStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("android_mcp_policy", Context.MODE_PRIVATE)

    private val defaultBlockedPackages = setOf(
        "com.agilebits.onepassword",
        "com.x8bit.bitwarden",
        "com.lastpass.lpandroid",
        "keepass2android.keepass2android",
        "com.google.android.apps.authenticator2",
        "com.authy.authy",
        "com.duosecurity.duomobile",
        "com.paypal.android.p2pmobile",
        "com.venmo",
        "com.phonepe.app",
        "com.google.android.apps.nbu.paisa.user",
        "net.one97.paytm",
    )

    val allowedDeepLinkSchemes = setOf(
        "https", "http", "tel", "mailto", "geo", "smsto", "sms",
        "market", "whatsapp", "tg", "slack", "spotify", "youtube", "intent"
    )

    fun getBlockedPackages(): Set<String> {
        val custom = prefs.getStringSet("blocked_packages", emptySet()) ?: emptySet()
        return defaultBlockedPackages + custom
    }

    fun isPackageBlocked(packageName: String): Boolean =
        packageName in getBlockedPackages()

    fun addBlockedPackage(packageName: String) {
        val updated = (prefs.getStringSet("blocked_packages", emptySet()) ?: emptySet()).toMutableSet()
        updated.add(packageName)
        prefs.edit().putStringSet("blocked_packages", updated).apply()
    }

    fun getAllowedNotificationPackages(): Set<String> =
        prefs.getStringSet("allowed_notification_packages", emptySet()) ?: emptySet()

    fun setAllowedNotificationPackages(packages: Set<String>) {
        prefs.edit().putStringSet("allowed_notification_packages", packages).apply()
    }

    fun isAllowAllNonBlockedNotifications(): Boolean =
        prefs.getBoolean("allow_all_non_blocked_notifications", true)

    fun setAllowAllNonBlockedNotifications(allow: Boolean) {
        prefs.edit().putBoolean("allow_all_non_blocked_notifications", allow).apply()
    }

    fun isWifiModeEnabled(): Boolean =
        prefs.getBoolean("wifi_mode_enabled", false)

    fun setWifiModeEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("wifi_mode_enabled", enabled).apply()
    }

    fun getOrCreatePairingToken(): String {
        val existing = prefs.getString("pairing_token", null)
        if (!existing.isNullOrBlank()) return existing
        return regeneratePairingToken()
    }

    fun regeneratePairingToken(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        val token = bytes.joinToString("") { "%02x".format(it) }
        prefs.edit().putString("pairing_token", token).apply()
        return token
    }
}
