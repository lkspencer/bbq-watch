package dev.kirk.bbqwatch.data

import dev.kirk.bbqwatch.protocol.CombustionParser
import dev.kirk.bbqwatch.protocol.RawTemperatures
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Fake advertisements (encoded as real packets, then run through the real
 * parser) so the screens and graphs can be checked without lighting the
 * smoker. It's a made-up cook that is [LIVE_START_MIN] minutes old when the
 * demo starts: two gauges cycling with the fire, a brisket climbing, a second
 * brisket in the stall, a chicken climbing on the cooling right side, and a
 * finished piece resting off the smoker.
 */
object DemoFeed {
    const val LIVE_START_MIN = 200.0

    private fun f2c(f: Double) = (f - 32.0) * 5.0 / 9.0

    /** Smoker warming from 70 °F toward [target] over the first half hour. */
    private fun warm(m: Double, target: Double) = 70.0 + (target - 70.0) * (1 - exp(-m / 15.0))

    /** Big swings: fire just stoked, so at "now" it's climbing fast (double arrow). */
    fun leftGrillF(m: Double) = warm(m, 250.0 + 25.0 * sin(2 * PI * m / 40.0))
    fun rightGrillF(m: Double) = warm(m, 235.0 - 10.0 * sin(2 * PI * m / 50.0))

    private fun interp(m: Double, vararg table: Pair<Double, Double>): Double {
        if (m <= table.first().first) return table.first().second
        for (i in 1 until table.size) {
            val (m1, v1) = table[i]
            if (m <= m1) {
                val (m0, v0) = table[i - 1]
                return v0 + (v1 - v0) * (m - m0) / (m1 - m0)
            }
        }
        return table.last().second
    }

    fun brisketCoreF(m: Double) = interp(m, 0.0 to 38.0, 60.0 to 90.0, 120.0 to 128.0, 180.0 to 150.0, 240.0 to 172.0, 300.0 to 190.0, 360.0 to 203.0)
    fun stallCoreF(m: Double) = interp(m, 0.0 to 40.0, 60.0 to 100.0, 120.0 to 145.0, 160.0 to 158.0, 260.0 to 160.0, 330.0 to 185.0, 380.0 to 203.0)
    /** Held flat by evaporation in the stall, then climbing ahead of the core as the bark sets (~25 min into the demo). */
    fun stallSurfaceF(m: Double) = interp(m, 0.0 to 45.0, 60.0 to 112.0, 120.0 to 154.0, 160.0 to 163.0, 225.0 to 165.0, 260.0 to 186.0, 330.0 to 200.0, 380.0 to 214.0)
    /** Hot and fast: over 1 °F/min at "now" (double arrow). */
    fun chickenCoreF(m: Double) = interp(m, 0.0 to 40.0, 100.0 to 95.0, 150.0 to 110.0, 190.0 to 130.0, 230.0 to 175.0, 260.0 to 185.0)
    fun restingCoreF(m: Double) = interp(m, 0.0 to 40.0, 150.0 to 195.0, 185.0 to 203.0, 195.0 to 201.0, 260.0 to 175.0)
    fun restingAmbientF(m: Double) =
        if (m < 185.0) leftGrillF(m) - 8.0 else interp(m, 185.0 to leftGrillF(185.0) - 8.0, 190.0 to 110.0, 200.0 to 82.0, 260.0 to 76.0)

    /** Manufacturer-data payloads (vendor ID stripped) for [elapsedMs] into the live demo. */
    fun packets(elapsedMs: Long): List<ByteArray> = packetsAt(LIVE_START_MIN + elapsedMs / 60_000.0)

    fun packetsAt(m: Double): List<ByteArray> = listOf(
        gauge("DEMOLEFT01", f2c(leftGrillF(m))),
        gauge("DEMORIGHT2", f2c(rightGrillF(m))),
        probe(0xDE000001, probeId = 1, coreF = brisketCoreF(m), ambientF = leftGrillF(m) - 10.0),
        probe(0xDE000002, probeId = 2, coreF = stallCoreF(m), ambientF = leftGrillF(m) - 5.0, surfaceF = stallSurfaceF(m)),
        probe(0xDE000003, probeId = 3, coreF = chickenCoreF(m), ambientF = rightGrillF(m) - 12.0),
        probe(0xDE000004, probeId = 4, coreF = restingCoreF(m), ambientF = restingAmbientF(m)),
    )

    /** Back-fill [log] with the demo cook from minute 0 up to "now" (= [LIVE_START_MIN]). */
    fun fillHistory(log: HistoryLog, nowWallMs: Long) {
        var m = 0.0
        while (m <= LIVE_START_MIN) {
            val wall = nowWallMs - ((LIVE_START_MIN - m) * 60_000).toLong()
            packetsAt(m).forEach { packet -> CombustionParser.parse(packet)?.let { log.record(it, wall) } }
            m += 0.25
        }
    }

    fun gauge(serial: String, tempC: Double?, flags: Int = if (tempC != null) 0x01 else 0x00): ByteArray {
        val out = ByteArray(22)
        out[0] = 3
        serial.toByteArray(Charsets.UTF_8).copyInto(out, 1, 0, minOf(10, serial.length))
        val raw = tempC?.let { Math.round((it + 20.0) / 0.1).toInt().coerceIn(0, 0x1FFF) } ?: 0
        out[11] = (raw and 0xFF).toByte()
        out[12] = (raw shr 8).toByte()
        out[13] = flags.toByte()
        out[14] = 100
        return out
    }

    /**
     * A repeated-probe (product type 2) packet with the core on T2 and ambient
     * on T8, the way a probe pushed most of the way in reports them.
     */
    fun probe(
        serial: Long,
        probeId: Int,
        coreF: Double,
        ambientF: Double,
        surfaceF: Double? = null,
        mode: Int = 0,
        productType: Int = 2,
    ): ByteArray {
        val core = f2c(coreF)
        val ambient = f2c(ambientF)
        val temps = DoubleArray(8) { i -> core + (ambient - core) * i / 7.0 }
        temps[1] = core
        temps[3] = surfaceF?.let(::f2c) ?: (core + (ambient - core) * 0.15)
        temps[7] = ambient
        val out = ByteArray(22)
        out[0] = productType.toByte()
        for (i in 0..3) out[1 + i] = (serial shr (8 * i)).toByte()
        RawTemperatures.pack(IntArray(8) { RawTemperatures.celsiusToRaw(temps[it]) }).copyInto(out, 5)
        out[18] = ((mode and 0x03) or (((probeId - 1) and 0x07) shl 5)).toByte()
        // core index 1 (T2), surface index 0 (T4), ambient index 3 (T8); battery OK
        val virtual = 1 or (0 shl 3) or (3 shl 5)
        out[19] = (virtual shl 1).toByte()
        return out
    }
}
