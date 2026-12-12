package dev.kirk.bbqwatch.data

import dev.kirk.bbqwatch.protocol.CombustionParser
import dev.kirk.bbqwatch.ui.ChartAxis
import dev.kirk.bbqwatch.ui.ChartScale
import dev.kirk.bbqwatch.ui.GraphRange
import dev.kirk.bbqwatch.ui.graphWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

class HistoryLogTest {

    private val t0 = 1_765_000_000_000L // an arbitrary wall-clock instant

    @Test
    fun `readings are averaged into 30 second buckets`() {
        val log = HistoryLog()
        for (s in 0 until 90) log.add("k", t0 + s * 1000L, if (s < 30) 100.0 else 110.0)
        val points = log.points("k", 0, Long.MAX_VALUE)
        assertEquals(3, points.size) // two committed buckets + the one still filling
        assertEquals(100f, points[0].celsius, 1e-4f)
        assertEquals(110f, points[1].celsius, 1e-4f)
        assertEquals(t0 + 14_500, points[0].timeMs)
    }

    @Test
    fun `points are filtered to the requested window`() {
        val log = HistoryLog()
        for (m in 0..60) log.add("k", t0 + m * 60_000L, m.toDouble())
        val last10 = log.points("k", t0 + 50 * 60_000L, t0 + 60 * 60_000L)
        assertEquals(11, last10.size)
        assertEquals(50f, last10.first().celsius, 1e-4f)
    }

    @Test
    fun `old points are pruned and empty series dropped`() {
        val log = HistoryLog(retentionMs = 3_600_000L)
        for (m in 0..120) log.add("k", t0 + m * 60_000L, 1.0)
        log.prune(t0 + 120 * 60_000L)
        assertTrue(log.points("k", 0, Long.MAX_VALUE).first().timeMs >= t0 + 60 * 60_000L)
        log.prune(t0 + 1_000 * 60_000L)
        assertEquals(1, log.points("k", 0, Long.MAX_VALUE).size) // only the bucket still filling survives
    }

    @Test
    fun `history survives a save and load`() {
        val log = HistoryLog()
        for (m in 0..30) {
            log.add("a", t0 + m * 60_000L, m.toDouble())
            log.add("b", t0 + m * 60_000L, -m.toDouble())
        }
        assertTrue(log.dirty)
        val bytes = ByteArrayOutputStream().also { log.write(DataOutputStream(it)) }.toByteArray()
        assertFalse(log.dirty)
        val loaded = HistoryLog().apply { read(DataInputStream(ByteArrayInputStream(bytes))) }
        // The in-progress bucket isn't saved; everything committed is.
        assertEquals(log.points("a", 0, Long.MAX_VALUE).dropLast(1), loaded.points("a", 0, Long.MAX_VALUE))
        assertEquals(log.points("b", 0, Long.MAX_VALUE).dropLast(1), loaded.points("b", 0, Long.MAX_VALUE))
    }

    @Test
    fun `cook starts after the last long silence`() {
        val log = HistoryLog()
        log.add("k", t0, 20.0)                                   // yesterday's cook
        log.add("k", t0 + 60_000, 20.0)
        val today = t0 + 20 * 3_600_000L
        for (m in 0..300 step 1) log.add("k", today + m * 60_000L, 100.0)
        val start = log.sessionStart(listOf("k"))!!
        assertTrue(start >= today && start < today + 60_000)
        assertNull(log.sessionStart(listOf("missing")))
    }

    @Test
    fun `instant-read probe packets are not graphed`() {
        val log = HistoryLog()
        log.record(CombustionParser.parse(DemoFeed.probe(0x1, 1, 140.0, 140.0, mode = 1))!!, t0)
        assertTrue(log.points(HistoryKeys.probeCore(0x1), 0, Long.MAX_VALUE).isEmpty())
    }

    @Test
    fun `graph windows cover the requested range`() {
        val log = HistoryLog()
        val now = t0 + 10 * 3_600_000L
        DemoFeed.fillHistory(log, now)
        val lines = listOf(GraphLine("LEFT", GraphLine.Role.LEFT, HistoryKeys.gauge("DEMOLEFT01"), null))

        val (from30, to30, data30) = graphWindow(log, lines, GraphRange.THIRTY_MIN, now)
        assertEquals(now - 30 * 60_000L, from30)
        assertEquals(now, to30)
        assertTrue(data30[0].size in 55..62)

        val (fromCook, _, dataCook) = graphWindow(log, lines, GraphRange.COOK, now)
        val expectedStart = now - (DemoFeed.LIVE_START_MIN * 60_000).toLong()
        assertTrue(kotlin.math.abs(fromCook - expectedStart) <= 60_000)
        assertTrue(dataCook[0].size > 350)
    }
}

class ChartScaleTest {
    @Test
    fun `picks a nice step with at most six intervals`() {
        assertEquals(ChartAxis(240.0, 260.0, 5.0), ChartScale.compute(241.3, 259.0))
        assertEquals(ChartAxis(0.0, 300.0, 50.0), ChartScale.compute(38.0, 262.0))
        assertEquals(ChartAxis(225.0, 230.0, 5.0), ChartScale.compute(225.0, 225.0))
        assertEquals(ChartAxis(-200.0, 1000.0, 200.0), ChartScale.compute(-10.0, 999.0))
    }
}
