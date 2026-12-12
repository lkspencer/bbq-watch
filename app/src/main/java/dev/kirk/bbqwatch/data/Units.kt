package dev.kirk.bbqwatch.data

import dev.kirk.bbqwatch.trend.Direction
import dev.kirk.bbqwatch.trend.Trend
import kotlin.math.abs
import kotlin.math.roundToInt

enum class TempUnit(val symbol: String) {
    FAHRENHEIT("°F"),
    CELSIUS("°C");

    fun fromCelsius(c: Double): Double = if (this == FAHRENHEIT) c * 9.0 / 5.0 + 32.0 else c

    fun toCelsius(v: Double): Double = if (this == FAHRENHEIT) (v - 32.0) * 5.0 / 9.0 else v

    /** Converts a temperature *difference* (e.g. a rate), which has no offset. */
    fun deltaFromCelsius(c: Double): Double = if (this == FAHRENHEIT) c * 9.0 / 5.0 else c

    /** "225°", or "--" when there's no reading. */
    fun format(celsius: Double?): String =
        celsius?.let { "${fromCelsius(it).roundToInt()}°" } ?: "--"

    /** "+1.2°/min"; null when there's no rate yet. */
    fun formatRate(ratePerMinuteC: Double?): String? {
        val rate = ratePerMinuteC?.let(::deltaFromCelsius) ?: return null
        val shown = (rate * 10).roundToInt() / 10.0
        if (shown == 0.0) return "0.0°/min"
        val sign = if (shown > 0) "+" else "−"
        return "$sign${"%.1f".format(abs(shown))}°/min"
    }
}

/** Plain-text arrow for complications, where we can't draw our own; doubled when fast. */
fun Trend.arrowText(): String {
    val one = when (direction) {
        Direction.RISING -> "↑"
        Direction.FALLING -> "↓"
        Direction.STEADY -> "→"
        Direction.UNKNOWN -> ""
    }
    return if (fast) one + one else one
}
