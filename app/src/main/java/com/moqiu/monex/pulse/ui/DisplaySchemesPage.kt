package com.moqiu.monex.pulse.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.moqiu.monex.pulse.device.DisplaySnapshot
import com.moqiu.monex.pulse.device.OriginalDisplay
import com.moqiu.monex.pulse.display.*
import java.util.UUID

@Composable
internal fun DisplaySchemesPage(
    items: List<DisplayScheme>, manager: DisplaySchemes, draft: DisplayDraft,
    display: DisplaySnapshot, original: OriginalDisplay, safety: DisplaySafety, controls: DisplayController,
) {
    var editor by rememberSaveable { mutableStateOf<String?>(null) }
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    var applying by rememberSaveable { mutableStateOf<String?>(null) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    val targets = draft.targets(display, original)
    val base = original.size.value

    Action("新建方案", Modifier.fillMaxWidth(), prominent = true) { editor = "new" }
    message?.let { GlassNotice(it) }
    safety.notice?.let { GlassNotice(it) }
    if (safety.recoveryRequired) Action("重新检查并恢复", onClick = controls::recover)
    if (items.isEmpty()) StatusLine(Glyph.Layers, "暂无显示方案")
    else if (!safety.capability.canChangeSize) Caption(safety.capability.reason)
    items.forEach { scheme ->
        val effectiveDpi = if (scheme.autoDpi) matchingDensity(original, scheme.size) else scheme.dpi
        val change = pendingDisplayChange(display, scheme.size, effectiveDpi)
        val available = effectiveDpi?.validDensity() == true
        Panel {
            SectionTitle(scheme.name, if (available && change.isEmpty) "当前生效" else null)
            val details = if (scheme.autoDpi) "${scheme.size} · 自动 DPI" else displayParameters(scheme.size, scheme.dpi)
            Txt(details, color = palette.link)
            if (!available) Caption("无法计算有效的 DPI")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Action("应用", enabled = available && !change.isEmpty && safety.canApplyDisplay()) { applying = scheme.id }
                Action("编辑") { editor = scheme.id }
                ReportTextButton("删除", dangerous = true) { removing = scheme.id }
            }
        }
    }

    if (editor != null) {
        val scheme = items.firstOrNull { it.id == editor }
        val seedSize = scheme?.size ?: targets.size ?: display.naturalLogicalSize
        val seedDpi = scheme?.dpi ?: targets.dpi
        DisplayModal(if (scheme == null) "新建显示方案" else "编辑显示方案", sheet = true,
            onDismiss = { editor = null }) { close ->
            var name by rememberSaveable { mutableStateOf(scheme?.name.orEmpty()) }
            var width by rememberSaveable { mutableStateOf(seedSize?.width?.toString().orEmpty()) }
            var height by rememberSaveable { mutableStateOf(seedSize?.height?.toString().orEmpty()) }
            var locked by rememberSaveable { mutableStateOf(base != null && seedSize != null && !aspectChanged(base, seedSize)) }
            var density by rememberSaveable { mutableStateOf(seedDpi?.toString().orEmpty()) }
            var auto by rememberSaveable { mutableStateOf(scheme?.autoDpi ?: draft.autoDpi) }
            SchemeName(name) { name = it }
            ResolutionFields(width, height, base, locked, { width = it }, { height = it }) { locked = it }
            DisplayToggleRow("自动匹配 DPI", auto, original.density.value != null && base != null || auto) { auto = !auto }
            val size = inputSize(width, height)
            val dpi = if (auto) matchingDensity(original, size) else density.toIntOrNull()
            if (auto) InfoRow("计算结果", dpi?.let { "$it DPI" } ?: "不可用")
            else NumberInput("目标 DPI", "DPI", density, { density = it }, Modifier.fillMaxWidth())
            val valid = name.isNotBlank() && size != null && dpi?.validDensity() == true
            when {
                size == null -> Caption("宽高需在 200～16384 px 范围内。")
                dpi?.validDensity() != true -> Caption(if (auto) "无法自动匹配 DPI" else "请输入 ${allowedDensity.first}～${allowedDensity.last} DPI。")
                name.isNotEmpty() && name.isBlank() -> Caption("名称不能全为空格")
            }
            Action("保存方案", Modifier.fillMaxWidth(), prominent = true, enabled = valid) {
                val saved = manager.save(DisplayScheme(scheme?.id ?: UUID.randomUUID().toString(), name.trim(),
                    checkNotNull(size), checkNotNull(dpi), auto))
                message = if (saved) "方案已保存" else "无法保存方案"
                if (saved) close()
            }
        }
    }
    items.firstOrNull { it.id == removing }?.let { scheme ->
        DisplayModal("删除显示方案", onDismiss = { removing = null }) { close ->
            Caption("删除「${scheme.name}」？")
            ReportTextButton("确认删除", Modifier.fillMaxWidth(), dangerous = true) {
                message = if (manager.remove(scheme.id)) "方案已删除" else "无法删除方案"
                close()
            }
        }
    }
    items.firstOrNull { it.id == applying }?.let { scheme ->
        val dpi = if (scheme.autoDpi) matchingDensity(original, scheme.size) else scheme.dpi
        val change = pendingDisplayChange(display, scheme.size, dpi)
        DisplayChangePreview(change, display, original, safety, controls,
            valid = dpi?.validDensity() == true, onDismiss = { applying = null })
    }
}

@Composable
private fun SchemeName(value: String, update: (String) -> Unit) {
    io.github.neoruaa.glasmio.ui.GlasmioTextField(
        value, { update(it.take(40)) }, placeholder = "方案名称",
        modifier = Modifier.fillMaxWidth().surfaceMaterial(ControlShape)
            .semantics { contentDescription = "方案名称" },
    )
}
