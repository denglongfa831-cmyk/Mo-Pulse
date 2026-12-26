package com.moqiu.monex.pulse.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.neoruaa.glasmio.ui.GlasmioBottomSheet
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.ui.GlasmioMenu
import io.github.neoruaa.glasmio.ui.GlasmioSegmentedControl
import io.github.neoruaa.glasmio.glass.GlassSurface
import androidx.compose.foundation.horizontalScroll
import io.github.neoruaa.glasmio.ui.GlasmioSlider
import kotlin.math.roundToInt

@Composable
internal fun DisplayCard(
    modifier: Modifier = Modifier, onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) = GlassSurface(modifier.fillMaxWidth(), shape = CardShape, onClick = onClick) {
    Column(Modifier.fillMaxWidth(), content = content)
}

@Composable
internal fun DisplayDivider(modifier: Modifier = Modifier) {
    val line = palette.stroke
    Canvas(modifier.fillMaxWidth().height(1.dp)) { drawLine(line, Offset(0f, .5f), Offset(size.width, .5f), 1f) }
}

@Composable
internal fun DisplayValue(
    value: String,
    modifier: Modifier = Modifier,
    scale: Int = 26,
    color: Color = palette.ink,
) {
    AnimatedContent(
        targetState = value, modifier = modifier, label = "显示数值",
        transitionSpec = {
            fadeIn(motion<Float>()) togetherWith fadeOut(motion<Float>())
        },
    ) { text ->
        BasicText(text, style = TextStyle(fontSize = scale.sp, lineHeight = (scale + 5).sp,
            fontWeight = FontWeight.Medium, color = color, fontFeatureSettings = "tnum", letterSpacing = (-.6).sp))
    }
}

@Composable
internal fun DisplayGroupRow(
    title: String, icon: Glyph, subtitle: String? = null, highlight: Boolean = false,
    expanded: Boolean? = null, onClick: () -> Unit,
) {
    val arrow by animateFloatAsState(when (expanded) { null -> 0f; true -> -90f; false -> 90f }, motion(), label = "展开箭头")
    GlasmioListRow(
        titleContent = { Txt(title, Type.Body) }, detail = subtitle, onClick = onClick,
        modifier = Modifier.semantics { if (expanded != null) stateDescription = if (expanded) "已展开" else "已折叠" },
        showTopSeparator = false,
        leading = { Icon(icon, Modifier.size(18.dp), if (highlight) palette.accent else palette.muted) },
        trailing = { Icon(Glyph.Arrow, Modifier.size(16.dp).rotate(arrow), palette.muted) },
    )
}

@Composable
internal fun DisplaySegmentedTrack(
    labels: List<String>, selected: Int?, enabled: Boolean,
    available: (Int) -> Boolean = { true }, directDrag: Boolean = false, onSelect: (Int) -> Unit,
) {
    if (labels.isEmpty()) return
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val textWidth = remember(labels, measurer, density) {
        labels.maxOf { measurer.measure(it, TextStyle(fontSize = Type.Label.size.sp, fontWeight = FontWeight.Medium)).size.width }
    }
    val scroll = rememberGlassScrollState()
    val items = remember(labels) { labels.mapIndexed { index, label -> index to label } }
    BoxWithConstraints(Modifier.fillMaxWidth().clip(Pill).padding(2.dp)) {
        val cell = maxOf(maxWidth / labels.size, Rhythm.tap, with(density) { textWidth.toDp() } + 16.dp)
        val cellPx = with(density) { cell.roundToPx() }
        val viewport = constraints.maxWidth
        LaunchedEffect(selected, viewport, cellPx, labels) {
            if (selected != null && selected in labels.indices) {
                scroll.animateScrollTo(((selected + .5f) * cellPx - viewport / 2f).roundToInt().coerceAtLeast(0))
            }
        }
        Box(Modifier.horizontalScroll(scroll)) {
            val height = maxOf(Rhythm.tap, with(density) { 20.sp.toDp() } + 18.dp)
            if (directDrag) {
                LiquidDisplaySegments(
                    labels, selected, enabled, available, onSelect, Modifier.width(cell * items.size),
                    height, scroll,
                )
            } else GlasmioSegmentedControl(
                items = items, selected = selected,
                onSelected = { index ->
                    if (canSubmitSegment(index, items.size, enabled, available)) onSelect(index)
                },
                modifier = Modifier.width(cell * items.size), height = height,
                enabled = enabled, deferSelection = true,
            ) { index, active ->
                Txt(labels[index], Type.Label, maxLines = 1,
                    color = when {
                        active -> palette.link
                        enabled && available(index) -> palette.ink
                        else -> palette.muted
                    })
            }
        }
    }
}

internal fun canSubmitSegment(index: Int, count: Int, enabled: Boolean, available: (Int) -> Boolean) =
    enabled && index in 0 until count && available(index)

@Composable
internal fun DisplayDensitySlider(value: Int, range: IntRange, enabled: Boolean, onValueChange: (Int) -> Unit) {
    if (range.isEmpty() || range.first == range.last) return
    GlasmioSlider(
        value = value.coerceIn(range).toFloat(), onValueChange = { onValueChange(it.roundToInt()) },
        valueRange = range.first.toFloat()..range.last.toFloat(), enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .semantics { contentDescription = "显示密度" },
    )
}

@Composable
internal fun DisplayToggleRow(title: String, checked: Boolean, enabled: Boolean = true, onToggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Txt(title, Type.Body, Modifier.weight(1f))
        GlassToggle(checked, title, enabled, onToggle)
    }
}

@Composable
internal fun DisplayRestoreMenu(canRestore: (DisplayRestore) -> Boolean, onRestore: (DisplayRestore) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    if (expanded) RequirePageCapture()
    GlasmioMenu(
        expanded = expanded, onExpandedChange = { expanded = it }, itemCount = DisplayRestore.entries.size,
        anchor = { open -> ToolbarButton(Glyph.More, "更多显示选项", open) },
    ) { _, close ->
        RequirePageCapture() // Keep sampling through the closing morph.
        DisplayRestore.entries.forEachIndexed { index, item ->
            val enabled = canRestore(item)
            GlasmioListRow(
                title = item.label, showDisclosure = false, showTopSeparator = index > 0,
                detail = if (enabled) null else "不可用",
                onClick = if (enabled) ({ close(); onRestore(item) }) else null,
            )
        }
    }
}

@Composable
internal fun DisplayApplyButton(enabled: Boolean, onClick: () -> Unit) =
    Action("应用修改", Modifier.fillMaxWidth(), enabled, prominent = true, onClick = onClick)

@Composable
internal fun DisplayModal(
    title: String,
    sheet: Boolean = false,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.(close: () -> Unit) -> Unit,
) {
    if (sheet) {
        ScrollGlassWindow { scroll ->
            GlasmioBottomSheet(title = title, onDismissRequest = onDismiss, fitContent = true) {
                Column(
                    Modifier.fillMaxWidth().imePadding().verticalScroll(scroll)
                        .padding(horizontal = 19.dp).padding(bottom = 19.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) { content(onDismiss) }
            }
        }
        return
    }
    ScrollGlassWindow { scroll ->
        io.github.neoruaa.glasmio.ui.GlasmioAlertDialog(onDismissRequest = onDismiss, title = title) {
            Column(Modifier.fillMaxWidth().imePadding().verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(12.dp)) { content(onDismiss) }
        }
    }
}
