package com.moqiu.monex.pulse.recording

import android.content.ContentValues
import android.content.Context
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore.Video.Media
import java.io.IOException

/** The exporter and the editor can run together. Recovery must skip both active rows. */
internal object ReplayFiles {
    private val active = mutableSetOf<String>()
    private var lastName = 0L
    private const val JOURNAL = "replay_pending"

    @Synchronized fun recover(context: Context) {
        val pending = context.getSharedPreferences(JOURNAL, 0)
        for ((key, value) in pending.all) {
            if (value !is String || value in active) continue
            runCatching {
                context.contentResolver.delete(Uri.parse(value),
                    "${Media.IS_PENDING}=1 AND ${Media.OWNER_PACKAGE_NAME}=?", arrayOf(context.packageName))
                pending.edit().remove(key).apply()
            }
        }
    }

    @Synchronized private fun name(game: String?): String {
        lastName = maxOf(System.currentTimeMillis(), lastName + 1)
        return "MoPulse_Replay_$lastName" + game?.let { "_$it" }.orEmpty() + ".mp4"
    }

    fun publish(
        context: Context, game: String?, estimatedBytes: Long, checkActive: () -> Unit,
        write: (MediaMuxer) -> Unit,
    ): Pair<Uri, Long> {
        if (Environment.getExternalStorageDirectory().usableSpace < estimatedBytes + VideoBudget.margin)
            throw IOException("Low storage")
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(Media.DISPLAY_NAME, name(game))
            put(Media.MIME_TYPE, "video/mp4")
            put(Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/MoPulse")
            put(Media.IS_PENDING, 1)
        }
        checkActive()
        val pending = context.getSharedPreferences(JOURNAL, 0)
        val uri = checkNotNull(resolver.insert(Media.EXTERNAL_CONTENT_URI, values))
        val key = uri.toString()
        synchronized(this) { active.add(key) }
        var settled = false
        try {
            check(pending.edit().putString(key, key).commit())
            checkNotNull(resolver.openFileDescriptor(uri, "rw")).use { fd ->
                val muxer = MediaMuxer(fd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                try {
                    write(muxer)
                    muxer.stop()
                } finally {
                    muxer.release()
                }
            }
            val duration = MediaMetadataRetriever().use {
                it.setDataSource(context, uri)
                it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            }
            check(duration != null && duration > 0)
            values.clear()
            values.put(Media.IS_PENDING, 0)
            checkActive()
            check(resolver.update(uri, values, null, null) == 1)
            settled = true
            return uri to duration
        } finally {
            if (!settled) settled = runCatching { resolver.delete(uri, null, null) }.isSuccess
            synchronized(this) {
                if (settled) pending.edit().remove(key).apply()
                active.remove(key)
            }
        }
    }
}
