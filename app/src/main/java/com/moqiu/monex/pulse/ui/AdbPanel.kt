package com.moqiu.monex.pulse.ui

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.moqiu.monex.pulse.permissions.*
import io.github.neoruaa.glasmio.glass.GlassEmphasis
import io.github.neoruaa.glasmio.ui.GlasmioButton

@Composable
internal fun AdbPanel() {
    val context = LocalContext.current
    val link by AdbCommands.link.collectAsState()
    var allowed by remember { mutableStateOf(context.canNotifyPair()) }
    var hint by remember { mutableStateOf("") }
    var notificationDenied by remember { mutableStateOf(false) }
    var networkDenied by remember { mutableStateOf(false) }
    var starting by remember { mutableStateOf(false) }
    var attached by remember { mutableStateOf(true) }
    DisposableEffect(Unit) { onDispose { attached = false } }
    LifecycleResumeEffect(Unit) {
        allowed = context.canNotifyPair()
        if (allowed) notificationDenied = false
        if (context.canDiscover()) networkDenied = false
        if (allowed && !networkDenied) hint = ""
        onPauseOrDispose { }
    }

    fun openSettings(intent: Intent) {
        if (runCatching { context.startActivity(intent) }.isFailure) {
            hint = "请在系统设置中开启相关权限"
            runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
        }
    }

    fun startPairing() {
        starting = true
        hint = ""
        val ready = object : ResultReceiver(Handler(Looper.getMainLooper())) {
            override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                starting = false
                if (resultCode == 1 && attached) {
                    openSettings(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
                } else if (resultCode != 1) hint = "无法启动配对，请检查通知权限"
            }
        }
        runCatching {
            context.startForegroundService(Intent(context, PairService::class.java)
                .setAction(PairService.START).putExtra("ready", ready))
        }.onFailure {
            starting = false
            hint = "无法启动配对，请重试"
        }
    }

    val notices = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = context.canNotifyPair()
        notificationDenied = !allowed
        if (!allowed) hint = "请在系统设置中允许通知"
    }
    val network = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        networkDenied = !it
        if (it) startPairing() else hint = "请允许本地网络访问"
    }
    Panel {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Glyph.Code, Modifier.size(23.dp), palette.accent)
            Txt("ADB 模式", Type.Body, Modifier.weight(1f))
            AnimatedContent(link.text, label = "ADB 连接状态") { status ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    if (status == "已连接") Icon(Glyph.Check, Modifier.size(17.dp), palette.accent)
                    Txt(status, Type.Label, color = when (status) {
                        "配对失败" -> dangerColor()
                        "未连接", "连接已断开" -> palette.muted
                        else -> palette.accent
                    })
                }
            }
        }
        AnimatedVisibility(visible = !link.verified) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                GlasmioButton(
                    modifier = Modifier.fillMaxWidth().heightIn(min = Rhythm.tap),
                    enabled = !allowed, emphasis = GlassEmphasis.Regular, sampleBackdrop = true,
                    onClick = {
                        when {
                            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != 0 && !notificationDenied ->
                                notices.launch(Manifest.permission.POST_NOTIFICATIONS)
                            else -> openSettings(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                        }
                    },
                ) {
                    Icon(if (allowed) Glyph.Check else Glyph.Bell, Modifier.size(17.dp), palette.link)
                    Spacer(Modifier.width(7.dp))
                    Txt(if (allowed) "通知权限已允许" else "允许通知权限", Type.Label,
                        color = if (allowed) palette.muted else palette.ink)
                }
                Action("打开开发者选项", Modifier.fillMaxWidth(), prominent = true, enabled = allowed && !starting) {
                    when {
                        context.canDiscover() -> startPairing()
                        networkDenied -> openSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:${context.packageName}")))
                        else -> network.launch("android.permission.ACCESS_LOCAL_NETWORK")
                    }
                }
                Column(Modifier.padding(horizontal = 4.dp)) {
                    Caption(hint.ifEmpty { "请连接 Wi-Fi，并开启无线调试" })
                    if (hint.isEmpty()) Caption("在通知栏输入六位配对码")
                }
            }
        }
    }
}
