package dev.kirk.bbqwatch.trend

enum class Direction { RISING, FALLING, STEADY, UNKNOWN }

/**
 * [ratePerMinuteC] is the least-squares slope in °C per minute, null until
 * there's enough history. [fast] marks a rapid rise or fall (double arrow).
 */
data class Trend(val direction: Direction, val ratePerMinuteC: Double?, val fast: Boolean = false) {
    companion object {
        val UNKNOWN = Trend(Direction.UNKNOWN, null)
    }
}

/**
 * Momentum of one temperature series.
 *
 * Readings arrive several times a second (the probe itself plus every MeatNet
 * node repeating it), so they're averaged into [bucketMs] buckets first. The
 * trend is the least-squares slope over the last [windowMs] of buckets, which
 * smooths fire flare-ups and the 0.05–0.1 °C quantisation steps.
 *
 * Direction uses hysteresis: it takes a slope of [thresholdCPerMin] to start
 * showing an arrow, and the slope has to fall below half of that before it
 * goes back to steady, so the arrow doesn't flicker around the threshold.
 * "Fast" works the same way: on at [fastThresholdCPerMin], off below 3/4 of it.
 */
class TrendTracker(
    private val thresholdCPerMin: Double,
    private val fastThresholdCPerMin: Double = thresholdCPerMin * 6,
    private val windowMs: Long = 3 * 60_000L,
    private val minSpanMs: Long = 45_000L,
    private val bucketMs: Long = 5_000L,
    private val staleMs: Long = 2 * 60_000L,
) {
    private data class Point(val timeMs: Long, val valueC: Double)

    private val points = ArrayDeque<Point>()
    private var bucketStart = -1L
    private var bucketTimeSum = 0.0
    private var bucketSum = 0.0
    private var bucketCount = 0
    private var lastSampleMs = -1L
    private var direction = Direction.UNKNOWN
    private var fast = false

    fun add(timeMs: Long, valueC: Double) {
        // Out of order (a late batch from the radio, or a slower MeatNet repeat): drop it.
        // elapsedRealtime never goes backwards, so this isn't a clock change.
        if (lastSampleMs >= 0 && timeMs < lastSampleMs) return
        if (lastSampleMs >= 0 && timeMs - lastSampleMs > staleMs) reset() // gap: old momentum is meaningless
        lastSampleMs = timeMs

        if (bucketCount > 0 && timeMs - bucketStart >= bucketMs) flushBucket()
        if (bucketCount == 0) bucketStart = timeMs
        bucketTimeSum += timeMs.toDouble()
        bucketSum += valueC
        bucketCount++

        while (points.isNotEmpty() && timeMs - points.first().timeMs > windowMs) points.removeFirst()
    }

    fun trend(nowMs: Long): Trend {
        if (lastSampleMs < 0 || nowMs - lastSampleMs > staleMs) {
            direction = Direction.UNKNOWN
            fast = false
            return Trend.UNKNOWN
        }
        val window = points.filter { nowMs - it.timeMs <= windowMs }
        if (window.size < 4 || window.last().timeMs - window.first().timeMs < minSpanMs) {
            direction = Direction.UNKNOWN
            fast = false
            return Trend.UNKNOWN
        }

        val slope = slopePerMinute(window)
        direction = when (direction) {
            Direction.RISING -> if (slope >= thresholdCPerMin / 2) Direction.RISING else classify(slope)
            Direction.FALLING -> if (slope <= -thresholdCPerMin / 2) Direction.FALLING else classify(slope)
            else -> classify(slope)
        }
        val speed = kotlin.math.abs(slope)
        fast = when (direction) {
            Direction.RISING, Direction.FALLING ->
                if (fast) speed >= fastThresholdCPerMin * 0.75 else speed >= fastThresholdCPerMin
            else -> false
        }
        return Trend(direction, slope, fast)
    }

    private fun classify(slope: Double) = when {
        slope >= thresholdCPerMin -> Direction.RISING
        slope <= -thresholdCPerMin -> Direction.FALLING
        else -> Direction.STEADY
    }

    private fun slopePerMinute(window: List<Point>): Double {
        val t0 = window.first().timeMs
        val xs = window.map { (it.timeMs - t0) / 60_000.0 }
        val ys = window.map { it.valueC }
        val mx = xs.average()
        val my = ys.average()
        var num = 0.0
        var den = 0.0
        for (i in xs.indices) {
            num += (xs[i] - mx) * (ys[i] - my)
            den += (xs[i] - mx) * (xs[i] - mx)
        }
        return if (den == 0.0) 0.0 else num / den
    }

    private fun flushBucket() {
        points.addLast(Point((bucketTimeSum / bucketCount).toLong(), bucketSum / bucketCount))
        bucketTimeSum = 0.0
        bucketSum = 0.0
        bucketCount = 0
    }

    private fun reset() {
        points.clear()
        bucketTimeSum = 0.0
        bucketSum = 0.0
        bucketCount = 0
        direction = Direction.UNKNOWN
        fast = false
    }

    companion object {
        private const val F_PER_C = 9.0 / 5.0

        /**
         * Food core changes slowly: 0.15 °F/min separates a real climb from the
         * stall; 1 °F/min is fast (hot-and-fast chicken, or a probe just inserted).
         */
        fun forCore() = TrendTracker(thresholdCPerMin = 0.15 / F_PER_C, fastThresholdCPerMin = 1.0 / F_PER_C)

        /**
         * Cooker air swings with the fire: 0.5 °F/min sustained counts as moving;
         * 3 °F/min is fast (fire taking off, or the lid open / fire dying).
         */
        fun forAmbient() = TrendTracker(thresholdCPerMin = 0.5 / F_PER_C, fastThresholdCPerMin = 3.0 / F_PER_C)
    }
}
