package com.moqiu.monex.pulse.recording

import android.content.ContentUris
import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.provider.MediaStore.Video.Media
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

internal data class ReplayItem(
    val uri: Uri, val saved: Long, val duration: Long, val pkg: String?, val revision: Long,
)

private val replayName = Regex("""MoPulse_Replay_([0-9]{13})(?:_([a-zA-Z0-9_.]+))?\.mp4""")

internal fun replayIdentity(name: String): Pair<Long, String?>? {
    val match = replayName.matchEntire(name) ?: return null
    return match.groupValues[1].toLong() to match.groups[2]?.value
}

internal fun Context.videoChanges() = callbackFlow {
    val observer = object : ContentObserver(null) {
        override fun onChange(selfChange: Boolean) { trySend(Unit) }
    }
    contentResolver.registerContentObserver(Media.EXTERNAL_CONTENT_URI, true, observer)
    trySend(Unit)
    awaitClose { contentResolver.unregisterContentObserver(observer) }
}.conflate()

internal fun Context.replays(recent: Boolean): List<ReplayItem> {
    val columns = arrayOf(Media._ID, Media.DISPLAY_NAME, Media.DURATION, Media.GENERATION_MODIFIED)
    val filter = "${Media.OWNER_PACKAGE_NAME}=? AND ${Media.RELATIVE_PATH}=? AND ${Media.MIME_TYPE}=? " +
        "AND ${Media.IS_PENDING}=0 AND ${Media.IS_TRASHED}=0 AND ${Media.DISPLAY_NAME} LIKE ?"
    val args = arrayOf(packageName, "Movies/MoPulse/", "video/mp4", "MoPulse_Replay_%")
    val collection = Media.EXTERNAL_CONTENT_URI
    val items = ArrayList<ReplayItem>()
    contentResolver.query(collection, columns, filter, args, "${Media.DATE_ADDED} DESC, ${Media._ID} DESC")?.use { cursor ->
        while (cursor.moveToNext()) {
            val (time, pkg) = replayIdentity(cursor.getString(1)) ?: continue
            items.add(ReplayItem(ContentUris.withAppendedId(collection, cursor.getLong(0)),
                time, cursor.getLong(2), pkg, cursor.getLong(3)))
            if (recent && items.size == 3) break
        }
    }
    return items.sortedByDescending { it.saved }
}
