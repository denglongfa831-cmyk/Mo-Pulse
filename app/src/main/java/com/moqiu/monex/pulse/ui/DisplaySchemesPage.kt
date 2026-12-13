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

    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Txt("已保存 ${items.size} 个", Type.Section)
            Caption("新方案沿用当前选择")
        }
        Action("新建方案", prominent = true) { editor = "new" }
    }
    if (message != null || safety.notice != null || safety.recoveryRequired) {
        DisplayCard {
            Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                message?.let { GlassNotice(it) }
                safety.notice?.let { GlassNotice(it) }
                if (safety.recoveryRequired) {
                    Action("重新检查并恢复", onClick = controls::recover)
                }
            }
        }
    }
    if (items.isEmpty()) DisplayCard {
        Box(Modifier.padding(Rhythm.inset)) { StatusLine(Glyph.Layers, "尚无显示方案", "保存常用的分辨率和 DPI，方便下次切换。") }
    }
    items.forEach { scheme ->
        val effectiveDpi = if (scheme.autoDpi) matchingDensity(original, scheme.size) else scheme.dpi
        val change = pendingDisplayChange(display, scheme.size, effectiveDpi)
        val available = effectiveDpi?.validDensity() == true
        DisplayCard {
            Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                SectionTitle(scheme.name, if (available && change.isEmpty) "当前生效" else null)
                val details = buildList {
                    add(scheme.size.toString())
                    add(if (scheme.autoDpi) "自动 DPI" else "${scheme.dpi} DPI")
                }
                Txt(details.joinToString(" · "), Type.Body, color = palette.link)
                if (effectiveDpi?.validDensity() != true) Caption("当前无法为此方案计算有效的 DPI。")
                if (!safety.capability.canChangeSize) Caption(safety.capability.reason)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Action("应用", enabled = available && !change.isEmpty && safety.canApplyDisplay()) { applying = scheme.id }
                    Action("编辑") { editor = scheme.id }
                    ReportTextButton("删除", dangerous = true) { removing = scheme.id }
                }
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
            DisplaySectionTitle("方案名称")
            SchemeName(name) { name = it }
            ResolutionFields(width, height, base, locked, { width = it }, { height = it }) { locked = it }
            DisplayToggleRow("DPI 自动匹配", auto, original.density.value != null && base != null || auto) { auto = !auto }
            val size = inputSize(width, height)
            val dpi = if (auto) matchingDensity(original, size) else density.toIntOrNull()
            if (auto) InfoRow("计算结果", dpi?.let { "$it DPI" } ?: "不可用")
            else NumberInput("目标 DPI", "DPI", density, { density = it }, Modifier.fillMaxWidth())
            val valid = name.isNotBlank() && size != null && dpi?.validDensity() == true
            if (!valid) Caption("填写名称、有效尺寸和 DPI 后即可保存。")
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
