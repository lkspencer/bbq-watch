package dev.kirk.bbqwatch.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.Text
import dev.kirk.bbqwatch.data.AlarmKind
import dev.kirk.bbqwatch.data.Reading
import dev.kirk.bbqwatch.data.TempUnit
import dev.kirk.bbqwatch.trend.Direction

/**
 * Up / down / flat arrow for a reading's momentum; a double arrowhead when
 * it's changing fast. Draws nothing while there's too little history.
 */
@Composable
fun TrendArrow(direction: Direction, size: Dp, modifier: Modifier = Modifier, fast: Boolean = false) {
    val color = when (direction) {
        Direction.RISING -> BbqColors.Rising
        Direction.FALLING -> BbqColors.Falling
        Direction.STEADY -> BbqColors.Steady
        Direction.UNKNOWN -> Color.Transparent
    }
    val description = when (direction) {
        Direction.RISING -> if (fast) "rising fast" else "rising"
        Direction.FALLING -> if (fast) "falling fast" else "falling"
        Direction.STEADY -> "steady"
        Direction.UNKNOWN -> ""
    }
    Canvas(modifier.size(size).semantics { contentDescription = description }) {
        if (direction == Direction.UNKNOWN) return@Canvas
        // Drawn pointing right, then rotated: up = -90°, down = +90°.
        val degrees = when (direction) {
            Direction.RISING -> -90f
            Direction.FALLING -> 90f
            else -> 0f
        }
        val w = this.size.width
        val midY = w / 2
        fun head(tipX: Float, depth: Float, halfWidth: Float) = Path().apply {
            moveTo(tipX, midY)
            lineTo(tipX - depth, midY - halfWidth)
            lineTo(tipX - depth, midY + halfWidth)
            close()
        }
        rotate(degrees) {
            if (fast && direction != Direction.STEADY) {
                // Two stacked heads on a short shaft: reads as "⇈" at a glance.
                drawLine(color, Offset(w * 0.06f, midY), Offset(w * 0.40f, midY), w * 0.16f, StrokeCap.Round)
                drawPath(head(w * 0.66f, w * 0.34f, w * 0.38f), color)
                drawPath(head(w * 1.0f, w * 0.34f, w * 0.38f), color)
            } else {
                drawLine(color, Offset(w * 0.12f, midY), Offset(w * 0.72f, midY), w * 0.16f, StrokeCap.Round)
                drawPath(head(w * 0.95f, w * 0.43f, w * 0.36f), color)
            }
        }
    }
}

/** "225°" with its arrow beside it, and the rate underneath. */
@Composable
fun ReadingBlock(
    label: String,
    reading: Reading,
    unit: TempUnit,
    modifier: Modifier = Modifier,
    tempSize: TextUnit = 34.sp,
    arrowSize: Dp = 18.dp,
    footer: String? = null,
    footerColor: Color = BbqColors.Muted,
    /** "Lo 225 · Hi 275" under the rate; " " keeps a row free so neighbours line up. */
    alarmLine: String? = null,
    /** The alarm going off on this reading, if any: colours the value red (high) or blue (low). */
    alarm: AlarmKind? = null,
) {
    val valueColor = when {
        reading.celsius == null -> BbqColors.Muted
        alarm != null -> alarm.color
        reading.stale -> BbqColors.Stale
        else -> Color.White
    }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            label,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            color = BbqColors.Label,
            letterSpacing = 1.sp,
            maxLines = 1,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                unit.format(reading.celsius),
                fontSize = tempSize,
                fontWeight = FontWeight.SemiBold,
                color = valueColor,
                maxLines = 1,
                softWrap = false,
            )
            TrendArrow(
                if (reading.stale) Direction.UNKNOWN else reading.trend.direction,
                arrowSize,
                fast = reading.trend.fast,
            )
        }
        val rate = if (reading.stale) null else unit.formatRate(reading.trend.ratePerMinuteC)
        Text(
            rate ?: " ",
            fontSize = 11.sp,
            color = BbqColors.Muted,
            maxLines = 1,
        )
        if (alarmLine != null) {
            Text(
                alarmLine,
                fontSize = 10.sp,
                color = alarm?.color ?: BbqColors.Muted,
                maxLines = 1,
                softWrap = false,
            )
        }
        if (footer != null) {
            Text(
                footer,
                fontSize = 11.sp,
                color = footerColor,
                textAlign = TextAlign.Center,
                maxLines = 2,
            )
        }
    }
}

/** Two readings side by side with a hairline between, the layout every page shares. */
@Composable
fun SideBySide(
    title: String,
    left: @Composable (Modifier) -> Unit,
    right: @Composable (Modifier) -> Unit,
    status: String?,
    statusColor: Color = BbqColors.Muted,
) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            title,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            color = BbqColors.Accent,
            letterSpacing = 1.sp,
        )
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            left(Modifier.weight(1f))
            Box(
                Modifier
                    .width(1.dp)
                    .height(56.dp)
                    .padding(vertical = 4.dp),
            ) {
                Canvas(Modifier.fillMaxHeight().width(1.dp)) {
                    drawLine(BbqColors.Divider, Offset(0f, 0f), Offset(0f, size.height), 1.dp.toPx())
                }
            }
            right(Modifier.weight(1f))
        }
        Spacer(Modifier.height(4.dp))
        Text(
            status ?: " ",
            fontSize = 12.sp,
            color = statusColor,
            textAlign = TextAlign.Center,
            maxLines = 2,
            modifier = Modifier.padding(horizontal = 18.dp),
        )
    }
}

/** "now", "45 s", "3 min", "2 h". */
fun ago(ms: Long): String = when {
    ms < 5_000 -> "now"
    ms < 60_000 -> "${ms / 1000} s"
    ms < 3_600_000 -> "${ms / 60_000} min"
    else -> "${ms / 3_600_000} h"
}
