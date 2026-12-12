package dev.kirk.bbqwatch.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.format.DateFormat
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import dev.kirk.bbqwatch.data.AlarmKey
import dev.kirk.bbqwatch.data.AlarmSettings
import dev.kirk.bbqwatch.data.AlarmTarget
import dev.kirk.bbqwatch.data.BbqRepository
import dev.kirk.bbqwatch.data.BbqSnapshot
import dev.kirk.bbqwatch.data.CookStatus
import dev.kirk.bbqwatch.data.Meat
import dev.kirk.bbqwatch.data.TempUnit

/** Hold a probe page (or its All temps row): what's on it, Wrapped, and its alarms. */
class ProbeMenuActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BbqRepository.init(this)
        val slot = intent.getIntExtra(EXTRA_SLOT, 0)
        if (slot !in 1..dev.kirk.bbqwatch.data.PROBE_SLOTS) {
            finish()
            return
        }
        val is24h = DateFormat.is24HourFormat(this)
        setContent {
            BbqTheme {
                val settings by BbqRepository.alarmSettings.collectAsStateWithLifecycle()
                val snapshot by BbqRepository.snapshot.collectAsStateWithLifecycle()
                val unit by BbqRepository.unit.collectAsStateWithLifecycle()
                val meats by BbqRepository.meats.collectAsStateWithLifecycle()
                val cooks by BbqRepository.cooks.collectAsStateWithLifecycle()
                val cook = cooks.getOrNull(slot - 1)
                AppScaffold(timeText = { BbqTimeText() }) {
                    ProbeMenuScreen(
                        slot, snapshot, unit, settings, meats[slot], cook, is24h,
                        onMeat = { startActivity(MeatActivity.forProbe(this@ProbeMenuActivity, slot)) },
                        onWrap = { if (cook?.wrappedAtMs == null) BbqRepository.markWrapped(slot) else BbqRepository.undoWrap(slot) },
                        onEdit = { startActivity(AlarmValueActivity.intent(this@ProbeMenuActivity, it)) },
                    )
                }
            }
        }
    }

    companion object {
        private const val EXTRA_SLOT = "slot"

        fun intent(context: Context, slot: Int): Intent = Intent(context, ProbeMenuActivity::class.java).putExtra(EXTRA_SLOT, slot)
    }
}

@Composable
fun ProbeMenuScreen(
    slot: Int,
    snapshot: BbqSnapshot,
    unit: TempUnit,
    settings: AlarmSettings,
    meat: Meat?,
    cook: CookStatus?,
    is24h: Boolean,
    onMeat: () -> Unit = {},
    onWrap: () -> Unit = {},
    onEdit: (AlarmKey) -> Unit = {},
) {
    val section = AlarmSection("Probe $slot", listOf(AlarmTarget.coreOf(slot), AlarmTarget.ambientOf(slot)))
    val listState = rememberScalingLazyListState(initialCenterItemIndex = 1)
    ScreenScaffold(scrollState = listState) { contentPadding ->
        ScalingLazyColumn(state = listState, contentPadding = contentPadding, modifier = Modifier.fillMaxSize()) {
            item {
                ListHeader {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(section.title, maxLines = 1)
                        Text(sectionNow(section, snapshot, unit), fontSize = 12.sp, color = BbqColors.Muted, maxLines = 1)
                    }
                }
            }
            item {
                FilledTonalButton(
                    onClick = onMeat,
                    modifier = Modifier.fillMaxWidth(),
                    colors = if (meat != null) ButtonDefaults.filledVariantButtonColors() else ButtonDefaults.filledTonalButtonColors(),
                    label = { Text("Meat") },
                    secondaryLabel = { Text(meat?.label ?: "Not set", maxLines = 1) },
                )
            }
            item {
                val wrapped = cook?.wrappedAtMs
                FilledTonalButton(
                    onClick = onWrap,
                    enabled = cook != null,
                    modifier = Modifier.fillMaxWidth(),
                    colors = if (wrapped != null) ButtonDefaults.filledVariantButtonColors() else ButtonDefaults.filledTonalButtonColors(),
                    label = { Text("Wrapped") },
                    secondaryLabel = {
                        Text(
                            when {
                                cook == null -> "No cook on this probe"
                                wrapped != null -> "${clockTime(wrapped, is24h)} · tap to undo"
                                else -> "Tap when you wrap it"
                            },
                            maxLines = 1,
                        )
                    },
                )
            }
            section.keys.forEach { key ->
                item(key = "${key.target.name}.${key.kind.name}") {
                    val limit = settings.limit(key)
                    FilledTonalButton(
                        onClick = { onEdit(key) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = if (limit != null) ButtonDefaults.filledVariantButtonColors() else ButtonDefaults.filledTonalButtonColors(),
                        label = { Text(buttonLabel(key)) },
                        secondaryLabel = { Text(limitText(key.kind, limit, unit), maxLines = 1) },
                    )
                }
            }
        }
    }
}
