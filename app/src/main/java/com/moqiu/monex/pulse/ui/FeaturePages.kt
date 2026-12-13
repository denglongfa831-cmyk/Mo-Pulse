package com.moqiu.monex.pulse.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.moqiu.monex.pulse.device.Reported
import io.github.neoruaa.glasmio.ui.GlasmioTextField

@Composable
internal fun NumberInput(
    label: String, unit: String, value: String, onValueChange: (String) -> Unit, modifier: Modifier,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Txt(label, Type.Label, color = palette.muted)
        GlasmioTextField(
            value = value,
            onValueChange = { onValueChange(it.filter { digit -> digit in '0'..'9' }.take(6)) },
            modifier = Modifier.fillMaxWidth().heightIn(min = Rhythm.tap).surfaceMaterial(ControlShape)
                .semantics { contentDescription = label },
            placeholder = "输入数值",
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            trailing = { Txt(unit, Type.Label, color = palette.muted) },
        )
    }
}

@Composable
internal fun Segment(label: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    io.github.neoruaa.glasmio.ui.GlasmioButton(
        onClick = onClick, enabled = enabled,
        modifier = Modifier.semantics { this.selected = selected },
    ) { Txt(label, Type.Label, color = if (selected) palette.accent else palette.muted) }
}

@Composable
internal fun <T> ReportRow(label: String, reported: Reported<T>, format: (T) -> String = { it.toString() }) {
    InfoRow(label, reported.text(format), reported.reason.takeIf { reported.value == null })
}

