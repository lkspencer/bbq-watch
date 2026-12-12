package dev.kirk.bbqwatch.ui

import android.text.format.DateFormat
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import dev.kirk.bbqwatch.data.ActiveAlarm
import dev.kirk.bbqwatch.data.AlarmKind
import dev.kirk.bbqwatch.data.AlarmSettings
import dev.kirk.bbqwatch.data.AlarmTarget
import dev.kirk.bbqwatch.data.BbqSnapshot
import dev.kirk.bbqwatch.data.CookStatus
import dev.kirk.bbqwatch.data.GaugeView
import dev.kirk.bbqwatch.data.Meat
import dev.kirk.bbqwatch.data.ProbeView
import dev.kirk.bbqwatch.data.Reading
import dev.kirk.bbqwatch.data.TempUnit
import dev.kirk.bbqwatch.protocol.ProbeMode

/** Page 1: left gauge on the left, right gauge on the right. */
@Composable
fun GrillPage(
    snapshot: BbqSnapshot,
    unit: TempUnit,
    monitoring: Boolean,
    demo: Boolean = false,
    alarms: AlarmSettings = AlarmSettings(),
    activeAlarms: List<ActiveAlarm> = emptyList(),
    onOpenGraph: () -> Unit = {},
    onOpenAlarms: () -> Unit = {},
) {
    ScreenScaffold {
        Box(Modifier.fillMaxSize().tapToOpen(onOpenGraph, onOpenAlarms), contentAlignment = Alignment.Center) {
            val alarm = activeAlarms.firstFor(AlarmTarget.GRILL)
            val (status, color) = if (alarm != null) {
                "${alarm.key.target.title} ${alarmWords(alarm, unit)}" to alarm.key.kind.color
            } else {
                grillStatus(snapshot, monitoring)
            }
            val (leftLine, rightLine) = alignedLines(
                alarms.summary(AlarmTarget.LEFT_GRILL, unit),
                alarms.summary(AlarmTarget.RIGHT_GRILL, unit),
            )
            val (leftFooter, rightFooter) = alignedLines(
                gaugeFooter(snapshot.left, snapshot.nowMs),
                gaugeFooter(snapshot.right, snapshot.nowMs),
            )
            SideBySide(
                title = if (demo) "SMOKER · DEMO" else "SMOKER",
                left = { m ->
                    GaugeBlock(
                        "LEFT", snapshot.left, unit, m, leftFooter,
                        leftLine, activeAlarms.firstFor(listOf(AlarmTarget.LEFT_GRILL))?.key?.kind,
                    )
                },
                right = { m ->
                    GaugeBlock(
                        "RIGHT", snapshot.right, unit, m, rightFooter,
                        rightLine, activeAlarms.firstFor(listOf(AlarmTarget.RIGHT_GRILL))?.key?.kind,
                    )
                },
                status = status,
                statusColor = color,
            )
        }
    }
}

/** An un-snoozed alarm on one of [targets] if there is one, else a snoozed one. */
private fun List<ActiveAlarm>.firstFor(targets: List<AlarmTarget>): ActiveAlarm? =
    filter { it.key.target in targets }.sortedBy { it.snoozed }.firstOrNull()

/** "over 275°" / "under 225°" / "reached 203°" */
internal fun alarmWords(alarm: ActiveAlarm, unit: TempUnit): String = when (alarm.key.kind) {
    AlarmKind.HIGH -> "over "
    AlarmKind.LOW -> "under "
    AlarmKind.DONE -> "reached "
} + unit.format(alarm.limitC)

/** Side-by-side blocks need the same number of rows to line up: pad the side without a line. */
private fun alignedLines(a: String?, b: String?): Pair<String?, String?> =
    if (a == null && b == null) null to null else (a ?: " ") to (b ?: " ")

private fun grillStatus(snapshot: BbqSnapshot, monitoring: Boolean): Pair<String?, Color> = when {
    !monitoring -> "Not monitoring — see Setup" to BbqColors.Warning
    snapshot.left == null && snapshot.right == null && snapshot.allGauges.isEmpty() ->
        "Listening for gauges…" to BbqColors.Muted
    listOfNotNull(snapshot.left, snapshot.right).any { it.overheating } -> "Gauge sensor overheating!" to BbqColors.Danger
    listOfNotNull(snapshot.left, snapshot.right).any { it.batteryLow } -> "Gauge battery low" to BbqColors.Warning
    else -> TAP_HINT to BbqColors.Muted
}

private const val TAP_HINT = "Tap: graph · Hold: alarms"
private const val PROBE_HINT = "Tap: graph · Hold: meat & alarms"

/** Whole-page tap (graph) and long-press (alarms) target, without a full-screen ripple. */
@Composable
private fun Modifier.tapToOpen(onClick: (() -> Unit)?, onLongClick: () -> Unit): Modifier =
    combinedClickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = null,
        onLongClick = onLongClick,
        onClick = onClick ?: {},
    )

/** "not heard" / "no sensor" / "3 min ago", or null when the gauge is fine. */
private fun gaugeFooter(gauge: GaugeView?, nowMs: Long): String? = when {
    gauge == null -> "not heard"
    !gauge.sensorPresent -> "no sensor"
    gauge.temp.stale -> "${ago(nowMs - gauge.lastSeenMs)} ago"
    else -> null
}

@Composable
private fun GaugeBlock(
    label: String,
    gauge: GaugeView?,
    unit: TempUnit,
    modifier: Modifier,
    footer: String?,
    alarmLine: String?,
    alarm: AlarmKind?,
) {
    ReadingBlock(label, gauge?.temp ?: Reading.NONE, unit, modifier, footer = footer, alarmLine = alarmLine, alarm = alarm)
}

/** Pages 2–5: one probe each, core on the left, ambient on the right. */
@Composable
fun ProbePage(
    slot: Int,
    probe: ProbeView?,
    assignedSerial: Long?,
    snapshot: BbqSnapshot,
    unit: TempUnit,
    demo: Boolean = false,
    alarms: AlarmSettings = AlarmSettings(),
    activeAlarms: List<ActiveAlarm> = emptyList(),
    cook: CookStatus? = null,
    meat: Meat? = null,
    nowWallMs: Long = System.currentTimeMillis(),
    onOpenGraph: () -> Unit = {},
    onOpenAlarms: () -> Unit = {},
) {
    val is24h = DateFormat.is24HourFormat(LocalContext.current)
    ScreenScaffold {
        Box(
            Modifier.fillMaxSize().tapToOpen(onOpenGraph.takeIf { assignedSerial != null }, onOpenAlarms),
            contentAlignment = Alignment.Center,
        ) {
            val instant = probe?.mode == ProbeMode.INSTANT_READ
            val coreTarget = AlarmTarget.coreOf(slot)
            val ambientTarget = AlarmTarget.ambientOf(slot)
            val alarm = activeAlarms.firstFor(listOf(coreTarget, ambientTarget))
            val coreAlarm = activeAlarms.firstFor(listOf(coreTarget))?.key?.kind
            val ambientAlarm = activeAlarms.firstFor(listOf(ambientTarget))?.key?.kind
            val (coreLine, ambientLine) = alignedLines(alarms.summary(coreTarget, unit), alarms.summary(ambientTarget, unit))
            // Surface sits under the core; the ambient side gets a blank row so the columns line up.
            val surfaceLine = probe?.surface?.celsius?.takeIf { !instant }?.let { "Surface ${unit.format(it)}" }
            val cookText = cook?.let { cookLine(it, unit, nowWallMs, is24h) }
            val status: Pair<String?, Color> = when {
                alarm != null ->
                    (if (alarm.key.target.core) "Core " else "Ambient ") + alarmWords(alarm, unit) to alarm.key.kind.color
                assignedSerial == null -> "No probe assigned\n(Setup → Devices)" to BbqColors.Muted
                probe == null -> "Probe %08X not heard".format(assignedSerial) to BbqColors.Muted
                probe.core.stale -> "Last heard ${ago(snapshot.nowMs - probe.lastSeenMs)} ago" to BbqColors.Warning
                instant -> "Instant read mode" to BbqColors.Accent
                probe.batteryLow -> "Probe battery low" to BbqColors.Warning
                cookText != null -> cookText
                else -> PROBE_HINT to BbqColors.Muted
            }
            SideBySide(
                title = when {
                    demo -> "PROBE $slot · DEMO"
                    meat != null -> "PROBE $slot · ${meat.cut.label.uppercase()}"
                    else -> "PROBE $slot"
                },
                left = { m ->
                    ReadingBlock(
                        if (instant) "INSTANT" else "CORE", probe?.core ?: Reading.NONE, unit, m,
                        alarmLine = coreLine, alarm = coreAlarm, footer = surfaceLine,
                    )
                },
                right = { m ->
                    ReadingBlock(
                        "AMBIENT", probe?.ambient ?: Reading.NONE, unit, m,
                        alarmLine = ambientLine, alarm = ambientAlarm, footer = surfaceLine?.let { " " },
                    )
                },
                status = status.first,
                statusColor = status.second,
            )
        }
    }
}

/** Last page: device assignment, units, demo, start/stop. */
@Composable
fun SetupPage(
    snapshot: BbqSnapshot,
    unit: TempUnit,
    monitoring: Boolean,
    demo: Boolean,
    problem: String?,
    alarmCount: Int,
    pastCookCount: Int,
    onDevices: () -> Unit,
    onAlarms: () -> Unit,
    onPastCooks: () -> Unit,
    onSwap: () -> Unit,
    onToggleUnit: () -> Unit,
    onToggleDemo: () -> Unit,
    onToggleMonitoring: () -> Unit,
) {
    val listState = rememberScalingLazyListState()
    ScreenScaffold(scrollState = listState) { contentPadding ->
        ScalingLazyColumn(
            state = listState,
            contentPadding = contentPadding,
            modifier = Modifier.fillMaxSize(),
        ) {
            item { ListHeader { Text("Setup") } }
            if (problem != null) {
                item {
                    Text(
                        problem,
                        color = BbqColors.Warning,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            item {
                Button(
                    onClick = onDevices,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Devices") },
                    secondaryLabel = {
                        Text("${snapshot.allGauges.size} gauges · ${snapshot.allProbes.size} probes heard")
                    },
                )
            }
            item {
                FilledTonalButton(
                    onClick = onAlarms,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Alarms") },
                    secondaryLabel = { Text(if (alarmCount == 0) "None set" else "$alarmCount set") },
                )
            }
            item {
                FilledTonalButton(
                    onClick = onPastCooks,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Past cooks") },
                    secondaryLabel = { Text(if (pastCookCount == 0) "None saved yet" else "$pastCookCount saved") },
                )
            }
            item {
                FilledTonalButton(
                    onClick = onSwap,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Swap left ⇄ right") },
                )
            }
            item {
                FilledTonalButton(
                    onClick = onToggleUnit,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Units") },
                    secondaryLabel = { Text(unit.symbol) },
                )
            }
            item {
                FilledTonalButton(
                    onClick = onToggleMonitoring,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(if (monitoring) "Stop monitoring" else "Start monitoring") },
                    secondaryLabel = { Text(if (monitoring) "Scanning in background" else "Stopped") },
                )
            }
            item {
                FilledTonalButton(
                    onClick = onToggleDemo,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Demo data") },
                    secondaryLabel = { Text(if (demo) "On — fake readings" else "Off") },
                    colors = if (demo) ButtonDefaults.filledVariantButtonColors() else ButtonDefaults.filledTonalButtonColors(),
                )
            }
        }
    }
}
