package dev.kirk.bbqwatch.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListState
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TimeText
import dev.kirk.bbqwatch.data.Assignments
import dev.kirk.bbqwatch.data.BbqRepository
import dev.kirk.bbqwatch.data.BbqSnapshot
import dev.kirk.bbqwatch.data.GaugeSide
import dev.kirk.bbqwatch.data.PROBE_SLOTS
import dev.kirk.bbqwatch.data.ProbeView
import dev.kirk.bbqwatch.data.TempUnit

/**
 * Tap a device to move it: gauges cycle Left → Right → unassigned, probes
 * cycle 1 → 2 → 3 → 4 → unassigned. Whatever already held that spot swaps
 * into the tapped device's old one. The live temperature on each row is how
 * you tell which physical gauge/probe it is.
 */
class DevicesActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            BbqTheme {
                val snapshot by BbqRepository.snapshot.collectAsStateWithLifecycle()
                val unit by BbqRepository.unit.collectAsStateWithLifecycle()
                AppScaffold(timeText = { BbqTimeText() }) {
                    DevicesScreen(snapshot, unit) { serial: Long ->
                        startActivity(ProbeNumberActivity.intent(this@DevicesActivity, serial))
                    }
                }
            }
        }
    }
}

private fun nextSide(side: GaugeSide?): GaugeSide? = when (side) {
    null -> GaugeSide.LEFT
    GaugeSide.LEFT -> GaugeSide.RIGHT
    GaugeSide.RIGHT -> null
}

@Composable
fun DevicesScreen(
    snapshot: BbqSnapshot,
    unit: TempUnit,
    listState: ScalingLazyListState = rememberScalingLazyListState(),
    onPickProbe: (Long) -> Unit = {},
) {
    ScreenScaffold(scrollState = listState) { contentPadding ->
        ScalingLazyColumn(state = listState, contentPadding = contentPadding, modifier = Modifier.fillMaxSize()) {
            item { ListHeader { Text("Gauges") } }
            if (snapshot.allGauges.isEmpty()) {
                item { Hint("None heard yet. Gauges must be powered on and in range.") }
            }
            snapshot.allGauges.forEach { gauge ->
                item(key = "g-${gauge.serial}") {
                    val side = snapshot.assignments.sideOf(gauge.serial)
                    FilledTonalButton(
                        onClick = { BbqRepository.updateAssignments { it.withGauge(gauge.serial, nextSide(side)) } },
                        modifier = Modifier.fillMaxWidth(),
                        colors = if (side != null) ButtonDefaults.filledVariantButtonColors() else ButtonDefaults.filledTonalButtonColors(),
                        label = { Text(side?.name ?: "Unassigned") },
                        secondaryLabel = {
                            Text("${unit.format(gauge.temp.celsius)} · ${gauge.serial}", maxLines = 1)
                        },
                    )
                }
            }
            item { ListHeader { Text("Probes") } }
            if (snapshot.allProbes.isEmpty()) {
                item { Hint("None heard yet. Take a probe out of its charger.") }
            } else {
                item {
                    Hint(
                        "Probe names from the Combustion app aren't sent over Bluetooth. " +
                            "Tap each probe once and pick its number; the watch remembers it.",
                    )
                }
            }
            snapshot.allProbes.sortedBy { snapshot.assignments.slotOf(it.serial) ?: 99 }.forEach { probe ->
                item(key = "p-${probe.serial}") {
                    val a = snapshot.assignments
                    val slot = a.slotOf(probe.serial)
                    val manual = a.isManual(probe.serial)
                    val label = when {
                        slot != null && manual -> "#$slot"
                        slot != null -> "#$slot? (tap to set)"
                        manual -> "Hidden"
                        else -> "Not set (tap)"
                    }
                    FilledTonalButton(
                        onClick = { onPickProbe(probe.serial) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = if (manual && slot != null) {
                            ButtonDefaults.filledVariantButtonColors()
                        } else {
                            ButtonDefaults.filledTonalButtonColors()
                        },
                        label = { Text(label, maxLines = 1) },
                        secondaryLabel = { Text(probeTemps(probe, unit) + " · " + probe.serialText, maxLines = 1) },
                    )
                }
            }
            item {
                FilledTonalButton(
                    onClick = { BbqRepository.clearHistory() },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Clear graph history") },
                )
            }
            item {
                FilledTonalButton(
                    onClick = { BbqRepository.forgetDevices() },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Forget all devices") },
                )
            }
        }
    }
}

/** "90° / 204°": core / ambient, the pair to match against the Combustion app. */
private fun probeTemps(probe: ProbeView, unit: TempUnit) =
    "${unit.format(probe.core.celsius)} / ${unit.format(probe.ambient.celsius)}"

/**
 * "Which probe is this?" — pick #1–#4 for one probe (by serial). The live
 * core / ambient on top is what you match against the Combustion app.
 */
class ProbeNumberActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val serial = intent.getLongExtra(EXTRA_SERIAL, -1L)
        setContent {
            BbqTheme {
                val snapshot by BbqRepository.snapshot.collectAsStateWithLifecycle()
                val unit by BbqRepository.unit.collectAsStateWithLifecycle()
                AppScaffold(timeText = { BbqTimeText() }) {
                    ProbeNumberScreen(serial, snapshot, unit) { choice ->
                        BbqRepository.updateAssignments { it.withProbeOverride(serial, choice) }
                        finish()
                    }
                }
            }
        }
    }

    companion object {
        private const val EXTRA_SERIAL = "serial"

        fun intent(context: Context, serial: Long): Intent =
            Intent(context, ProbeNumberActivity::class.java).putExtra(EXTRA_SERIAL, serial)
    }
}

/** [onChoose] gets 1..4, [Assignments.OFF] to hide, or null to go back to the probe's broadcast ID. */
@Composable
fun ProbeNumberScreen(serial: Long, snapshot: BbqSnapshot, unit: TempUnit, onChoose: (Int?) -> Unit) {
    val probe = snapshot.allProbes.firstOrNull { it.serial == serial }
    val current = snapshot.assignments.probeOverrides[serial]
    val listState = rememberScalingLazyListState()
    ScreenScaffold(scrollState = listState) { contentPadding ->
        ScalingLazyColumn(state = listState, contentPadding = contentPadding, modifier = Modifier.fillMaxSize()) {
            item { ListHeader { Text("Which probe is this?") } }
            item {
                Text(
                    (probe?.let { probeTemps(it, unit) } ?: "not heard") + "\n" + "%08X".format(serial),
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            (1..PROBE_SLOTS).forEach { n ->
                item(key = n) {
                    FilledTonalButton(
                        onClick = { onChoose(n) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = if (current == n) ButtonDefaults.filledVariantButtonColors() else ButtonDefaults.filledTonalButtonColors(),
                        label = { Text("#$n") },
                    )
                }
            }
            item {
                FilledTonalButton(
                    onClick = { onChoose(Assignments.OFF) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Hide this probe") },
                )
            }
            item {
                FilledTonalButton(
                    onClick = { onChoose(null) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Use its probe ID") },
                    secondaryLabel = { Text("Broadcasts ID ${probe?.onAirId ?: "?"}") },
                )
            }
        }
    }
}

@Composable
internal fun Hint(text: String) {
    Text(
        text,
        fontSize = 12.sp,
        color = BbqColors.Muted,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
}
