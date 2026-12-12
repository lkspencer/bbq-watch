package dev.kirk.bbqwatch.trend

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.sin

class TrendTrackerTest {

    private val fPerMinInC = 5.0 / 9.0

    /** Feed 4 readings a second from [fromS] to [toS] seconds. */
    private fun TrendTracker.feed(fromS: Int, toS: Int, valueAt: (Double) -> Double) {
        var ms = fromS * 1000L
        while (ms <= toS * 1000L) {
            add(ms, valueAt(ms / 1000.0))
            ms += 250
        }
    }

    @Test
    fun `no arrow until there is enough history`() {
        val t = TrendTracker.forCore()
        t.feed(0, 20) { 50.0 + it / 60.0 }
        assertEquals(Direction.UNKNOWN, t.trend(20_000).direction)
    }

    @Test
    fun `flat series is steady`() {
        val t = TrendTracker.forCore()
        t.feed(0, 120) { 70.0 }
        val trend = t.trend(120_000)
        assertEquals(Direction.STEADY, trend.direction)
        assertEquals(0.0, trend.ratePerMinuteC!!, 1e-6)
    }

    @Test
    fun `brisket climbing a third of a degree F per minute shows rising`() {
        val t = TrendTracker.forCore()
        t.feed(0, 180) { 60.0 + 0.33 * fPerMinInC * it / 60.0 }
        val trend = t.trend(180_000)
        assertEquals(Direction.RISING, trend.direction)
        assertEquals(0.33 * fPerMinInC, trend.ratePerMinuteC!!, 0.01)
    }

    @Test
    fun `stall drift under the threshold is steady`() {
        val t = TrendTracker.forCore()
        t.feed(0, 180) { 70.0 + 0.05 * fPerMinInC * it / 60.0 }
        assertEquals(Direction.STEADY, t.trend(180_000).direction)
    }

    @Test
    fun `grill dropping 3 F per minute shows falling`() {
        val t = TrendTracker.forAmbient()
        t.feed(0, 120) { 120.0 - 3 * fPerMinInC * it / 60.0 }
        assertEquals(Direction.FALLING, t.trend(120_000).direction)
    }

    @Test
    fun `fire flicker without a real trend stays steady`() {
        val t = TrendTracker.forAmbient()
        // ±2 °C swinging every 20 s around a constant 110 °C.
        t.feed(0, 180) { 110.0 + 2.0 * sin(it * 2 * Math.PI / 20.0) }
        assertEquals(Direction.STEADY, t.trend(180_000).direction)
    }

    @Test
    fun `hysteresis keeps the arrow while the climb merely slows`() {
        val threshold = 0.5
        val t = TrendTracker(thresholdCPerMin = threshold)
        t.feed(0, 180) { 100.0 + 1.0 * it / 60.0 }
        assertEquals(Direction.RISING, t.trend(180_000).direction)
        // Slope eases to 0.35 °C/min: below the 0.5 entry threshold, above the 0.25 exit.
        val base = 100.0 + 3.0
        t.feed(181, 400) { base + 0.35 * (it - 180) / 60.0 }
        assertEquals(Direction.RISING, t.trend(400_000).direction)
        // A tracker that never saw the climb calls the same slope steady.
        val fresh = TrendTracker(thresholdCPerMin = threshold)
        fresh.feed(181, 400) { base + 0.35 * (it - 180) / 60.0 }
        assertEquals(Direction.STEADY, fresh.trend(400_000).direction)
    }

    @Test
    fun `core climbing over 1 F per minute is fast, a normal climb is not`() {
        val quick = TrendTracker.forCore()
        quick.feed(0, 180) { 40.0 + 2.0 * fPerMinInC * it / 60.0 }
        assertEquals(Trend(Direction.RISING, quick.trend(180_000).ratePerMinuteC, fast = true), quick.trend(180_000))

        val normal = TrendTracker.forCore()
        normal.feed(0, 180) { 40.0 + 0.5 * fPerMinInC * it / 60.0 }
        assertEquals(Direction.RISING, normal.trend(180_000).direction)
        assertEquals(false, normal.trend(180_000).fast)
    }

    @Test
    fun `grill crashing 5 F per minute is a fast fall`() {
        val t = TrendTracker.forAmbient()
        t.feed(0, 120) { 120.0 - 5 * fPerMinInC * it / 60.0 }
        val trend = t.trend(120_000)
        assertEquals(Direction.FALLING, trend.direction)
        assertEquals(true, trend.fast)
    }

    @Test
    fun `fast has hysteresis too`() {
        val t = TrendTracker(thresholdCPerMin = 0.5, fastThresholdCPerMin = 2.0)
        t.feed(0, 180) { 100.0 + 2.5 * it / 60.0 }
        assertEquals(true, t.trend(180_000).fast)
        // Eases to 1.7 °C/min: under 2.0 to switch on, over 1.5 to switch off -> stays fast.
        val base = 100.0 + 7.5
        t.feed(181, 400) { base + 1.7 * (it - 180) / 60.0 }
        assertEquals(true, t.trend(400_000).fast)
        // Down to 1.0 °C/min: still rising, no longer fast.
        val base2 = base + 1.7 * 220 / 60.0
        t.feed(401, 620) { base2 + 1.0 * (it - 400) / 60.0 }
        val trend = t.trend(620_000)
        assertEquals(Direction.RISING, trend.direction)
        assertEquals(false, trend.fast)
    }

    @Test
    fun `old momentum is dropped after a signal gap`() {
        val t = TrendTracker.forCore()
        t.feed(0, 180) { 60.0 + it / 60.0 }
        assertEquals(Direction.RISING, t.trend(180_000).direction)
        // Nothing heard for three minutes: unknown, and a single new reading doesn't revive it.
        assertEquals(Direction.UNKNOWN, t.trend(360_000).direction)
        t.add(360_000, 65.0)
        assertEquals(Direction.UNKNOWN, t.trend(360_000).direction)
    }

    @Test
    fun `sparse background readings still show momentum`() {
        // Low-power batched scanning: a smoker gauge heard only every 5–40 s.
        val t = TrendTracker.forAmbient()
        val gaps = listOf(5, 12, 40, 7, 25, 9, 33, 15, 6, 28, 11, 20)
        var s = 0
        repeat(3) { gaps.forEach { g -> s += g; t.add(s * 1000L, 120.0 - s / 60.0 * 1.5) } } // −1.5 °C/min
        assertEquals(Direction.FALLING, t.trend(s * 1000L).direction)
        // A lull of 90 s doesn't drop the arrow.
        assertEquals(Direction.FALLING, t.trend(s * 1000L + 90_000).direction)
    }

    @Test
    fun `a late out-of-order reading is ignored, not a reset`() {
        val t = TrendTracker.forCore()
        t.feed(0, 180) { 60.0 + it / 60.0 }
        t.add(170_000, 10.0) // older than the last sample: dropped
        val trend = t.trend(180_000)
        assertEquals(Direction.RISING, trend.direction)
        assertEquals(1.0, trend.ratePerMinuteC!!, 0.05)
    }
}
