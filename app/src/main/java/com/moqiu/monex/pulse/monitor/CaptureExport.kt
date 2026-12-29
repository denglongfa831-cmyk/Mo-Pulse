package com.moqiu.monex.pulse.monitor

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import java.io.BufferedWriter
import java.io.File
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal fun csvField(raw: Any?): String {
    val text = raw?.toString().orEmpty()
    // Keep user-controlled labels as literal cells in spreadsheet apps.
    val safe = if (raw is String && text.trimStart().firstOrNull() in listOf('=', '+', '-', '@')) "'$text" else text
    return "\"${safe.replace("\"", "\"\"")}\""
}

internal object CaptureExport {
    fun write(context: Context, ids: Collection<String>, output: OutputStream) {
        require(ids.isNotEmpty())
        CaptureStorage(context.applicationContext).use { storage ->
            if (ids.size == 1) csv(storage, ids.first(), output)
            else ZipOutputStream(output).use { zip ->
                ids.forEachIndexed { index, id ->
                    zip.putNextEntry(ZipEntry("MoPulse-${index + 1}.csv"))
                    csv(storage, id, zip)
                    zip.closeEntry()
                }
            }
        }
    }

    private fun csv(storage: CaptureStorage, id: String, output: OutputStream) {
        val db = storage.readableDatabase
        val args = arrayOf(id)
        val identity = db.rawQuery(
            "SELECT label,package_name,started_elapsed FROM captures WHERE id=? AND state!='active'", args,
        ).use {
            check(it.moveToFirst()) { "记录已删除" }
            Triple(it.getString(0), it.getString(1), it.getLong(2) * 1_000_000)
        }
        val writer = BufferedWriter(OutputStreamWriter(output, Charsets.UTF_8))
        writer.write("\uFEFF")
        writer.appendLine("record_id,app_name,package_name,sample_type,observation_elapsed_ns,relative_observation_s," +
            "fps,frame_time_ms,power_W,current_mA,voltage_V,battery_temperature_C,fps_valid,power_valid," +
            "current_valid,voltage_valid,temperature_valid,frame_valid,power_direction,source,interval_index," +
            "presentation_source_ns,presentation_elapsed_ns,presentation_relative_s,count_window_ns,power_window_s," +
            "current_observed_elapsed_ns,voltage_observed_elapsed_ns,temperature_observed_elapsed_ns,power_observed_elapsed_ns," +
            "observed_package,frame_mask,battery_mask,effective_fps,power_window_start_ns,sampling_state,hardware_json")
        db.rawQuery("""
            SELECT 0 AS kind,COALESCE(sampled_at,elapsed) AS at,fps,NULL,watts,current_ma,voltage_v,temperature,
                direction,CASE WHEN frame_attempt=1 THEN frame_source ELSE power_source END,NULL,NULL,NULL,
                count_window_ns,power_window_s,frame_attempt,power_attempt,current_at_ns,voltage_at_ns,temperature_at_ns,power_at_ns,
                package_name,masked,battery_mask,${fpsColumn(false)},power_start_ns,NULL,hardware
            FROM readings WHERE capture=?
            UNION ALL
            SELECT 1,COALESCE(r.sampled_at,r.elapsed),NULL,i.span,NULL,NULL,NULL,NULL,NULL,r.frame_source,
                i.ordinal,i.presented_ns,i.presented_elapsed_ns,NULL,NULL,1,0,NULL,NULL,NULL,NULL,
                r.package_name,i.mask,NULL,NULL,NULL,NULL,NULL
            FROM intervals i JOIN readings r ON r.capture=i.capture AND r.elapsed=i.elapsed WHERE i.capture=?
            UNION ALL
            SELECT 2,at_ns,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,NULL,0,0,NULL,NULL,NULL,NULL,
                NULL,NULL,NULL,NULL,NULL,state,NULL
            FROM sampling_marks WHERE capture=?
            ORDER BY at,kind,11
        """.trimIndent(), arrayOf(id, id, id)).use { rows ->
            while (rows.moveToNext()) {
                val isFrame = rows.getInt(0) == 1
                val at = rows.getLong(1)
                val aligned = rows.getLong(12).takeUnless { rows.isNull(12) }
                val frameAttempt = rows.getInt(15) != 0
                val powerAttempt = rows.getInt(16) != 0
                val frameMask = rows.getInt(22)
                val batteryMask = rows.getInt(23)
                fun valid(column: Int, bit: Int) = if (powerAttempt) !rows.isNull(column) && batteryMask and bit == 0 else null
                val fields = listOf(id, identity.first, identity.second,
                    if (rows.getInt(0) == 2) "sampling_mark" else if (isFrame) "frame" else if (frameAttempt && powerAttempt) "legacy_combined" else if (frameAttempt) "fps" else "battery",
                    at, (at - identity.third) / 1e9,
                    rows.value(2), rows.value(3), rows.value(4), rows.value(5), rows.value(6), rows.value(7),
                    (!rows.isNull(2) && frameMask == 0).takeIf { frameAttempt && !isFrame },
                    valid(4, MASK_WATTS), valid(5, MASK_CURRENT), valid(6, MASK_VOLTAGE), valid(7, MASK_TEMPERATURE),
                    (frameMask == 0).takeIf { isFrame },
                    rows.getString(8), rows.getString(9), rows.getInt(10).takeIf { isFrame },
                    rows.getLong(11).takeUnless { rows.isNull(11) }, aligned, aligned?.let { (it - identity.third) / 1e9 },
                    rows.getLong(13).takeUnless { rows.isNull(13) }, rows.getInt(14).takeUnless { rows.isNull(14) }) +
                    (17..20).map { column -> rows.getLong(column).takeUnless { rows.isNull(column) } } +
                    listOf(rows.getString(21), rows.getInt(22).takeIf { frameAttempt },
                        rows.getInt(23).takeIf { powerAttempt }, rows.value(24),
                        rows.getLong(25).takeUnless { rows.isNull(25) }, rows.getString(26), rows.getString(27))
                writer.write(fields.joinToString(",", transform = ::csvField))
                writer.write("\r\n")
            }
        }
        writer.flush()
    }

    fun shareFile(context: Context, name: String): File {
        val dir = File(context.cacheDir, "reports")
        dir.mkdirs()
        val expiry = System.currentTimeMillis() - 86_400_000
        dir.listFiles()?.filter { it.isFile && it.lastModified() < expiry }?.forEach(File::delete)
        return File(dir, name)
    }

    fun saveImage(context: Context, bitmap: Bitmap): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "MoPulse-${System.currentTimeMillis()}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/MoPulse")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values))
        try {
            check(resolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } == true)
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            check(resolver.update(uri, values, null, null) == 1)
            return uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }
}
