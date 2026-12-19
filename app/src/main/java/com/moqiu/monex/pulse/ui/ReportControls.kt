package com.moqiu.monex.pulse.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.github.neoruaa.glasmio.ui.GlasmioMenu

@Composable
internal fun dangerColor(): Color = if (palette.dark) Color(0xFFFF9B96) else Color(0xFFAF2935)

@Composable
internal fun ReportIconButton(
    glyph: Glyph, label: String, modifier: Modifier = Modifier, enabled: Boolean = true,
    selected: Boolean = false, onClick: () -> Unit,
) {
    val ink = when {
        !enabled -> palette.muted.copy(alpha = .48f)
        selected -> palette.accent
        else -> palette.ink
    }
    io.github.neoruaa.glasmio.ui.GlasmioIconButton(
        onClick = onClick, enabled = enabled, size = Rhythm.tap,
        modifier = modifier.semantics { contentDescription = label; if (selected) this.selected = true },
    ) {
        Icon(glyph, Modifier.size(21.dp), ink)
    }
}

@Composable
internal fun ReportTextButton(
    label: String, modifier: Modifier = Modifier, enabled: Boolean = true, dangerous: Boolean = false,
    emphasized: Boolean = false, onClick: () -> Unit,
) {
    val ink = if (!enabled) palette.muted.copy(alpha = .5f) else if (dangerous) dangerColor() else palette.link
    io.github.neoruaa.glasmio.ui.GlasmioButton(
        onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = Rhythm.tap),
        emphasis = if (emphasized && !dangerous) io.github.neoruaa.glasmio.glass.GlassEmphasis.Prominent
            else io.github.neoruaa.glasmio.glass.GlassEmphasis.Regular,
    ) {
        Txt(label, Type.Label, color = if (enabled && emphasized && !dangerous) Color.White else ink,
            align = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

@Composable
internal fun ReportTabs(labels: List<String>, selectedIndex: Int, onSelect: (Int) -> Unit) {
    DisplaySegmentedTrack(labels, selectedIndex, enabled = true, onSelect = onSelect)
}

@Composable
internal fun ReportRowAction(
    title: String, glyph: Glyph, detail: String? = null, expanded: Boolean? = null, checked: Boolean? = null,
    dangerous: Boolean = false, enabled: Boolean = true, onClick: () -> Unit,
) {
    val angle by animateFloatAsState(if (expanded == null) 0f else if (expanded) -90f else 90f,
        motion(), label = "报告分组")
    val tone = if (dangerous) dangerColor() else if (!enabled) palette.muted else palette.ink
    io.github.neoruaa.glasmio.ui.GlasmioListRow(
        titleContent = { Txt(title, Type.Body, color = tone) }, detail = detail,
        enabled = enabled, onClick = onClick, showTopSeparator = false,
        modifier = Modifier.semantics {
            if (expanded != null) stateDescription = if (expanded) "已展开" else "已折叠"
            if (checked != null) selected = checked
        },
        leading = { Icon(glyph, Modifier.size(18.dp), if (dangerous) tone else palette.muted) },
        trailing = {
            if (checked == null) Icon(Glyph.Arrow, Modifier.size(16.dp).rotate(angle), palette.muted)
            else if (checked) Icon(Glyph.Check, Modifier.size(18.dp), palette.accent)
        },
    )
}

@Composable
internal fun ReportMenu(
    expanded: Boolean, setExpanded: (Boolean) -> Unit, itemCount: Int, label: String,
    enabled: Boolean = true, content: @Composable ColumnScope.() -> Unit,
) {
    if (expanded) RequirePageCapture()
    GlasmioMenu(
        expanded = expanded, onExpandedChange = setExpanded, itemCount = itemCount,
        anchor = { open -> ReportIconButton(Glyph.More, label, enabled = enabled, onClick = open) },
    ) { _, _ ->
        RequirePageCapture() // Keep sampling through the closing morph.
        Column(Modifier.widthIn(min = 218.dp, max = 290.dp).padding(vertical = 4.dp), content = content)
    }
}
