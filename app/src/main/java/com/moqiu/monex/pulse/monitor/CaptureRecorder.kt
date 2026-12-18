package com.moqiu.monex.pulse.monitor

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.util.UUID

internal data class CaptureItem(
    val id: String, val packageName: String?, val label: String, val startedAt: Long, val durationMs: Long,
    val averageFps: Double?, val averageWatts: Double?, val powerDirection: PowerDirection?,
    val title: String = "", val notes: String = "", val favorite: Boolean = false, val maxTemp: Double? = null,
)

internal data class CaptureDetail(
    val item: CaptureItem, val endedAt: Long, val interrupted: Boolean,
    val lowFps: Double?, val maxFps: Double?, val minFps: Double?, val peakWatts: Double?, val stutters: Long?,
    val temperatureAvg: Double?, val temperaturePeak: Double?, val temperatureMin: Double?,
    val validFps: Int, val fpsAttempts: Int, val validPower: Int, val powerAttempts: Int,
    val validTemperature: Int, val validFrameTime: Int, val points: List<CapturePoint>,
)

internal data class CapturePoint(
    val seconds: Double, val fps: Double?, val watts: Double?, val temperature: Double?,
    val frameMs: Double?, val frameMin: Double?, val frameMax: Double?,
    val frameAttempt: Boolean, val powerAttempt: Boolean, val breakFrames: Boolean,
    val layer: String?, val direction: String?, val current: Double? = null, val voltage: Double? = null,
    val currentSeconds: Double? = null, val voltageSeconds: Double? = null,
    val temperatureSeconds: Double? = null, val wattSeconds: Double? = null,
)

internal fun Context.homePackage(): String? {
    val intent = android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME)
    return packageManager.resolveActivity(intent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
        ?.activityInfo?.packageName
}

internal fun ForegroundApp.isSystemDestination(home: String?) =
    packageName == home || packageName.endsWith(".launcher") || activity.endsWith("RecentsActivity")

internal fun samplingPreferences(context: Context) =
    context.getSharedPreferences("sampling", Context.MODE_PRIVATE)

internal data class CaptureState(
    val guarded: Boolean = false,
    val pinned: ForegroundApp? = null,
    val session: String? = null,
    val owner: String? = null,
    val startedAt: Long = 0,
    val target: String? = null,
    val label: String? = null,
    val seconds: Long = 0,
    val samples: Int = 0,
    val limitSeconds: Long? = null,
    val message: String? = null,
) {
    val active get() = session != null
    fun durationAt(now: Long): Long =
        (now - startedAt).coerceIn(0L, limitSeconds?.times(1000L) ?: Long.MAX_VALUE)

    fun expired(now: Long): Boolean = limitSeconds != null && now - startedAt >= limitSeconds * 1000L
}

/** One writer for recording actions and raw observations from every entry point. */
internal object CaptureRecorder {
    private val worker = Dispatchers.IO.limitedParallelism(1)
    private val mutable = MutableStateFlow(CaptureState())
    val state = mutable.asStateFlow()
    private val listed = MutableStateFlow<List<CaptureItem>>(emptyList())
    val history = listed.asStateFlow()
    private lateinit var storage: CaptureStorage
    private var start = 0L
    private var lastClockWrite = 0L
    private var lastTemperatureNs: Long? = null
    private var lastVoltageNs: Long? = null

    fun clock() {
        val now = elapsedMs()
        mutable.update { current ->
            if (!current.active) current else current.copy(seconds = maxOf(current.seconds, current.durationAt(now) / 1000))
        }
    }

    suspend fun checkpoint() = withContext(worker) {
        val current = state.value
        val active = current.session ?: return@withContext
        val now = elapsedMs()
        if (now - lastClockWrite < 2000 || !::storage.isInitialized) return@withContext
        runCatching { storage.touch(active, current.durationAt(now)) }.onFailure(::report)
        lastClockWrite = now
    }

    private fun initialize(context: Context) {
        if (::storage.isInitialized) return
        val store = CaptureStorage(context.applicationContext)
        store.recover()
        storage = store
        listed.value = store.history()
    }

    suspend fun restore(context: Context) = withContext(worker) {
        runCatching { initialize(context) }.onFailure(::report)
        Unit
    }

    suspend fun start(context: Context, owner: String, preferred: ForegroundApp?, name: String?, limitSeconds: Long? = null) = withContext(worker) {
        if (mutable.value.active || (limitSeconds != null && limitSeconds !in 1L..599999L)) return@withContext
        runCatching {
            initialize(context)
            val id = UUID.randomUUID().toString()
            val time = elapsedMs()
            val guarded = samplingPreferences(context).getBoolean("guard", true)
            val initial = preferred?.takeUnless { guarded &&
                (it.isSystemDestination(context.homePackage()) || it.packageName == context.packageName) }
            storage.create(id, time, initial?.packageName, name.takeIf { initial != null }, CaptureEnvironment.read(context))
            if (guarded) storage.mark(id, SamplingMark(time * 1_000_000L, SamplingState.Uncertain))
            start = time
            lastClockWrite = time
            lastTemperatureNs = null
            lastVoltageNs = null
            mutable.value = CaptureState(guarded = guarded, pinned = initial, session = id, owner = owner, startedAt = time, limitSeconds = limitSeconds,
                target = initial?.packageName, label = name.takeIf { initial != null })
        }.onFailure(::report)
        Unit
    }

    suspend fun mark(capture: CaptureState, state: SamplingState) {
        val id = capture.session ?: return
        val mark = SamplingMark(android.os.SystemClock.elapsedRealtimeNanos(), state)
        withContext(worker) {
            if (mutable.value.session == id) storage.mark(id, mark)
        }
    }

    suspend fun tick(sample: MonitorSample) = withContext(worker) {
        val previous = mutable.value
        val id = previous.session ?: return@withContext
        val time = sample.elapsedNs / 1_000_000L
        if (sample.sessionId != previous.owner || time < start || previous.expired(time)) return@withContext
        val target = sample.target?.packageName.takeIf { sample.frameAttempt || !previous.guarded }
        val chosen = previous.target ?: target
        val label = if (previous.target != null) previous.label else sample.targetName.takeIf { target != null }
        val sameTarget = chosen != null && target == chosen
        val offset = sample.frameElapsedOffsetNs
        val skip = if (offset == null) 0 else sample.frameTimestampsNs.indices.takeWhile { i ->
            sample.frameTimestampsNs[i] + offset - (sample.frameIntervalsMs[i] * 1_000_000.0).toLong() < start * 1_000_000L
        }.size
        val data = if (skip == 0) sample else {
            val spans = sample.frameIntervalsMs.drop(skip)
            val stamps = sample.frameTimestampsNs.drop(skip)
            sample.copy(frameIntervalsMs = spans, frameTimestampsNs = stamps,
                stutters = sample.stutters.filter { it.presentedAtMonotonicNs in stamps },
                fps = if (spans.isEmpty()) null else 1000.0 * spans.size / spans.sumOf(Float::toDouble))
        }
        val framesFit = sameTarget && (data.frameIntervalsMs.isNotEmpty() ||
            (data.frameWindowStartNs ?: Long.MAX_VALUE) >= start * 1_000_000L)
        try {
            val stamp = sample.temperatureAtNs
            val volts = sample.voltageAtNs
            val voltageIsNew = volts == null || volts >= start * 1_000_000 && volts != lastVoltageNs
            val tempIsNew = stamp == null || stamp >= start * 1_000_000 && stamp != lastTemperatureNs
            storage.append(id, time - start, chosen, label, data.copy(
                temperatureC = sample.temperatureC.takeIf { tempIsNew },
                voltageV = sample.voltageV.takeIf { voltageIsNew },
            ), framesFit)
            if (tempIsNew && sample.temperatureC != null) lastTemperatureNs = stamp
            if (voltageIsNew && sample.voltageV != null) lastVoltageNs = volts
            mutable.update { current ->
                current.copy(pinned = current.pinned ?: sample.target?.takeIf { sameTarget }, target = chosen, label = label, seconds = maxOf((time - start) / 1000, current.seconds),
                    samples = current.samples + if (sameTarget) 1 else 0)
            }
        } catch (e: Exception) {
            runCatching { storage.finish(id, previous.durationAt(elapsedMs()), true) }
            report(e)
            mutable.value = mutable.value.copy(session = null)
            runCatching { listed.value = storage.history() }
        }
    }

    suspend fun stop(interrupted: Boolean, expectedOwner: String? = null, expectedSession: String? = null) = withContext(worker) {
        val previous = mutable.value
        val id = previous.session ?: return@withContext
        if (expectedOwner != null && previous.owner != expectedOwner) return@withContext
        if (expectedSession != null && id != expectedSession) return@withContext
        val duration = previous.durationAt(elapsedMs())
        runCatching {
            val saved = storage.finish(id, duration, interrupted)
            mutable.value = CaptureState(message = if (saved) null else "未获取有效性能数据")
            listed.value = storage.history()
        }.onFailure {
            report(it)
            mutable.value = mutable.value.copy(session = null)
        }
        Unit
    }

    suspend fun detail(context: Context, id: String): CaptureDetail? = withContext(worker) {
        runCatching { initialize(context); storage.detail(id) }.getOrNull()
    }

    suspend fun read(context: Context, id: String, plots: Boolean = true, raw: Boolean = false): CaptureReport? = withContext(Dispatchers.IO) {
        CaptureStorage(context.applicationContext).use { it.report(id, plots, raw) }
    }

    suspend fun annotate(context: Context, id: String, title: String, notes: String, favorite: Boolean) =
        withContext(worker) {
            runCatching {
                initialize(context)
                storage.annotate(id, title, notes, favorite)
                listed.value = storage.history()
            }.isSuccess
        }

    suspend fun delete(context: Context, ids: Set<String>): Boolean = withContext(worker) {
        runCatching {
            initialize(context)
            storage.remove(ids).also { if (it) listed.value = storage.history() }
        }.getOrElse { report(it); false }
    }

    private fun report(e: Throwable) {
        MonitorDiagnostics.event("capture/storage", "${e.javaClass.simpleName} ${e.message.orEmpty()}")
        mutable.update { it.copy(message = "无法写入记录") }
    }
}

internal class CaptureStorage(context: Context) : SQLiteOpenHelper(context, "monitor-captures.db", null, 4) {
    private var timeline = SamplingTimeline()

    fun mark(id: String, mark: SamplingMark) {
        if (!timeline.add(mark)) return
        writableDatabase.insertOrThrow("sampling_marks", null, ContentValues().apply {
            put("capture", id)
            put("at_ns", mark.at)
            put("state", mark.state.name)
        })
    }

    private fun samplingSchema(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE sampling_marks(capture TEXT NOT NULL REFERENCES captures(id) ON DELETE CASCADE, at_ns INTEGER NOT NULL, state TEXT NOT NULL, PRIMARY KEY(capture,at_ns)) WITHOUT ROWID")
        db.execSQL("ALTER TABLE intervals ADD COLUMN mask INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE readings ADD COLUMN adjusted_fps REAL")
        db.execSQL("ALTER TABLE readings ADD COLUMN raw_fps REAL")
        db.execSQL("ALTER TABLE readings ADD COLUMN masked INTEGER NOT NULL DEFAULT 0")
    }

    init { setWriteAheadLoggingEnabled(true) }

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
        db.execSQL("PRAGMA synchronous=FULL")
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE captures (
                id TEXT PRIMARY KEY, created_at INTEGER NOT NULL, started_elapsed INTEGER NOT NULL,
                package_name TEXT, label TEXT, state TEXT NOT NULL, seconds INTEGER NOT NULL DEFAULT 0,
                duration_ms INTEGER NOT NULL DEFAULT 0, ended_at INTEGER
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE readings (
                capture TEXT NOT NULL REFERENCES captures(id) ON DELETE CASCADE, elapsed INTEGER NOT NULL,
                package_name TEXT, layer TEXT, frame_source TEXT, fps REAL, frame_gap INTEGER NOT NULL,
                watts REAL, direction TEXT, temperature REAL, power_source TEXT, stutters INTEGER NOT NULL,
                frame_attempt INTEGER NOT NULL DEFAULT 1, power_attempt INTEGER NOT NULL DEFAULT 1, sampled_at INTEGER, count_window_ns INTEGER,
                PRIMARY KEY (capture, elapsed)
            )
        """.trimIndent())
        db.execSQL("""
            CREATE TABLE intervals (
                capture TEXT NOT NULL REFERENCES captures(id) ON DELETE CASCADE, elapsed INTEGER NOT NULL,
                ordinal INTEGER NOT NULL, span REAL NOT NULL,
                PRIMARY KEY (capture, elapsed, ordinal)
            ) WITHOUT ROWID
        """.trimIndent())
        db.execSQL("CREATE INDEX intervals_percentile ON intervals(capture, span DESC)")
        reportMigration.forEach(db::execSQL)
        samplingSchema(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion == 1) captureMigration.forEach(db::execSQL)
        if (oldVersion < 3) reportMigration.forEach(db::execSQL)
        if (oldVersion < 4) samplingSchema(db)
    }

    fun recover() {
        writableDatabase.execSQL("""
            UPDATE captures SET state='interrupted', ended_at=created_at+duration_ms
            WHERE state='active'
        """.trimIndent())
    }

    fun create(id: String, started: Long, target: String?, label: String?, env: CaptureEnvironment) {
        timeline = SamplingTimeline()
        writableDatabase.insertOrThrow("captures", null, ContentValues().apply {
            put("id", id)
            put("created_at", System.currentTimeMillis())
            put("started_elapsed", started)
            put("package_name", target)
            put("label", label)
            put("state", "active")
            put("device_model", env.device)
            put("width_px", env.width)
            put("height_px", env.height)
            put("density_dpi", env.dpi)
            put("refresh_hz", env.hz)
        })
    }

    fun touch(id: String, duration: Long) {
        writableDatabase.execSQL("UPDATE captures SET duration_ms=MAX(duration_ms,?), seconds=MAX(seconds,?) WHERE id=? AND state='active'",
            arrayOf<Any>(duration, duration / 1000, id))
    }

    fun append(id: String, duration: Long, target: String?, label: String?, sample: MonitorSample, framesFit: Boolean) {
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            db.update("captures", ContentValues().apply {
                put("package_name", target)
                put("label", label)
            }, "id=? AND state='active'", arrayOf(id))
            touch(id, duration)
            val masks = IntArray(sample.frameIntervalsMs.size) { i ->
                val offset = sample.frameElapsedOffsetNs ?: return@IntArray 0
                val end = (sample.frameTimestampsNs.getOrNull(i) ?: return@IntArray 0) + offset
                timeline.mask(end - (sample.frameIntervalsMs[i] * 1_000_000.0).toLong(), end)
            }
            val counterMask = sample.countedWindowNs?.let {
                val from = sample.frameWindowStartNs ?: (sample.elapsedNs - it)
                timeline.mask(from, from + it)
            } ?: 0
            val masked = framesFit && (counterMask != 0 || masks.any { it != 0 })
            fun rate(limit: Int): Double? {
                if (masks.isEmpty()) return sample.fps.takeIf { counterMask <= limit }
                val spans = sample.frameIntervalsMs.filterIndexed { i, _ -> masks[i] <= limit }
                return if (spans.isEmpty()) null else 1000.0 * spans.size / spans.sumOf(Float::toDouble)
            }
            val row = ContentValues().apply {
                if (masked) {
                    put("masked", 1)
                    put("adjusted_fps", rate(0))
                    put("raw_fps", rate(1))
                }
                put("capture", id)
                put("elapsed", sample.elapsedNs)
                put("sampled_at", sample.elapsedNs)
                put("package_name", sample.target?.packageName.takeIf { framesFit })
                put("layer", sample.layer.takeIf { framesFit })
                put("frame_source", sample.frameSource.takeIf { framesFit })
                put("fps", sample.fps.takeIf { framesFit })
                put("frame_gap", if (sample.frameAttempt && (!framesFit || sample.frameGap)) 1 else 0)
                put("watts", sample.watts)
                put("direction", sample.direction.name.takeIf { sample.powerAttempt })
                put("temperature", sample.temperatureC)
                put("power_source", sample.powerSource)
                put("stutters", if (framesFit) sample.stutters.size else 0)
                put("count_window_ns", sample.countedWindowNs.takeIf { framesFit && sample.fps != null })
                put("frame_attempt", if (sample.frameAttempt) 1 else 0)
                put("power_attempt", if (sample.powerAttempt) 1 else 0)
                put("current_ma", sample.currentMa)
                put("voltage_v", sample.voltageV)
                put("power_window_s", sample.averagedPowerSeconds)
                put("current_at_ns", sample.currentAtNs.takeIf { sample.currentMa != null })
                put("voltage_at_ns", sample.voltageAtNs.takeIf { sample.voltageV != null })
                put("temperature_at_ns", sample.temperatureAtNs.takeIf { sample.temperatureC != null })
                put("power_at_ns", sample.powerAtNs.takeIf { sample.watts != null })
            }
            var key = sample.elapsedNs
            while (db.insertWithOnConflict("readings", null, row, SQLiteDatabase.CONFLICT_IGNORE) == -1L) {
                check(key - sample.elapsedNs < 8) { "Duplicate sample key" }
                row.put("elapsed", ++key)
            }
            if (framesFit && sample.frameIntervalsMs.isNotEmpty()) {
                db.compileStatement("INSERT INTO intervals(capture, elapsed, ordinal, span, presented_ns, presented_elapsed_ns, mask) VALUES (?,?,?,?,?,?,?)").use { insert ->
                    insert.bindString(1, id)
                    insert.bindLong(2, key)
                    sample.frameIntervalsMs.forEachIndexed { index, ms ->
                        insert.bindLong(3, index.toLong())
                        insert.bindDouble(4, ms.toDouble())
                        val rawTime = sample.frameTimestampsNs.getOrNull(index)
                        rawTime?.let { insert.bindLong(5, it) } ?: insert.bindNull(5)
                        val aligned = rawTime?.let { t -> sample.frameElapsedOffsetNs?.let { t + it } }
                        aligned?.let { insert.bindLong(6, it) } ?: insert.bindNull(6)
                        insert.bindLong(7, masks[index].toLong())
                        insert.executeInsert()
                    }
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun finish(id: String, duration: Long, interrupted: Boolean): Boolean {
        val db = writableDatabase
        db.beginTransaction()
        try {
            touch(id, duration)
            val valid = db.rawQuery("SELECT 1 FROM captures c WHERE id=? AND $captureHasData", arrayOf(id))
                .use(Cursor::moveToFirst)
            if (valid) db.update("captures", ContentValues().apply {
                put("state", if (interrupted) "interrupted" else "done")
                put("ended_at", System.currentTimeMillis())
            }, "id=? AND state='active'", arrayOf(id))
            else db.delete("captures", "id=? AND state='active'", arrayOf(id))
            db.setTransactionSuccessful()
            return valid
        } finally { db.endTransaction() }
    }

    fun annotate(id: String, title: String, notes: String, favorite: Boolean) {
        writableDatabase.update("captures", ContentValues().apply {
            put("title", title.trim().take(100))
            put("notes", notes.trim().take(3000))
            put("favorite", if (favorite) 1 else 0)
        }, "id=? AND state!='active'", arrayOf(id))
    }

    fun remove(ids: Set<String>): Boolean {
        val db = writableDatabase
        db.beginTransaction()
        try {
            var removed = 0
            for (id in ids) removed += db.delete("captures", "id=? AND state!='active'", arrayOf(id))
            db.setTransactionSuccessful()
            return removed > 0
        } finally { db.endTransaction() }
    }

    fun history(): List<CaptureItem> = readableDatabase.rawQuery("""
        SELECT ${itemColumns(false)} FROM captures c
        WHERE c.state!='active' AND $captureHasData
        ORDER BY c.created_at DESC, c.rowid DESC
    """.trimIndent(), null).use { c -> buildList { while (c.moveToNext()) add(readItem(c)) } }

    fun detail(id: String, plots: Boolean = true, raw: Boolean = false): CaptureDetail? {
        val filter = frameFilter(raw)
        val fps = fpsColumn(raw)
        val db = readableDatabase
        val header = db.rawQuery("""
            SELECT ${itemColumns(raw)}, COALESCE(c.ended_at,c.created_at+c.duration_ms),c.state,c.started_elapsed
            FROM captures c WHERE c.id=? AND c.state!='active' AND $captureHasData
        """.trimIndent(), arrayOf(id)).use { c ->
            if (c.moveToFirst()) Header(readItem(c), c.getLong(12), c.getString(13) == "interrupted", c.getLong(14)) else null
        } ?: return null
        val intervals = db.rawQuery("SELECT COUNT(*), COUNT(DISTINCT elapsed) FROM intervals WHERE $filter AND capture=?", arrayOf(id)).use {
            it.moveToFirst(); it.getLong(0) to it.getInt(1)
        }
        val low = if (intervals.first >= 100) db.rawQuery(
            "SELECT AVG(span) FROM (SELECT span FROM intervals WHERE $filter AND capture=? ORDER BY span DESC LIMIT ?)",
            arrayOf(id, ((intervals.first + 99) / 100).toString()),
        ).use { it.moveToFirst(); it.doubleOrNull(0)?.takeIf { n -> n > 0 }?.let { n -> 1000.0 / n } } else null
        return db.rawQuery("""
            SELECT MAX($fps),MIN($fps),MAX(CASE WHEN direction=? THEN watts END),SUM(stutters),
                   AVG(temperature),MAX(temperature),MIN(temperature),COUNT($fps),SUM(frame_attempt),
                   COUNT(watts),SUM(power_attempt),COUNT(temperature)
            FROM readings WHERE capture=?
        """.trimIndent(), arrayOf(header.item.powerDirection?.name.orEmpty(), id)).use { c ->
            c.moveToFirst()
            CaptureDetail(header.item, header.ended, header.interrupted, low, c.doubleOrNull(0), c.doubleOrNull(1),
                c.doubleOrNull(2), c.getLong(3).takeIf { intervals.first > 0 }, c.doubleOrNull(4), c.doubleOrNull(5),
                c.doubleOrNull(6), c.getInt(7), c.getInt(8), c.getInt(9), c.getInt(10), c.getInt(11), intervals.second,
                if (plots) series(db, header, raw) else emptyList())
        }
    }

    private fun series(db: SQLiteDatabase, header: Header, raw: Boolean): List<CapturePoint> = db.rawQuery("""
        SELECT COALESCE(r.sampled_at,r.elapsed),${fpsColumn(raw)},r.watts,r.temperature,
          (SELECT span FROM intervals i WHERE ${frameFilter(raw)} AND i.capture=r.capture AND i.elapsed=r.elapsed ORDER BY ordinal DESC LIMIT 1),
          (SELECT MIN(span) FROM intervals i WHERE ${frameFilter(raw)} AND i.capture=r.capture AND i.elapsed=r.elapsed),
          (SELECT MAX(span) FROM intervals i WHERE ${frameFilter(raw)} AND i.capture=r.capture AND i.elapsed=r.elapsed),
          r.frame_attempt,r.power_attempt,(r.frame_gap OR r.masked),r.layer,r.direction,r.current_ma,r.voltage_v,
          r.current_at_ns,r.voltage_at_ns,r.temperature_at_ns,r.power_at_ns
        FROM readings r WHERE r.capture=? ORDER BY r.elapsed
    """.trimIndent(), arrayOf(header.item.id)).use { c ->
        buildList {
            while (c.moveToNext()) {
                val t = relativeCaptureSeconds(c.getLong(0), header.bootStartMs, header.item.durationMs) ?: continue
                fun stamp(index: Int) = c.getLong(index).takeUnless { c.isNull(index) }
                    ?.let { relativeCaptureSeconds(it, header.bootStartMs, header.item.durationMs) }
                add(CapturePoint(t, c.doubleOrNull(1), c.doubleOrNull(2), c.doubleOrNull(3), c.doubleOrNull(4),
                    c.doubleOrNull(5), c.doubleOrNull(6), c.getInt(7) != 0, c.getInt(8) != 0, c.getInt(9) != 0,
                    c.getString(10), c.getString(11), c.doubleOrNull(12), c.doubleOrNull(13),
                    stamp(14), stamp(15), stamp(16), stamp(17)))
            }
        }
    }

    private fun Cursor.doubleOrNull(i: Int) = if (isNull(i)) null else getDouble(i)

    private fun readItem(c: Cursor): CaptureItem {
        val pkg = c.getString(1)
        val direction = when {
            c.doubleOrNull(6) != null -> PowerDirection.Discharging
            c.doubleOrNull(7) != null -> PowerDirection.Charging
            else -> null
        }
        return CaptureItem(c.getString(0), pkg, c.getString(2) ?: pkg ?: "未识别应用", c.getLong(3), c.getLong(4),
            c.doubleOrNull(5), c.doubleOrNull(6) ?: c.doubleOrNull(7), direction,
            c.getString(8), c.getString(9), c.getInt(10) != 0, c.doubleOrNull(11))
    }

    private data class Header(val item: CaptureItem, val ended: Long, val interrupted: Boolean, val bootStartMs: Long)

    companion object {
        private fun itemColumns(raw: Boolean) = """
            c.id,c.package_name,c.label,c.created_at,c.duration_ms,
            COALESCE((SELECT 1000.0*SUM(frames)/NULLIF(SUM(ms),0) FROM (
                SELECT COUNT(*) frames,SUM(span) ms FROM intervals WHERE capture=c.id AND ${frameFilter(raw)}
                UNION ALL SELECT SUM((${fpsColumn(raw)})*count_window_ns/1000000000.0),SUM(count_window_ns/1000000.0)
                    FROM readings WHERE capture=c.id AND (${fpsColumn(raw)}) IS NOT NULL AND count_window_ns>0
            )),(SELECT AVG(${fpsColumn(raw)}) FROM readings WHERE capture=c.id)),
            (SELECT AVG(watts) FROM readings WHERE capture=c.id AND direction='Discharging'),
            (SELECT AVG(watts) FROM readings WHERE capture=c.id AND direction='Charging'),
            c.title,c.notes,c.favorite,(SELECT MAX(temperature) FROM readings WHERE capture=c.id)
        """.trimIndent()
    }
}

internal fun frameFilter(raw: Boolean) = if (raw) "mask<2" else "mask=0"
internal fun fpsColumn(raw: Boolean) =
    "CASE WHEN masked=0 THEN fps ELSE " + (if (raw) "raw_fps" else "adjusted_fps") + " END"

internal val captureMigration = listOf(
    "ALTER TABLE captures ADD COLUMN duration_ms INTEGER NOT NULL DEFAULT 0",
    "ALTER TABLE captures ADD COLUMN ended_at INTEGER",
    "ALTER TABLE readings ADD COLUMN frame_attempt INTEGER NOT NULL DEFAULT 1",
    "ALTER TABLE readings ADD COLUMN power_attempt INTEGER NOT NULL DEFAULT 1",
    "ALTER TABLE readings ADD COLUMN sampled_at INTEGER",
    "ALTER TABLE readings ADD COLUMN count_window_ns INTEGER",
    """UPDATE captures SET duration_ms=MAX(seconds*1000,COALESCE(
        (SELECT CAST((MAX(elapsed)-started_elapsed*1000000+999999)/1000000 AS INTEGER) FROM readings WHERE capture=captures.id),0))""".trimIndent(),
    "UPDATE captures SET ended_at=created_at+duration_ms WHERE state!='active'",
)

internal const val captureHasData = """(EXISTS(SELECT 1 FROM readings WHERE capture=c.id AND (fps IS NOT NULL OR watts IS NOT NULL OR temperature IS NOT NULL))
     OR EXISTS(SELECT 1 FROM intervals WHERE capture=c.id))"""

internal fun relativeCaptureSeconds(sampleNs: Long, startMs: Long, durationMs: Long): Double? {
    val offset = (sampleNs - startMs * 1_000_000L) / 1_000_000_000.0
    return offset.takeIf { it >= 0 && it <= durationMs / 1000.0 + .001 }
}
