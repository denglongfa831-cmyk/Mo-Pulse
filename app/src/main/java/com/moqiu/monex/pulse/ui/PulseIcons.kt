package com.moqiu.monex.pulse.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp
import io.github.neoruaa.glasmio.icons.GlasmioIconResolver
import io.github.neoruaa.glasmio.icons.MaterialGlasmioIconResolver

internal val PulseIcons = GlasmioIconResolver { name ->
    PulseVectors[name.removeSuffix(".fill")] ?: MaterialGlasmioIconResolver.resolve(name)
}

private val iconPaths = mapOf(
    "play" to "M12 3A9 9 0 1 1 12 21A9 9 0 1 1 12 3 M10 8.5L16 12L10 15.5Z",
    "house" to "M3 11 12 4 21 11 M5 10V20H19V10 M9 20V15H15V20",
    "square.stack" to "M5 4H19Q21 4 21 6V15Q21 17 19 17H5Q3 17 3 15V6Q3 4 5 4Z M12 17V21 M8 21H16",
    "waveform" to "M2 12H6L9 5L13 19L16 9L18 12H22",
    "music.note.list" to "M7 3H17Q20 3 20 6V18Q20 21 17 21H7Q4 21 4 18V6Q4 3 7 3Z M8 16V12 M12 16V7 M16 16V10",
    "gearshape" to "M8 3H16L17 7L21 9V15L17 17L16 21H8L7 17L3 15V9L7 7Z M12 9A3 3 0 1 1 12 15A3 3 0 1 1 12 9",
    "iphone" to "M7 3H17C18 3 19 4 19 5V19C19 20 18 21 17 21H7C6 21 5 20 5 19V5C5 4 6 3 7 3Z M10 17H14",
    "lock.shield" to "M12 3 20 6V12C20 16 16 20 12 21C8 20 4 16 4 12V6Z M9 12 11.5 14.5 15 10",
    "battery" to "M3 7H19V17H3Z M22 10V14 M6 12H13",
    "chart.xyaxis.line" to "M4 4V20H21 M7 15L12 9L15 12L20 6",
    "circle.lefthalf.filled" to "M12 3A9 9 0 1 1 12 21A9 9 0 1 1 12 3 M12 3V21 M9 8 6 11 M9 12 6 15",
)
private val PulseVectors = iconPaths.mapValues { (name, path) ->
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).addPath(
        pathData = PathParser().parsePathString(path).toNodes(), stroke = SolidColor(Color.Black),
        strokeLineWidth = 1.65f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
    ).build()
}
