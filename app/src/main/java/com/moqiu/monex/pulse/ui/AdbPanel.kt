package com.moqiu.monex.pulse.ui

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.moqiu.monex.pulse.permissions.*

@Composable
internal fun AdbPanel() {
    val context = LocalContext.current
    val link by AdbCommands.link.collectAsState()
    val found by LocalDiscovery.ports.collectAsState()
    var pairing by remember { mutableStateOf(false) }
    var manualPair by remember { mutableStateOf("") }
    var manualPort by remember { mutableStateOf("") }
    val pair = if (manualPair.isEmpty()) found.pair else manualPair.toIntOrNull()
    val port = if (manualPort.isEmpty()) found.connect else manualPort.toIntOrNull()
    val distinct = pair == null || pair != port
    var hint by remember { mutableStateOf("") }
    var requestNotice by remember { mutableStateOf(false) }
    fun requiresNetwork() = android.os.Build.VERSION.SDK_INT >= 37 &&
        context.checkSelfPermission("android.permission.ACCESS_LOCAL_NETWORK") != 0
    fun notifyPair() {
        LocalDiscovery.scan(context)
        PairReply.show(context, manualPair.toIntOrNull(), manualPort.toIntOrNull())
        hint = "请在两分钟内打开系统配对窗口，从通知回复。若未发现端口，请分屏手动配对。"
    }
    val notice = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) notifyPair() else hint = "未允许通知，仍可使用分屏配对"
    }
    val network = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        if (!allowed) hint = "未允许本地网络发现，请分屏手动填写端口"
        else if (requestNotice) notice.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        else LocalDiscovery.scan(context)
        requestNotice = false
    }
    LaunchedEffect(Unit) {
        if (!link.verified && !requiresNetwork()) LocalDiscovery.scan(context)
    }
    Panel {
        StatusLine(Glyph.Shield, "ADB 模式", link.text)
        if (link.verified || link.busy) {
            Action(if (link.busy) "取消" else "断开连接", Modifier.fillMaxWidth()) {
                PairReply.cancel(context)
                AdbCommands.disconnect()
            }
        } else {
            Caption("连接 Wi-Fi，在开发者选项中打开无线调试。首次使用请选择「使用配对码配对设备」。重启后请重新检查连接端口。")
            Action("打开开发者选项", Modifier.fillMaxWidth()) {
                runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
                    .onFailure { hint = "请手动打开系统设置中的开发者选项" }
            }
            Action("发现本机端口", Modifier.fillMaxWidth()) {
                manualPair = ""
                manualPort = ""
                if (requiresNetwork()) network.launch("android.permission.ACCESS_LOCAL_NETWORK")
                else LocalDiscovery.scan(context)
            }
            Caption("连接端口 · 无线调试主页 IP 地址冒号后的数字")
            ReportField(manualPort, found.connect?.let { "已发现 $it" } ?: "手动输入连接端口") {
                if (it.matches(Regex("[0-9]{0,5}"))) manualPort = it
            }
            Action("连接已配对设备", Modifier.fillMaxWidth(), enabled = port != null && port in 1024..65535 && distinct,
                prominent = true) {
                PairReply.cancel(context)
                AdbCommands.start(null, null, port)
            }
            Action("配对或重新配对", Modifier.fillMaxWidth()) { pairing = true }
            Action("通知栏输入配对码", Modifier.fillMaxWidth()) {
                if (requiresNetwork() && manualPair.isBlank()) {
                    requestNotice = true
                    network.launch("android.permission.ACCESS_LOCAL_NETWORK")
                } else notice.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
            if (hint.isNotEmpty()) Caption(hint)
            if (!distinct) Caption("请分别填写配对端口和连接端口")
        }
    }
    if (pairing) DisplayModal("无线调试配对", onDismiss = { pairing = false }) { close ->
        var code by remember { mutableStateOf("") }
        Caption("分屏保持系统配对窗口开启，输入该窗口中的临时端口和六位配对码。")
        ReportField(manualPair, found.pair?.let { "已发现配对端口 $it" } ?: "配对端口") {
            if (it.matches(Regex("[0-9]{0,5}"))) manualPair = it
        }
        ReportField(code, "六位配对码") { if (it.matches(Regex("[0-9]{0,6}"))) code = it }
        if (!distinct) Caption("配对端口与连接端口不能相同")
        Action("配对", Modifier.fillMaxWidth(), enabled = distinct && code.length == 6 &&
            pair != null && pair in 1024..65535 && (port == null || port in 1024..65535), prominent = true) {
            PairReply.cancel(context)
            AdbCommands.start(pair, code, port)
            code = ""
            close()
        }
    }
}
