package com.moqiu.monex.pulse.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import io.github.neoruaa.glasmio.core.LocalGlassAppearance
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest

// One lifetime per theme, including child dialogs. Sources only expose busy flags,
// never offsets, velocities or gesture progress.
internal class GlassActivity {
    private val sources = mutableStateListOf<() -> Boolean>()
    val busy by derivedStateOf(structuralEqualityPolicy()) { sources.any { it() } }

    fun attach(source: () -> Boolean): () -> Unit {
        sources.add(source)
        return { sources.remove(source) }
    }
}

private val LocalGlassActivity = compositionLocalOf<GlassActivity?> { null }

@Composable
internal fun TrackGlassActivity(source: () -> Boolean) {
    val activity = LocalGlassActivity.current ?: return
    val current by rememberUpdatedState(source)
    DisposableEffect(activity) {
        val detach = activity.attach { current() }
        onDispose { detach() }
    }
}

@Composable
internal fun rememberGlassScrollState(): ScrollState {
    val scroll = rememberScrollState()
    TrackGlassActivity { scroll.isScrollInProgress }
    return scroll
}

internal suspend fun Flow<Boolean>.collectGlassActivity(setReduced: (Boolean) -> Unit) {
    collectLatest { busy ->
        if (!busy) delay(120)
        setReduced(busy)
    }
}

@Composable
internal fun DynamicGlass(enabled: Boolean, content: @Composable () -> Unit) {
    val base = LocalGlassAppearance.current
    val activity = if (enabled && base.usesRefraction) remember { GlassActivity() } else null
    val held = remember(activity) { mutableStateOf(false) }
    if (activity != null) {
        LaunchedEffect(activity) {
            snapshotFlow { activity.busy }.collectGlassActivity { held.value = it }
        }
    }
    // The immediate read covers the first composition of a transition, even
    // before the flow collector runs. The collector bridges gaps between events.
    val appearance = if (activity != null && (held.value || activity.busy)) {
        remember(base) { base.copy(liquidGlassEnabled = false, reduceTransparency = false) }
    } else base
    CompositionLocalProvider(
        LocalGlassActivity provides activity,
        LocalGlassAppearance provides appearance,
        content = content,
    )
}

@Composable
internal fun ScrollGlassWindow(content: @Composable (ScrollState) -> Unit) {
    // A new modal must never draw a frame using just the wallpaper.
    if (RequirePageCapture()) content(rememberGlassScrollState())
}
