package dev.kirk.bbqwatch.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListState
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import dev.kirk.bbqwatch.data.ActiveAlarm
import dev.kirk.bbqwatch.data.AlarmKind
import dev.kirk.bbqwatch.data.AlarmTarget
import dev.kirk.bbqwatch.data.BbqSnapshot
import dev.kirk.bbqwatch.data.GraphTarget
import dev.kirk.bbqwatch.data.PROBE_SLOTS
import dev.kirk.bbqwatch.data.Reading
import dev.kirk.bbqwatch.data.TempUnit
import dev.kirk.bbqwatch.trend.Direction

/**
 * The page left of Smoker: every temperature in one scrolling grid, smoker
 * left/right then each probe's core/ambient, with arrows. Tap a row for its
 * graph, hold it for its alarms, same as the full pages.
 */
@Composable
fun AllPage(
    snapshot: BbqSnapshot,
    unit: TempUnit,
    demo: Boolean,
    activeAlarms: List<ActiveAlarm>,
    // Open with the smoker row near the top and the first probes below it.
    listState: ScalingLazyListState = rememberScalingLazyListState(initialCenterItemIndex = 2),
    onOpenGraph: (GraphTarget) -> Unit = {},
    onOpenAlarms: (AlarmTarget) -> Unit = {},
    /** Hold a probe row: that probe's screen (meat, wrapped, alarms). */
    onOpenProbe: (Int) -> Unit = {},
) {
    // Un-snoozed alarms win if a target somehow has two.
    val alarming = activeAlarms.sortedByDescending { it.snoozed }.associate { it.key.target to it.key.kind }
    ScreenScaffold(scrollState = listState) { contentPadding ->
        ScalingLazyColumn(state = listState, contentPadding = contentPadding, modifier = Modifier.fillMaxSize()) {
            // No title: it would sit behind the clock. The column labels say what the rows are.
            item { Captions("left", "right", lead = if (demo) "DEMO" else null) }
            item {
                GridRow(
                    label = "Smoker",
                    a = snapshot.left?.temp,
                    b = snapshot.right?.temp,
                    unit = unit,
                    aAlarm = alarming[AlarmTarget.LEFT_GRILL],
                    bAlarm = alarming[AlarmTarget.RIGHT_GRILL],
                    onClick = { onOpenGraph(GraphTarget.Grill) },
                    onLongClick = { onOpenAlarms(AlarmTarget.LEFT_GRILL) },
                )
            }
            item { Captions("core", "ambient") }
            (1..PROBE_SLOTS).forEach { slot ->
                item(key = "probe$slot") {
                    val probe = snapshot.probes[slot - 1]
                    val assigned = snapshot.assignments.probeSlots[slot - 1] != null
                    GridRow(
                        label = "#$slot",
                        a = probe?.core,
                        b = probe?.ambient,
                        unit = unit,
                        aAlarm = alarming[AlarmTarget.coreOf(slot)],
                        bAlarm = alarming[AlarmTarget.ambientOf(slot)],
                        onClick = { if (assigned) onOpenGraph(GraphTarget.Probe(slot)) },
                        onLongClick = { onOpenProbe(slot) },
                    )
                }
            }
        }
    }
}

private val CELL = 64.dp
private val ROW_PADDING = PaddingValues(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)

/** Column headings over the cells, lined up with the cards' contents. */
@Composable
private fun Captions(a: String, b: String, lead: String? = null) {
    Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 8.dp)) {
        Text(lead.orEmpty(), fontSize = 10.sp, color = BbqColors.Accent, maxLines = 1, modifier = Modifier.weight(1f))
        listOf(a, b).forEach {
            Text(it, fontSize = 10.sp, color = BbqColors.Muted, textAlign = TextAlign.Center, modifier = Modifier.width(CELL))
        }
    }
}

@Composable
private fun GridRow(
    label: String,
    a: Reading?,
    b: Reading?,
    unit: TempUnit,
    aAlarm: AlarmKind?,
    bAlarm: AlarmKind?,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    // A pill rather than a Card: Card's minimum height doubles every row.
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .combinedClickable(onLongClick = onLongClick, onClick = onClick)
            .padding(ROW_PADDING),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            color = BbqColors.Label,
            maxLines = 1,
            modifier = Modifier.weight(1f),
        )
        Cell(a, unit, aAlarm)
        Cell(b, unit, bAlarm)
    }
}

/** "315°" and its arrow, centred in a fixed-width cell so the columns line up. */
@Composable
private fun Cell(reading: Reading?, unit: TempUnit, alarm: AlarmKind?) {
    val r = reading ?: Reading.NONE
    val color = when {
        r.celsius == null -> BbqColors.Muted
        r.stale -> BbqColors.Stale
        alarm != null -> alarm.color
        else -> Color.White
    }
    Row(
        Modifier.width(CELL),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(unit.format(r.celsius), fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = color, maxLines = 1, softWrap = false)
        Spacer(Modifier.width(2.dp))
        TrendArrow(if (r.stale) Direction.UNKNOWN else r.trend.direction, 12.dp, fast = r.trend.fast)
    }
}
