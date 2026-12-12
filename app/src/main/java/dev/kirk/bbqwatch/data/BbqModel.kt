package dev.kirk.bbqwatch.data

import dev.kirk.bbqwatch.protocol.CombustionAdvertisement
import dev.kirk.bbqwatch.protocol.GaugeAdvertisement
import dev.kirk.bbqwatch.protocol.ProbeAdvertisement
import dev.kirk.bbqwatch.protocol.ProbeMode
import dev.kirk.bbqwatch.trend.Trend
import dev.kirk.bbqwatch.trend.TrendTracker

const val PROBE_SLOTS = 4

/**
 * After this long without a packet a reading is shown as stale (greyed, no
 * arrow). Generous because the background scan is low-power and batched and
 * can miss a quiet gauge for a while; a smoker doesn't move that fast.
 */
const val STALE_AFTER_MS = 2 * 60_000L

/** After this long without a packet the value is dropped entirely. */
const val LOST_AFTER_MS = 10 * 60_000L

enum class GaugeSide { LEFT, RIGHT }

data class Reading(val celsius: Double?, val trend: Trend, val stale: Boolean) {
    companion object {
        val NONE = Reading(null, Trend.UNKNOWN, stale = false)
    }
}

data class GaugeView(
    val serial: String,
    val temp: Reading,
    val sensorPresent: Boolean,
    val batteryLow: Boolean,
    val overheating: Boolean,
    val lastSeenMs: Long,
)

data class ProbeView(
    val serial: Long,
    val serialText: String,
    val core: Reading,
    val ambient: Reading,
    /** The sensor nearest the meat's surface: climbs before the core when a stall breaks. */
    val surface: Reading = Reading.NONE,
    val mode: ProbeMode,
    val batteryLow: Boolean,
    val onAirId: Int,
    val lastSeenMs: Long,
)

data class BbqSnapshot(
    val left: GaugeView?,
    val right: GaugeView?,
    /** Index 0 = probe 1. */
    val probes: List<ProbeView?>,
    /** Every device heard this session, for the assignment screen. */
    val allGauges: List<GaugeView>,
    val allProbes: List<ProbeView>,
    val assignments: Assignments,
    val lastPacketMs: Long?,
    /** When this snapshot was taken (elapsedRealtime), for "last heard 3 min ago". */
    val nowMs: Long,
) {
    companion object {
        val EMPTY = BbqSnapshot(null, null, List(PROBE_SLOTS) { null }, emptyList(), emptyList(), Assignments(), null, 0L)
    }
}

/**
 * Which physical device is "Left", "Right" and "Probe 1..4".
 *
 * Probes: the page follows the probe ID you set in the Combustion app, which
 * the probe broadcasts (probe ID 3 -> PROBE 3 page), live, so renumbering a
 * probe in the app moves it on the watch too. The last ID heard is remembered
 * so a probe that drops out keeps its page. A manual placement from the
 * Devices screen ([probeOverrides]) wins over the ID; 0 there means "keep
 * this probe off the probe pages".
 *
 * Gauges: the names set in the Combustion app ("left ggg", "right ggg") live
 * in that app, not on the gauges, so they can't be read over BLE. The first
 * gauge heard becomes Left; Setup can swap them. Keyed by serial.
 */
data class Assignments(
    val leftGauge: String? = null,
    val rightGauge: String? = null,
    /** Last on-air probe ID (1..8) heard from each probe serial. */
    val probeIds: Map<Long, Int> = emptyMap(),
    /** Manual placements: probe serial -> slot 1..4, or [OFF]. */
    val probeOverrides: Map<Long, Int> = emptyMap(),
) {
    /**
     * Index 0 = probe 1; value = probe serial. Manual placements first, then
     * every other probe on the page matching its ID. If two probes claim the
     * same ID, the lower serial gets the page and the other shows as
     * unassigned on the Devices screen.
     */
    val probeSlots: List<Long?> by lazy {
        val slots = arrayOfNulls<Long>(PROBE_SLOTS)
        probeOverrides.entries.sortedBy { it.key }.forEach { (serial, slot) ->
            if (slot in 1..PROBE_SLOTS) slots[slot - 1] = serial
        }
        probeIds.keys.sorted().forEach { serial ->
            if (serial in probeOverrides) return@forEach
            val id = probeIds.getValue(serial)
            if (id in 1..PROBE_SLOTS && slots[id - 1] == null) slots[id - 1] = serial
        }
        slots.toList()
    }

    fun sideOf(gaugeSerial: String): GaugeSide? = when (gaugeSerial) {
        leftGauge -> GaugeSide.LEFT
        rightGauge -> GaugeSide.RIGHT
        else -> null
    }

    /** 1-based slot, or null when not on a probe page. */
    fun slotOf(probeSerial: Long): Int? = probeSlots.indexOf(probeSerial).takeIf { it >= 0 }?.plus(1)

    /** True when the probe's page comes from a manual placement rather than its ID. */
    fun isManual(probeSerial: Long): Boolean = probeSerial in probeOverrides

    fun withGaugeSeen(serial: String): Assignments = when {
        sideOf(serial) != null -> this
        leftGauge == null -> copy(leftGauge = serial)
        rightGauge == null -> copy(rightGauge = serial)
        else -> this
    }

    fun withProbeSeen(serial: Long, onAirId: Int): Assignments =
        if (probeIds[serial] == onAirId) this else copy(probeIds = probeIds + (serial to onAirId))

    fun swappedGauges(): Assignments = copy(leftGauge = rightGauge, rightGauge = leftGauge)

    /** Put [serial] on [side] (or unassign with null). Whatever was there swaps into its old place. */
    fun withGauge(serial: String, side: GaugeSide?): Assignments {
        val current = sideOf(serial)
        if (current == side) return this
        var left = leftGauge
        var right = rightGauge
        val displaced = when (side) {
            GaugeSide.LEFT -> left
            GaugeSide.RIGHT -> right
            null -> null
        }
        when (current) {
            GaugeSide.LEFT -> left = displaced
            GaugeSide.RIGHT -> right = displaced
            null -> {}
        }
        when (side) {
            GaugeSide.LEFT -> left = serial
            GaugeSide.RIGHT -> right = serial
            null -> {}
        }
        return copy(leftGauge = left, rightGauge = right)
    }

    /**
     * Manual placement: [slot] 1..4, [OFF], or null to go back to following the
     * probe's ID. Another probe sitting on that page by ID gives it up.
     */
    fun withProbeOverride(serial: Long, slot: Int?): Assignments {
        val overrides = probeOverrides.toMutableMap()
        if (slot == null) {
            overrides.remove(serial)
        } else {
            // Two manual placements can't share a page: the older one goes back to auto.
            if (slot in 1..PROBE_SLOTS) overrides.entries.removeAll { it.key != serial && it.value == slot }
            overrides[serial] = slot
        }
        return copy(probeOverrides = overrides)
    }

    companion object {
        const val OFF = 0
    }
}

/**
 * Pure (Android-free) state of everything heard over the air. Not thread-safe;
 * the repository serialises access.
 */
class BbqModel(var assignments: Assignments = Assignments()) {

    private class GaugeRecord(var ad: GaugeAdvertisement, var lastSeenMs: Long) {
        val trend = TrendTracker.forAmbient()
    }

    private class ProbeRecord(var ad: ProbeAdvertisement, var lastSeenMs: Long) {
        val coreTrend = TrendTracker.forCore()
        val ambientTrend = TrendTracker.forAmbient()
        val surfaceTrend = TrendTracker.forCore()
    }

    private val gauges = LinkedHashMap<String, GaugeRecord>()
    private val probes = LinkedHashMap<Long, ProbeRecord>()
    private var lastPacketMs: Long? = null

    /** Returns true when the assignments changed (so they can be persisted). */
    fun ingest(ad: CombustionAdvertisement, nowMs: Long): Boolean {
        lastPacketMs = maxOf(lastPacketMs ?: nowMs, nowMs)
        val before = assignments
        when (ad) {
            is GaugeAdvertisement -> {
                val record = gauges.getOrPut(ad.serial) { GaugeRecord(ad, nowMs) }
                if (nowMs < record.lastSeenMs) return false // older than what we have
                record.ad = ad
                record.lastSeenMs = nowMs
                ad.temperatureC?.let { record.trend.add(nowMs, it) }
                assignments = assignments.withGaugeSeen(ad.serial)
            }
            is ProbeAdvertisement -> {
                if (ad.mode == ProbeMode.ERROR || ad.mode == ProbeMode.RESERVED) return false
                val record = probes.getOrPut(ad.serial) { ProbeRecord(ad, nowMs) }
                if (nowMs < record.lastSeenMs) return false // older than what we have
                record.ad = ad
                record.lastSeenMs = nowMs
                if (ad.mode == ProbeMode.NORMAL) {
                    ad.coreC?.let { record.coreTrend.add(nowMs, it) }
                    ad.ambientC?.let { record.ambientTrend.add(nowMs, it) }
                    ad.surfaceC?.let { record.surfaceTrend.add(nowMs, it) }
                }
                assignments = assignments.withProbeSeen(ad.serial, ad.probeId)
            }
        }
        return assignments != before
    }

    fun forgetDevices() {
        gauges.clear()
        probes.clear()
        assignments = Assignments()
        lastPacketMs = null
    }

    fun snapshot(nowMs: Long): BbqSnapshot {
        val gaugeViews = gauges.values
            .filter { nowMs - it.lastSeenMs <= LOST_AFTER_MS }
            .map { it.view(nowMs) }
        val probeViews = probes.values
            .filter { nowMs - it.lastSeenMs <= LOST_AFTER_MS }
            .map { it.view(nowMs) }
        val bySerial = probeViews.associateBy { it.serial }
        val gaugeBySerial = gaugeViews.associateBy { it.serial }
        return BbqSnapshot(
            left = assignments.leftGauge?.let(gaugeBySerial::get),
            right = assignments.rightGauge?.let(gaugeBySerial::get),
            probes = assignments.probeSlots.map { serial -> serial?.let(bySerial::get) },
            allGauges = gaugeViews,
            allProbes = probeViews,
            assignments = assignments,
            lastPacketMs = lastPacketMs,
            nowMs = nowMs,
        )
    }

    private fun GaugeRecord.view(nowMs: Long): GaugeView {
        val stale = nowMs - lastSeenMs > STALE_AFTER_MS
        return GaugeView(
            serial = ad.serial,
            temp = Reading(ad.temperatureC, if (stale) Trend.UNKNOWN else trend.trend(nowMs), stale),
            sensorPresent = ad.sensorPresent,
            batteryLow = ad.batteryLow,
            overheating = ad.overheating,
            lastSeenMs = lastSeenMs,
        )
    }

    private fun ProbeRecord.view(nowMs: Long): ProbeView {
        val stale = nowMs - lastSeenMs > STALE_AFTER_MS
        val instantRead = ad.mode == ProbeMode.INSTANT_READ
        return ProbeView(
            serial = ad.serial,
            serialText = ad.serialText,
            core = Reading(
                ad.coreC,
                if (stale || instantRead) Trend.UNKNOWN else coreTrend.trend(nowMs),
                stale,
            ),
            ambient = Reading(
                ad.ambientC,
                if (stale || instantRead) Trend.UNKNOWN else ambientTrend.trend(nowMs),
                stale,
            ),
            surface = Reading(
                ad.surfaceC,
                if (stale || instantRead) Trend.UNKNOWN else surfaceTrend.trend(nowMs),
                stale,
            ),
            mode = ad.mode,
            batteryLow = ad.batteryLow,
            onAirId = ad.probeId,
            lastSeenMs = lastSeenMs,
        )
    }
}
