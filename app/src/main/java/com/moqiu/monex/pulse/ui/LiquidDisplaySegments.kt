// Adapted from Glasmio 0.1.6 GlassControls.kt (NEORUAA and contributors, Apache-2.0).
// MoPulse replaces pointer tracking and position animation. Original lens, label
// sampling and geometry retained. See assets/opensource/Glasmio-LICENSE.txt.
package com.moqiu.monex.pulse.ui

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.*
import com.kyant.shapes.Capsule
import io.github.neoruaa.glasmio.core.*
import io.github.neoruaa.glasmio.glass.*
import io.github.neoruaa.glasmio.glass.render.backdrops.*
import io.github.neoruaa.glasmio.glass.render.drawPlainBackdrop
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

internal fun nearestStop(position: Float, count: Int, available: (Int) -> Boolean): Int? {
    var best: Int? = null
    var distance = Float.POSITIVE_INFINITY
    for (index in 0 until count) {
        val delta = abs(position - index)
        if (delta < distance && available(index)) {
            best = index
            distance = delta
        }
    }
    return best
}

private class SegmentMotion(initial: Int, private val scope: CoroutineScope) {
    var position by mutableFloatStateOf(initial.toFloat())
    // A press outside the thumb closes the initial gap once. Pointer deltas
    // remain 1:1 even while that spring is running.
    private var gap by mutableFloatStateOf(0f)
    val rendered get() = position + gap
    var velocity by mutableFloatStateOf(0f)
    var dragging by mutableStateOf(false)
    var held = false
    private var springJob: Job? = null
    private var destination: Int? = initial

    fun grab(origin: Float) {
        springJob?.cancel()
        destination = null
        held = true
        gap = rendered - origin
        position = origin
        velocity = 0f
        if (gap != 0f) {
            springJob = scope.launch {
                AnimationState(gap).animateTo(0f, spring(.88f, 1000f, .001f)) {
                    gap = value
                    if (!dragging) this@SegmentMotion.velocity = velocity
                }
            }
        }
    }

    fun settle(index: Int, speed: Float = velocity) {
        if (held || destination == index) return
        springJob?.cancel()
        position = rendered
        gap = 0f
        destination = index
        springJob = scope.launch {
            AnimationState(position, speed.coerceIn(-8f, 8f)).animateTo(
                index.toFloat(), spring(.82f, 850f, .001f),
            ) {
                position = value
                this@SegmentMotion.velocity = velocity
            }
            velocity = 0f
        }
    }
}

@Composable
internal fun LiquidDisplaySegments(
    labels: List<String>, selected: Int?, enabled: Boolean, available: (Int) -> Boolean,
    onSelect: (Int) -> Unit, modifier: Modifier, height: Dp, scroll: ScrollState,
) {
    val scope = rememberCoroutineScope()
    val ltr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val motion = remember(labels, ltr) { SegmentMotion(selected ?: 0, scope) }
    val currentSelected by rememberUpdatedState(selected)
    val canChoose by rememberUpdatedState(available)
    val submit by rememberUpdatedState(onSelect)
    val lift = remember(scope) {
        DampedDragAnimation(
            animationScope = scope, initialValue = 0f, valueRange = 0f..1f,
            visibilityThreshold = .001f, initialScale = 1f, pressedScale = SegmentedIndicatorPressedScale,
            onDragStarted = {}, onDragStopped = {}, onDrag = { _, _ -> },
            lensStyle = NativeControlLensStyle.SegmentedIndicator,
        )
    }
    LaunchedEffect(motion, selected) { selected?.let { motion.settle(it) } }
    val active by remember(motion) {
        derivedStateOf {
            if (motion.dragging) nearestStop(motion.position, labels.size, canChoose) else currentSelected
        }
    }
    // Intercept touch before selectable, which still handles keyboard and accessibility.
    // Vertical gestures remain free for the page. Overflow can scroll from outside the lens.
    val input = if (!enabled) Modifier else Modifier.pointerInput(motion, scroll) {
        awaitEachGesture {
            val down = awaitFirstDown(pass = PointerEventPass.Initial)
            val width = size.width.toFloat() / labels.size
            if (width <= 0f) return@awaitEachGesture
            val direction = if (ltr) 1f else -1f
            val start = motion.rendered
            val touch = (if (ltr) down.position.x else size.width - down.position.x) / width - .5f
            val onLens = currentSelected != null && abs(touch - start) <= .5f
            val tracker = VelocityTracker()
            tracker.addPosition(down.uptimeMillis, down.position)
            down.consume()
            val tapped = touch.roundToInt().takeIf { it in labels.indices && canChoose(it) }
            val origin = if (!onLens && scroll.maxValue == 0 && tapped != null) tapped.toFloat() else start
            motion.grab(origin)
            lift.press()
            var choice: Int? = null
            var speed = 0f
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val point = event.changes.singleOrNull() ?: break
                    if (point.id != down.id || point.isConsumed) break
                    val delta = point.position - down.position
                    tracker.addPosition(point.uptimeMillis, point.position)
                    if (!motion.dragging) {
                        if (abs(delta.y) > viewConfiguration.touchSlop && abs(delta.y) > abs(delta.x)) break
                        if (abs(delta.x) > viewConfiguration.touchSlop && !onLens && scroll.maxValue > 0) break
                        if (abs(delta.x) > (if (onLens) 1.dp.toPx() else viewConfiguration.touchSlop) &&
                            abs(delta.x) > abs(delta.y)) motion.dragging = true
                    }
                    if (motion.dragging) {
                        point.consume()
                        motion.position = (origin + direction * delta.x / width).coerceIn(0f, labels.lastIndex.toFloat())
                        speed = direction * tracker.calculateVelocity().x / width
                        motion.velocity = speed.coerceIn(-4f, 4f)
                    }
                    if (!point.pressed) {
                        point.consume()
                        choice = if (motion.dragging) nearestStop(motion.position, labels.size, canChoose)
                        else tapped?.takeIf(canChoose)
                        break
                    }
                }
            } finally {
                motion.held = false
                lift.release()
                val releaseSpeed = when {
                    choice == null -> 0f
                    motion.dragging -> speed
                    else -> motion.velocity
                }
                (choice ?: currentSelected)?.let { motion.settle(it, releaseSpeed) }
                motion.dragging = false
            }
            choice?.let { submit(it) }
        }
    }
    val colors = LocalGlassColors.current
    val appearance = LocalGlassAppearance.current
    val tabsBackdrop = rememberLayerBackdrop()
    val trackBackdrop = rememberLayerBackdrop()
    val backdrop = rememberCombinedBackdrop(LocalGlassBackdrop.current, trackBackdrop)
    val track = colors.segmentedControlBackground.let {
        if (appearance.reduceTransparency) it.compositeOver(colors.elevatedBackground) else it
    }
    val resting = if (colors.isDark) Color(0xFF636366) else Color.White
    val lifted by remember(lift) { derivedStateOf { lift.pressProgress > .0001f } }
    val refract = appearance.usesRefraction && lifted && active != null
    val lens = remember(backdrop, tabsBackdrop, lift, motion, resting) {
        Modifier.drawPlainBackdrop(
            backdrop = backdrop, shape = { Capsule() },
            effects = {
                nativeControlLens(
                    style = NativeControlLensStyle.SegmentedIndicator,
                    liftProgress = lift.pressProgress, isDark = colors.isDark,
                    liftedContent = tabsBackdrop, restingColor = resting,
                )
            },
            layerBlock = {
                val v = motion.velocity / 10f
                scaleX = 1f / (1f - (v * .75f).coerceIn(-.18f, .18f))
                scaleY = 1f - (v * .25f).coerceIn(-.14f, .14f)
            },
        )
    }
    BoxWithConstraints(modifier.swipeBackExcluded(enabled).height(height).selectableGroup()
        .alpha(if (enabled) 1f else .45f).then(input)) {
        val cell = constraints.maxWidth.toFloat() / labels.size
        val indicator = Modifier.align(AbsoluteAlignment.TopLeft)
            .graphicsLayer {
                val index = if (ltr) motion.rendered else labels.lastIndex - motion.rendered
                translationX = 2.dp.toPx() + index * cell
                translationY = 2.dp.toPx()
                if (!refract) {
                    val v = motion.velocity / 10f
                    scaleX = 1f / (1f - (v * .75f).coerceIn(-.18f, .18f))
                    scaleY = 1f - (v * .25f).coerceIn(-.14f, .14f)
                }
            }
            .size(with(LocalDensity.current) { cell.toDp() } - 4.dp, height - 4.dp)
        Box(Modifier.fillMaxSize()
            .then(if (refract) Modifier.layerBackdrop(trackBackdrop, reuseContent = true) else Modifier)
            .clip(Capsule()).background(track))
        if (active != null && !refract) Box(indicator.background(resting, Capsule()))
        @Composable
        fun Labels(optical: Boolean) {
            Row(Modifier.fillMaxSize().then(
                if (optical) Modifier.clearAndSetSemantics { }.alpha(0f).layerBackdrop(tabsBackdrop)
                else Modifier.clip(Capsule())
            ).padding(vertical = 2.dp)) {
                labels.forEachIndexed { index, label ->
                    val allowed = enabled && available(index)
                    val selectedTab = active == index
                    Box(Modifier.weight(1f).fillMaxHeight().clip(Capsule())
                        .then(if (optical) Modifier else Modifier.selectable(
                            selected = selectedTab, enabled = allowed, role = Role.Tab,
                            interactionSource = null, indication = null,
                            onClick = { lift.press(); onSelect(index); lift.release() },
                        )), contentAlignment = Alignment.Center) {
                        Txt(label, Type.Label, maxLines = 1, color = when {
                            selectedTab -> palette.link
                            allowed -> palette.ink
                            else -> palette.muted
                        })
                    }
                }
            }
        }
        Labels(false)
        if (refract) {
            Labels(true)
            Box(indicator.clearAndSetSemantics { }) {
                Box(Modifier.fillMaxSize().layout { measurable, bounds ->
                    val progress = lift.pressProgress
                    val w = bounds.maxWidth + (24.dp.toPx() * progress).roundToInt()
                    val h = bounds.maxHeight + (16.dp.toPx() * progress).roundToInt()
                    val child = measurable.measure(Constraints.fixed(w, h))
                    layout(bounds.maxWidth, bounds.maxHeight) {
                        child.place((bounds.maxWidth - w) / 2, (bounds.maxHeight - h) / 2)
                    }
                }.then(lens))
            }
        }
    }
}
