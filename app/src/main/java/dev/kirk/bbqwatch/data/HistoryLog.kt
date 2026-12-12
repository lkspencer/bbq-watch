package dev.kirk.bbqwatch.data

import dev.kirk.bbqwatch.protocol.CombustionAdvertisement
import dev.kirk.bbqwatch.protocol.GaugeAdvertisement
import dev.kirk.bbqwatch.protocol.ProbeAdvertisement
import dev.kirk.bbqwatch.protocol.ProbeMode
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

/** One graph point: wall-clock time (epoch ms) and the bucket's average °C. */
data class HistoryPoint(val timeMs: Long, val celsius: Float)

/** History is keyed by device serial (not slot), so moving a probe to another slot takes its graph with it. */
object HistoryKeys {
    fun gauge(serial: String) = "g:$serial"
    fun probeCore(serial: Long) = "p:%08X:core".format(serial)
    fun probeAmbient(serial: Long) = "p:%08X:amb".format(serial)
    fun probeSurface(serial: Long) = "p:%08X:surf".format(serial)

    /** The probe serial in a [probeCore] key, else null. */
    fun probeOfCoreKey(key: String): Long? =
        if (key.startsWith("p:") && key.endsWith(":core")) key.substring(2, key.length - 5).toLongOrNull(16) else null
}

/**
 * Long-term temperature history for the graphs: readings averaged into
 * [bucketMs] buckets, kept for [retentionMs]. A 12-hour cook is ~1,400 points
 * per line. Uses wall-clock time so a saved history still lines up after the
 * watch reboots. Not thread-safe; the repository serialises access.
 */
class HistoryLog(
    private val bucketMs: Long = 30_000L,
    private val retentionMs: Long = 24 * 3_600_000L,
) {
    private class Series {
        val points = ArrayList<HistoryPoint>()
        var bucketStart = -1L
        var timeSum = 0.0
        var valueSum = 0.0
        var count = 0

        fun current(): HistoryPoint? =
            if (count == 0) null else HistoryPoint((timeSum / count).toLong(), (valueSum / count).toFloat())

        fun flush() {
            current()?.let(points::add)
            timeSum = 0.0
            valueSum = 0.0
            count = 0
        }
    }

    private val series = LinkedHashMap<String, Series>()

    /** True when there are committed points not yet saved. */
    var dirty = false
        private set

    fun add(key: String, wallMs: Long, celsius: Double) {
        val s = series.getOrPut(key) { Series() }
        // Clock stepped backwards past what we've stored: ignore until it catches up.
        if (s.points.isNotEmpty() && wallMs < s.points.last().timeMs) return
        if (s.count > 0 && wallMs < s.bucketStart) return
        if (s.count > 0 && wallMs - s.bucketStart >= bucketMs) {
            s.flush()
            dirty = true
        }
        if (s.count == 0) s.bucketStart = wallMs
        s.timeSum += wallMs.toDouble()
        s.valueSum += celsius
        s.count++
    }

    /** Record whatever a packet carries that we graph. */
    fun record(ad: CombustionAdvertisement, wallMs: Long) {
        when (ad) {
            is GaugeAdvertisement -> ad.temperatureC?.let { add(HistoryKeys.gauge(ad.serial), wallMs, it) }
            is ProbeAdvertisement -> if (ad.mode == ProbeMode.NORMAL) {
                ad.coreC?.let { add(HistoryKeys.probeCore(ad.serial), wallMs, it) }
                ad.ambientC?.let { add(HistoryKeys.probeAmbient(ad.serial), wallMs, it) }
                ad.surfaceC?.let { add(HistoryKeys.probeSurface(ad.serial), wallMs, it) }
            }
        }
    }

    /** Points in [fromMs, toMs], including the bucket still filling so the line reaches "now". */
    fun points(key: String, fromMs: Long, toMs: Long): List<HistoryPoint> {
        val s = series[key] ?: return emptyList()
        val out = s.points.filter { it.timeMs in fromMs..toMs }.toMutableList()
        s.current()?.takeIf { it.timeMs in fromMs..toMs }?.let(out::add)
        return out
    }

    /** Every series held, e.g. to find the probes that have history. */
    val keys: Set<String> get() = series.keys.toSet()

    /**
     * Start of the current cook across [keys]: walk back from the newest point
     * until a silence longer than [gapMs]. Null when there's no data.
     */
    fun sessionStart(keys: Collection<String>, gapMs: Long = 3 * 3_600_000L): Long? {
        val times = keys.flatMap { key ->
            val s = series[key] ?: return@flatMap emptyList()
            s.points.map { it.timeMs } + listOfNotNull(s.current()?.timeMs)
        }.sorted()
        if (times.isEmpty()) return null
        var start = times.last()
        for (i in times.indices.reversed()) {
            if (start - times[i] > gapMs) break
            start = times[i]
        }
        return start
    }

    fun prune(nowWallMs: Long) {
        val cutoff = nowWallMs - retentionMs
        val it = series.values.iterator()
        while (it.hasNext()) {
            val s = it.next()
            if (s.points.removeAll { p -> p.timeMs < cutoff }) dirty = true
            if (s.points.isEmpty() && s.count == 0) it.remove()
        }
    }

    fun clear() {
        series.clear()
        dirty = true
    }

    fun write(out: DataOutputStream) {
        out.writeInt(MAGIC)
        out.writeInt(VERSION)
        val nonEmpty = series.filterValues { it.points.isNotEmpty() }
        out.writeInt(nonEmpty.size)
        for ((key, s) in nonEmpty) {
            out.writeUTF(key)
            out.writeInt(s.points.size)
            for (p in s.points) {
                out.writeLong(p.timeMs)
                out.writeFloat(p.celsius)
            }
        }
        dirty = false
    }

    fun read(input: DataInputStream) {
        if (input.readInt() != MAGIC || input.readInt() != VERSION) throw IOException("not a history file")
        series.clear()
        repeat(input.readInt()) {
            val key = input.readUTF()
            val s = Series()
            repeat(input.readInt()) { s.points.add(HistoryPoint(input.readLong(), input.readFloat())) }
            series[key] = s
        }
        dirty = false
    }

    private companion object {
        const val MAGIC = 0x42425148 // "BBQH"
        const val VERSION = 1
    }
}

/** What a graph screen shows. */
sealed interface GraphTarget {
    data object Grill : GraphTarget
    data class Probe(val slot: Int) : GraphTarget
}

/** One line on a graph. [role] picks its colour in the UI. */
data class GraphLine(val label: String, val role: Role, val key: String, val currentC: Double?) {
    enum class Role { LEFT, RIGHT, CORE, SURFACE, AMBIENT }
}

/** The lines for [target] given the current assignments; empty slots are skipped. */
fun graphLines(target: GraphTarget, snapshot: BbqSnapshot): List<GraphLine> {
    val a = snapshot.assignments
    return when (target) {
        GraphTarget.Grill -> listOfNotNull(
            a.leftGauge?.let { GraphLine("LEFT", GraphLine.Role.LEFT, HistoryKeys.gauge(it), snapshot.left?.temp?.celsius) },
            a.rightGauge?.let { GraphLine("RIGHT", GraphLine.Role.RIGHT, HistoryKeys.gauge(it), snapshot.right?.temp?.celsius) },
        )
        is GraphTarget.Probe -> {
            val serial = a.probeSlots.getOrNull(target.slot - 1) ?: return emptyList()
            val probe = snapshot.probes.getOrNull(target.slot - 1)
            listOf(
                GraphLine("CORE", GraphLine.Role.CORE, HistoryKeys.probeCore(serial), probe?.core?.celsius),
                GraphLine("SURF", GraphLine.Role.SURFACE, HistoryKeys.probeSurface(serial), probe?.surface?.celsius),
                GraphLine("AMB", GraphLine.Role.AMBIENT, HistoryKeys.probeAmbient(serial), probe?.ambient?.celsius),
            )
        }
    }
}
