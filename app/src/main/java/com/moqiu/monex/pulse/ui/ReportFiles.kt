package com.moqiu.monex.pulse.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.moqiu.monex.pulse.monitor.CaptureExport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun ExportDataDialog(ids: List<String>, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val many = ids.size > 1
    val mime = if (many) "application/zip" else "text/csv"
    val extension = if (many) "zip" else "csv"
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mime)) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                val success = withContext(Dispatchers.IO) {
                    runCatching {
                        checkNotNull(context.contentResolver.openOutputStream(uri)).use { CaptureExport.write(context, ids, it) }
                    }.isSuccess
                }
                status = if (success) "数据已保存" else "保存失败，请检查剩余空间与目标文件"
                busy = false
            }
        } else busy = false
    }
    ScrollGlassWindow { scroll ->
        io.github.neoruaa.glasmio.ui.GlasmioAlertDialog(
            title = if (many) "导出性能记录" else "导出原始 CSV", onDismissRequest = close,
            properties = DialogProperties(dismissOnBackPress = !busy, dismissOnClickOutside = !busy,
                usePlatformDefaultWidth = false),
        ) {
            Column(Modifier.fillMaxWidth().verticalScroll(scroll)) {
                StatusLine(Glyph.Export, if (many) "ZIP · ${ids.size} 条记录" else "CSV · UTF-8",
                    if (many) "每条记录独立保存为 CSV。" else "含原始样本与采样时间。")
                DisplayDivider(Modifier.padding(horizontal = 13.dp))
                ReportRowAction("选择文件位置", Glyph.Folder, enabled = !busy) {
                    busy = true
                    try { save.launch("MoPulse-${System.currentTimeMillis()}.$extension") }
                    catch (_: Exception) { busy = false; status = "系统文件选择器不可用" }
                }
                DisplayDivider(Modifier.padding(horizontal = 13.dp))
                ReportRowAction("系统分享", Glyph.Export, enabled = !busy) {
                    busy = true
                    scope.launch {
                        status = runCatching {
                            val file = withContext(Dispatchers.IO) {
                                CaptureExport.shareFile(context, "MoPulse-${System.currentTimeMillis()}.$extension").also {
                                    it.outputStream().use { stream -> CaptureExport.write(context, ids, stream) }
                                }
                            }
                            shareReportFile(context, file, mime)
                        }.exceptionOrNull()?.let { "无法分享文件" }
                        busy = false
                    }
                }
                val message = if (busy) "正在处理" else status
                message?.let { Caption(it, Modifier.padding(start = 14.dp, end = 14.dp, bottom = 10.dp)) }
            }
        }

    }
}

internal fun shareReportFile(context: Context, file: File, type: String) {
    val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.reports", file)
    val send = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newUri(context.contentResolver, file.name, uri)
    context.startActivity(Intent.createChooser(send, null))
}
