package dev.kirk.bbqwatch.data

import dev.kirk.bbqwatch.protocol.CombustionParser
import dev.kirk.bbqwatch.trend.Direction
import dev.kirk.bbqwatch.trend.Trend
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlarmsTest {

    private fun f(f: Double) = TempUnit.FAHRENHEIT.toCelsius(f)

    private fun reading(fahrenheit: Double, direction: Direction, stale: Boolean = false) =
        Reading(f(fahrenheit), Trend(direction, 0.0), stale)

    private val leftHigh = AlarmKey(AlarmTarget.LEFT_GRILL, AlarmKind.HIGH)
    private val leftLow = AlarmKey(AlarmTarget.LEFT_GRILL, AlarmKind.LOW)

    /** A snapshot with only the left gauge, at [fahrenheit] heading [direction]. */
    private fun leftAt(fahrenheit: Double, direction: Direction, nowMs: Long = 0L) = BbqSnapshot.EMPTY.copy(
        left = GaugeView("L", reading(fahrenheit, direction), true, false, false, nowMs),
        nowMs = nowMs,
    )

    // --- when a limit trips ---

    @Test
    fun highNeedsToBeOverAndRising() {
        val limit = f(275.0)
        assertTrue(AlarmKind.HIGH.trips(reading(280.0, Direction.RISING), limit))
        assertFalse("over but coming down", AlarmKind.HIGH.trips(reading(280.0, Direction.FALLING), limit))
        assertFalse("over but flat", AlarmKind.HIGH.trips(reading(280.0, Direction.STEADY), limit))
        assertFalse("not enough history for an arrow", AlarmKind.HIGH.trips(reading(280.0, Direction.UNKNOWN), limit))
        assertFalse("rising but under", AlarmKind.HIGH.trips(reading(270.0, Direction.RISING), limit))
        assertFalse("stale", AlarmKind.HIGH.trips(reading(280.0, Direction.RISING, stale = true), limit))
        assertFalse("no reading", AlarmKind.HIGH.trips(null, limit))
    }

    @Test
    fun lowNeedsToBeUnderAndFalling() {
        val limit = f(225.0)
        assertTrue(AlarmKind.LOW.trips(reading(220.0, Direction.FALLING), limit))
        assertFalse("under but recovering", AlarmKind.LOW.trips(reading(220.0, Direction.RISING), limit))
        assertFalse("under but flat", AlarmKind.LOW.trips(reading(220.0, Direction.STEADY), limit))
        assertFalse("falling but still over", AlarmKind.LOW.trips(reading(230.0, Direction.FALLING), limit))
    }

    // --- done temps (probe cores) ---

    private val probe2Done = AlarmKey(AlarmTarget.PROBE2_CORE, AlarmKind.DONE)

    /** A snapshot with probe 2's core at [fahrenheit]. */
    private fun probe2CoreAt(fahrenheit: Double, direction: Direction = Direction.STEADY, stale: Boolean = false, nowMs: Long = 0L) =
        BbqSnapshot.EMPTY.copy(
            probes = listOf(
                null,
                ProbeView(2, "00000002", reading(fahrenheit, direction, stale), reading(250.0, Direction.STEADY, stale),
                    mode = dev.kirk.bbqwatch.protocol.ProbeMode.NORMAL, batteryLow = false, onAirId = 2, lastSeenMs = nowMs),
                null,
                null,
            ),
            nowMs = nowMs,
        )

    @Test
    fun doneGoesOffAtTheTempWhicheverWayTheArrowPoints() {
        val limit = f(203.0)
        assertTrue(AlarmKind.DONE.trips(reading(203.0, Direction.STEADY), limit))
        assertTrue("a slow finish has no rising arrow", AlarmKind.DONE.trips(reading(204.0, Direction.UNKNOWN), limit))
        assertFalse(AlarmKind.DONE.trips(reading(202.0, Direction.RISING), limit))
        assertFalse("not yet on a stale reading", AlarmKind.DONE.trips(reading(204.0, Direction.RISING, stale = true), limit))
        assertTrue("held while the probe is quiet", AlarmKind.DONE.trips(reading(204.0, Direction.RISING, stale = true), limit, wasActive = true))
        assertTrue("a degree of wobble doesn't re-arm", AlarmKind.DONE.trips(reading(201.0, Direction.FALLING), limit, wasActive = true))
        assertFalse("5 °F below re-arms", AlarmKind.DONE.trips(reading(197.0, Direction.FALLING), limit, wasActive = true))
    }

    @Test
    fun okQuietsADoneAlarmUntilTheProbeGoesIntoTheNextBrisket() {
        val engine = AlarmEngine()
        val settings = AlarmSettings().with(probe2Done, f(203.0))
        assertFalse(engine.evaluate(probe2CoreAt(200.0, nowMs = 0), settings, 0))
        assertTrue(engine.evaluate(probe2CoreAt(203.0, nowMs = 1_000), settings, 1_000))
        engine.snooze(2_000)
        // Resting with the probe in for an hour: quiet the whole time, even after 10 minutes.
        for (t in 60_000L..3_600_000L step 60_000L) {
            assertFalse(engine.evaluate(probe2CoreAt(205.0, nowMs = t), settings, t))
        }
        assertTrue(engine.active.single().snoozed)
        // Moved into the next brisket at 165 °F: re-arms...
        assertFalse(engine.evaluate(probe2CoreAt(165.0, nowMs = 3_700_000), settings, 3_700_000))
        assertTrue(engine.active.isEmpty())
        // ...and goes off again when that one is done.
        assertTrue(engine.evaluate(probe2CoreAt(203.0, nowMs = 9_000_000), settings, 9_000_000))
    }

    @Test
    fun doneSettings() {
        val s = AlarmSettings().with(probe2Done, f(203.0))
        assertEquals(s, AlarmSettings.decode(s.encode()))
        assertEquals("Done 203", s.summary(AlarmTarget.PROBE2_CORE, TempUnit.FAHRENHEIT))
        // A done temp only exists on a core; anything else in storage is dropped.
        assertEquals(AlarmSettings(), AlarmSettings.decode("LEFT_GRILL.DONE=95.0,PROBE1_CORE.HIGH=90.0"))
        assertEquals(203, AlarmEditing.startValue(probe2Done, AlarmSettings(), null, TempUnit.FAHRENHEIT))
        assertEquals(95, AlarmEditing.startValue(probe2Done, AlarmSettings(), null, TempUnit.CELSIUS))
        assertEquals(1, AlarmEditing.step(TempUnit.FAHRENHEIT, AlarmKind.DONE))
        assertNull(AlarmEditing.conflict(probe2Done, 100, s, TempUnit.FAHRENHEIT))
        assertEquals(16, AlarmKey.ALL.size) // 2 smoker sides × 2 + 4 probes × (done + high + low)
    }

    // --- settings ---

    @Test
    fun settingsRoundTrip() {
        val s = AlarmSettings()
            .with(leftHigh, 135.0)
            .with(AlarmKey(AlarmTarget.PROBE3_AMBIENT, AlarmKind.LOW), 93.33333333333333)
        assertEquals(s, AlarmSettings.decode(s.encode()))
        assertEquals(2, s.count)
        assertNull(s.with(leftHigh, null).limit(leftHigh))
    }

    @Test
    fun decodeSkipsJunk() {
        val s = AlarmSettings.decode("LEFT_GRILL.HIGH=135.0,NOPE.HIGH=1,LEFT_GRILL.SIDEWAYS=2,RIGHT_GRILL.LOW=x,,=")
        assertEquals(AlarmSettings(mapOf(leftHigh to 135.0)), s)
        assertEquals(AlarmSettings(), AlarmSettings.decode(null))
    }

    @Test
    fun summary() {
        val s = AlarmSettings().with(leftHigh, f(275.0)).with(leftLow, f(225.0))
        assertEquals("Lo 225 · Hi 275", s.summary(AlarmTarget.LEFT_GRILL, TempUnit.FAHRENHEIT))
        assertEquals("Hi 275", s.with(leftLow, null).summary(AlarmTarget.LEFT_GRILL, TempUnit.FAHRENHEIT))
        assertEquals("Lo 107 · Hi 135", s.summary(AlarmTarget.LEFT_GRILL, TempUnit.CELSIUS))
        assertNull(s.summary(AlarmTarget.RIGHT_GRILL, TempUnit.FAHRENHEIT))
    }

    @Test
    fun startValues() {
        val none = AlarmSettings()
        val rising = reading(251.0, Direction.RISING)
        // New limits start 25° either side of the current temperature, on a 5° step.
        assertEquals(275, AlarmEditing.startValue(leftHigh, none, rising, TempUnit.FAHRENHEIT))
        assertEquals(225, AlarmEditing.startValue(leftLow, none, rising, TempUnit.FAHRENHEIT))
        // Nothing heard: 275 / 225.
        assertEquals(275, AlarmEditing.startValue(leftHigh, none, null, TempUnit.FAHRENHEIT))
        assertEquals(225, AlarmEditing.startValue(leftLow, none, null, TempUnit.FAHRENHEIT))
        // An existing limit starts where it is, and survives the °F→°C→°F round trip.
        val set = none.with(leftLow, f(225.0))
        assertEquals(225, AlarmEditing.startValue(leftLow, set, rising, TempUnit.FAHRENHEIT))
        // A new high never starts below the low.
        val highLow = none.with(leftLow, f(300.0))
        assertEquals(325, AlarmEditing.startValue(leftHigh, highLow, rising, TempUnit.FAHRENHEIT))
        assertEquals("At or above your high (275°)", AlarmEditing.conflict(leftLow, 280, none.with(leftHigh, f(275.0)), TempUnit.FAHRENHEIT))
        assertNull(AlarmEditing.conflict(leftLow, 225, none.with(leftHigh, f(275.0)), TempUnit.FAHRENHEIT))
    }

    // --- engine: when to buzz ---

    @Test
    fun buzzesAtOnceThenEvery30sWhileTripped() {
        val engine = AlarmEngine()
        val s = AlarmSettings().with(leftHigh, f(275.0))
        assertFalse(engine.evaluate(leftAt(270.0, Direction.RISING), s, 0))
        assertTrue(engine.active.isEmpty())

        assertTrue("first trip", engine.evaluate(leftAt(276.0, Direction.RISING), s, 1_000))
        assertEquals(listOf(leftHigh), engine.active.map { it.key })
        assertFalse(engine.evaluate(leftAt(277.0, Direction.RISING), s, 2_000))
        assertFalse(engine.evaluate(leftAt(278.0, Direction.RISING), s, 30_000))
        assertTrue("repeat after 30 s", engine.evaluate(leftAt(279.0, Direction.RISING), s, 31_000))
        assertEquals(1_000L, engine.active.single().sinceMs)
    }

    @Test
    fun clearsWhenItTurnsAroundOrDropsBack() {
        val engine = AlarmEngine()
        val s = AlarmSettings().with(leftHigh, f(275.0))
        assertTrue(engine.evaluate(leftAt(280.0, Direction.RISING), s, 0))
        assertFalse("still over, but heading down now", engine.evaluate(leftAt(280.0, Direction.FALLING), s, 60_000))
        assertTrue(engine.active.isEmpty())
        assertTrue("rising again later", engine.evaluate(leftAt(281.0, Direction.RISING), s, 120_000))
        assertFalse(engine.evaluate(leftAt(270.0, Direction.RISING), s, 180_000))
        assertTrue(engine.active.isEmpty())
    }

    @Test
    fun flickerCantBuzzMoreThanEvery30s() {
        val engine = AlarmEngine()
        val s = AlarmSettings().with(leftHigh, f(275.0))
        assertTrue(engine.evaluate(leftAt(275.5, Direction.RISING), s, 0))
        assertFalse(engine.evaluate(leftAt(274.5, Direction.RISING), s, 5_000))
        assertFalse("back over 10 s later: no second buzz yet", engine.evaluate(leftAt(275.5, Direction.RISING), s, 10_000))
        assertTrue(engine.evaluate(leftAt(275.5, Direction.RISING), s, 30_000))
    }

    @Test
    fun okQuietsFor10MinutesThenRepeatsIfStillGoing() {
        val engine = AlarmEngine()
        val s = AlarmSettings().with(leftHigh, f(275.0))
        assertTrue(engine.evaluate(leftAt(280.0, Direction.RISING), s, 0))
        engine.snooze(5_000)
        assertTrue(engine.active.single().snoozed)
        for (t in 6_000L until 605_000L step 30_000L) {
            assertFalse("quiet at $t", engine.evaluate(leftAt(285.0, Direction.RISING), s, t))
            assertTrue(engine.active.single().snoozed)
        }
        assertTrue("snooze over, still climbing", engine.evaluate(leftAt(300.0, Direction.RISING), s, 605_000))
        assertFalse(engine.active.single().snoozed)
    }

    @Test
    fun changingTheLimitCancelsTheSnooze() {
        val engine = AlarmEngine()
        val s = AlarmSettings().with(leftHigh, f(275.0))
        assertTrue(engine.evaluate(leftAt(280.0, Direction.RISING), s, 0))
        engine.snooze(1_000)
        assertFalse(engine.evaluate(leftAt(282.0, Direction.RISING), s, 40_000))
        val lower = s.with(leftHigh, f(270.0))
        assertTrue(engine.evaluate(leftAt(282.0, Direction.RISING), lower, 41_000))
        assertTrue("turned off", engine.evaluate(leftAt(282.0, Direction.RISING), lower.with(leftHigh, null), 42_000).not())
        assertTrue(engine.active.isEmpty())
    }

    @Test
    fun highAndLowAreIndependent() {
        val engine = AlarmEngine()
        val s = AlarmSettings().with(leftHigh, f(275.0)).with(leftLow, f(225.0))
        assertTrue(engine.evaluate(leftAt(220.0, Direction.FALLING), s, 0))
        assertEquals(listOf(leftLow), engine.active.map { it.key })
        assertFalse(engine.evaluate(leftAt(250.0, Direction.STEADY), s, 60_000))
        assertTrue(engine.active.isEmpty())
    }

    /** Background batches: readings arrive late and out of order; the low alarm still trips on real timing. */
    @Test
    fun batchedOutOfOrderReadings() {
        val model = BbqModel()
        val f2c = { f: Double -> TempUnit.FAHRENHEIT.toCelsius(f) }
        // Left gauge falling 2 °F/min from 200 °F, heard every ~8 s, delivered in 20 s batches, shuffled.
        val heard = (0..30).map { i -> i * 8_000L to 200.0 - i * 8.0 / 60.0 * 2.0 }
        heard.chunked(3).forEach { batch ->
            batch.shuffled(java.util.Random(1)).forEach { (t, f) ->
                model.ingest(CombustionParser.parse(DemoFeed.gauge("LEFTGAUGE1", f2c(f)))!!, t)
            }
        }
        val now = 30 * 8_000L + 15_000L
        val snap = model.snapshot(now)
        assertEquals(Direction.FALLING, snap.left!!.temp.trend.direction)
        val s = AlarmSettings().with(leftLow, f2c(195.0))
        assertTrue(AlarmEngine().evaluate(snap, s, now))
    }

    /** End to end on the demo cook: left grill climbing fast, right grill drifting down, probe 3 ambient follows right. */
    @Test
    fun demoCook() {
        val model = BbqModel()
        var t = 0L
        while (t <= 240_000) {
            DemoFeed.packets(t).forEach { model.ingest(CombustionParser.parse(it)!!, t) }
            t += 1_000
        }
        val snap = model.snapshot(240_000)
        val leftF = TempUnit.FAHRENHEIT.fromCelsius(snap.left!!.temp.celsius!!)
        val rightF = TempUnit.FAHRENHEIT.fromCelsius(snap.right!!.temp.celsius!!)

        val s = AlarmSettings()
            .with(leftHigh, f(leftF - 5)) // over and rising: goes off
            .with(leftLow, f(leftF + 50)) // under, but rising: quiet
            .with(AlarmKey(AlarmTarget.RIGHT_GRILL, AlarmKind.LOW), f(rightF + 5)) // under and falling: goes off
            .with(AlarmKey(AlarmTarget.RIGHT_GRILL, AlarmKind.HIGH), f(rightF - 50)) // over, but falling: quiet
            .with(AlarmKey(AlarmTarget.PROBE3_AMBIENT, AlarmKind.LOW), f(rightF)) // ambient = right − 12, falling
        val engine = AlarmEngine()
        assertTrue(engine.evaluate(snap, s, 240_000))
        assertEquals(
            setOf(leftHigh, AlarmKey(AlarmTarget.RIGHT_GRILL, AlarmKind.LOW), AlarmKey(AlarmTarget.PROBE3_AMBIENT, AlarmKind.LOW)),
            engine.active.map { it.key }.toSet(),
        )
    }
}
