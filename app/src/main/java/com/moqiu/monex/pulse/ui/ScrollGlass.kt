package com.moqiu.monex.pulse.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import io.github.neoruaa.glasmio.core.GlassAppearance
import io.github.neoruaa.glasmio.core.LocalGlassAppearance
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest

// Keep the theme's original appearance available to nested windows even during a fling.
internal val LocalScrollGlassBase = compositionLocalOf<GlassAppearance?> { null }

internal suspend fun Flow<Boolean>.collectScrollGlass(setReduced: (Boolean) -> Unit) {
    collectLatest { scrolling ->
        if (!scrolling) delay(120)
        setReduced(scrolling)
    }
}

@Composable
internal fun rememberScrollReduction(scroll: ScrollState): State<Boolean>? {
    if (LocalScrollGlassBase.current == null) return null
    // ScrollState belongs to one page. Changing pages drops both the flag and pending restore.
    val reduced = remember(scroll) { mutableStateOf(false) }
    LaunchedEffect(scroll) {
        snapshotFlow { scroll.isScrollInProgress }.collectScrollGlass { reduced.value = it }
    }
    return reduced
}

@Composable
internal fun ScrollGlass(reduced: State<Boolean>?, content: @Composable () -> Unit) {
    val base = LocalScrollGlassBase.current ?: LocalGlassAppearance.current
    val appearance = if (reduced?.value == true) {
        remember(base) { base.copy(liquidGlassEnabled = false, reduceTransparency = false) }
    } else base
    CompositionLocalProvider(
        LocalGlassAppearance provides appearance,
        content = content,
    )
}

@Composable
internal fun ScrollGlassWindow(content: @Composable (ScrollState) -> Unit) {
    val scroll = rememberScrollState()
    ScrollGlass(rememberScrollReduction(scroll)) { content(scroll) }
}
