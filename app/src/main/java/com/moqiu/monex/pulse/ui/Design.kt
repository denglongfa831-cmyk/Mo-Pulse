package com.moqiu.monex.pulse.ui

import io.github.neoruaa.glasmio.glass.GlassSurface
import io.github.neoruaa.glasmio.glass.GlasmioBackdropHost
import io.github.neoruaa.glasmio.glass.GlasmioBackdropProvider
import io.github.neoruaa.glasmio.glass.render.backdrops.conditionalLayerBackdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberLayerBackdrop
import io.github.neoruaa.glasmio.glass.trackBackdropPosition
import io.github.neoruaa.glasmio.glass.navigationGlassBackground
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.shapes.Capsule
import io.github.neoruaa.glasmio.core.GlassAppearance
import io.github.neoruaa.glasmio.core.GlasmioShapes
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.core.LocalGlassAppearance
import io.github.neoruaa.glasmio.core.defaultGlassColors
import io.github.neoruaa.glasmio.core.glasmioColorScheme
import io.github.neoruaa.glasmio.glass.GlassEmphasis
import io.github.neoruaa.glasmio.glass.LocalBlurBackdrop
import io.github.neoruaa.glasmio.glass.LocalGlassBackdrop
import io.github.neoruaa.glasmio.glass.rememberSharedGlassBackdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.LayerBackdrop
import io.github.neoruaa.glasmio.icons.GlasmioIconProvider
import io.github.neoruaa.glasmio.ui.GlasmioButton
import io.github.neoruaa.glasmio.ui.GlasmioSwitch

internal object Rhythm {
    val page = 18.dp
    val block = 16.dp
    val inset = 16.dp
    val gap = 10.dp
    val tap = 48.dp
    val icon = 20.dp
}

internal val PulseColors.link get() = if (dark) Color(0xFF79BBFF) else Color(0xFF005ABB)

@Immutable
data class PulseColors(
    val background: Color, val panel: Color, val subtle: Color, val stroke: Color,
    val ink: Color, val muted: Color, val accent: Color, val accentFill: Color,
    val blueTint: Color, val hero: Color, val dark: Boolean,
)

private val Light = PulseColors(
    Color(0xFFF5F7FB), Color(0xFFFFFFFF), Color(0xFFEBF0F7), Color(0xFFD9DFE9),
    Color(0xFF101725), Color(0xFF515F73), Color(0xFF007AFF), Color(0xFFE1EFFF),
    Color(0xFF92C5FF), Color(0xFF101E36), dark = false,
)
private val Dark = PulseColors(
    Color(0xFF090C12), Color(0xFF141922), Color(0xFF202832), Color(0xFF354052),
    Color(0xFFF4F7FF), Color(0xFFB1BCCD), Color(0xFF007AFF), Color(0xFF142F51),
    Color(0xFF75B7FF), Color(0xFF122440), dark = true,
)

private val LocalPulseColors = staticCompositionLocalOf<PulseColors> { error("Missing PulseTheme") }
internal val palette: PulseColors @Composable get() = LocalPulseColors.current
private val shapes = GlasmioShapes()
internal val CardShape = com.kyant.shapes.RoundedRectangle(17.dp)
internal val LargeShape = shapes.large
internal val ControlShape = shapes.small
internal val Pill = Capsule()

internal fun <T> motion() = spring<T>(dampingRatio = 0.88f, stiffness = Spring.StiffnessMediumLow)

@Composable
internal fun PulseTheme(
    dark: Boolean, optical: Boolean = false, pageCapture: LayerBackdrop? = null, windowContent: Boolean = false,
    glassDiffusion: Float = 0.5f, reduceGlassOnScroll: Boolean = true,
    content: @Composable () -> Unit,
) {
    val colors = if (dark) Dark else Light
    val glassColors = remember(colors) {
        defaultGlassColors(dark, colors.accent).copy(
            groupedBackground = colors.background, elevatedBackground = colors.panel,
            content = colors.ink, secondaryContent = colors.muted, separator = colors.stroke.copy(alpha = .68f),
            prominentContainer = colors.accent,
        )
    }
    GlasmioTheme(
        isDark = dark,
        colors = glassColors,
        colorScheme = remember(colors) { glasmioColorScheme(dark, colors.accent) },
        shapes = shapes,
        appearance = GlassAppearance(liquidGlassEnabled = optical, reduceTransparency = !optical, glassDiffusion = glassDiffusion.coerceIn(0f, 1f)),
    ) {
        CompositionLocalProvider(LocalPulseColors provides colors) {
            DynamicGlass(reduceGlassOnScroll) {
                GlasmioIconProvider(resolver = PulseIcons) {
                    if (windowContent) content() else PulseBackdropProvider(pageCapture, content = content)
                }
            }
        }
    }
}

// The pinned toolbar samples the page body independently of the outer scene.
internal fun PulseColors.wallpaper() = Brush.verticalGradient(
    0f to androidx.compose.ui.graphics.lerp(background, blueTint, if (dark) .09f else .16f),
    .58f to background,
    1f to androidx.compose.ui.graphics.lerp(background, blueTint, .045f),
)

private val LocalWallpaper = compositionLocalOf<LayerBackdrop?> { null }

@Composable
internal fun PulseBackdropProvider(pageCapture: LayerBackdrop?, content: @Composable () -> Unit) {
    val enabled = LocalGlassAppearance.current.usesBackdrop
    val colors = palette
    val wallpaper = remember(colors) { colors.wallpaper() }
    GlasmioBackdropHost(
        modifier = Modifier.fillMaxSize(),
        sampledContent = {
            Box(Modifier.fillMaxSize().background(wallpaper))
        },
    ) { scene ->
        val overlay = if (pageCapture != null && enabled) rememberSharedGlassBackdrop(scene, pageCapture) else scene
        CompositionLocalProvider(LocalWallpaper provides scene, LocalBlurBackdrop provides overlay, content = content)
    }
}

// Glasmio 0.1.7 keeps coordinates attached even with recording disabled.
// Only the host writes the full-window wallpaper. Each equally sized animated
// page reads those same pixels in its own local space (including edge insets).
// Never pass a page body or a different window's layer as this source.
@android.annotation.SuppressLint("RestrictedApi")
@Composable
internal fun PageWallpaper(capture: LayerBackdrop?, content: @Composable () -> Unit) {
    val wallpaper = checkNotNull(LocalWallpaper.current)
    val scene = rememberLayerBackdrop(graphicsLayer = wallpaper.graphicsLayer)
    val overlay = if (capture != null) rememberSharedGlassBackdrop(scene, capture) else scene
    // Pinned pages paint their full body except for horizontal safe insets.
    // Replay the already recorded wallpaper behind those margins in landscape.
    val safe = WindowInsets.safeDrawing
    val direction = LocalLayoutDirection.current
    Box(Modifier.fillMaxSize().drawBehind {
        if (safe.getLeft(this, direction) > 0 || safe.getRight(this, direction) > 0) {
            drawLayer(wallpaper.graphicsLayer)
        }
    }.conditionalLayerBackdrop(scene, captureEnabled = false)
        .trackBackdropPosition(scene)) {
        GlasmioBackdropProvider(scene) {
            CompositionLocalProvider(LocalBlurBackdrop provides overlay, content = content)
        }
    }
}

// Inline decoration for layouts whose measurement and parent data must stay on the same node.
@Composable
internal fun Modifier.surfaceMaterial(shape: Shape = CardShape): Modifier =
    navigationGlassBackground(
        backdrop = LocalGlassBackdrop.current, shape = { shape }, containerColor = io.github.neoruaa.glasmio.core.LocalGlassColors.current.container,
        navigationMaterial = true, innerShadows = null, isDark = palette.dark,
        appearance = LocalGlassAppearance.current,
    ).clip(shape)

internal fun canUseOptics(hardware: Boolean) = hardware

internal enum class Type(val size: Int, val line: Int, val weight: FontWeight, val spacing: Float = 0f) {
    Display(31, 38, FontWeight.SemiBold, -0.65f),
    Title(24, 30, FontWeight.Medium, -0.45f),
    Section(17, 23, FontWeight.SemiBold, -0.15f),
    Metric(25, 32, FontWeight.Medium, -0.4f),
    Body(15, 22, FontWeight.Normal),
    Detail(13, 19, FontWeight.Normal),
    Label(14, 20, FontWeight.Medium),
    Mono(11, 16, FontWeight.Normal, 0.2f),
}

@Composable
internal fun Txt(
    text: String,
    type: Type = Type.Body,
    modifier: Modifier = Modifier,
    color: Color = palette.ink,
    align: TextAlign = TextAlign.Start,
    maxLines: Int = Int.MAX_VALUE,
) {
    BasicText(
        text = text, modifier = modifier, maxLines = maxLines, overflow = TextOverflow.Ellipsis,
        style = TextStyle(
            color = color, fontSize = type.size.sp, lineHeight = type.line.sp,
            fontWeight = type.weight, letterSpacing = type.spacing.sp, textAlign = align,
            fontFamily = if (type == Type.Mono) FontFamily.Monospace else FontFamily.SansSerif,
            fontFeatureSettings = "tnum",
        ),
    )
}

@Composable
internal fun Caption(text: String, modifier: Modifier = Modifier) = Txt(text, Type.Detail, modifier, palette.muted)

@Composable
internal fun SectionTitle(text: String, trailing: String? = null) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Txt(text, Type.Section, Modifier.weight(1f).semantics { heading() })
        trailing?.let { Txt(it, Type.Label, color = palette.muted) }
    }
}

@Composable
internal fun Panel(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) = GlassSurface(modifier.fillMaxWidth(), shape = CardShape) {
    Column(Modifier.fillMaxWidth().padding(Rhythm.inset),
        verticalArrangement = Arrangement.spacedBy(Rhythm.gap), content = content)
}

@Composable
internal fun Action(
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    prominent: Boolean = false,
    onClick: () -> Unit,
) {
    val color = when {
        !enabled -> palette.muted
        prominent -> Color(0xFFFFFFFF)
        else -> palette.ink
    }
    GlasmioButton(
        onClick = onClick, modifier = modifier.heightIn(min = Rhythm.tap), enabled = enabled,
        emphasis = if (prominent) GlassEmphasis.Prominent else GlassEmphasis.Regular,
        sampleBackdrop = true,
    ) {
        Txt(label, Type.Label, color = color, align = TextAlign.Center)
    }
}

@Composable
internal fun Badge(label: String, active: Boolean = false, dot: Boolean = false) {
    Row(
        Modifier.surfaceMaterial(Pill)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (dot) Box(Modifier.size(6.dp).clip(Pill).background(if (active) palette.accent else palette.muted))
        Txt(label, Type.Label, color = if (active) palette.accent else palette.muted)
    }
}

@Composable
internal fun GlassToggle(checked: Boolean, label: String, enabled: Boolean = true, onChange: () -> Unit) {
    GlasmioSwitch(checked, { if (it != checked) onChange() }, enabled = enabled,
        modifier = Modifier.semantics { contentDescription = label }, onTintColor = palette.accent)
}

@Composable
internal fun GlassNotice(text: String) {
    StatusLine(Glyph.Info, text)
}

@Composable
internal fun StatusLine(glyph: Glyph, title: String, detail: String? = null, error: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(Rhythm.gap)) {
        Icon(glyph, Modifier.size(Rhythm.icon), if (error) dangerColor() else palette.link)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Txt(title, Type.Label, color = if (error) dangerColor() else palette.ink)
            detail?.let { Caption(it) }
        }
    }
}

@Composable
internal fun Meter(fraction: Float) {
    Box(Modifier.fillMaxWidth().height(5.dp).clip(Pill).background(palette.stroke)) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().clip(Pill).background(palette.accent))
    }
}

@Composable
internal fun Module(title: String, detail: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(title, detail)
        Panel(content = content)
    }
}

internal enum class Glyph {
    Pulse, Home, Screen, Record, Settings, Shield, Battery, Bolt, Rate, Layers, Arrow,
    Back, Close, Check, Info, Theme, Drop, Bell, Cloud, Switch, Folder, Lock, Code, External,
    Device, More, Star, Edit, Compare, Export, Trash, Search, Filter, Expand, Reset, Picture,
}

@Composable
internal fun Icon(glyph: Glyph, modifier: Modifier = Modifier.size(22.dp), color: Color = palette.ink) {
    Canvas(modifier) { paintIcon(glyph, color) }
}

private fun DrawScope.paintIcon(glyph: Glyph, color: Color) {
    val t = size.minDimension / 24f
    fun o(x: Float, y: Float) = Offset(x * t, y * t)
    val stroke = Stroke(1.65f * t, cap = StrokeCap.Round, join = StrokeJoin.Round)
    fun line(vararg points: Float) {
        val path = Path().apply {
            moveTo(points[0] * t, points[1] * t)
            for (index in 2 until points.size step 2) lineTo(points[index] * t, points[index + 1] * t)
        }
        drawPath(path, color, style = stroke)
    }
    fun ring(x: Float, y: Float, radius: Float) = drawCircle(color, radius * t, o(x, y), style = stroke)
    fun box(x: Float, y: Float, width: Float, height: Float, round: Float) =
        drawRoundRect(color, o(x, y), Size(width * t, height * t), androidx.compose.ui.geometry.CornerRadius(round * t), style = stroke)
    when (glyph) {
        Glyph.Pulse -> line(2f, 12f, 6f, 12f, 9.5f, 5f, 13.2f, 19f, 16.1f, 10f, 18f, 12f, 22f, 12f)
        Glyph.Home -> { line(3f, 10f, 12f, 3f, 21f, 10f, 20f, 10f, 20f, 20f, 4f, 20f, 4f, 10f); line(10f, 20f, 10f, 14f, 14f, 14f, 14f, 20f) }
        Glyph.Screen -> { box(2.8f, 4f, 18.4f, 13f, 2f); line(8f, 21f, 16f, 21f); line(12f, 17f, 12f, 21f) }
        Glyph.Record -> { box(4f, 4f, 16f, 17f, 2f); line(8f, 9f, 16f, 9f); line(8f, 13f, 16f, 13f); line(8f, 17f, 13f, 17f) }
        Glyph.Settings -> {
            ring(12f, 12f, 3.1f)
            val path = Path().apply {
                for (index in 0 until 32) {
                    val angle = (index / 32.0) * Math.PI * 2
                    val radius = if (index % 4 in 1..2) 9.7 else 7.9
                    val point = o((12 + radius * kotlin.math.cos(angle)).toFloat(), (12 + radius * kotlin.math.sin(angle)).toFloat())
                    if (index == 0) moveTo(point.x, point.y) else lineTo(point.x, point.y)
                }
                close()
            }
            drawPath(path, color, style = stroke)
        }
        Glyph.Shield -> { line(12f, 3f, 20f, 6f, 19.2f, 14f, 16.8f, 18f, 12f, 21f, 7.2f, 18f, 4.8f, 14f, 4f, 6f, 12f, 3f); line(9f, 12f, 11f, 14f, 15f, 10f) }
        Glyph.Battery -> { box(2f, 7f, 17f, 10f, 2f); line(22f, 10f, 22f, 14f); line(6f, 12f, 14f, 12f) }
        Glyph.Bolt -> line(13f, 2f, 5f, 13f, 11f, 13f, 10f, 22f, 19f, 10f, 13f, 10f, 13f, 2f)
        Glyph.Rate -> { drawArc(color, 161f, 218f, false, o(3f, 5f), Size(18f * t, 18f * t), style = stroke); line(12f, 14f, 17f, 9f); ring(12f, 14f, 1.1f) }
        Glyph.Layers -> { line(3f, 8f, 12f, 3f, 21f, 8f, 12f, 13f, 3f, 8f); line(3f, 12f, 12f, 17f, 21f, 12f); line(3f, 16f, 12f, 21f, 21f, 16f) }
        Glyph.Arrow -> line(9f, 6f, 15f, 12f, 9f, 18f)
        Glyph.Back -> line(15f, 6f, 9f, 12f, 15f, 18f)
        Glyph.Close -> { line(6f, 6f, 18f, 18f); line(6f, 18f, 18f, 6f) }
        Glyph.Check -> line(5f, 12f, 10f, 17f, 19f, 7f)
        Glyph.Info -> { ring(12f, 12f, 9f); line(12f, 11f, 12f, 16f); drawCircle(color, t, o(12f, 7.5f)) }
        Glyph.Theme -> { ring(12f, 12f, 8.5f); drawArc(color, -90f, 180f, true, o(5.5f, 5.5f), Size(13f * t, 13f * t)) }
        Glyph.Drop -> { line(12f, 2.8f, 6f, 10.2f, 5f, 13.3f, 5.6f, 16.7f, 8f, 19.5f, 12f, 20.7f, 16f, 19.5f, 18.4f, 16.7f, 19f, 13.3f, 18f, 10.2f, 12f, 2.8f); line(8.4f, 14.2f, 9.4f, 16.5f) }
        Glyph.Bell -> { line(4f, 17f, 6f, 13f, 6f, 9f, 7.5f, 5.5f, 12f, 4f, 16.5f, 5.5f, 18f, 9f, 18f, 13f, 20f, 17f, 4f, 17f); line(10f, 20f, 14f, 20f) }
        Glyph.Cloud -> { val p = Path().apply { moveTo(6*t, 17*t); cubicTo(0f, 17*t, 1*t, 10*t, 7*t, 10*t); cubicTo(8*t, 4*t, 17*t, 4*t, 18*t, 10*t); cubicTo(24*t, 10*t, 24*t, 17*t, 18*t, 17*t); close() }; drawPath(p, color, style = stroke) }
        Glyph.Switch -> { box(3f, 6f, 18f, 12f, 6f); ring(9f, 12f, 2.6f) }
        Glyph.Folder -> line(3f, 5f, 9f, 5f, 11f, 8f, 21f, 8f, 21f, 19f, 3f, 19f, 3f, 5f)
        Glyph.Lock -> { box(5f, 11f, 14f, 10f, 2f); drawArc(color, 180f, 180f, false, o(8f, 3f), Size(8f * t, 9f * t), style = stroke); line(12f, 15f, 12f, 17f) }
        Glyph.Code -> { line(8f, 6f, 3f, 12f, 8f, 18f); line(16f, 6f, 21f, 12f, 16f, 18f); line(14f, 4f, 10f, 20f) }
        Glyph.Device -> { box(6f, 2.8f, 12f, 18.4f, 2.2f); line(10.5f, 17.5f, 13.5f, 17.5f) }
        Glyph.More -> (5..19 step 7).forEach { drawCircle(color, 1.35f * t, o(it.toFloat(), 12f)) }
        Glyph.Star -> line(12f, 3f, 14.6f, 9f, 21f, 9.8f, 16.2f, 14.1f, 17.7f, 20.5f, 12f, 17.2f, 6.3f, 20.5f, 7.8f, 14.1f, 3f, 9.8f, 9.4f, 9f, 12f, 3f)
        Glyph.Edit -> { line(4f, 16f, 15.5f, 4.5f, 19.5f, 8.5f, 8f, 20f, 4f, 20f, 4f, 16f); line(13.5f, 6.5f, 17.5f, 10.5f) }
        Glyph.Compare -> { line(6f, 5f, 6f, 20f); line(12f, 10f, 12f, 20f); line(18f, 3f, 18f, 20f) }
        Glyph.Export -> { line(12f, 3f, 12f, 15f); line(8f, 11f, 12f, 15f, 16f, 11f); line(4f, 16f, 4f, 21f, 20f, 21f, 20f, 16f) }
        Glyph.Trash -> { line(4f, 6f, 20f, 6f); line(9f, 6f, 9f, 3f, 15f, 3f, 15f, 6f); line(6f, 6f, 7f, 21f, 17f, 21f, 18f, 6f); line(10f, 10f, 10f, 17f); line(14f, 10f, 14f, 17f) }
        Glyph.Search -> { ring(10f, 10f, 6f); line(15f, 15f, 20f, 20f) }
        Glyph.Filter -> { line(4f, 6f, 20f, 6f); line(7f, 12f, 17f, 12f); line(10f, 18f, 14f, 18f) }
        Glyph.Expand -> { line(9f, 4f, 4f, 4f, 4f, 9f); line(15f, 4f, 20f, 4f, 20f, 9f); line(4f, 15f, 4f, 20f, 9f, 20f); line(20f, 15f, 20f, 20f, 15f, 20f) }
        Glyph.Reset -> { drawArc(color, -136f, 280f, false, o(4f, 4f), Size(16f*t, 16f*t), style = stroke); line(4f, 4f, 4f, 10f, 10f, 10f) }
        Glyph.Picture -> { box(3f, 4f, 18f, 16f, 2f); ring(8f, 9f, 1.4f); line(5f, 18f, 11f, 12f, 15f, 16f, 19f, 12f) }
        Glyph.External -> { line(11f, 5f, 5f, 5f, 5f, 19f, 19f, 19f, 19f, 13f); line(13f, 5f, 19f, 5f, 19f, 11f); line(11f, 13f, 19f, 5f) }
    }
}
