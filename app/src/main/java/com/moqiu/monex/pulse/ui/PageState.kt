package com.moqiu.monex.pulse.ui

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.StateFlow

// Keep the last frame mounted during navigation, including a cancelled back swipe.
@Composable
internal fun <T> StateFlow<T>.pageState(numbers: Boolean = false): State<T> {
    val active = LocalPageActive.current
    val owner = LocalLifecycleOwner.current
    val shown = remember(this) { mutableStateOf(value) }
    LaunchedEffect(this, owner, active, numbers) {
        if (active) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            shown.value = this@pageState.value
            if (numbers) this@pageState.collectNumbers(shown.value) { shown.value = it }
            else collect { shown.value = it }
        }
    }
    return shown
}

@Composable
internal fun <T, R> State<T>.field(selector: (T) -> R): R =
    remember(this, selector) { derivedStateOf(structuralEqualityPolicy()) { selector(value) } }.value

// Meter text follows the latest reading. Its associated gesture or graph
// continues to use the original state, even while the number is held.
@Composable
internal fun <T> displayedNumber(current: T, source: Any? = Unit): T {
    val latest = rememberUpdatedState(current)
    val active = LocalPageActive.current
    val owner = LocalLifecycleOwner.current
    val shown = remember(source) { mutableStateOf(current) }
    LaunchedEffect(owner, active, source) {
        if (active) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            shown.value = latest.value
            snapshotFlow { latest.value }.collectNumbers(shown.value) { shown.value = it }
        }
    }
    return shown.value
}
