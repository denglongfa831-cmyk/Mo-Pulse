package com.moqiu.monex.pulse.ui

import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

// The first part of travel belongs to the finger. Only a committed pop can
// advance beyond it. API 33 / button back starts the same spring from zero.
internal const val TRACK_LIMIT = .32f
internal fun fingerTravel(progress: Float) = progress.coerceIn(0f, 1f) * TRACK_LIMIT

internal data class PagePose(val x: Float, val scale: Float, val radius: Float, val dim: Float)

internal fun pagePose(travel: Float, rightEdge: Boolean, front: Boolean): PagePose {
    val t = travel.coerceIn(0f, 1f)
    val lift = (t / TRACK_LIMIT).coerceAtMost(1f)
    val sign = if (rightEdge) -1f else 1f
    if (front) return PagePose(sign * t, 1f - .10f * lift, 28f * lift, 0f)
    val covered = coveredFraction(t)
    return PagePose(0f, 1f + .045f * covered, 0f, .18f * covered)
}

private fun coveredFraction(t: Float) =
    (1f - (t / TRACK_LIMIT).coerceAtMost(1f) * .72f - t * .28f).coerceIn(0f, 1f)

internal enum class BackPhase { Idle, Tracking, Restoring, Leaving, Entering }

// A transaction captures one pair of destinations. Stale callbacks cannot
// pop a newly opened route or complete a transaction twice.
@Stable
internal class PageMotion(initial: String) {
    var front by mutableStateOf(initial)
        private set
    var behind by mutableStateOf<String?>(null)
        private set
    var phase by mutableStateOf(BackPhase.Idle)
        private set
    val moving by derivedStateOf(structuralEqualityPolicy()) { phase != BackPhase.Idle }
    private var travel by mutableFloatStateOf(0f)
    private var rightEdge by mutableStateOf(false)
    private var generation = 0L

    fun pose(foreground: Boolean) = pagePose(travel, rightEdge, foreground)
    val dim: Float get() = .18f * coveredFraction(travel)

    fun start(destination: String): Long? {
        if (destination == front) return null
        if (phase != BackPhase.Idle && !(phase == BackPhase.Restoring && behind == destination)) return null
        behind = destination
        phase = BackPhase.Tracking
        return ++generation
    }

    fun track(token: Long, progress: Float, right: Boolean) {
        if (token != generation || phase != BackPhase.Tracking) return
        rightEdge = right
        travel = fingerTravel(progress)
    }

    fun release(token: Long, commit: Boolean): Boolean {
        if (token != generation || phase != BackPhase.Tracking) return false
        phase = if (commit) BackPhase.Leaving else BackPhase.Restoring
        return true
    }

    fun finish(token: Long): Boolean {
        if (token != generation || phase !in listOf(BackPhase.Restoring, BackPhase.Leaving, BackPhase.Entering)) return false
        val pop = phase == BackPhase.Leaving
        if (pop) front = checkNotNull(behind)
        behind = null
        travel = 0f
        rightEdge = false
        phase = BackPhase.Idle
        return pop
    }

    private suspend fun settle(token: Long, valid: () -> Boolean, pop: () -> Unit) {
        val target = if (phase == BackPhase.Leaving) 1f else 0f
        animate(travel, target, animationSpec = spring(dampingRatio = .94f, stiffness = 470f)) { value, _ ->
            if (generation == token) travel = value.coerceIn(0f, 1f)
        }
        if (token != generation) return
        if (target == 1f && !valid()) {
            phase = BackPhase.Restoring
            settle(token, valid, pop)
        } else if (finish(token)) pop()
    }

    fun end(scope: CoroutineScope, token: Long, commit: Boolean, valid: () -> Boolean, pop: () -> Unit) {
        if (!release(token, commit)) return
        // Cancellation of the Android event flow must not cancel the return spring.
        scope.launch { settle(token, valid, pop) }
    }

    fun beginEntry(destination: String): Long? {
        if (destination == front) return null
        val token = ++generation
        behind = front
        front = destination
        phase = BackPhase.Entering
        rightEdge = false
        travel = 1f
        return token
    }

    suspend fun completeEntry(token: Long) {
        if (token == generation && phase == BackPhase.Entering) settle(token, { true }, {})
    }

    suspend fun navigate(destination: String) {
        completeEntry(beginEntry(destination) ?: return)
    }
}

@Composable
internal fun PageBackHandler(
    motion: PageMotion, current: String, parent: String?, enabled: Boolean, pop: () -> Unit,
): () -> Unit {
    val scope = rememberCoroutineScope()
    val allowed = enabled && parent != null && current == motion.front
    val latest by rememberUpdatedState(if (allowed) current to parent else null)
    val latestPop by rememberUpdatedState(pop)
    val valid = { latest == (current to parent) }
    val commit = { latestPop() }
    // Keep this installed through a settlement, consuming additional Back events
    // without starting another transaction. At the root the system owns Back.
    PredictiveBackHandler(enabled = allowed) { events ->
        val token = if (valid() && parent != null) motion.start(parent) else null
        try {
            events.collect { event ->
                if (token != null) motion.track(token, event.progress, event.swipeEdge == BackEventCompat.EDGE_RIGHT)
            }
            if (token != null) motion.end(scope, token, valid(), valid, commit)
        } catch (cancelled: CancellationException) {
            if (token != null) motion.end(scope, token, false, valid, commit)
            throw cancelled
        }
    }
    return {
        if (parent != null && valid()) motion.start(parent)?.let {
            motion.end(scope, it, true, valid, commit)
        }
    }
}

@Composable
internal fun PageLayer(motion: PageMotion, foreground: Boolean, transform: Boolean = true, content: @Composable () -> Unit) {
    val moving = motion.moving
    val modifier = if (foreground) Modifier else Modifier.clearAndSetSemantics {}
    val layer = if (!transform) Modifier else Modifier.graphicsLayer {
        val pose = motion.pose(foreground)
        translationX = size.width * pose.x
        scaleX = pose.scale
        scaleY = pose.scale
        shape = if (pose.radius == 0f) RectangleShape else RoundedCornerShape(pose.radius.dp)
        clip = true
        shadowElevation = (pose.radius / 2).dp.toPx()
    }
    Box(modifier.fillMaxSize().zIndex(if (foreground) 1f else 0f).then(layer)
        .background(palette.background.copy(alpha = 1f))) {
        content()
        // A changing scrim must not invalidate the page's own draw pass.
        if (!foreground && transform) Box(
            Modifier.matchParentSize().zIndex(9f).graphicsLayer {}.drawBehind {
                val alpha = motion.dim
                if (alpha > 0f) drawRect(Color.Black, alpha = alpha)
            }
        )
        // The stationary scaffold still owns a live tab bar. Each moving
        // body consumes its own input, including the body behind a swipe.
        if (moving && transform) Box(Modifier.fillMaxSize().zIndex(10f).pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) awaitPointerEvent().changes.forEach { it.consume() }
            }
        })
    }
}
