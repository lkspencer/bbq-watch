package dev.kirk.bbqwatch.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.format.DateFormat
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import dev.kirk.bbqwatch.data.BbqRepository
import dev.kirk.bbqwatch.data.CookRecord
import dev.kirk.bbqwatch.data.GraphLine
import dev.kirk.bbqwatch.data.HistoryPoint
import dev.kirk.bbqwatch.data.TempUnit

/** Setup → Past cooks: every saved cook, newest first. Tap one for its graph and numbers. */
class CooksActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BbqRepository.init(this)
        setContent {
            BbqTheme {
                val cooks by BbqRepository.pastCooks.collectAsStateWithLifecycle()
                AppScaffold(timeText = { BbqTimeText() }) {
                    CooksScreen(cooks) { startActivity(CookDetailActivity.intent(this@CooksActivity, it.id)) }
                }
            }
        }
    }
}

/** "Dec 14 · Brisket 14 lb", or "Dec 14 · Probe 2" when the meat wasn't set. */
private fun CookRecord.title(): String = dayLabel(startMs) + when {
    meat != null -> " · " + meat.cut.label + (meat.weightLb?.let { " $it lb" } ?: "")
    slot > 0 -> " · Probe $slot"
    else -> ""
}

/** "11h 20m · stall 3h 10m" */
private fun CookRecord.summary(): String =
    duration(cookMs) + " · " + (stallMs?.let { "stall ${duration(it)}" } ?: "no stall")

@Composable
fun CooksScreen(cooks: List<CookRecord>, onOpen: (CookRecord) -> Unit = {}) {
    val listState = rememberScalingLazyListState()
    ScreenScaffold(scrollState = listState) { contentPadding ->
        ScalingLazyColumn(state = listState, contentPadding = contentPadding, modifier = Modifier.fillMaxSize()) {
            item { ListHeader { Text("Past cooks") } }
            if (cooks.isEmpty()) {
                item {
                    Hint(
                        "A cook is saved when a probe goes into fridge-cold meat and cooks for an hour or more. " +
                            "Probes moved into meat that's already cooking aren't saved.",
                    )
                }
            }
            cooks.forEach { cook ->
                item(key = cook.id) {
                    FilledTonalButton(
                        onClick = { onOpen(cook) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(cook.title(), maxLines = 1) },
                        secondaryLabel = { Text(cook.summary(), maxLines = 1) },
                    )
                }
            }
        }
    }
}

/** One saved cook: its graph, the numbers, and Delete. */
class CookDetailActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BbqRepository.init(this)
        val id = intent.getStringExtra(EXTRA_ID)
        val is24h = DateFormat.is24HourFormat(this)
        setContent {
            BbqTheme {
                val cooks by BbqRepository.pastCooks.collectAsStateWithLifecycle()
                val unit by BbqRepository.unit.collectAsStateWithLifecycle()
                val cook = cooks.firstOrNull { it.id == id }
                AppScaffold(timeText = { BbqTimeText() }) {
                    if (cook == null) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Hint("Cook deleted") }
                    } else {
                        CookDetailScreen(
                            cook, unit, is24h,
                            onMeat = { startActivity(MeatActivity.forCook(this@CookDetailActivity, cook.id)) },
                            onDelete = {
                                BbqRepository.deleteCook(cook.id)
                                finish()
                            },
                        )
                    }
                }
            }
        }
    }

    companion object {
        private const val EXTRA_ID = "id"

        fun intent(context: Context, id: String): Intent =
            Intent(context, CookDetailActivity::class.java).putExtra(EXTRA_ID, id)
    }
}

@Composable
fun CookDetailScreen(cook: CookRecord, unit: TempUnit, is24h: Boolean, onMeat: () -> Unit = {}, onDelete: () -> Unit = {}) {
    val listState = rememberScalingLazyListState(initialCenterItemIndex = 1)
    var confirming by remember { mutableStateOf(false) }
    val lines = listOf(
        GraphLine("CORE", GraphLine.Role.CORE, "", null),
        GraphLine("SURF", GraphLine.Role.SURFACE, "", null),
        GraphLine("AMB", GraphLine.Role.AMBIENT, "", null),
    )
    val data = remember(cook) {
        listOf<(dev.kirk.bbqwatch.data.CookSample) -> Float>({ it.coreC }, { it.surfaceC }, { it.ambientC }).map { pick ->
            cook.samples.mapNotNull { s -> pick(s).takeIf { !it.isNaN() }?.let { HistoryPoint(s.timeMs, it) } }
        }
    }
    ScreenScaffold(scrollState = listState) { contentPadding ->
        ScalingLazyColumn(state = listState, contentPadding = contentPadding, modifier = Modifier.fillMaxSize()) {
            item { ListHeader { Text(cook.title()) } }
            item {
                TemperatureChart(
                    lines = lines,
                    data = data,
                    fromMs = cook.startMs,
                    toMs = cook.endMs,
                    unit = unit,
                    is24h = is24h,
                    endLabel = clockTime(cook.endMs, is24h),
                    modifier = Modifier.size(width = 178.dp, height = 110.dp),
                )
            }
            val facts = listOfNotNull(
                "Started ${clockTime(cook.startMs, is24h)} at ${unit.format(cook.startCoreC)}",
                cook.stallMs?.let { "Stall ${duration(it)} at ${unit.format(cook.stallTempC)}" } ?: "No stall",
                cook.wrapMs?.let { "Wrapped ${clockTime(it, is24h)} at ${unit.format(cook.wrapCoreC)}" },
                cook.doneAtMs?.let { "Done ${unit.format(cook.doneC)} at ${clockTime(it, is24h)}" }
                    ?: "Peak ${unit.format(cook.peakC)} at ${clockTime(cook.peakAtMs, is24h)}",
                "Cook ${duration(cook.cookMs)}" + (cook.smokerAvgC?.let { " · smoker ${unit.format(it)}" } ?: ""),
            )
            facts.forEach { fact ->
                item {
                    Text(
                        fact,
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            item {
                FilledTonalButton(
                    onClick = onMeat,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Meat") },
                    secondaryLabel = { Text(cook.meat?.label ?: "Not set — tap to label it", maxLines = 1) },
                )
            }
            item {
                FilledTonalButton(
                    onClick = { if (confirming) onDelete() else confirming = true },
                    modifier = Modifier.fillMaxWidth(),
                    colors = if (confirming) ButtonDefaults.filledTonalButtonColors(containerColor = BbqColors.Danger) else ButtonDefaults.filledTonalButtonColors(),
                    label = { Text(if (confirming) "Tap again to delete" else "Delete this cook") },
                )
            }
        }
    }
}
