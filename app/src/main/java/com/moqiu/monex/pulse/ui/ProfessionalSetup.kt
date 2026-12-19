package com.moqiu.monex.pulse.ui

import android.content.Context
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.moqiu.monex.pulse.permissions.*
import com.moqiu.monex.pulse.monitor.MonitorRuntime

@Composable
internal fun ProfessionalSetup(
    checks: ProfessionalChecks,
    permission: PermissionState,
    mode: com.moqiu.monex.pulse.permissions.WorkMode,
    verifyRoot: () -> Unit,
    refresh: () -> Unit,
    onFinish: () -> Unit,
    onNormal: () -> Unit,
    onExit: () -> Unit,
) {
    val context = LocalContext.current
    val service = monitorStatus()
    var feedback by rememberSaveable { mutableStateOf<String?>(null) }
    val system = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { refresh() }
    val notification = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh() }

    fun go(intent: Intent, fallback: Intent? = null) {
        feedback = null
        val result = runCatching { system.launch(intent) }
        if (result.isFailure && (fallback == null || runCatching { system.launch(fallback) }.isFailure)) {
            feedback = "设备未提供此设置页面，请在系统设置中查看 MoPulse。"
        }
    }

    val pkg = Uri.parse("package:${context.packageName}")
    val detail = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg)
    val notificationSettings = Intent(
        if (checks.channelBlocked) Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS else Settings.ACTION_APP_NOTIFICATION_SETTINGS,
    ).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName).putExtra(Settings.EXTRA_CHANNEL_ID, MONITOR_CHANNEL)

    ScrollGlassWindow { scroll ->
        io.github.neoruaa.glasmio.ui.GlasmioAlertDialog(title = "专业模式配置", onDismissRequest = {}, properties = DialogProperties(
            dismissOnBackPress = false, dismissOnClickOutside = false, usePlatformDefaultWidth = false,
        )) {
            Column(Modifier.fillMaxWidth().verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(9.dp)) {
                val required = if (checks.vendorReviewRequired) 5 else 4
                val done = required - checks.missing().size - if (permission.verified(mode)) 0 else 1
                SectionTitle("权限检查", "$done / $required")
                Meter(done.toFloat() / required)
                Caption("通过检查后可使用监测、悬浮监视窗和通知快捷控制。")
                DisplayDivider()
                SetupRow("${mode.label}授权", permission.description(mode), permission.verified(mode),
                    if (permission.checking) "验证中" else "验证", enabled = !permission.checking && mode == com.moqiu.monex.pulse.permissions.WorkMode.Root, action = verifyRoot)
                SetupRow("悬浮窗", "在游戏上显示悬浮监视窗", checks.overlay, "去授权") {
                    go(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkg), Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION))
                }
                SetupRow("监测通知", if (checks.channelBlocked) "系统关闭了监测通知类别" else "查看实时读数和快捷控制",
                    checks.notifications && !checks.channelBlocked, "去授权") {
                    val ask = context.getSharedPreferences("monitor_ui", Context.MODE_PRIVATE)
                    if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
                        !ask.getBoolean("professional_notification_requested", false)) {
                        ask.edit().putBoolean("professional_notification_requested", true).apply()
                        runCatching { notification.launch(Manifest.permission.POST_NOTIFICATIONS) }
                            .onFailure { go(notificationSettings, detail) }
                    } else go(notificationSettings, detail)
                }
                DisplayDivider()
                DisplaySectionTitle("持续采集")
                SetupRow("忽略电池优化", "减少系统休眠对持续采集的中断", checks.batteryExempt, "去设置") {
                    go(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), detail)
                }
                if (checks.vendorReviewRequired) {
                    DisplayDivider()
                    Txt("ColorOS 后台运行与自启动", Type.Body)
                    Caption((if (checks.vendorReviewed) "已人工确认检查。" else "等待人工确认。") +
                        " Android 无法核实厂商开关。请检查允许后台运行、自启动或同类选项，随后确认。")
                    InfoRow("Android 后台状态", if (checks.backgroundRestricted) "报告受限" else "未报告受限")
                    InfoRow("采集服务", if (service.running) "运行中" else if (service.initializing) "正在启动" else "未运行")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Action("应用设置") { go(detail) }
                        if (!checks.vendorReviewed) Action("确认已检查") {
                            ProfessionalAccess.acknowledgeVendor(context)
                            refresh()
                        }
                    }
                }
                feedback?.let { Caption(it) }
                DisplayDivider()
                Action("开始使用", Modifier.fillMaxWidth(), enabled = checks.systemReady && permission.verified(mode),
                    prominent = true, onClick = onFinish)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Action("使用普通模式", onClick = onNormal)
                    Action("退出应用", onClick = onExit)
                }
            }
        }
    }
}

@Composable
private fun SetupRow(title: String, usage: String, ready: Boolean, button: String,
                     enabled: Boolean = true, action: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Txt(title, Type.Body)
            Caption(usage)
        }
        if (ready) {
            Box(Modifier.size(24.dp).clip(CircleShape).background(palette.accentFill), contentAlignment = Alignment.Center) {
                Icon(Glyph.Check, Modifier.size(16.dp), palette.link)
            }
            Caption("已授权")
        } else Action(button, enabled = enabled, onClick = action)
    }
}
