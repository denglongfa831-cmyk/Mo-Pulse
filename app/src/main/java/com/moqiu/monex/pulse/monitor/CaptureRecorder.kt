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
    val hardware: Hardware? = null,
    val temperatureSeconds: Double? = null, val wattSeconds: Double? = null,
)

internal fun Context.homePackage(): String? {
    val intent = android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_HOME)
    return packageManager.resolveActivity(intent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
        ?.activityInfo?.packageName
}

internal data class CaptureState(
    val smart: Boolean = false,
    val pinned: ForegroundApp? = null,
    val session: String? = null,
    val owner: String? = null,
    val startedAt: Long = 0,
    val external: Boolean = false,
    val label: String? = null,
    val seconds: Long = 0,
    val samples: Int = 0,
    val limitSeconds: Long? = null,
    val message: String? = null,
) {
    val target get() = pinned?.packageName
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
    private var historyLoaded = false
    private lateinit var storage: CaptureStorage
    private var start = 0L
    private var lastClockWrite = 0L
    private var lastTemperatureNs: Long? = null
    private var lastVoltageNs: Long? = null

    fun clock() {
        val now = elapsedMs()
        mutable.update { current ->
            val seconds = current.durationAt(now) / 1000
            if (!current.active || current.seconds >= seconds) current else current.copy(seconds = seconds)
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
    }

    // Recovery runs at startup. Defer the correlated statistics queries until a list is shown.
    suspend fun loadHistory(context: Context) = withContext(worker) {
        runCatching {
            initialize(context)
            if (!historyLoaded) {
                listed.value = storage.history()
                historyLoaded = true
            }
        }.onFailure(::report)
        Unit
    }

    private fun refreshFinished(id: String) {
        if (!historyLoaded) return
        val item = storage.history(id).singleOrNull() ?: return
        val rows = listed.value.toMutableList()
        val index = rows.indexOfFirst { it.startedAt <= item.startedAt }
        rows.add(if (index < 0) rows.size else index, item)
        listed.value = rows
    }

    suspend fun restore(context: Context) = withContext(worker) {
        runCatching { initialize(context) }.onFailure(::report)
        Unit
    }

    @Volatile private lateinit var automation: SmartRecording
    private var automationOwner: String? = null
    val waitingForStart get() = ::automation.isInitialized && automation.waiting

    // Focus, deadlines and manual controls all act on the same writer. Never queue a
    // delayed stop against a package alone, since its next session may already exist.
    suspend fun reconcile(
        context: Context, owner: String, foreground: ForegroundApp? = null, at: Long = elapsedMs(),
    ) = withContext(worker) {
        if (MonitorRuntime.state.value.id != owner) return@withContext
        val current = mutable.value
        if (current.active && current.owner != owner) return@withContext
        val prefs = SmartPreferences.get(context)
        if (automationOwner != owner) {
            automation = prefs.recordingPolicy()
            automationOwner = owner
        }
        val settings = prefs.effective.value
        val action = automation.decide(settings, current, at, foreground)
        if (action.finish) finish(false)
        val app = action.start ?: return@withContext
        if (!mutable.value.active && MonitorRuntime.state.value.id == owner) {
            create(context, owner, true, settings.limitSeconds, app, smart = true)
            if (!mutable.value.active) automation.suppress(app.packageName)
        }
    }

    private lateinit var gate: CaptureGate
    private val pending = ArrayDeque<MonitorSample>()

    suspend fun start(
        context: Context, owner: String, external: Boolean, limitSeconds: Long? = null, prior: ForegroundApp? = null,
    ) = withContext(worker) {
        if (MonitorRuntime.state.value.id != owner) return@withContext
        if (limitSeconds != null && limitSeconds !in 1L..599999L) return@withContext
        if (mutable.value.active) {
            if (!mutable.value.smart || mutable.value.owner != owner) return@withContext
            finish(false, suppress = true)
        }
        if (::automation.isInitialized) automation.cancelStart()
        create(context, owner, external, limitSeconds, prior, smart = false)
    }

    private fun create(
        context: Context, owner: String, external: Boolean, limitSeconds: Long?, prior: ForegroundApp?, smart: Boolean,
    ) {
        runCatching {
            val initial = prior?.takeIf { external && it.recordable(context.packageName, context.homePackage()) }
            if (smart && initial == null) return
            initialize(context)
            val id = UUID.randomUUID().toString()
            val time = elapsedMs()
            storage.create(id, time, CaptureEnvironment.read(context))
            val label = initial?.let { app ->
                runCatching {
                    val pm = context.packageManager
                    pm.getApplicationLabel(pm.getApplicationInfo(app.packageName, 0)).toString()
                }.getOrNull()
            }
            if (initial != null) storage.pin(id, initial.packageName, label)
            start = time
            gate = CaptureGate(time * 1_000_000L)
            storage.mark(id, SamplingMark(gate.confirmed, SamplingState.Uncertain))
            pending.clear()
            lastClockWrite = time
            lastTemperatureNs = null
            lastVoltageNs = null
            mutable.value = CaptureState(smart = smart, external = external, session = id, owner = owner,
                startedAt = time, limitSeconds = limitSeconds, pinned = initial, label = label)
        }.onFailure(::report)
    }

    suspend fun observe(capture: CaptureState, view: ForegroundSnapshot, own: String, home: String?, name: String?, at: Long) {
        write(capture.session) { current, id ->
            if (current.expired(at / 1_000_000L) || at <= gate.confirmed) return@write
            val decision = view.decide(current.pinned, own, home, current.external)
            if (current.pinned == null && decision.pinned != null) {
                val app = decision.pinned
                storage.pin(id, app.packageName, name)
                mutable.update { it.copy(pinned = app, label = name) }
            }
            advance(id, at, decision.state)
        }
    }

    suspend fun pause(capture: CaptureState, state: SamplingState, at: Long = android.os.SystemClock.elapsedRealtimeNanos()) {
        write(capture.session) { _, id -> advance(id, at, state) }
    }

    private fun advance(id: String, at: Long, state: SamplingState) {
        gate.observe(at, state).forEach { storage.mark(id, it) }
        while (pending.isNotEmpty() && pending.first().elapsedNs <= gate.confirmed) append(id, pending.removeFirst())
    }

    suspend fun tick(session: String, sample: MonitorSample) = write(session) { current, id ->
        val time = sample.elapsedNs / 1_000_000L
        if (sample.sessionId != current.owner || time < start || current.expired(time)) return@write
        // Bound the queue even if the privileged channel stops responding.
        if (pending.size >= 12) advance(id, sample.elapsedNs, SamplingState.Uncertain)
        if (sample.elapsedNs <= gate.confirmed) append(id, sample) else pending.addLast(sample)
    }

    private fun append(id: String, sample: MonitorSample) {
        val previous = mutable.value
        val stamp = sample.temperatureAtNs
        val volts = sample.voltageAtNs
        val voltageIsNew = volts == null || volts >= start * 1_000_000 && volts != lastVoltageNs
        val tempIsNew = stamp == null || stamp >= start * 1_000_000 && stamp != lastTemperatureNs
        val duration = previous.durationAt(sample.elapsedNs / 1_000_000L)
        val valid = storage.append(id, duration, previous.target, sample.copy(
            temperatureC = sample.temperatureC.takeIf { tempIsNew },
            voltageV = sample.voltageV.takeIf { voltageIsNew },
        ))
        lastClockWrite = maxOf(lastClockWrite, sample.elapsedNs / 1_000_000L)
        if (tempIsNew && sample.temperatureC != null) lastTemperatureNs = stamp
        if (voltageIsNew && sample.voltageV != null) lastVoltageNs = volts
        mutable.update { it.copy(seconds = maxOf(duration / 1000, it.seconds), samples = it.samples + if (valid) 1 else 0) }
    }

    private suspend fun write(session: String?, block: (CaptureState, String) -> Unit) = withContext(worker) {
        val current = mutable.value
        if (session == null || current.session != session) return@withContext
        try {
            block(current, session)
        } catch (e: Exception) {
            if (current.smart) current.target?.let(automation::suppress)
            runCatching { storage.finish(session, current.durationAt(elapsedMs()), true) }
            report(e)
            mutable.value = mutable.value.copy(session = null)
            runCatching { refreshFinished(session) }
        }
    }

    suspend fun stop(interrupted: Boolean, expectedOwner: String? = null, expectedSession: String? = null) = withContext(worker) {
        val previous = mutable.value
        val id = previous.session ?: return@withContext
        if (expectedOwner != null && previous.owner != expectedOwner) return@withContext
        if (expectedSession != null && id != expectedSession) return@withContext
        finish(interrupted, suppress = !interrupted)
    }

    private fun finish(interrupted: Boolean, suppress: Boolean = false) {
        val previous = mutable.value
        val id = previous.session ?: return
        if (previous.smart && suppress) previous.target?.let(automation::suppress)
        val duration = previous.durationAt(elapsedMs())
        runCatching {
            gate.close()?.let { storage.mark(id, it) }
            while (pending.isNotEmpty()) append(id, pending.removeFirst())
            val saved = storage.finish(id, duration, interrupted)
            mutable.value = CaptureState(message = if (saved) null else "未获取有效性能数据")
            if (saved) refreshFinished(id)
        }.onFailure {
            report(it)
            mutable.value = mutable.value.copy(session = null)
        }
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
                if (historyLoaded) {
                    listed.value = listed.value.map {
                        if (it.id == id) it.copy(title = title.trim().take(100), notes = notes.trim().take(3000), favorite = favorite)
                        else it
                    }
                } else {
                    listed.value = storage.history()
                    historyLoaded = true
                }
            }.isSuccess
        }

    suspend fun delete(context: Context, ids: Set<String>): Boolean = withContext(worker) {
        runCatching {
            initialize(context)
            storage.remove(ids).also { if (it) listed.value = listed.value.filterNot { row -> row.id in ids } }
        }.getOrElse { report(it); false }
    }

    private fun report(e: Throwable) {
        MonitorDiagnostics.event("capture/storage", "${e.javaClass.simpleName} ${e.message.orEmpty()}")
        mutable.update { it.copy(message = "无法写入记录") }
    }
}

internal class CaptureStorage(context: Context) : SQLiteOpenHelper(context, "monitor-captures.db", null, 6) {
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

    private fun isolationSchema(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE captures ADD COLUMN isolated INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE readings ADD COLUMN battery_mask INTEGER NOT NULL DEFAULT 0")
        db.execSQL("ALTER TABLE readings ADD COLUMN power_start_ns INTEGER")
        // Raw observations remain in readings. Legacy rows have a zero mask.
        db.execSQL("""
            CREATE VIEW capture_stats AS SELECT capture,elapsed,sampled_at,layer,frame_gap,masked,
                fps,adjusted_fps,raw_fps,count_window_ns,stutters,direction,power_window_s,power_source,
                current_at_ns,voltage_at_ns,temperature_at_ns,power_at_ns,frame_attempt,power_attempt,
                battery_mask,
                CASE WHEN (battery_mask & $MASK_WATTS)=0 THEN watts END AS watts,
                CASE WHEN (battery_mask & $MASK_CURRENT)=0 THEN current_ma END AS current_ma,
                CASE WHEN (battery_mask & $MASK_VOLTAGE)=0 THEN voltage_v END AS voltage_v,
                CASE WHEN (battery_mask & $MASK_TEMPERATURE)=0 THEN temperature END AS temperature
            FROM readings
        """.trimIndent())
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
        isolationSchema(db)
        hardwareSchema(db)
    }

    private fun hardwareSchema(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE readings ADD COLUMN hardware TEXT")
        db.execSQL("ALTER TABLE captures ADD COLUMN target_fps INTEGER")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion == 1) captureMigration.forEach(db::execSQL)
        if (oldVersion < 3) reportMigration.forEach(db::execSQL)
        if (oldVersion < 4) samplingSchema(db)
        if (oldVersion < 5) isolationSchema(db)
        if (oldVersion < 6) hardwareSchema(db)
    }

    fun recover() {
        writableDatabase.execSQL("""
            UPDATE captures SET state='interrupted', ended_at=created_at+duration_ms
            WHERE state='active'
        """.trimIndent())
    }

    fun pin(id: String, target: String, label: String?) {
        val values = ContentValues().apply {
            put("target_fps", com.moqiu.monex.pulse.recording.GameProfiles.all.value[target]?.target)
            put("package_name", target)
            put("label", label)
        }
        check(writableDatabase.update("captures", values, "id=? AND state='active' AND package_name IS NULL", arrayOf(id)) == 1)
    }

    fun create(id: String, started: Long, env: CaptureEnvironment) {
        timeline = SamplingTimeline()
        writableDatabase.insertOrThrow("captures", null, ContentValues().apply {
            put("id", id)
            put("created_at", System.currentTimeMillis())
            put("started_elapsed", started)
            put("isolated", 1)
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

    fun append(id: String, duration: Long, target: String?, sample: MonitorSample): Boolean {
        val db = writableDatabase
        val filter = timeline.filterSample(target, sample)
        db.beginTransactionNonExclusive()
        try {
            touch(id, duration)
            val row = ContentValues(32).apply {
                sample.hardware?.takeIf { target != null && it.pkg == target && timeline.mask(it.at, sample.elapsedNs + 1) == 0 }?.let {
                    put("hardware", it.encode())
                }
                put("battery_mask", filter.batteryMask)
                put("power_start_ns", sample.powerStartNs)
                if (filter.frameMask != 0) {
                    put("masked", filter.frameMask)
                    put("adjusted_fps", filter.validFps)
                    put("raw_fps", filter.rawFps)
                }
                put("capture", id)
                put("elapsed", sample.elapsedNs)
                put("sampled_at", sample.elapsedNs)
                put("package_name", sample.target?.packageName)
                put("layer", sample.layer)
                put("frame_source", sample.frameSource)
                put("fps", sample.fps)
                put("frame_gap", if (sample.frameAttempt && (filter.frameMask != 0 || sample.frameGap)) 1 else 0)
                put("watts", sample.watts)
                put("direction", sample.direction.name.takeIf { sample.powerAttempt })
                put("temperature", sample.temperatureC)
                put("power_source", sample.powerSource)
                put("stutters", filter.stutters)
                put("count_window_ns", sample.countedWindowNs.takeIf { sample.fps != null })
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
            if (sample.frameIntervalsMs.isNotEmpty()) {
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
                        insert.bindLong(7, filter.intervals[index].toLong())
                        insert.executeInsert()
                    }
                }
            }
            db.setTransactionSuccessful()
            return filter.validFps != null || sample.watts != null && filter.batteryMask and MASK_WATTS == 0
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

    fun history(id: String? = null): List<CaptureItem> = readableDatabase.rawQuery("""
        SELECT ${itemColumns(false)} FROM captures c
        WHERE c.state!='active' AND $captureHasData ${if (id == null) "" else "AND c.id=?"}
        ORDER BY c.created_at DESC, c.rowid DESC
    """.trimIndent(), id?.let { arrayOf(it) }).use { c -> buildList { while (c.moveToNext()) add(readItem(c)) } }

    fun detail(id: String, plots: Boolean = true, raw: Boolean = false, rawPlot: Boolean = raw): CaptureDetail? {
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
                   AVG(temperature),MAX(temperature),MIN(temperature),COUNT($fps),SUM(CASE WHEN (battery_mask & $MASK_OBSERVATION)=0 OR ($fps) IS NOT NULL THEN frame_attempt ELSE 0 END),
                   COUNT(watts),SUM(CASE WHEN (battery_mask & $MASK_OBSERVATION)=0 THEN power_attempt ELSE 0 END),COUNT(temperature)
            FROM capture_stats WHERE capture=?
        """.trimIndent(), arrayOf(header.item.powerDirection?.name.orEmpty(), id)).use { c ->
            c.moveToFirst()
            CaptureDetail(header.item, header.ended, header.interrupted, low, c.doubleOrNull(0), c.doubleOrNull(1),
                c.doubleOrNull(2), c.getLong(3).takeIf { intervals.first > 0 }, c.doubleOrNull(4), c.doubleOrNull(5),
                c.doubleOrNull(6), c.getInt(7), c.getInt(8), c.getInt(9), c.getInt(10), c.getInt(11), intervals.second,
                if (plots) series(db, header, rawPlot) else emptyList())
        }
    }

    private fun series(db: SQLiteDatabase, header: Header, raw: Boolean): List<CapturePoint> = db.rawQuery("""
        SELECT COALESCE(r.sampled_at,r.elapsed),${fpsColumn(raw)},r.watts,r.temperature,
          (SELECT span FROM intervals i WHERE ${frameFilter(raw)} AND i.capture=r.capture AND i.elapsed=r.elapsed ORDER BY ordinal DESC LIMIT 1),
          (SELECT MIN(span) FROM intervals i WHERE ${frameFilter(raw)} AND i.capture=r.capture AND i.elapsed=r.elapsed),
          (SELECT MAX(span) FROM intervals i WHERE ${frameFilter(raw)} AND i.capture=r.capture AND i.elapsed=r.elapsed),
          r.frame_attempt,r.power_attempt,(r.frame_gap OR r.masked),r.layer,r.direction,r.current_ma,r.voltage_v,
          r.current_at_ns,r.voltage_at_ns,r.temperature_at_ns,r.power_at_ns,
          (SELECT hardware FROM readings v WHERE v.capture=r.capture AND v.elapsed=r.elapsed)
        FROM capture_stats r WHERE r.capture=? ORDER BY r.elapsed
    """.trimIndent(), arrayOf(header.item.id)).use { c ->
        buildList {
            while (c.moveToNext()) {
                val t = relativeCaptureSeconds(c.getLong(0), header.bootStartMs, header.item.durationMs) ?: continue
                fun stamp(index: Int) = c.getLong(index).takeUnless { c.isNull(index) }
                    ?.let { relativeCaptureSeconds(it, header.bootStartMs, header.item.durationMs) }
                add(CapturePoint(t, c.doubleOrNull(1), c.doubleOrNull(2), c.doubleOrNull(3), c.doubleOrNull(4),
                    c.doubleOrNull(5), c.doubleOrNull(6), c.getInt(7) != 0, c.getInt(8) != 0, c.getInt(9) != 0,
                    c.getString(10), c.getString(11), c.doubleOrNull(12), c.doubleOrNull(13),
                    stamp(14), stamp(15), decodeHardware(c.getString(18)), stamp(16), stamp(17)))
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
                    FROM capture_stats WHERE capture=c.id AND (${fpsColumn(raw)}) IS NOT NULL AND count_window_ns>0
            )),(SELECT AVG(${fpsColumn(raw)}) FROM capture_stats WHERE capture=c.id)),
            (SELECT AVG(watts) FROM capture_stats WHERE capture=c.id AND direction='Discharging'),
            (SELECT AVG(watts) FROM capture_stats WHERE capture=c.id AND direction='Charging'),
            c.title,c.notes,c.favorite,(SELECT MAX(temperature) FROM capture_stats WHERE capture=c.id)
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

internal const val captureHasData = """(c.isolated=0 OR c.package_name IS NOT NULL) AND (EXISTS(SELECT 1 FROM readings WHERE capture=c.id AND (fps IS NOT NULL OR watts IS NOT NULL OR temperature IS NOT NULL))
     OR EXISTS(SELECT 1 FROM intervals WHERE capture=c.id))"""

internal fun relativeCaptureSeconds(sampleNs: Long, startMs: Long, durationMs: Long): Double? {
    val offset = (sampleNs - startMs * 1_000_000L) / 1_000_000_000.0
    return offset.takeIf { it >= 0 && it <= durationMs / 1000.0 + .001 }
}
