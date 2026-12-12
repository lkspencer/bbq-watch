package dev.kirk.bbqwatch.data

import dev.kirk.bbqwatch.trend.Direction
import dev.kirk.bbqwatch.trend.Trend
import kotlin.math.roundToInt

/**
 * What an alarm watches: a grill gauge (by side, so it follows Swap) or a
 * probe's core or ambient sensor (by probe number, so it follows the Devices
 * picker). Grills and ambients have a high and a low; a core has a done temp.
 */
enum class AlarmTarget(
    val title: String,
    val side: GaugeSide? = null,
    val probeSlot: Int? = null,
    val core: Boolean = false,
) {
    LEFT_GRILL("Smoker left", side = GaugeSide.LEFT),
    RIGHT_GRILL("Smoker right", side = GaugeSide.RIGHT),
    PROBE1_CORE("Probe 1 core", probeSlot = 1, core = true),
    PROBE1_AMBIENT("Probe 1 ambient", probeSlot = 1),
    PROBE2_CORE("Probe 2 core", probeSlot = 2, core = true),
    PROBE2_AMBIENT("Probe 2 ambient", probeSlot = 2),
    PROBE3_CORE("Probe 3 core", probeSlot = 3, core = true),
    PROBE3_AMBIENT("Probe 3 ambient", probeSlot = 3),
    PROBE4_CORE("Probe 4 core", probeSlot = 4, core = true),
    PROBE4_AMBIENT("Probe 4 ambient", probeSlot = 4);

    /** The alarms this target can have. */
    val kinds: List<AlarmKind> get() = if (core) listOf(AlarmKind.DONE) else listOf(AlarmKind.HIGH, AlarmKind.LOW)

    fun reading(snapshot: BbqSnapshot): Reading? = when (side) {
        GaugeSide.LEFT -> snapshot.left?.temp
        GaugeSide.RIGHT -> snapshot.right?.temp
        null -> snapshot.probes.getOrNull(probeSlot!! - 1)?.let { if (core) it.core else it.ambient }
    }

    companion object {
        val GRILL = listOf(LEFT_GRILL, RIGHT_GRILL)

        fun ambientOf(slot: Int): AlarmTarget = entries.first { it.probeSlot == slot && !it.core }

        fun coreOf(slot: Int): AlarmTarget = entries.first { it.probeSlot == slot && it.core }
    }
}

/**
 * HIGH and LOW watch a smoker or ambient temperature and need momentum.
 * DONE watches a probe's core: it goes off when the core reaches the temp,
 * whichever way the arrow points, so a slow finish still gets noticed.
 */
enum class AlarmKind { HIGH, LOW, DONE }

data class AlarmKey(val target: AlarmTarget, val kind: AlarmKind) {
    companion object {
        /** Every alarm in display order: each target's high then low, or its done temp. */
        val ALL: List<AlarmKey> = AlarmTarget.entries.flatMap { t -> t.kinds.map { AlarmKey(t, it) } }
    }
}

/** Once a done alarm has gone off, the core has to fall this far below the done temp to re-arm it (5 °F). */
const val DONE_REARM_C = 2.8

/**
 * The high/low limit for each target, in °C (null = off).
 *
 * A limit only trips when the temperature is past it AND still heading the
 * wrong way: a high alarm needs a rising arrow, a low alarm a falling one.
 * So a grill that's over its high but already coming back down (vents
 * closed, lid shut) stays quiet.
 */
data class AlarmSettings(val limitsC: Map<AlarmKey, Double> = emptyMap()) {

    fun limit(key: AlarmKey): Double? = limitsC[key]

    fun limit(target: AlarmTarget, kind: AlarmKind): Double? = limitsC[AlarmKey(target, kind)]

    fun with(key: AlarmKey, celsius: Double?): AlarmSettings =
        copy(limitsC = if (celsius == null) limitsC - key else limitsC + (key to celsius))

    val count: Int get() = limitsC.size

    /** "Lo 225 · Hi 275", "Hi 275", "Done 203", or null when nothing is set. */
    fun summary(target: AlarmTarget, unit: TempUnit): String? {
        val parts = listOfNotNull(
            limit(target, AlarmKind.LOW)?.let { "Lo ${unit.fromCelsius(it).roundToInt()}" },
            limit(target, AlarmKind.HIGH)?.let { "Hi ${unit.fromCelsius(it).roundToInt()}" },
            limit(target, AlarmKind.DONE)?.let { "Done ${unit.fromCelsius(it).roundToInt()}" },
        )
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    /** "LEFT_GRILL.HIGH=135.0,PROBE2_AMBIENT.LOW=93.3" */
    fun encode(): String = AlarmKey.ALL.mapNotNull { key ->
        limitsC[key]?.let { "${key.target.name}.${key.kind.name}=$it" }
    }.joinToString(",")

    companion object {
        fun decode(text: String?): AlarmSettings = AlarmSettings(
            text.orEmpty().split(',').mapNotNull { entry ->
                val (name, value) = entry.split('=').takeIf { it.size == 2 } ?: return@mapNotNull null
                val (target, kind) = name.split('.').takeIf { it.size == 2 } ?: return@mapNotNull null
                val key = AlarmKey(
                    AlarmTarget.entries.firstOrNull { it.name == target } ?: return@mapNotNull null,
                    AlarmKind.entries.firstOrNull { it.name == kind } ?: return@mapNotNull null,
                ).takeIf { it in AlarmKey.ALL } ?: return@mapNotNull null
                val c = value.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return@mapNotNull null
                key to c
            }.toMap(),
        )
    }
}

/**
 * HIGH/LOW: past the limit and still moving away from it, on a fresh reading.
 * DONE: the core has reached the temp. Once it has gone off ([wasActive]) it
 * stays on until the core drops [DONE_REARM_C] below (the probe went into the
 * next piece of meat), and a probe that goes quiet for a bit (resting in a
 * cooler) doesn't count as a drop.
 */
fun AlarmKind.trips(reading: Reading?, limitC: Double, wasActive: Boolean = false): Boolean {
    val c = reading?.celsius ?: return false
    return when (this) {
        AlarmKind.HIGH -> !reading.stale && c > limitC && reading.trend.direction == Direction.RISING
        AlarmKind.LOW -> !reading.stale && c < limitC && reading.trend.direction == Direction.FALLING
        AlarmKind.DONE -> when {
            reading.stale -> wasActive
            wasActive -> c > limitC - DONE_REARM_C
            else -> c >= limitC
        }
    }
}

/** An alarm that is tripped right now. [snoozed] = the user hit OK; it won't buzz until the snooze ends. */
data class ActiveAlarm(
    val key: AlarmKey,
    val celsius: Double,
    val limitC: Double,
    val trend: Trend,
    val sinceMs: Long,
    val snoozed: Boolean,
)

/**
 * Decides when to buzz. Pure and not thread-safe; the repository serialises
 * access. Times are elapsedRealtime.
 *
 * - A newly tripped alarm buzzes at once, then every [repeatMs] while it
 *   stays tripped.
 * - No alarm buzzes more often than every [repeatMs], even if it flickers
 *   off and on around its limit.
 * - OK ([snooze]) quiets the alarms that are going off for [snoozeMs]. If
 *   one is still tripped after that, it buzzes again. A done alarm stays
 *   quiet after OK until it re-arms (the core drops back below).
 * - Changing an alarm's limit cancels its snooze.
 */
class AlarmEngine(
    private val repeatMs: Long = 30_000L,
    private val snoozeMs: Long = 10 * 60_000L,
) {
    private class State {
        var sinceMs: Long? = null
        var lastBuzzMs: Long? = null
        var snoozedUntilMs: Long = Long.MIN_VALUE
        var limitC: Double? = null
    }

    private val states = HashMap<AlarmKey, State>()

    var active: List<ActiveAlarm> = emptyList()
        private set

    /** Re-check every limit against [snapshot]. Returns true when the watch should buzz now. */
    fun evaluate(snapshot: BbqSnapshot, settings: AlarmSettings, nowMs: Long): Boolean {
        var buzz = false
        val list = ArrayList<ActiveAlarm>()
        for (key in AlarmKey.ALL) {
            val limit = settings.limit(key)
            val state = states.getOrPut(key) { State() }
            if (limit != state.limitC) {
                state.limitC = limit
                state.snoozedUntilMs = Long.MIN_VALUE
            }
            val reading = key.target.reading(snapshot)
            if (limit == null || !key.kind.trips(reading, limit, wasActive = state.sinceMs != null)) {
                state.sinceMs = null
                if (key.kind == AlarmKind.DONE) state.snoozedUntilMs = Long.MIN_VALUE
                continue
            }
            val since = state.sinceMs ?: nowMs.also { state.sinceMs = it }
            val snoozed = nowMs < state.snoozedUntilMs
            val last = state.lastBuzzMs
            if (!snoozed && (last == null || nowMs - last >= repeatMs)) {
                state.lastBuzzMs = nowMs
                buzz = true
            }
            list += ActiveAlarm(key, reading!!.celsius!!, limit, reading.trend, since, snoozed)
        }
        active = list
        return buzz
    }

    /** OK pressed: quiet everything that's going off now. */
    fun snooze(nowMs: Long) {
        active.forEach {
            states[it.key]?.snoozedUntilMs = if (it.key.kind == AlarmKind.DONE) Long.MAX_VALUE else nowMs + snoozeMs
        }
        active = active.map { it.copy(snoozed = true) }
    }

    fun reset() {
        states.clear()
        active = emptyList()
    }
}

/** Limit editing works in whole display degrees: 5 °F or 2 °C per bezel click, 1° for done temps. */
object AlarmEditing {
    fun step(unit: TempUnit): Int = if (unit == TempUnit.FAHRENHEIT) 5 else 2

    fun step(unit: TempUnit, kind: AlarmKind): Int = if (kind == AlarmKind.DONE) 1 else step(unit)

    /** Where a new done temp starts: 203 °F, the usual brisket / pork butt finish. */
    val DEFAULT_DONE_C = TempUnit.FAHRENHEIT.toCelsius(203.0)

    fun range(unit: TempUnit): IntRange = if (unit == TempUnit.FAHRENHEIT) 0..1000 else -20..540

    /**
     * Where the picker starts: the current limit, or (for a new one) 25 °F
     * past the current temperature, kept on the right side of the other limit.
     */
    fun startValue(key: AlarmKey, settings: AlarmSettings, reading: Reading?, unit: TempUnit): Int {
        settings.limit(key)?.let { return unit.fromCelsius(it).roundToInt() }
        if (key.kind == AlarmKind.DONE) return unit.fromCelsius(DEFAULT_DONE_C).roundToInt()
        val gap = if (unit == TempUnit.FAHRENHEIT) 25.0 else 15.0
        val high = key.kind == AlarmKind.HIGH
        val base = reading?.celsius?.let(unit::fromCelsius)
            ?: unit.fromCelsius(TempUnit.FAHRENHEIT.toCelsius(250.0))
        var value = if (high) base + gap else base - gap
        val other = settings.limit(key.target, if (high) AlarmKind.LOW else AlarmKind.HIGH)?.let(unit::fromCelsius)
        if (other != null) {
            if (high && value <= other) value = other + gap
            if (!high && value >= other) value = other - gap
        }
        val step = step(unit)
        return ((value / step).roundToInt() * step).coerceIn(range(unit))
    }

    /** A low at or above the high (or the reverse) can never both be right. */
    fun conflict(key: AlarmKey, value: Int, settings: AlarmSettings, unit: TempUnit): String? {
        if (key.kind == AlarmKind.DONE) return null
        val high = key.kind == AlarmKind.HIGH
        val other = settings.limit(key.target, if (high) AlarmKind.LOW else AlarmKind.HIGH)
            ?.let { unit.fromCelsius(it).roundToInt() } ?: return null
        return when {
            high && value <= other -> "At or below your low ($other°)"
            !high && value >= other -> "At or above your high ($other°)"
            else -> null
        }
    }
}
