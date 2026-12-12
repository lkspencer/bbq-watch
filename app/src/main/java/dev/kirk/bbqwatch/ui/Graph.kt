package dev.kirk.bbqwatch.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.format.DateFormat
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TimeText
import dev.kirk.bbqwatch.data.BbqRepository
import dev.kirk.bbqwatch.data.BbqSnapshot
import dev.kirk.bbqwatch.data.GraphLine
import dev.kirk.bbqwatch.data.GraphTarget
import dev.kirk.bbqwatch.data.HistoryLog
import dev.kirk.bbqwatch.data.HistoryPoint
import dev.kirk.bbqwatch.data.TempUnit
import dev.kirk.bbqwatch.data.graphLines
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

enum class GraphRange(val label: String, val spanMs: Long?) {
    THIRTY_MIN("30 MIN", 30 * 60_000L),
    TWO_HOURS("2 H", 2 * 3_600_000L),
    COOK("COOK", null),
}

/** Y axis in display units: gridlines every [step] from [lo] to [hi]. */
data class ChartAxis(val lo: Double, val hi: Double, val step: Double)

object ChartScale {
    private val STEPS = doubleArrayOf(5.0, 10.0, 20.0, 25.0, 50.0, 100.0, 200.0)
    private const val MAX_INTERVALS = 6

    /** Smallest "nice" step that covers [min]..[max] in at most six gridline intervals. */
    fun compute(min: Double, max: Double): ChartAxis {
        val lo0 = minOf(min, max)
        val hi0 = maxOf(min, max)
        for (step in STEPS) {
            val lo = floor(lo0 / step) * step
            var hi = ceil(hi0 / step) * step
            if (hi <= lo) hi = lo + step
            if ((hi - lo) / step <= MAX_INTERVALS) return ChartAxis(lo, hi, step)
        }
        val step = STEPS.last()
        return ChartAxis(floor(lo0 / step) * step, maxOf(ceil(hi0 / step) * step, floor(lo0 / step) * step + step), step)
    }
}

/** Points further apart than this are drawn as a break in the line (signal lost). */
private const val LINE_GAP_MS = 2 * 60_000L

/** The cook range never shows less than half an hour, so a fresh cook isn't stretched across the screen. */
private const val MIN_COOK_SPAN_MS = 30 * 60_000L

fun lineColor(role: GraphLine.Role): Color = when (role) {
    GraphLine.Role.LEFT -> Color(0xFFFFB74D)
    GraphLine.Role.RIGHT -> Color(0xFF4DD0E1)
    GraphLine.Role.CORE -> Color(0xFFFF8A65)
    GraphLine.Role.SURFACE -> Color(0xFFCE93D8)
    GraphLine.Role.AMBIENT -> Color(0xFF90A4AE)
}

/** Time window and data for [range]; the cook range runs from the start of the current session. */
fun graphWindow(
    log: HistoryLog,
    lines: List<GraphLine>,
    range: GraphRange,
    nowWallMs: Long,
): Triple<Long, Long, List<List<HistoryPoint>>> {
    val from = range.spanMs?.let { nowWallMs - it }
        ?: minOf(log.sessionStart(lines.map { it.key }) ?: nowWallMs, nowWallMs - MIN_COOK_SPAN_MS)
    return Triple(from, nowWallMs, lines.map { log.points(it.key, from, nowWallMs) })
}

/**
 * Tap a page to open its graph. Tap the chart, or turn the bezel, to switch
 * between the last 30 minutes, 2 hours and the whole cook. Swipe right to go back.
 */
class GraphActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BbqRepository.init(this)
        val slot = intent.getIntExtra(EXTRA_SLOT, 0)
        val target = if (slot == 0) GraphTarget.Grill else GraphTarget.Probe(slot)
        val is24h = DateFormat.is24HourFormat(this)

        setContent {
            BbqTheme {
                val snapshot by BbqRepository.snapshot.collectAsStateWithLifecycle()
                val unit by BbqRepository.unit.collectAsStateWithLifecycle()
                val demo by BbqRepository.demo.collectAsStateWithLifecycle()
                var rangeIndex by rememberSaveable { mutableStateOf(lastRange.ordinal) }
                val range = GraphRange.entries[rangeIndex]
                AppScaffold(timeText = { BbqTimeText() }) {
                    GraphScreen(
                        target = target,
                        snapshot = snapshot,
                        range = range,
                        unit = unit,
                        is24h = is24h,
                        demo = demo,
                        nowWallMs = BbqRepository.wallNow(),
                        query = { lines, now -> BbqRepository.withHistory { graphWindow(it, lines, range, now) } },
                        onCycleRange = { delta ->
                            rangeIndex = Math.floorMod(rangeIndex + delta, GraphRange.entries.size)
                            lastRange = GraphRange.entries[rangeIndex]
                        },
                    )
                }
            }
        }
    }

    companion object {
        private const val EXTRA_SLOT = "slot"

        /** Remembered while the app is alive, so every graph opens on the range you last used. */
        private var lastRange = GraphRange.COOK

        fun intent(context: Context, target: GraphTarget): Intent =
            Intent(context, GraphActivity::class.java).putExtra(
                EXTRA_SLOT,
                when (target) {
                    GraphTarget.Grill -> 0
                    is GraphTarget.Probe -> target.slot
                },
            )
    }
}

@Composable
fun GraphScreen(
    target: GraphTarget,
    snapshot: BbqSnapshot,
    range: GraphRange,
    unit: TempUnit,
    is24h: Boolean,
    demo: Boolean,
    nowWallMs: Long,
    query: (List<GraphLine>, Long) -> Triple<Long, Long, List<List<HistoryPoint>>>,
    onCycleRange: (Int) -> Unit,
) {
    val lines = graphLines(target, snapshot)
    val (fromMs, toMs, data) = query(lines, nowWallMs)
    val title = when (target) {
        GraphTarget.Grill -> "SMOKER"
        is GraphTarget.Probe -> "PROBE ${target.slot}"
    }

    val focusRequester = remember { FocusRequester() }
    var rotaryAccum by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    ScreenScaffold {
        Box(
            Modifier
                .fillMaxSize()
                .onRotaryScrollEvent { event ->
                    rotaryAccum += event.verticalScrollPixels
                    if (abs(rotaryAccum) > 80f) {
                        onCycleRange(if (rotaryAccum > 0) 1 else -1)
                        rotaryAccum = 0f
                    }
                    true
                }
                .focusRequester(focusRequester)
                .focusable(),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.height(14.dp))
                Text(
                    (if (demo) "$title · DEMO" else title) + " · " + range.label,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = BbqColors.Accent,
                    letterSpacing = 1.sp,
                    maxLines = 1,
                )
                Spacer(Modifier.height(2.dp))
                TemperatureChart(
                    lines = lines,
                    data = data,
                    fromMs = fromMs,
                    toMs = toMs,
                    unit = unit,
                    is24h = is24h,
                    modifier = Modifier
                        .size(width = 178.dp, height = 118.dp)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) { onCycleRange(1) },
                )
                Spacer(Modifier.height(2.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (lines.isEmpty()) {
                        Text("Nothing assigned here", fontSize = 11.sp, color = BbqColors.Muted)
                    }
                    lines.forEach { line ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Canvas(Modifier.size(6.dp)) { drawCircle(lineColor(line.role)) }
                            Spacer(Modifier.width(3.dp))
                            // Three lines don't fit with their temperatures on a round screen; the page has them.
                            Text(
                                if (lines.size > 2) line.label else "${line.label} ${unit.format(line.currentC)}",
                                fontSize = 10.sp,
                                color = Color.White,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun TemperatureChart(
    lines: List<GraphLine>,
    data: List<List<HistoryPoint>>,
    fromMs: Long,
    toMs: Long,
    unit: TempUnit,
    is24h: Boolean,
    modifier: Modifier = Modifier,
    /** Label at the right end of the time axis: "now" live, a clock time for a saved cook. */
    endLabel: String = "now",
) {
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(fontSize = 9.sp, color = BbqColors.Muted)
    val timeFormat = remember(is24h) { DateTimeFormatter.ofPattern(if (is24h) "H:mm" else "h:mm") }
    fun clock(ms: Long) = timeFormat.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

    Canvas(modifier) {
        val plot = Rect(
            left = 26.dp.toPx(),
            top = 6.dp.toPx(),
            right = size.width - 6.dp.toPx(),
            bottom = size.height - 14.dp.toPx(),
        )
        val values = data.flatten().map { unit.fromCelsius(it.celsius.toDouble()) }
        if (values.isEmpty()) {
            drawCentered(measurer, "No history yet", TextStyle(fontSize = 12.sp, color = BbqColors.Muted), plot.center)
            return@Canvas
        }
        val axis = ChartScale.compute(values.min(), values.max())
        fun y(v: Double) = plot.bottom - ((v - axis.lo) / (axis.hi - axis.lo)).toFloat() * plot.height
        fun x(t: Long) = plot.left + ((t - fromMs).toFloat() / (toMs - fromMs).coerceAtLeast(1)) * plot.width

        // Gridlines with their temperatures.
        var tick = axis.lo
        while (tick <= axis.hi + 1e-6) {
            val ty = y(tick)
            drawLine(BbqColors.Divider, Offset(plot.left, ty), Offset(plot.right, ty), 1.dp.toPx())
            val label = measurer.measure("${tick.roundToInt()}°", labelStyle)
            drawText(label, topLeft = Offset(plot.left - label.size.width - 3.dp.toPx(), ty - label.size.height / 2f))
            tick += axis.step
        }

        // Time labels: start, middle, now.
        val timeY = plot.bottom + 2.dp.toPx()
        drawText(measurer.measure(clock(fromMs), labelStyle), topLeft = Offset(plot.left, timeY))
        measurer.measure(clock((fromMs + toMs) / 2), labelStyle).let {
            drawText(it, topLeft = Offset(plot.center.x - it.size.width / 2f, timeY))
        }
        measurer.measure(endLabel, labelStyle).let {
            drawText(it, topLeft = Offset(plot.right - it.size.width, timeY))
        }

        // The lines; ambient first so core / left draws on top.
        val order = lines.indices.sortedBy { if (lines[it].role == GraphLine.Role.AMBIENT) 0 else 1 }
        clipRect(plot.left, plot.top - 4.dp.toPx(), plot.right + 4.dp.toPx(), plot.bottom + 4.dp.toPx()) {
            for (i in order) {
                val points = data.getOrNull(i) ?: continue
                if (points.isEmpty()) continue
                val color = lineColor(lines[i].role)
                val path = Path()
                var previous: HistoryPoint? = null
                for (p in points) {
                    val px = x(p.timeMs)
                    val py = y(unit.fromCelsius(p.celsius.toDouble()))
                    if (previous == null || p.timeMs - previous.timeMs > LINE_GAP_MS) path.moveTo(px, py) else path.lineTo(px, py)
                    previous = p
                }
                drawPath(path, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                val last = points.last()
                drawCircle(color, 3.dp.toPx(), Offset(x(last.timeMs), y(unit.fromCelsius(last.celsius.toDouble()))))
            }
        }
    }
}

private fun DrawScope.drawCentered(measurer: TextMeasurer, text: String, style: TextStyle, center: Offset) {
    val layout = measurer.measure(text, style)
    drawText(layout, topLeft = Offset(center.x - layout.size.width / 2f, center.y - layout.size.height / 2f))
}
