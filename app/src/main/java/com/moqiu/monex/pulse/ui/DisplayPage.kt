package com.moqiu.monex.pulse.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.moqiu.monex.pulse.device.DisplaySnapshot
import com.moqiu.monex.pulse.device.OriginalDisplay
import com.moqiu.monex.pulse.device.decimal
import com.moqiu.monex.pulse.display.*
import com.moqiu.monex.pulse.domain.PixelSize

@Composable
internal fun DisplayPage(
    display: DisplaySnapshot,
    original: OriginalDisplay,
    safety: DisplaySafety,
    controls: DisplayController,
    draft: DisplayDraft,
    schemeCount: Int,
    restore: DisplayRestore?,
    onRestore: (DisplayRestore?) -> Unit,
    openSchemes: () -> Unit,
    onAnchor: (String, Float) -> Unit,
    rateState: RefreshRateState,
    rateAuthorized: Boolean,
    selectRate: (Float?) -> Unit,
) {
    var sheet by rememberSaveable { mutableStateOf<String?>(null) }
    var preview by rememberSaveable { mutableStateOf(false) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    val targets = draft.targets(display, original)
    val base = original.size.value
    val presets = SizePreset.entries.filter { it.shortEdge != null }
    val range = densitySliderRange(display, targets.size, targets.matchedDpi)
    val ready = !targets.change.isEmpty && targets.issue == null && safety.canApplyDisplay() && !rateState.writing

    Box(Modifier.onGloballyPositioned { onAnchor("displayStart", it.positionInRoot().y) }) {
        RefreshRateCard(display, rateState, rateAuthorized, safety.busy || safety.recoveryRequired, selectRate)
    }
    Column(Modifier.onGloballyPositioned { onAnchor("resolution", it.positionInRoot().y) },
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle("分辨率与 DPI", if (safety.capability.canChangeSize) "需确认" else "只读预览")
        Panel {
            val changed = !targets.change.isEmpty
            val currentSize = display.naturalLogicalSize?.toString() ?: "不可用"
            val currentDpi = display.logicalDpi.text { "$it DPI" }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                InfoRow("当前生效", "$currentSize · $currentDpi")
                if (changed) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Txt("待应用", Type.Label, Modifier.weight(1f), palette.link)
                        Txt("${targets.size ?: "不可用"} · ${targets.dpi ?: "不可用"} DPI", Type.Label,
                            Modifier.weight(1.12f), palette.link, align = androidx.compose.ui.text.style.TextAlign.End)
                    }
                }
            }
            DisplayDivider()
            val selected = if (draft.custom == null) draft.preset ?: presets.firstOrNull {
                base != null && it.size(base) == display.naturalLogicalSize
            } else null
            SectionTitle("分辨率", if (draft.custom != null) "自定义" else selected?.label)
            DisplaySegmentedTrack(presets.map(SizePreset::label), presets.indexOf(selected).takeIf { it >= 0 },
                enabled = base != null, directDrag = true) {
                draft.preset = presets[it]
                draft.custom = null
            }
            if (base == null) Caption(original.size.reason)
            DisplayGroupRow("自定义分辨率", Glyph.Edit, targets.size?.toString()) { sheet = "size" }
            DisplayDivider()
            DisplayToggleRow("自动匹配 DPI", draft.autoDpi, targets.matchedDpi != null || draft.autoDpi) {
                draft.autoDpi = !draft.autoDpi
            }
            if (draft.autoDpi) InfoRow("匹配结果", targets.matchedDpi?.let { "$it DPI" } ?: "不可用")
            else {
                DisplayGroupRow("手动 DPI", Glyph.Edit, targets.dpi?.let { "$it DPI" }) { sheet = "dpi" }
                if (range != null && targets.dpi != null) {
                    DisplayDensitySlider(targets.dpi, range, enabled = true) { draft.manualDpi = it }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Caption(range.first.toString())
                        Caption(range.last.toString())
                    }
                    if (targets.dpi !in range) Caption("输入值超出滑杆范围，以精确输入为准。")
                }
            }
            DisplayDivider()
            when {
                targets.issue != null -> StatusLine(Glyph.Info, targets.issue, error = true)
                changed -> Caption("应用前将预览修改，未确认会自动回退。")
                else -> Caption("所选参数与当前值一致")
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Action("撤销选择", Modifier.weight(1f), enabled = draft.preset != null || draft.custom != null ||
                    draft.autoDpi || draft.manualDpi != null) { draft.reset(DisplayRestore.All) }
                Action("应用修改", Modifier.weight(1f), enabled = ready, prominent = true) { preview = true }
            }
        }
    }
    safety.notice?.let { GlassNotice(it) }
    if (!targets.change.isEmpty && !safety.capability.canChangeSize && !safety.busy && !safety.recoveryRequired) {
        Caption(safety.capability.reason)
    }
    if (safety.recoveryRequired) Action("恢复安全事务", onClick = controls::recover)
    DisplayCard {
        ReportRowAction("恢复分辨率与 DPI", Glyph.Reset,
            enabled = canRestoreDisplay(DisplayRestore.All, original, safety) && !rateState.writing) {
            onRestore(DisplayRestore.All)
        }
        DisplayDivider(Modifier.padding(horizontal = Rhythm.inset))
        DisplayGroupRow("我的显示方案", Glyph.Layers, "$schemeCount 个", highlight = true, onClick = openSchemes)
        DisplayDivider(Modifier.padding(start = 54.dp, end = 13.dp))
        DisplayGroupRow("面板与原始参数", Glyph.Info, expanded = advanced) { advanced = !advanced }
        AnimatedVisibility(advanced, enter = expandVertically(motion()) + fadeIn(motion()),
            exit = shrinkVertically(motion()) + fadeOut(motion())) {
            Column(Modifier.padding(horizontal = 15.dp, vertical = 8.dp)) {
                ReportRow("分辨率", original.size)
                ReportRow("显示密度", original.density) { "$it DPI" }
                ReportRow("活动面板模式", display.physicalSize)
                ReportRow("像素密度 X / Y", display.physicalDpi) { (x, y) -> "${x.decimal()} / ${y.decimal()} ppi" }
            }
        }
    }

    if (sheet == "size") {
        DisplayModal("自定义分辨率", sheet = true, onDismiss = { sheet = null }) { close ->
            var width by rememberSaveable { mutableStateOf(targets.size?.width?.toString().orEmpty()) }
            var height by rememberSaveable { mutableStateOf(targets.size?.height?.toString().orEmpty()) }
            var locked by rememberSaveable { mutableStateOf(draft.lockRatio && base != null) }
            ResolutionFields(width, height, base, locked, { width = it }, { height = it }) { locked = it }
            Caption("宽高按设备原始方向保存。")
            val size = inputSize(width, height)
            if ((width.isNotEmpty() || height.isNotEmpty()) && size == null) Caption("宽高需在 200～16384 px 范围内。")
            Action("完成", Modifier.fillMaxWidth(), prominent = true, enabled = size != null) {
                draft.custom = checkNotNull(size)
                draft.preset = null
                draft.lockRatio = locked
                close()
            }
        }
    }
    if (sheet == "dpi") {
        DisplayModal("精确输入 DPI", sheet = true, onDismiss = { sheet = null }) { close ->
            var value by rememberSaveable { mutableStateOf(targets.dpi?.toString().orEmpty()) }
            NumberInput("目标 DPI", "DPI", value, { value = it }, Modifier.fillMaxWidth())
            val dpi = value.toIntOrNull()?.takeIf(Int::validDensity)
            if (value.isNotBlank() && dpi == null) Caption("请输入 ${allowedDensity.first}～${allowedDensity.last} DPI。")
            Action("完成", Modifier.fillMaxWidth(), prominent = true, enabled = dpi != null && !draft.autoDpi) {
                draft.manualDpi = dpi
                close()
            }
        }
    }
    if (preview || restore != null) {
        val action = restore
        DisplayChangePreview(
            change = action?.change() ?: targets.change, display = display,
            original = original, safety = safety, controls = controls,
            title = action?.label ?: "预览修改",
            valid = if (action == null) targets.issue == null else canRestoreDisplay(action, original, safety),
            onSubmitted = { action?.let(draft::reset) },
            onDismiss = { preview = false; onRestore(null) },
        )
    }
}

@Composable
internal fun DisplaySectionTitle(text: String, modifier: Modifier = Modifier) {
    Txt(text, Type.Section, modifier.padding(start = 2.dp).semantics { heading() })
}

internal fun canRestoreDisplay(item: DisplayRestore, original: OriginalDisplay, safety: DisplaySafety): Boolean =
    safety.canApplyDisplay() && when (item) {
        DisplayRestore.Resolution -> original.size.value != null
        DisplayRestore.Density -> original.density.value != null
        DisplayRestore.All -> original.size.value != null && original.density.value != null
    }

@Composable
internal fun DisplayChangePreview(
    change: DisplayChange, display: DisplaySnapshot, original: OriginalDisplay,
    safety: DisplaySafety, controls: DisplayController, title: String = "预览修改",
    valid: Boolean = true, onSubmitted: () -> Unit = {}, onDismiss: () -> Unit,
) {
    val focus = LocalFocusManager.current
    DisplayModal(title, onDismiss = onDismiss) { close ->
        val size = when (val requested = change.size) {
            is Change.Set -> requested.value
            Change.Reset -> original.size.value
            Change.Unchanged -> null
        }
        val dpi = when (val requested = change.dpi) {
            is Change.Set -> requested.value
            Change.Reset -> original.density.value
            Change.Unchanged -> null
        }
        StatusLine(Glyph.Shield, "15 秒内确认保留", "超时自动恢复修改前的值。")
        if (change.isEmpty) Caption("当前参数已与目标一致。")
        if (change.size != Change.Unchanged) InfoRow("分辨率", "${display.naturalLogicalSize ?: "不可用"} → ${size ?: "不可用"}")
        if (change.dpi != Change.Unchanged) InfoRow("显示密度", "${display.logicalDpi.text()} → ${dpi ?: "不可用"} DPI")
        val base = original.size.value
        if (size != null && base != null && aspectChanged(base, size)) Caption("比例变化可能改变部分应用的布局。")
        if (size != null && base != null && (size.width > base.width || size.height > base.height)) {
            Caption("高于原始分辨率的渲染可能增加 GPU 负载和功耗，面板物理像素数保持原值。")
        }
        if (!valid || !safety.canApplyDisplay()) Caption(safety.capability.reason)
        Action("继续修改", Modifier.fillMaxWidth(), enabled = valid && !change.isEmpty && safety.canApplyDisplay(),
            prominent = true) {
            focus.clearFocus()
            close()
            if (!change.isEmpty) controls.apply(change, display)
            onSubmitted()
        }
    }
}

@Composable
internal fun ResolutionFields(
    width: String, height: String, base: PixelSize?, locked: Boolean, setWidth: (String) -> Unit,
    setHeight: (String) -> Unit, setLocked: (Boolean) -> Unit,
) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        maxItemsInEachRow = if (androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.25f) 1 else 2) {
        NumberInput("宽度", "px", width, { value ->
            setWidth(value)
            if (locked && base != null) setHeight(value.toIntOrNull()?.let { matchingEdge(it, base.width, base.height).toString() }.orEmpty())
        }, Modifier.weight(1f))
        NumberInput("高度", "px", height, { value ->
            setHeight(value)
            if (locked && base != null) setWidth(value.toIntOrNull()?.let { matchingEdge(it, base.height, base.width).toString() }.orEmpty())
        }, Modifier.weight(1f))
    }
    DisplayToggleRow("锁定原始比例", locked, base != null) {
        setLocked(!locked)
        if (!locked && base != null) {
            width.toIntOrNull()?.let { setHeight(matchingEdge(it, base.width, base.height).toString()) }
        }
    }
}

internal fun inputSize(width: String, height: String): PixelSize? {
    val w = width.toIntOrNull() ?: return null
    val h = height.toIntOrNull() ?: return null
    return PixelSize(w, h).takeIf(PixelSize::validOverride)
}
