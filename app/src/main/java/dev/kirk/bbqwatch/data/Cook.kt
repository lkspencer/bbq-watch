package dev.kirk.bbqwatch.data

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import kotlin.math.abs
import kotlin.math.ln

/**
 * Where one piece of meat is in its cook.
 *
 * WARMING: climbing toward the stall zone (or straight to done for a small cut).
 * STALL: big cut sitting flat in the 140–180 °F zone while the smoker is hot.
 * PUSH: climbing again after the stall.
 * DONE: the core reached the probe's done temp.
 */
enum class CookPhase { WARMING, STALL, PUSH, DONE }

/** Times are wall clock (epoch ms), like the graph history they're worked out from. */
data class CookStatus(
    val startMs: Long,
    val lastMs: Long,
    /** The probe went into fridge-cold meat, so the whole cook was seen. */
    val startedCold: Boolean,
    val phase: CookPhase,
    val stallStartMs: Long? = null,
    /** False when the probe went into meat that was already stalling: it started before we could see it. */
    val stallStartKnown: Boolean = true,
    val stallEndMs: Long? = null,
    val stallTempC: Double? = null,
    /** In the stall, the surface is climbing while the core isn't yet. */
    val stallBreaking: Boolean = false,
    /** When the core should reach [etaTempC]. */
    val etaMs: Long? = null,
    val etaTempC: Double? = null,
    /** [etaTempC] is where the stall usually starts, not the done temp. */
    val etaIsStallZone: Boolean = false,
    /** Big cut in the stall zone that hasn't stalled yet: a finish time now would be a guess. */
    val inStallZone: Boolean = false,
    val doneAtMs: Long? = null,
    val peakC: Double,
    val peakAtMs: Long,
    /** When you tapped Wrapped on this probe during this cook. */
    val wrappedAtMs: Long? = null,
)

/**
 * Works out cooks from a probe's history (30 s points, see [HistoryLog]).
 * Pure, so it's the same after a restart: everything comes from the saved
 * history, nothing is remembered between calls.
 *
 * Big cuts don't heat along one smooth curve: the stall can hold the core
 * flat for hours. So instead of one finish time from the start, it follows
 * the phase: a heating-curve estimate to the stall zone, a stall timer (no
 * made-up time), then a heating-curve estimate to the done temp once the core
 * climbs again.
 */
object CookAnalyzer {
    /** A probe silent this long has left the meat (back in its charger, out of range). */
    const val SESSION_GAP_MS = 30 * 60_000L
    /** The core falling this far within [MOVE_WINDOW_MS] means the probe was pulled or moved to other meat (~14 °F). */
    const val MOVE_DROP_C = 8.0
    const val MOVE_WINDOW_MS = 5 * 60_000L
    /** The first minutes after a move are the probe settling; no trend is read from them. */
    const val SETTLE_MS = 10 * 60_000L
    /** Meat straight from the fridge: under 59 °F soon after the probe goes in. */
    const val COLD_START_C = 15.0
    const val COLD_CHECK_MS = 15 * 60_000L

    const val STALL_MIN_C = 60.0 // 140 °F
    const val STALL_MAX_C = 82.0 // 180 °F
    /** The milestone shown before a stall: about where big cuts start to stall (149 °F). */
    const val STALL_ZONE_C = 65.0
    /** Done temps at or above this (185 °F) are stall-prone cuts: brisket, pork butt, ribs. */
    const val BIG_CUT_DONE_C = 85.0
    /** Flatter than this over [WINDOW_MS] is a stall (about 6 °F an hour). */
    const val STALL_ENTER_RATE = 0.06
    /** Climbing faster than this again ends it (about 13 °F an hour). */
    const val STALL_EXIT_RATE = 0.12
    /** A flat core only counts as a stall if the smoker is this much hotter; otherwise the fire's out. */
    const val SMOKER_MARGIN_C = 20.0
    const val WINDOW_MS = 30 * 60_000L
    const val MIN_SPAN_MS = 20 * 60_000L
    /** Stall breaking: the surface climbing this fast (about 16 °F an hour)... */
    const val BREAK_SURFACE_RATE = 0.15
    /** ...and this much faster than the core. */
    const val BREAK_LEAD_RATE = 0.10
    const val BREAK_WINDOW_MS = 20 * 60_000L
    const val MAX_ETA_MS = 24 * 3_600_000L

    /**
     * Splits a probe's core history into one span per piece of meat: a new
     * span starts after a silence of [SESSION_GAP_MS] or a sudden drop of
     * [MOVE_DROP_C] (pulled out, or moved into the next brisket).
     */
    fun split(core: List<HistoryPoint>): List<IntRange> {
        if (core.isEmpty()) return emptyList()
        val spans = ArrayList<IntRange>()
        var start = 0
        // One drop is one move: after a split, no other until the fall has levelled off.
        var settling = false
        for (i in 1 until core.size) {
            val t = core[i].timeMs
            if (t - core[i - 1].timeMs > SESSION_GAP_MS) {
                spans += start until i
                start = i
                settling = false
                continue
            }
            var recentMax = Float.NEGATIVE_INFINITY
            var j = i - 1
            while (j >= 0 && t - core[j].timeMs <= MOVE_WINDOW_MS) {
                recentMax = maxOf(recentMax, core[j].celsius)
                j--
            }
            val drop = recentMax - core[i].celsius
            if (settling) {
                if (drop < MOVE_DROP_C / 2) settling = false
            } else if (drop >= MOVE_DROP_C) {
                spans += start until i
                start = i
                settling = true
            }
        }
        spans += start until core.size
        return spans
    }

    /** The current cook: the last span of [core], or null with no history. */
    fun current(
        core: List<HistoryPoint>,
        surface: List<HistoryPoint>,
        ambient: List<HistoryPoint>,
        doneC: Double?,
    ): CookStatus? = split(core).lastOrNull()?.let { analyze(core.slice(it), surface, ambient, doneC) }

    /** Cooks that are over: every span but the last, and the last too once the probe has been quiet a while. */
    fun finished(
        core: List<HistoryPoint>,
        surface: List<HistoryPoint>,
        ambient: List<HistoryPoint>,
        doneC: Double?,
        nowMs: Long,
    ): List<Pair<List<HistoryPoint>, CookStatus>> {
        val spans = split(core)
        return spans.filterIndexed { i, span -> i < spans.lastIndex || nowMs - core[span.last].timeMs > SESSION_GAP_MS }
            .map { span -> core.slice(span).let { pts -> pts to analyze(pts, surface, ambient, doneC) } }
    }

    /** Phase, stall and estimate for one piece of meat ([core] is just its span). */
    fun analyze(
        core: List<HistoryPoint>,
        surface: List<HistoryPoint>,
        ambient: List<HistoryPoint>,
        doneC: Double?,
    ): CookStatus {
        val start = core.first().timeMs
        val last = core.last().timeMs
        val settled = start + SETTLE_MS
        val coreS = Series(core)
        val ambS = Series(ambient.filter { it.timeMs in start..last })
        val surfS = Series(surface.filter { it.timeMs in start..last })

        val startedCold = core.asSequence().takeWhile { it.timeMs - start <= COLD_CHECK_MS }
            .minOf { it.celsius } < COLD_START_C
        var peak = core.first()
        core.forEach { if (it.celsius > peak.celsius) peak = it }

        var phase = CookPhase.WARMING
        var stallStart: Long? = null
        var stallKnown = true
        var stallEnd: Long? = null
        var doneAt: Long? = null
        for (p in core) {
            val t = p.timeMs
            val c = p.celsius.toDouble()
            if (doneC != null && c >= doneC) {
                phase = CookPhase.DONE
                doneAt = t
                break
            }
            val rate = coreS.fit(maxOf(t - WINDOW_MS, settled), t)?.slope ?: continue
            when (phase) {
                CookPhase.WARMING, CookPhase.PUSH -> {
                    // The smoker now, not its half-hour average: a dying fire shows up fast.
                    val smoker = ambS.mean(t - 5 * 60_000L, t)
                    val smokerHot = smoker == null || smoker - c >= SMOKER_MARGIN_C
                    if (c in STALL_MIN_C..STALL_MAX_C && rate < STALL_ENTER_RATE && smokerHot) {
                        phase = CookPhase.STALL
                        // Flat across the window, so it went flat about half a window ago.
                        val guess = t - WINDOW_MS / 2
                        stallKnown = guess - settled > 10 * 60_000L
                        stallStart = maxOf(guess, start)
                        stallEnd = null
                    }
                }
                CookPhase.STALL -> if (rate > STALL_EXIT_RATE) {
                    phase = CookPhase.PUSH
                    stallEnd = maxOf(t - WINDOW_MS / 2, stallStart!!)
                }
                CookPhase.DONE -> {}
            }
        }
        val stallTemp = stallStart?.let { coreS.mean(it - 1, stallEnd ?: last) }

        var breaking = false
        if (phase == CookPhase.STALL) {
            val from = maxOf(last - BREAK_WINDOW_MS, settled)
            val s = surfS.fit(from, last, minSpanMs = 15 * 60_000L)
            val k = coreS.fit(from, last, minSpanMs = 15 * 60_000L)
            breaking = s != null && k != null && s.slope > BREAK_SURFACE_RATE && s.slope - k.slope > BREAK_LEAD_RATE
        }

        var eta: Long? = null
        var etaTemp: Double? = null
        var toStallZone = false
        var inZone = false
        if (phase == CookPhase.WARMING || phase == CookPhase.PUSH) {
            val now = core.last().celsius.toDouble()
            val bigCut = doneC == null || doneC >= BIG_CUT_DONE_C
            val beforeStall = bigCut && stallStart == null
            val goal = when {
                beforeStall && now < STALL_ZONE_C - 2 -> STALL_ZONE_C.also { toStallZone = true }
                beforeStall && now <= STALL_MAX_C -> null.also { inZone = true }
                else -> doneC
            }
            val fit = coreS.fit(maxOf(last - WINDOW_MS, settled), last)
            val smoker = ambS.mean(last - WINDOW_MS, last)
            if (goal != null && goal > now && fit != null && smoker != null) {
                eta = heatingEta(last, now, fit.slope, fit.mean, smoker, goal)
                if (eta != null) etaTemp = goal
            }
        }
        return CookStatus(
            startMs = start,
            lastMs = last,
            startedCold = startedCold,
            phase = phase,
            stallStartMs = stallStart,
            stallStartKnown = stallKnown,
            stallEndMs = stallEnd,
            stallTempC = stallTemp,
            stallBreaking = breaking,
            etaMs = eta,
            etaTempC = etaTemp,
            etaIsStallZone = toStallZone && eta != null,
            inStallZone = inZone,
            doneAtMs = doneAt,
            peakC = peak.celsius.toDouble(),
            peakAtMs = peak.timeMs,
        )
    }

    /**
     * Newton's law of heating: the core climbs in proportion to how far below
     * the smoker it is, so it slows as it closes in. The rate constant comes
     * from the last half hour (slope / gap), then the curve is followed to
     * [goalC]. Null when the core isn't climbing or the smoker is too cool to
     * ever get there.
     */
    fun heatingEta(nowMs: Long, coreC: Double, slopePerMin: Double, windowMeanC: Double, smokerC: Double, goalC: Double): Long? {
        if (slopePerMin <= 0.01) return null
        val gap = smokerC - windowMeanC
        if (gap < 5.0 || goalC >= smokerC - 2.0) return null
        val k = slopePerMin / gap
        val minutes = ln((smokerC - coreC) / (smokerC - goalC)) / k
        val ms = (minutes * 60_000).toLong()
        return if (ms in 0..MAX_ETA_MS) nowMs + ms else null
    }

    /** Least-squares fits over a time window, from prefix sums. */
    private class Series(points: List<HistoryPoint>) {
        private val n = points.size
        private val ms = LongArray(n) { points[it].timeMs }
        private val origin = if (n > 0) ms[0] else 0L
        private val st = DoubleArray(n + 1)
        private val stt = DoubleArray(n + 1)
        private val sy = DoubleArray(n + 1)
        private val sty = DoubleArray(n + 1)

        init {
            for (i in 0 until n) {
                val t = (ms[i] - origin) / 60_000.0
                val y = points[i].celsius.toDouble()
                st[i + 1] = st[i] + t
                stt[i + 1] = stt[i] + t * t
                sy[i + 1] = sy[i] + y
                sty[i + 1] = sty[i] + t * y
            }
        }

        class Fit(val slope: Double, val mean: Double)

        /** First index with time > [timeMs]. */
        private fun after(timeMs: Long): Int {
            var lo = 0
            var hi = n
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (ms[mid] <= timeMs) lo = mid + 1 else hi = mid
            }
            return lo
        }

        /** Points with time in (fromMs, toMs]. */
        private fun range(fromMs: Long, toMs: Long): IntRange = after(fromMs) until after(toMs)

        fun mean(fromMs: Long, toMs: Long): Double? {
            val r = range(fromMs, toMs)
            if (r.isEmpty()) return null
            return (sy[r.last + 1] - sy[r.first]) / (r.last + 1 - r.first)
        }

        /** °C per minute and mean over (fromMs, toMs]; null without [minSpanMs] of data. */
        fun fit(fromMs: Long, toMs: Long, minSpanMs: Long = MIN_SPAN_MS): Fit? {
            val r = range(fromMs, toMs)
            val count = r.last + 1 - r.first
            if (count < 6 || ms[r.last] - ms[r.first] < minSpanMs) return null
            val a = r.first
            val b = r.last + 1
            val sT = st[b] - st[a]
            val sTT = stt[b] - stt[a]
            val sY = sy[b] - sy[a]
            val sTY = sty[b] - sty[a]
            val den = count * sTT - sT * sT
            if (abs(den) < 1e-9) return null
            return Fit((count * sTY - sT * sY) / den, sY / count)
        }
    }
}

/** One point of a saved cook, every couple of minutes. NaN = that sensor wasn't heard. */
data class CookSample(val timeMs: Long, val coreC: Float, val surfaceC: Float, val ambientC: Float)

/** A finished cook kept for later: one probe in one piece of meat, from the fridge to the end. */
data class CookRecord(
    val probeSerial: Long,
    /** Probe number it was on at the time, or 0. */
    val slot: Int,
    val startMs: Long,
    val endMs: Long,
    val startCoreC: Double,
    val peakC: Double,
    val peakAtMs: Long,
    val doneC: Double?,
    val doneAtMs: Long?,
    val stallStartMs: Long?,
    val stallEndMs: Long?,
    val stallTempC: Double?,
    val smokerAvgC: Double?,
    val samples: List<CookSample>,
    val meat: Meat? = null,
    val wrapMs: Long? = null,
) {
    val id: String get() = "%08X@%d".format(probeSerial, startMs)

    /** The core temperature when it was wrapped, from the nearest sample. */
    val wrapCoreC: Double? get() = wrapMs?.let { w -> samples.minByOrNull { abs(it.timeMs - w) }?.coreC?.toDouble() }

    /** To done if it got there, else to its peak. */
    val cookMs: Long get() = (doneAtMs ?: peakAtMs) - startMs

    val stallMs: Long? get() = stallStartMs?.let { (stallEndMs ?: endMs) - it }
}

/**
 * Saved cooks. Only cooks the watch saw from the start are kept: the probe
 * went into fridge-cold meat after [sinceMs] (when saving was turned on), it
 * cooked for an hour or more and got past 140 °F. A probe moved into meat
 * that was already cooking starts warm, so it isn't saved: its curve isn't a
 * real cook. Not thread-safe; the repository serialises access.
 */
class CookLog(var sinceMs: Long = Long.MAX_VALUE, private val maxRecords: Int = 100) {
    private val list = ArrayList<CookRecord>()

    /** Newest first. */
    val records: List<CookRecord> get() = list.sortedByDescending { it.startMs }

    var dirty = false
        private set

    fun eligible(status: CookStatus): Boolean =
        status.startedCold &&
            status.startMs >= sinceMs &&
            status.lastMs - status.startMs >= 60 * 60_000L &&
            status.peakC >= CookAnalyzer.STALL_MIN_C

    /** Adds the cook unless it's already saved. Returns true when added. */
    fun add(record: CookRecord): Boolean {
        if (list.any { it.id == record.id }) return false
        list += record
        if (list.size > maxRecords) list.remove(list.minBy { it.startMs })
        dirty = true
        return true
    }

    fun contains(serial: Long, startMs: Long): Boolean = list.any { it.probeSerial == serial && it.startMs == startMs }

    fun delete(id: String) {
        if (list.removeAll { it.id == id }) dirty = true
    }

    /** Label (or re-label) a saved cook, e.g. one saved before the probe's meat was set. */
    fun setMeat(id: String, meat: Meat?) {
        val i = list.indexOfFirst { it.id == id }
        if (i < 0 || list[i].meat == meat) return
        list[i] = list[i].copy(meat = meat)
        dirty = true
    }

    fun clear() {
        list.clear()
        dirty = true
    }

    fun write(out: DataOutputStream) {
        out.writeInt(MAGIC)
        out.writeInt(VERSION)
        out.writeInt(list.size)
        for (r in list) {
            out.writeLong(r.probeSerial)
            out.writeInt(r.slot)
            out.writeLong(r.startMs)
            out.writeLong(r.endMs)
            out.writeDouble(r.startCoreC)
            out.writeDouble(r.peakC)
            out.writeLong(r.peakAtMs)
            out.writeOptDouble(r.doneC)
            out.writeOptLong(r.doneAtMs)
            out.writeOptLong(r.stallStartMs)
            out.writeOptLong(r.stallEndMs)
            out.writeOptDouble(r.stallTempC)
            out.writeOptDouble(r.smokerAvgC)
            out.writeUTF(r.meat?.cut?.name.orEmpty())
            out.writeInt(r.meat?.weightLb ?: -1)
            out.writeOptLong(r.wrapMs)
            out.writeInt(r.samples.size)
            for (s in r.samples) {
                out.writeLong(s.timeMs)
                out.writeFloat(s.coreC)
                out.writeFloat(s.surfaceC)
                out.writeFloat(s.ambientC)
            }
        }
        dirty = false
    }

    fun read(input: DataInputStream) {
        if (input.readInt() != MAGIC) throw IOException("not a cook log")
        val version = input.readInt()
        if (version !in 1..VERSION) throw IOException("cook log version $version")
        list.clear()
        repeat(input.readInt()) {
            val r = CookRecord(
                probeSerial = input.readLong(),
                slot = input.readInt(),
                startMs = input.readLong(),
                endMs = input.readLong(),
                startCoreC = input.readDouble(),
                peakC = input.readDouble(),
                peakAtMs = input.readLong(),
                doneC = input.readOptDouble(),
                doneAtMs = input.readOptLong(),
                stallStartMs = input.readOptLong(),
                stallEndMs = input.readOptLong(),
                stallTempC = input.readOptDouble(),
                smokerAvgC = input.readOptDouble(),
                samples = emptyList(),
            )
            // v2 added the meat and wrap time, before the samples.
            var meat: Meat? = null
            var wrap: Long? = null
            if (version >= 2) {
                val cutName = input.readUTF()
                val cut = Cut.entries.firstOrNull { it.name == cutName }
                val weight = input.readInt().takeIf { it > 0 }
                meat = cut?.let { Meat(it, weight) }
                wrap = input.readOptLong()
            }
            val samples = List(input.readInt()) {
                CookSample(input.readLong(), input.readFloat(), input.readFloat(), input.readFloat())
            }
            list += r.copy(samples = samples, meat = meat, wrapMs = wrap)
        }
        dirty = false
    }

    companion object {
        private const val MAGIC = 0x42425143 // "BBQC"
        private const val VERSION = 2
        const val SAMPLE_MS = 2 * 60_000L

        /** A record of [core] (one cook's span) with the other sensors lined up, a point every [SAMPLE_MS]. */
        fun record(
            serial: Long,
            slot: Int,
            core: List<HistoryPoint>,
            surface: List<HistoryPoint>,
            ambient: List<HistoryPoint>,
            status: CookStatus,
            doneC: Double?,
            meat: Meat? = null,
            wrapMs: Long? = null,
        ): CookRecord {
            val samples = ArrayList<CookSample>()
            var lastKept: Long? = null
            for (p in core) {
                val last = lastKept
                if (last != null && p.timeMs - last < SAMPLE_MS && p !== core.last()) continue
                lastKept = p.timeMs
                samples += CookSample(p.timeMs, p.celsius, nearest(surface, p.timeMs), nearest(ambient, p.timeMs))
            }
            val smoker = ambient.filter { it.timeMs in status.startMs..status.lastMs }
            return CookRecord(
                probeSerial = serial,
                slot = slot,
                startMs = status.startMs,
                endMs = status.lastMs,
                startCoreC = core.first().celsius.toDouble(),
                peakC = status.peakC,
                peakAtMs = status.peakAtMs,
                doneC = doneC,
                doneAtMs = status.doneAtMs,
                stallStartMs = status.stallStartMs,
                stallEndMs = status.stallEndMs,
                stallTempC = status.stallTempC,
                smokerAvgC = smoker.takeIf { it.isNotEmpty() }?.map { it.celsius.toDouble() }?.average(),
                samples = samples,
                meat = meat,
                wrapMs = wrapMs,
            )
        }

        /** The value at [timeMs] if a point is within a minute of it, else NaN. */
        private fun nearest(points: List<HistoryPoint>, timeMs: Long): Float {
            var lo = 0
            var hi = points.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (points[mid].timeMs < timeMs) lo = mid + 1 else hi = mid
            }
            val best = listOfNotNull(points.getOrNull(lo - 1), points.getOrNull(lo)).minByOrNull { abs(it.timeMs - timeMs) }
            return if (best != null && abs(best.timeMs - timeMs) <= 60_000L) best.celsius else Float.NaN
        }

        private fun DataOutputStream.writeOptDouble(v: Double?) {
            writeBoolean(v != null)
            if (v != null) writeDouble(v)
        }

        private fun DataOutputStream.writeOptLong(v: Long?) {
            writeBoolean(v != null)
            if (v != null) writeLong(v)
        }

        private fun DataInputStream.readOptDouble(): Double? = if (readBoolean()) readDouble() else null

        private fun DataInputStream.readOptLong(): Long? = if (readBoolean()) readLong() else null
    }
}
