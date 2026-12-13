package com.moqiu.monex.pulse.permissions

import android.app.NotificationManager
import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

internal const val MONITOR_CHANNEL = "pulse_monitor"

internal data class ProfessionalChecks(
    val overlay: Boolean,
    val notifications: Boolean,
    val channelBlocked: Boolean,
    val batteryExempt: Boolean,
    val vendorReviewRequired: Boolean,
    val vendorReviewed: Boolean,
    val confirmed: Boolean,
    val backgroundRestricted: Boolean = false,
) {
    val systemReady get() = overlay && notifications && !channelBlocked && batteryExempt &&
        (!vendorReviewRequired || vendorReviewed)

    fun allows(rootVerified: Boolean) = systemReady && rootVerified && confirmed
    fun missing(): List<String> = buildList {
        if (!overlay) add("悬浮窗")
        if (!notifications || channelBlocked) add("监测通知")
        if (!batteryExempt) add("忽略电池优化")
        if (vendorReviewRequired && !vendorReviewed) add("厂商后台设置检查")
    }
}

internal object ProfessionalAccess {
    private fun storage(context: Context) = context.getSharedPreferences("professional_access", Context.MODE_PRIVATE)

    fun read(context: Context): ProfessionalChecks {
        val policy = context.getSystemService(PowerManager::class.java)
        val notice = context.getSystemService(NotificationManager::class.java)
        val device = listOf(Build.MANUFACTURER, Build.BRAND).joinToString(" ").lowercase(java.util.Locale.ROOT)
        val vendor = listOf("oppo", "oneplus", "realme").any(device::contains)
        return ProfessionalChecks(
            overlay = Settings.canDrawOverlays(context),
            notifications = notice.areNotificationsEnabled(),
            channelBlocked = notice.getNotificationChannel(MONITOR_CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE,
            batteryExempt = policy.isIgnoringBatteryOptimizations(context.packageName),
            vendorReviewRequired = vendor,
            vendorReviewed = storage(context).getBoolean("vendor_reviewed", false),
            confirmed = storage(context).getBoolean("setup_confirmed", false),
            backgroundRestricted = context.getSystemService(ActivityManager::class.java).isBackgroundRestricted,
        )
    }

    fun acknowledgeVendor(context: Context) {
        storage(context).edit().putBoolean("vendor_reviewed", true).apply()
    }

    fun finishSetup(context: Context, rootVerified: Boolean): Boolean {
        if (!rootVerified || !read(context).systemReady) return false
        storage(context).edit().putBoolean("setup_confirmed", true).apply()
        return true
    }
}
