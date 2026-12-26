package com.moqiu.monex.pulse.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// Measure the two sides independently. A long value can use a full line below its label.
@Composable
internal fun LabelRow(content: @Composable FlowRowScope.() -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(3.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

@Composable
internal fun SectionTitle(text: String, trailing: String? = null) {
    LabelRow {
        Txt(text, Type.Section, Modifier.padding(end = Rhythm.gap).semantics { heading() })
        trailing?.let { Txt(it, Type.Label, color = palette.muted) }
    }
}

@Composable
internal fun InfoRow(label: String, value: String, reason: String? = null, highlighted: Boolean = false) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        LabelRow {
            val type = if (highlighted) Type.Label else Type.Body
            Txt(label, type, Modifier.padding(end = Rhythm.gap), if (highlighted) palette.link else palette.ink)
            Txt(value, type, color = if (highlighted) palette.link else palette.muted)
        }
        reason?.let { Caption(it) }
    }
}

// Use the card or dialog's available width, including in split screen.
@Composable
internal fun AdaptiveColumns(
    columns: Int = 2,
    minCell: Dp = 112.dp,
    alignment: Alignment.Vertical = Alignment.CenterVertically,
    content: @Composable FlowRowScope.() -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = 8.dp
        val required = minCell * LocalDensity.current.fontScale * columns + gap * (columns - 1)
        FlowRow(
            Modifier.fillMaxWidth(),
            maxItemsInEachRow = if (maxWidth >= required) columns else 1,
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(gap),
            itemVerticalAlignment = alignment,
            content = content,
        )
    }
}
