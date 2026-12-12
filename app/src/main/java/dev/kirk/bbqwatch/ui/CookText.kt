package dev.kirk.bbqwatch.ui

import androidx.compose.ui.graphics.Color
import dev.kirk.bbqwatch.data.CookPhase
import dev.kirk.bbqwatch.data.CookStatus
import dev.kirk.bbqwatch.data.TempUnit
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** "2h 10m", "35m". */
fun duration(ms: Long): String {
    val m = (ms / 60_000).coerceAtLeast(0)
    return if (m < 60) "${m}m" else "${m / 60}h ${m % 60}m"
}

/** "9:30 PM" or "21:30". Estimates are rounded to 5 minutes: they aren't better than that. */
fun clockTime(ms: Long, is24h: Boolean, roundToFive: Boolean = false): String {
    val five = 5 * 60_000L
    val t = if (roundToFive) (ms + five / 2) / five * five else ms
    val pattern = if (is24h) "H:mm" else "h:mm a"
    return DateTimeFormatter.ofPattern(pattern).format(Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()))
}

/** "Dec 14" */
fun dayLabel(ms: Long): String =
    DateTimeFormatter.ofPattern("MMM d").format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

/**
 * The probe page's cook line, or null when there's nothing useful to say:
 * "Stall zone ~2:15 PM", "In the stall zone", "Stalled 2h 10m",
 * "Stall breaking · 2h 40m", "203° ~9:30 PM", "Done at 8:55 PM".
 */
fun cookLine(cook: CookStatus, unit: TempUnit, nowWallMs: Long, is24h: Boolean): Pair<String, Color>? = when (cook.phase) {
    CookPhase.STALL -> {
        val since = duration(nowWallMs - (cook.stallStartMs ?: nowWallMs)) + if (cook.stallStartKnown) "" else "+"
        val wrapped = if (cook.wrappedAtMs != null) " · wrapped" else ""
        (if (cook.stallBreaking) "Stall breaking · $since" else "Stalled $since$wrapped") to BbqColors.Accent
    }
    CookPhase.DONE -> cook.doneAtMs?.let { "Done at ${clockTime(it, is24h)}" to BbqColors.Done }
    CookPhase.WARMING, CookPhase.PUSH -> when {
        cook.etaMs != null && cook.etaIsStallZone ->
            "Stall zone ~${clockTime(cook.etaMs, is24h, roundToFive = true)}" to BbqColors.Accent
        cook.etaMs != null ->
            "${unit.format(cook.etaTempC)} ~${clockTime(cook.etaMs, is24h, roundToFive = true)}" to BbqColors.Accent
        cook.inStallZone -> "In the stall zone" to BbqColors.Accent
        else -> null
    }
}
