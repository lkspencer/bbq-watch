package dev.kirk.bbqwatch.data

import dev.kirk.bbqwatch.protocol.CombustionParser
import dev.kirk.bbqwatch.trend.Direction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssignmentsTest {

    @Test
    fun `first gauge heard is left, second right, third waits`() {
        val a = Assignments().withGaugeSeen("AAA").withGaugeSeen("BBB").withGaugeSeen("CCC").withGaugeSeen("AAA")
        assertEquals("AAA", a.leftGauge)
        assertEquals("BBB", a.rightGauge)
        assertNull(a.sideOf("CCC"))
    }

    @Test
    fun `probes land on the page matching their number, whatever order they are heard in`() {
        val a = Assignments()
            .withProbeSeen(0x30, onAirId = 3)
            .withProbeSeen(0x10, onAirId = 1)
            .withProbeSeen(0x40, onAirId = 4)
            .withProbeSeen(0x20, onAirId = 2)
        assertEquals(listOf<Long?>(0x10, 0x20, 0x30, 0x40), a.probeSlots)
    }

    @Test
    fun `renumbering a probe in the Combustion app moves it on the watch`() {
        val a = Assignments().withProbeSeen(0x30, onAirId = 3).withProbeSeen(0x30, onAirId = 2)
        assertEquals(2, a.slotOf(0x30))
        assertNull(a.probeSlots[2])
    }

    @Test
    fun `number clashes go to the lower serial and numbers past 4 get no page`() {
        val a = Assignments()
            .withProbeSeen(0x99, onAirId = 1)
            .withProbeSeen(0x11, onAirId = 1)
            .withProbeSeen(0x55, onAirId = 6)
        assertEquals(1, a.slotOf(0x11))
        assertNull(a.slotOf(0x99))
        assertNull(a.slotOf(0x55))
    }

    @Test
    fun `manual placement wins, can hide a probe, and can be undone`() {
        val auto = Assignments().withProbeSeen(0x1, onAirId = 1).withProbeSeen(0x2, onAirId = 2)
        val moved = auto.withProbeOverride(0x2, 1)
        assertEquals(1, moved.slotOf(0x2))
        assertNull(moved.slotOf(0x1)) // its number's page is taken by the manual placement
        assertTrue(moved.isManual(0x2))

        val hidden = auto.withProbeOverride(0x2, Assignments.OFF)
        assertNull(hidden.slotOf(0x2))
        assertEquals(1, hidden.slotOf(0x1))

        assertEquals(auto.probeSlots, moved.withProbeOverride(0x2, null).probeSlots)
    }

    @Test
    fun `two manual placements cannot share a page`() {
        val a = Assignments()
            .withProbeSeen(0x1, onAirId = 1).withProbeSeen(0x2, onAirId = 2)
            .withProbeOverride(0x1, 3)
            .withProbeOverride(0x2, 3)
        assertEquals(3, a.slotOf(0x2))
        assertEquals(1, a.slotOf(0x1)) // back to following its number
    }

    @Test
    fun `probe maps survive the preferences round trip`() {
        val map = mapOf(0x1000EBBEL to 3, 0xF0000001L to 1)
        assertEquals(map, BbqRepository.decodeProbeMap(BbqRepository.encodeProbeMap(map)))
        assertEquals(emptyMap<Long, Int>(), BbqRepository.decodeProbeMap(null))
        assertEquals(mapOf(0x1L to 2), BbqRepository.decodeProbeMap("00000001=2,garbage,=,ZZ=1"))
    }

    @Test
    fun `gauge reassignment swaps sides`() {
        val a = Assignments(leftGauge = "L", rightGauge = "R")
        assertEquals(Assignments(leftGauge = "R", rightGauge = "L"), a.swappedGauges())
        assertEquals(Assignments(leftGauge = "R", rightGauge = "L"), a.withGauge("L", GaugeSide.RIGHT))
        assertEquals(Assignments(leftGauge = null, rightGauge = "R"), a.withGauge("L", null))
        assertEquals(Assignments(leftGauge = "N", rightGauge = "R"), a.withGauge("N", GaugeSide.LEFT))
    }
}

class BbqModelTest {

    private fun BbqModel.feedDemo(fromMs: Long, toMs: Long) {
        var t = fromMs
        while (t <= toMs) {
            DemoFeed.packets(t).forEach { ingest(CombustionParser.parse(it)!!, t) }
            t += 1_000
        }
    }

    @Test
    fun `demo cook lands in the right places with arrows`() {
        val model = BbqModel()
        model.feedDemo(0, 180_000)
        val snap = model.snapshot(180_000)

        assertEquals("DEMOLEFT01", snap.left?.serial)
        assertEquals("DEMORIGHT2", snap.right?.serial)
        assertEquals(Direction.RISING, snap.left!!.temp.trend.direction)
        assertTrue(snap.left.temp.trend.fast)
        assertEquals(Direction.FALLING, snap.right!!.temp.trend.direction)
        assertFalse(snap.right.temp.trend.fast)

        val probes = snap.probes.map { assertNotNull(it); it!! }
        assertEquals(listOf(0xDE000001L, 0xDE000002L, 0xDE000003L, 0xDE000004L), probes.map { it.serial })
        assertEquals(Direction.RISING, probes[0].core.trend.direction)
        assertEquals(Direction.STEADY, probes[1].core.trend.direction) // in the stall
        assertEquals(Direction.FALLING, probes[2].ambient.trend.direction)
        assertTrue(probes[2].core.trend.fast) // hot-and-fast chicken
        assertFalse(probes[0].core.trend.fast)
        assertEquals(Direction.FALLING, probes[3].core.trend.direction) // resting
        val minute = DemoFeed.LIVE_START_MIN + 3
        assertEquals(DemoFeed.leftGrillF(minute), TempUnit.FAHRENHEIT.fromCelsius(snap.left.temp.celsius!!), 0.5)
    }

    @Test
    fun `silent devices go stale, then disappear, but keep their slot`() {
        val model = BbqModel()
        model.feedDemo(0, 60_000)

        val stale = model.snapshot(60_000 + STALE_AFTER_MS + 1)
        assertTrue(stale.left!!.temp.stale)
        assertEquals(Direction.UNKNOWN, stale.left.temp.trend.direction)

        val lost = model.snapshot(60_000 + LOST_AFTER_MS + 1)
        assertNull(lost.left)
        assertEquals("DEMOLEFT01", lost.assignments.leftGauge)
        assertEquals(0xDE000001L, lost.assignments.probeSlots[0])
    }

    @Test
    fun `ingest reports assignment changes only when something new is placed`() {
        val model = BbqModel()
        val packet = CombustionParser.parse(DemoFeed.gauge("G1", 100.0))!!
        assertTrue(model.ingest(packet, 0))
        assertEquals(false, model.ingest(packet, 1_000))
    }
}

class UnitsTest {
    @Test
    fun `formats temperatures and rates`() {
        assertEquals("225°", TempUnit.FAHRENHEIT.format((225.0 - 32) * 5 / 9))
        assertEquals("107°", TempUnit.CELSIUS.format(107.2))
        assertEquals("--", TempUnit.FAHRENHEIT.format(null))
        assertEquals("+1.8°/min", TempUnit.FAHRENHEIT.formatRate(1.0))
        assertEquals("−0.5°/min", TempUnit.CELSIUS.formatRate(-0.5))
        assertEquals("0.0°/min", TempUnit.FAHRENHEIT.formatRate(0.01))
        assertNull(TempUnit.FAHRENHEIT.formatRate(null))
    }
}
