package dev.kirk.bbqwatch.data

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.util.Log
import dev.kirk.bbqwatch.protocol.CombustionAdvertisement
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Process-wide home of the live data: the scanner feeds it, the service ticks
 * it, and the UI and complications read [snapshot].
 *
 * Live times are SystemClock.elapsedRealtime() so wall-clock changes can't
 * confuse the trend math; graph history uses wall-clock time so it survives a
 * reboot.
 */
object BbqRepository {
    private const val PREFS = "bbq"
    private const val KEY_LEFT = "left_gauge"
    private const val KEY_RIGHT = "right_gauge"
    /** v1.0/1.1 stored first-heard probe slots here; they ignored the user's probe numbers, so they're dropped. */
    private const val KEY_OLD_SLOT = "probe_slot_"
    private const val KEY_PROBE_IDS = "probe_ids"
    private const val KEY_PROBE_OVERRIDES = "probe_overrides"
    private const val KEY_UNIT = "unit"
    private const val KEY_ALARMS = "alarms"
    private const val KEY_MEAT = "meat"
    private const val KEY_WRAPS = "wraps"
    private const val HISTORY_FILE = "history.bin"
    private const val COOKS_FILE = "cooks.bin"
    /** When saving cooks was turned on (v1.11): cooks that started earlier are never saved. */
    private const val KEY_COOKS_SINCE = "cooks_since"
    /** Cook phases change over minutes, and the history they come from has 30 s points. */
    private const val COOK_CHECK_MS = 30_000L

    private val lock = Any()
    private val realModel = BbqModel()
    private var demoModel: BbqModel? = null
    private val model: BbqModel get() = demoModel ?: realModel
    private val realHistory = HistoryLog()
    private var demoHistory: HistoryLog? = null
    private val history: HistoryLog get() = demoHistory ?: realHistory
    private var prefs: SharedPreferences? = null
    private var historyFile: File? = null
    private var cooksFile: File? = null
    private val cookLog = CookLog()
    private var lastCookCheckMs: Long? = null

    private val _snapshot = MutableStateFlow(BbqSnapshot.EMPTY)
    val snapshot: StateFlow<BbqSnapshot> = _snapshot.asStateFlow()

    private val _unit = MutableStateFlow(TempUnit.FAHRENHEIT)
    val unit: StateFlow<TempUnit> = _unit.asStateFlow()

    /** True while the app's screen is showing, so the scanner can run at full speed. */
    val uiVisible = MutableStateFlow(false)

    /** True while MonitorService is scanning. */
    val monitoring = MutableStateFlow(false)

    /** Last BLE scan error code, or null. */
    val scanError = MutableStateFlow<Int?>(null)

    private val _alarmSettings = MutableStateFlow(AlarmSettings())
    val alarmSettings: StateFlow<AlarmSettings> = _alarmSettings.asStateFlow()

    private val alarmEngine = AlarmEngine()
    private val _activeAlarms = MutableStateFlow<List<ActiveAlarm>>(emptyList())

    /** Alarms tripped right now (including snoozed ones), refreshed by [checkAlarms]. */
    val activeAlarms: StateFlow<List<ActiveAlarm>> = _activeAlarms.asStateFlow()

    private val _meats = MutableStateFlow<Map<Int, Meat>>(emptyMap())

    /** What's on each probe page's probe (by probe number). Stays until changed. */
    val meats: StateFlow<Map<Int, Meat>> = _meats.asStateFlow()

    private val _wraps = MutableStateFlow<Map<Int, List<Long>>>(emptyMap())

    private val _cooks = MutableStateFlow<List<CookStatus?>>(List(PROBE_SLOTS) { null })

    /** Index 0 = probe 1: the cook each probe page's probe is in, or null. Refreshed every 30 s. */
    val cooks: StateFlow<List<CookStatus?>> = _cooks.asStateFlow()

    private val _pastCooks = MutableStateFlow<List<CookRecord>>(emptyList())

    /** Saved cooks, newest first. */
    val pastCooks: StateFlow<List<CookRecord>> = _pastCooks.asStateFlow()

    /** Demo mode: a throwaway model fed by [DemoFeed]; real assignments are untouched. */
    private val _demo = MutableStateFlow(false)
    val demo: StateFlow<Boolean> = _demo.asStateFlow()

    fun setDemo(on: Boolean) {
        synchronized(lock) {
            demoModel = if (on) BbqModel() else null
            demoHistory = if (on) HistoryLog().also { DemoFeed.fillHistory(it, wallNow()) } else null
            alarmEngine.reset()
            _activeAlarms.value = emptyList()
            lastCookCheckMs = null
        }
        _demo.value = on
        refresh()
    }

    fun init(context: Context) {
        synchronized(lock) {
            if (prefs != null) return
            val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            prefs = p
            realModel.assignments = Assignments(
                leftGauge = p.getString(KEY_LEFT, null),
                rightGauge = p.getString(KEY_RIGHT, null),
                probeIds = decodeProbeMap(p.getString(KEY_PROBE_IDS, null)),
                probeOverrides = decodeProbeMap(p.getString(KEY_PROBE_OVERRIDES, null)),
            )
            p.edit().apply { (1..PROBE_SLOTS).forEach { remove("$KEY_OLD_SLOT$it") } }.apply()
            _unit.value = if (p.getString(KEY_UNIT, null) == TempUnit.CELSIUS.name) TempUnit.CELSIUS else TempUnit.FAHRENHEIT
            _alarmSettings.value = AlarmSettings.decode(p.getString(KEY_ALARMS, null))
            _meats.value = Meat.decode(p.getString(KEY_MEAT, null))
            _wraps.value = Wraps.decode(p.getString(KEY_WRAPS, null))

            val file = File(context.applicationContext.filesDir, HISTORY_FILE)
            historyFile = file
            if (file.exists()) {
                try {
                    DataInputStream(file.inputStream().buffered()).use(realHistory::read)
                    realHistory.prune(wallNow())
                } catch (e: Exception) {
                    Log.w("BbqRepository", "discarding unreadable history", e)
                    realHistory.clear()
                }
            }

            // Cooks already under way when saving was turned on (or that were in the
            // history from before) are never saved.
            cookLog.sinceMs = p.getLong(KEY_COOKS_SINCE, 0L).takeIf { it > 0L }
                ?: wallNow().also { p.edit().putLong(KEY_COOKS_SINCE, it).apply() }
            val cooks = File(context.applicationContext.filesDir, COOKS_FILE)
            cooksFile = cooks
            if (cooks.exists()) {
                try {
                    DataInputStream(cooks.inputStream().buffered()).use(cookLog::read)
                } catch (e: Exception) {
                    Log.w("BbqRepository", "discarding unreadable cook log", e)
                }
            }
            _pastCooks.value = cookLog.records
        }
        refresh()
    }

    fun now(): Long = SystemClock.elapsedRealtime()

    fun wallNow(): Long = System.currentTimeMillis()

    /** Run [block] against the active (real or demo) graph history under the repository lock. */
    fun <T> withHistory(block: (HistoryLog) -> T): T = synchronized(lock) { block(history) }

    fun clearHistory() {
        synchronized(lock) { history.clear() }
        saveHistory()
    }

    /**
     * Write the real history to disk if it changed (atomic rename). Serialised
     * under the lock, written outside it. Called every minute by the service.
     */
    fun saveHistory() {
        val file = historyFile ?: return
        val bytes = synchronized(lock) {
            realHistory.prune(wallNow())
            if (!realHistory.dirty) return
            ByteArrayOutputStream().also { realHistory.write(DataOutputStream(it)) }.toByteArray()
        }
        try {
            val tmp = File(file.parentFile, "$HISTORY_FILE.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(file)) Log.w("BbqRepository", "history rename failed")
        } catch (e: Exception) {
            Log.w("BbqRepository", "history save failed", e)
        }
    }

    /** [fromDemo] packets only reach the demo model; real packets are dropped while the demo runs. */
    fun ingest(
        ad: CombustionAdvertisement,
        nowMs: Long = now(),
        fromDemo: Boolean = false,
        wallMs: Long = wallNow(),
    ) {
        val changed = synchronized(lock) {
            if (fromDemo != (demoModel != null)) return
            history.record(ad, wallMs)
            model.ingest(ad, nowMs).also { if (it) lastCookCheckMs = null }
        }
        if (changed) {
            saveAssignments()
            refresh(nowMs)
        }
    }

    /** Recompute the published snapshot (trends, staleness), and the cooks every 30 s. Called once a second by the service. */
    fun refresh(nowMs: Long = now()) {
        synchronized(lock) {
            _snapshot.value = model.snapshot(nowMs)
            val last = lastCookCheckMs
            if (last == null || nowMs - last !in 0 until COOK_CHECK_MS) {
                lastCookCheckMs = nowMs
                updateCooks(_snapshot.value)
            }
        }
    }

    /** Under the lock: each probe page's cook, and save any cook that has finished. */
    private fun updateCooks(snapshot: BbqSnapshot) {
        val settings = _alarmSettings.value
        val wraps = _wraps.value
        _cooks.value = (1..PROBE_SLOTS).map { slot ->
            val serial = snapshot.assignments.probeSlots[slot - 1] ?: return@map null
            CookAnalyzer.current(
                history.points(HistoryKeys.probeCore(serial), 0, Long.MAX_VALUE),
                history.points(HistoryKeys.probeSurface(serial), 0, Long.MAX_VALUE),
                history.points(HistoryKeys.probeAmbient(serial), 0, Long.MAX_VALUE),
                settings.limit(AlarmTarget.coreOf(slot), AlarmKind.DONE),
            )?.let { it.copy(wrappedAtMs = Wraps.within(wraps[slot], it.startMs, Long.MAX_VALUE)) }
        }
        if (demoModel != null) return // demo cooks are never saved
        val wall = wallNow()
        var added = false
        for (key in realHistory.keys) {
            val serial = HistoryKeys.probeOfCoreKey(key) ?: continue
            val slot = snapshot.assignments.slotOf(serial) ?: 0
            val doneC = if (slot > 0) settings.limit(AlarmTarget.coreOf(slot), AlarmKind.DONE) else null
            val core = realHistory.points(key, 0, Long.MAX_VALUE)
            val surface = realHistory.points(HistoryKeys.probeSurface(serial), 0, Long.MAX_VALUE)
            val ambient = realHistory.points(HistoryKeys.probeAmbient(serial), 0, Long.MAX_VALUE)
            for ((span, status) in CookAnalyzer.finished(core, surface, ambient, doneC, wall)) {
                if (!cookLog.eligible(status) || cookLog.contains(serial, status.startMs)) continue
                val record = CookLog.record(
                    serial, slot, span, surface, ambient, status, doneC,
                    meat = _meats.value[slot],
                    wrapMs = Wraps.within(wraps[slot], status.startMs, status.lastMs),
                )
                added = cookLog.add(record) || added
            }
        }
        if (added) _pastCooks.value = cookLog.records
    }

    /** Write the cook log if it changed. Called with the history save, and after a delete. */
    fun saveCooks() {
        val file = cooksFile ?: return
        val bytes = synchronized(lock) {
            if (!cookLog.dirty) return
            ByteArrayOutputStream().also { cookLog.write(DataOutputStream(it)) }.toByteArray()
        }
        try {
            val tmp = File(file.parentFile, "$COOKS_FILE.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(file)) Log.w("BbqRepository", "cook log rename failed")
        } catch (e: Exception) {
            Log.w("BbqRepository", "cook log save failed", e)
        }
    }

    /** Set (or clear) what's on probe [slot]; a new cut also sets that probe's done temp. */
    fun setMeat(slot: Int, meat: Meat?) {
        val old = _meats.value[slot]
        val doneKey = AlarmKey(AlarmTarget.coreOf(slot), AlarmKind.DONE)
        val done = Meat.doneTempAfter(old, meat, _alarmSettings.value.limit(doneKey))
        val meats = synchronized(lock) {
            (if (meat == null) _meats.value - slot else _meats.value + (slot to meat)).also { _meats.value = it }
        }
        prefs?.edit()?.putString(KEY_MEAT, Meat.encode(meats))?.apply()
        if (done != _alarmSettings.value.limit(doneKey)) setAlarm(doneKey, done)
    }

    /** Wrapped tapped on probe [slot]'s page: remember when, for this cook. */
    fun markWrapped(slot: Int) = updateWraps { Wraps.add(it, slot, wallNow()) }

    fun undoWrap(slot: Int) = updateWraps { Wraps.removeLast(it, slot) }

    private fun updateWraps(transform: (Map<Int, List<Long>>) -> Map<Int, List<Long>>) {
        val wraps = synchronized(lock) {
            lastCookCheckMs = null
            transform(_wraps.value).also { _wraps.value = it }
        }
        prefs?.edit()?.putString(KEY_WRAPS, Wraps.encode(wraps))?.apply()
        refresh()
    }

    /** Label a saved cook after the fact. */
    fun setCookMeat(id: String, meat: Meat?) {
        synchronized(lock) {
            cookLog.setMeat(id, meat)
            _pastCooks.value = cookLog.records
        }
        Thread(::saveCooks).start()
    }

    fun deleteCook(id: String) {
        synchronized(lock) {
            cookLog.delete(id)
            _pastCooks.value = cookLog.records
        }
        Thread(::saveCooks).start()
    }

    fun updateAssignments(transform: (Assignments) -> Assignments) {
        synchronized(lock) {
            model.assignments = transform(model.assignments)
            lastCookCheckMs = null
        }
        saveAssignments()
        refresh()
    }

    fun forgetDevices() {
        synchronized(lock) { model.forgetDevices() }
        saveAssignments()
        refresh()
    }

    fun setUnit(unit: TempUnit) {
        _unit.value = unit
        prefs?.edit()?.putString(KEY_UNIT, unit.name)?.apply()
    }

    /** Set ([celsius]) or turn off (null) one alarm. Shared by real and demo data. */
    fun setAlarm(key: AlarmKey, celsius: Double?) {
        val settings = synchronized(lock) {
            lastCookCheckMs = null // a new done temp changes the estimate
            _alarmSettings.value.with(key, celsius).also { _alarmSettings.value = it }
        }
        prefs?.edit()?.putString(KEY_ALARMS, settings.encode())?.apply()
        refresh()
    }

    /**
     * Re-check the alarms against the current [snapshot] (call [refresh]
     * first). Returns true when the watch should buzz now.
     */
    fun checkAlarms(nowMs: Long = now()): Boolean = synchronized(lock) {
        val buzz = alarmEngine.evaluate(_snapshot.value, _alarmSettings.value, nowMs)
        _activeAlarms.value = alarmEngine.active
        buzz
    }

    /** OK on an alarm: quiet everything going off now for 10 minutes. */
    fun snoozeAlarms(nowMs: Long = now()) {
        synchronized(lock) {
            alarmEngine.snooze(nowMs)
            _activeAlarms.value = alarmEngine.active
        }
    }

    /** Monitoring stopped: nothing is being checked, so nothing is going off. */
    fun stopAlarms() {
        synchronized(lock) {
            alarmEngine.reset()
            _activeAlarms.value = emptyList()
        }
    }

    private fun saveAssignments() {
        val a = synchronized(lock) {
            if (demoModel != null) return
            realModel.assignments
        }
        prefs?.edit()?.apply {
            putString(KEY_LEFT, a.leftGauge)
            putString(KEY_RIGHT, a.rightGauge)
            putString(KEY_PROBE_IDS, encodeProbeMap(a.probeIds))
            putString(KEY_PROBE_OVERRIDES, encodeProbeMap(a.probeOverrides))
            apply()
        }
    }

    /** "1000EBBE=3,1000EC49=1" */
    internal fun encodeProbeMap(map: Map<Long, Int>): String =
        map.entries.joinToString(",") { (serial, value) -> "%08X=%d".format(serial, value) }

    internal fun decodeProbeMap(text: String?): Map<Long, Int> =
        text.orEmpty().split(',').mapNotNull { entry ->
            val (serial, value) = entry.split('=').takeIf { it.size == 2 } ?: return@mapNotNull null
            val s = serial.toLongOrNull(16) ?: return@mapNotNull null
            val v = value.toIntOrNull() ?: return@mapNotNull null
            s to v
        }.toMap()
}
