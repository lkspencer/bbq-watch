package dev.kirk.bbqwatch.data

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CookTest {
    private val t0 = 1_765_000_000_000L
    private fun at(min: Double) = t0 + (min * 60_000).toLong()
    private fun Long.minutes() = (this - t0) / 60_000.0

    /**
     * A made-up brisket at 250 °F (121 °C), in °C by minute:
     * Newton heating from fridge cold to 68 °C, a 4-hour stall at 68 °C,
     * then Newton again (faster: wrapped) to past 95 °C.
     */
    private object Brisket {
        const val SMOKER = 121.0
        const val START = 3.0
        const val STALL = 68.0
        const val K1 = 0.0031
        const val K2 = 0.0045
        val stallStart = ln((SMOKER - START) / (SMOKER - STALL)) / K1 // ≈ 243 min
        val stallEnd = stallStart + 240.0
        fun timeTo(c: Double) = stallEnd + ln((SMOKER - STALL) / (SMOKER - c)) / K2

        fun core(m: Double): Double = when {
            m < stallStart -> SMOKER - (SMOKER - START) * exp(-K1 * m)
            m < stallEnd -> STALL + 0.15 * sin(m / 7.0) // a little wobble
            else -> SMOKER - (SMOKER - STALL) * exp(-K2 * (m - stallEnd))
        }

        /** Held near the core in the stall, then climbing for its last 40 minutes as the bark sets. */
        fun surface(m: Double): Double = when {
            m < stallEnd - 40 -> core(m) + 4.0
            m < stallEnd -> STALL + 4.0 + 0.3 * (m - (stallEnd - 40))
            else -> maxOf(core(m) + 4.0, STALL + 16.0)
        }
    }

    private fun series(fromMin: Double, toMin: Double, f: (Double) -> Double): List<HistoryPoint> {
        val out = ArrayList<HistoryPoint>()
        var m = fromMin
        while (m <= toMin + 1e-9) {
            out += HistoryPoint(at(m), f(m).toFloat())
            m += 0.5
        }
        return out
    }

    private fun brisketUntil(min: Double, doneC: Double? = 95.0): CookStatus = CookAnalyzer.current(
        series(0.0, min, Brisket::core),
        series(0.0, min, Brisket::surface),
        series(0.0, min) { Brisket.SMOKER + 3 * sin(it / 9.0) },
        doneC,
    )!!

    @Test fun warmingEstimatesTheStallZone() {
        val s = brisketUntil(120.0)
        assertEquals(CookPhase.WARMING, s.phase)
        assertTrue(s.startedCold)
        assertTrue(s.etaIsStallZone)
        assertEquals(CookAnalyzer.STALL_ZONE_C, s.etaTempC!!, 0.01)
        val truth = ln((Brisket.SMOKER - Brisket.START) / (Brisket.SMOKER - CookAnalyzer.STALL_ZONE_C)) / Brisket.K1
        assertEquals(truth, s.etaMs!!.minutes(), 10.0)
    }

    @Test fun inTheStallZoneBeforeItStallsThereIsNoFinishTime() {
        // Past 65 °C, still climbing, no stall yet: an honest "in the stall zone", no made-up time.
        val s = brisketUntil(Brisket.stallStart - 5)
        assertEquals(CookPhase.WARMING, s.phase)
        assertTrue(s.inStallZone)
        assertNull(s.etaMs)
    }

    @Test fun findsTheStall() {
        val s = brisketUntil(Brisket.stallStart + 90)
        assertEquals(CookPhase.STALL, s.phase)
        assertTrue(s.stallStartKnown)
        assertEquals(Brisket.stallStart, s.stallStartMs!!.minutes(), 20.0)
        assertEquals(Brisket.STALL, s.stallTempC!!, 0.5)
        assertNull(s.etaMs)
        assertFalse(s.stallBreaking)
    }

    @Test fun surfaceClimbingMeansTheStallIsBreaking() {
        val s = brisketUntil(Brisket.stallEnd - 5)
        assertEquals(CookPhase.STALL, s.phase)
        assertTrue(s.stallBreaking)
    }

    @Test fun afterTheStallItEstimatesTheDoneTemp() {
        val s = brisketUntil(Brisket.stallEnd + 60)
        assertEquals(CookPhase.PUSH, s.phase)
        assertEquals(Brisket.stallEnd, s.stallEndMs!!.minutes(), 20.0)
        assertEquals(95.0, s.etaTempC!!, 0.01)
        assertFalse(s.etaIsStallZone)
        assertEquals(Brisket.timeTo(95.0), s.etaMs!!.minutes(), 10.0)
    }

    @Test fun reachesDone() {
        val s = brisketUntil(Brisket.timeTo(96.0))
        assertEquals(CookPhase.DONE, s.phase)
        assertEquals(Brisket.timeTo(95.0), s.doneAtMs!!.minutes(), 1.0)
        assertNotNull(s.stallStartMs)
    }

    @Test fun smallCutGoesStraightToItsDoneTemp() {
        // Chicken at 165 °F (74 °C): not a stall-prone cut, so the estimate is to done from the start.
        val s = brisketUntil(120.0, doneC = 74.0)
        assertFalse(s.etaIsStallZone)
        assertEquals(74.0, s.etaTempC!!, 0.01)
    }

    @Test fun fireGoingOutIsNotAStall() {
        // The fire dies at minute 200 and the smoker sinks to 75 °C; the core levels off
        // because there's no heat left, not because of evaporation.
        fun smoker(m: Double) = if (m < 200) 121.0 else maxOf(75.0, 121.0 - (m - 200))
        val coreByMin = DoubleArray(401)
        coreByMin[0] = 3.0
        for (m in 1..400) coreByMin[m] = coreByMin[m - 1] + 0.005 * (smoker(m - 1.0) - coreByMin[m - 1])
        val core = series(0.0, 400.0) { m -> coreByMin[m.toInt()] }
        val ambient = series(0.0, 400.0, ::smoker)
        val s = CookAnalyzer.current(core, core, ambient, 95.0)!!
        assertEquals(CookPhase.WARMING, s.phase)
        assertNull(s.stallStartMs)
    }

    @Test fun probeMovedToAnotherBrisketStartsANewCook() {
        // Brisket A finishes at 95 °C; the probe goes into brisket B, already stalled at 70 °C.
        val doneAt = Brisket.timeTo(96.0)
        val core = series(0.0, doneAt, Brisket::core) +
            listOf(HistoryPoint(at(doneAt + 0.5), 85f), HistoryPoint(at(doneAt + 1.0), 72f)) +
            series(doneAt + 1.5, doneAt + 120) { 70.0 + 0.1 * sin(it) }
        val spans = CookAnalyzer.split(core)
        assertEquals(2, spans.size)

        val ambient = series(0.0, doneAt + 120) { Brisket.SMOKER }
        val now = CookAnalyzer.current(core, emptyList(), ambient, 95.0)!!
        assertFalse(now.startedCold)
        assertEquals(CookPhase.STALL, now.phase)
        // It was stalling before the probe went in: the timer is a minimum.
        assertFalse(now.stallStartKnown)

        val finished = CookAnalyzer.finished(core, emptyList(), ambient, 95.0, at(doneAt + 120))
        assertEquals(1, finished.size)
        assertTrue(finished[0].second.startedCold)
        assertEquals(CookPhase.DONE, finished[0].second.phase)
    }

    @Test fun oneDropIsOneMove() {
        // A probe pulled into the air falls for several minutes; that's one split, not one per point.
        val core = series(0.0, 60.0) { 90.0 } + series(60.5, 90.0) { m -> 25.0 + 65.0 * exp(-(m - 60) / 3.0) }
        assertEquals(2, CookAnalyzer.split(core).size)
    }

    @Test fun silenceEndsACook() {
        val core = series(0.0, 100.0) { 5.0 + it * 0.6 } + series(200.0, 230.0) { 20.0 }
        assertEquals(2, CookAnalyzer.split(core).size)
        assertEquals(2, CookAnalyzer.finished(core, emptyList(), emptyList(), null, at(300.0)).size)
        assertEquals(1, CookAnalyzer.finished(core, emptyList(), emptyList(), null, at(240.0)).size)
    }

    @Test fun etaNeedsAClimbAndAHotEnoughSmoker() {
        assertNull(CookAnalyzer.heatingEta(t0, 60.0, 0.0, 60.0, 120.0, 90.0))
        assertNull(CookAnalyzer.heatingEta(t0, 60.0, 0.2, 60.0, 92.0, 91.0))
        assertNotNull(CookAnalyzer.heatingEta(t0, 60.0, 0.2, 60.0, 120.0, 90.0))
    }

    @Test fun demoCookHasAStallOnProbe2() {
        val log = HistoryLog()
        DemoFeed.fillHistory(log, t0)
        fun of(serial: Long, doneC: Double?) = CookAnalyzer.current(
            log.points(HistoryKeys.probeCore(serial), 0, Long.MAX_VALUE),
            log.points(HistoryKeys.probeSurface(serial), 0, Long.MAX_VALUE),
            log.points(HistoryKeys.probeAmbient(serial), 0, Long.MAX_VALUE),
            doneC,
        )!!
        assertEquals(CookPhase.STALL, of(0xDE000002, 95.0).phase)
        assertEquals(CookPhase.WARMING, of(0xDE000001, 95.0).phase)
    }

    // --- saved cooks ---

    private fun finishedBrisket(startOffsetMin: Double = 0.0): Pair<List<HistoryPoint>, CookStatus> {
        val end = Brisket.timeTo(97.0)
        val core = series(0.0, end, Brisket::core).map { it.copy(timeMs = it.timeMs + (startOffsetMin * 60_000).toLong()) }
        val ambient = series(0.0, end) { Brisket.SMOKER }.map { it.copy(timeMs = it.timeMs + (startOffsetMin * 60_000).toLong()) }
        val status = CookAnalyzer.analyze(core, emptyList(), ambient, 95.0)
        return core to status
    }

    @Test fun onlyCookSeenFromTheStartAfterSavingWasTurnedOnAreKept() {
        val (_, status) = finishedBrisket()
        assertTrue(CookLog(sinceMs = t0).eligible(status))
        // Under way before saving was turned on (this weekend's cook): never saved.
        assertFalse(CookLog(sinceMs = t0 + 60_000).eligible(status))
        // A probe moved into meat that was already cooking starts warm.
        assertFalse(CookLog(sinceMs = 0).eligible(status.copy(startedCold = false)))
        // Too short to be a cook.
        assertFalse(CookLog(sinceMs = 0).eligible(status.copy(lastMs = status.startMs + 30 * 60_000)))
    }

    @Test fun savedCooksRoundTripAndDeduplicate() {
        val (core, status) = finishedBrisket()
        val ambient = series(0.0, Brisket.timeTo(97.0)) { Brisket.SMOKER }
        val record = CookLog.record(0x1000EC49, 2, core, emptyList(), ambient, status, 95.0)
        assertTrue(record.samples.size in 300..700)
        assertTrue(record.samples.first().surfaceC.isNaN())
        assertEquals(Brisket.SMOKER, record.smokerAvgC!!, 0.01)

        val log = CookLog(sinceMs = 0)
        assertTrue(log.add(record))
        assertFalse(log.add(record))
        val bytes = ByteArrayOutputStream().also { log.write(DataOutputStream(it)) }.toByteArray()
        val back = CookLog().apply { read(DataInputStream(ByteArrayInputStream(bytes))) }
        assertEquals(1, back.records.size)
        val r = back.records[0]
        assertEquals(record.copy(samples = emptyList()), r.copy(samples = emptyList()))
        assertEquals(record.samples.size, r.samples.size)
        assertEquals(record.samples[10].coreC, r.samples[10].coreC, 0f)
        assertTrue(abs(r.stallMs!! / 60_000.0 - 240.0) < 30)

        back.delete(r.id)
        assertTrue(back.records.isEmpty())
        assertTrue(back.dirty)
    }

    @Test fun keepsTheNewestCooks() {
        val log = CookLog(sinceMs = 0, maxRecords = 2)
        listOf(0.0, 3000.0, 6000.0).forEach { offset ->
            val (core, status) = finishedBrisket(offset)
            log.add(CookLog.record(1, 1, core, emptyList(), emptyList(), status, null))
        }
        assertEquals(listOf(at(6000.0), at(3000.0)), log.records.map { it.startMs })
    }
}
