package com.moqiu.monex.pulse.ui

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow

internal const val NUMBER_INTERVAL_MS = 250L

// Only for display snapshots. StateFlow or snapshotFlow retains the latest value while this
// collector sleeps. No timer is running once the source becomes idle.
internal suspend fun <T> Flow<T>.collectNumbers(
    initial: T,
    publish: (T) -> Unit,
) {
    var shown = initial
    delay(NUMBER_INTERVAL_MS)
    collect { next ->
        if (shown != next) {
            shown = next
            publish(next)
            delay(NUMBER_INTERVAL_MS)
        }
    }
}
