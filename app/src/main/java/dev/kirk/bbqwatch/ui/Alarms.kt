package dev.kirk.bbqwatch.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListState
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import dev.kirk.bbqwatch.data.ActiveAlarm
import dev.kirk.bbqwatch.data.AlarmEditing
import dev.kirk.bbqwatch.data.AlarmKey
import dev.kirk.bbqwatch.data.AlarmKind
import dev.kirk.bbqwatch.data.AlarmSettings
import dev.kirk.bbqwatch.data.AlarmTarget
import dev.kirk.bbqwatch.data.BbqRepository
import dev.kirk.bbqwatch.data.BbqSnapshot
import dev.kirk.bbqwatch.data.PROBE_SLOTS
import dev.kirk.bbqwatch.data.Reading
import dev.kirk.bbqwatch.data.TempUnit
import dev.kirk.bbqwatch.data.arrowText
import dev.kirk.bbqwatch.service.AlarmNotifier
import dev.kirk.bbqwatch.trend.Direction
import kotlin.math.abs

/** Every limit: each smoker side's high/low, and each probe's done temp and ambient high/low. */
class AlarmsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BbqRepository.init(this)
        val focus = intent.getStringExtra(EXTRA_TARGET)?.let { name -> AlarmTarget.entries.firstOrNull { it.name == name } }
        setContent {
            BbqTheme {
                val settings by BbqRepository.alarmSettings.collectAsStateWithLifecycle()
                val snapshot by BbqRepository.snapshot.collectAsStateWithLifecycle()
                val unit by BbqRepository.unit.collectAsStateWithLifecycle()
                AppScaffold(timeText = { BbqTimeText() }) {
                    AlarmsScreen(
                        settings, snapshot, unit,
                        listState = rememberScalingLazyListState(initialCenterItemIndex = alarmListCenter(focus)),
                        onEdit = { startActivity(AlarmValueActivity.intent(this@AlarmsActivity, it)) },
                        onTest = { AlarmNotifier.vibrate(this@AlarmsActivity) },
                    )
                }
            }
        }
    }

    companion object {
        private const val EXTRA_TARGET = "target"

        fun intent(context: Context, focus: AlarmTarget?): Intent =
            Intent(context, AlarmsActivity::class.java).putExtra(EXTRA_TARGET, focus?.name)
    }
}

/** One block of the alarm list: a header, then a button per alarm of its targets. */
class AlarmSection(val title: String, val targets: List<AlarmTarget>) {
    val keys: List<AlarmKey> get() = targets.flatMap { t -> t.kinds.map { AlarmKey(t, it) } }
}

/** Smoker left, smoker right, then one section per probe (done temp, ambient high, ambient low). */
val ALARM_SECTIONS: List<AlarmSection> =
    AlarmTarget.GRILL.map { AlarmSection(it.title, listOf(it)) } +
        (1..PROBE_SLOTS).map { AlarmSection("Probe $it", listOf(AlarmTarget.coreOf(it), AlarmTarget.ambientOf(it))) }

/** List index of [focus]'s first button (title, hint, then a header and buttons per section), so its header shows above it. */
fun alarmListCenter(focus: AlarmTarget?): Int {
    if (focus == null) return 1
    var index = 2
    for (section in ALARM_SECTIONS) {
        if (focus in section.targets) return index + 1
        index += 1 + section.keys.size
    }
    return 1
}

/** "now 251° ↑" for one target, "core 165° ↑ · amb 251° ↑" for a probe. */
internal fun sectionNow(section: AlarmSection, snapshot: BbqSnapshot, unit: TempUnit): String {
    fun now(target: AlarmTarget): String =
        target.reading(snapshot)?.let { r -> r.celsius?.let { "${unit.format(it)} ${r.trend.arrowText()}".trim() } } ?: "--"
    return if (section.targets.size == 1) {
        section.targets[0].reading(snapshot)?.celsius?.let { "now " + now(section.targets[0]) } ?: "not heard"
    } else {
        section.targets.joinToString(" · ") { (if (it.core) "core " else "amb ") + now(it) }
    }
}

/** "High" / "Low" for a smoker side; "Done temp" / "Ambient high" / "Ambient low" in a probe section. */
internal fun buttonLabel(key: AlarmKey): String = when (key.kind) {
    AlarmKind.DONE -> "Done temp"
    AlarmKind.HIGH -> if (key.target.probeSlot != null) "Ambient high" else "High"
    AlarmKind.LOW -> if (key.target.probeSlot != null) "Ambient low" else "Low"
}

@Composable
fun AlarmsScreen(
    settings: AlarmSettings,
    snapshot: BbqSnapshot,
    unit: TempUnit,
    listState: ScalingLazyListState = rememberScalingLazyListState(),
    onEdit: (AlarmKey) -> Unit = {},
    onTest: () -> Unit = {},
) {
    ScreenScaffold(scrollState = listState) { contentPadding ->
        ScalingLazyColumn(state = listState, contentPadding = contentPadding, modifier = Modifier.fillMaxSize()) {
            item { ListHeader { Text("Alarms") } }
            item { Hint("High/low: past the limit and still heading that way. Done: the core got there.") }
            ALARM_SECTIONS.forEach { section ->
                item(key = section.title) {
                    ListHeader {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(section.title, maxLines = 1)
                            Text(
                                sectionNow(section, snapshot, unit),
                                fontSize = 12.sp,
                                color = BbqColors.Muted,
                                maxLines = 1,
                            )
                        }
                    }
                }
                section.keys.forEach { key ->
                    val kind = key.kind
                    item(key = "${key.target.name}.${kind.name}") {
                        val limit = settings.limit(key)
                        FilledTonalButton(
                            onClick = { onEdit(key) },
                            modifier = Modifier.fillMaxWidth(),
                            colors = if (limit != null) {
                                ButtonDefaults.filledVariantButtonColors()
                            } else {
                                ButtonDefaults.filledTonalButtonColors()
                            },
                            label = { Text(buttonLabel(key)) },
                            secondaryLabel = { Text(limitText(kind, limit, unit), maxLines = 1) },
                        )
                    }
                }
            }
            item {
                FilledTonalButton(
                    onClick = onTest,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Test vibration") },
                )
            }
        }
    }
}

/** "Over 275° & rising" / "Under 225° & falling" / "At 203°" / "Off" */
internal fun limitText(kind: AlarmKind, limitC: Double?, unit: TempUnit): String = when {
    limitC == null -> "Off"
    kind == AlarmKind.HIGH -> "Over ${unit.format(limitC)} & rising"
    kind == AlarmKind.LOW -> "Under ${unit.format(limitC)} & falling"
    else -> "At ${unit.format(limitC)}"
}

/** Pick one limit: bezel or −/+ in 5 °F steps, Set saves it, Off clears it. */
class AlarmValueActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BbqRepository.init(this)
        val target = AlarmTarget.entries.firstOrNull { it.name == intent.getStringExtra(EXTRA_TARGET) }
        val kind = AlarmKind.entries.firstOrNull { it.name == intent.getStringExtra(EXTRA_KIND) }
        if (target == null || kind == null) {
            finish()
            return
        }
        val key = AlarmKey(target, kind)
        setContent {
            BbqTheme {
                val settings by BbqRepository.alarmSettings.collectAsStateWithLifecycle()
                val snapshot by BbqRepository.snapshot.collectAsStateWithLifecycle()
                val unit by BbqRepository.unit.collectAsStateWithLifecycle()
                var value by rememberSaveable {
                    mutableIntStateOf(AlarmEditing.startValue(key, settings, target.reading(snapshot), unit))
                }
                AppScaffold(timeText = { BbqTimeText() }) {
                    AlarmValueScreen(
                        key = key,
                        value = value,
                        unit = unit,
                        reading = target.reading(snapshot),
                        isSet = settings.limit(key) != null,
                        warning = AlarmEditing.conflict(key, value, settings, unit),
                        onStep = { clicks ->
                            value = (value + clicks * AlarmEditing.step(unit, kind)).coerceIn(AlarmEditing.range(unit))
                        },
                        onSet = {
                            BbqRepository.setAlarm(key, unit.toCelsius(value.toDouble()))
                            finish()
                        },
                        onOff = {
                            BbqRepository.setAlarm(key, null)
                            finish()
                        },
                    )
                }
            }
        }
    }

    companion object {
        private const val EXTRA_TARGET = "target"
        private const val EXTRA_KIND = "kind"

        fun intent(context: Context, key: AlarmKey): Intent =
            Intent(context, AlarmValueActivity::class.java)
                .putExtra(EXTRA_TARGET, key.target.name)
                .putExtra(EXTRA_KIND, key.kind.name)
    }
}

@Composable
fun AlarmValueScreen(
    key: AlarmKey,
    value: Int,
    unit: TempUnit,
    reading: Reading?,
    isSet: Boolean,
    warning: String?,
    onStep: (Int) -> Unit,
    onSet: () -> Unit,
    onOff: () -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    var rotaryAccum by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    ScreenScaffold {
        Box(
            Modifier
                .fillMaxSize()
                .onRotaryScrollEvent { event ->
                    rotaryAccum += event.verticalScrollPixels
                    if (abs(rotaryAccum) > ROTARY_STEP_PX) {
                        onStep(if (rotaryAccum > 0) 1 else -1)
                        rotaryAccum = 0f
                    }
                    true
                }
                .focusRequester(focusRequester)
                .focusable(),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.height(10.dp))
                Text(
                    key.target.title.uppercase() + " · " + key.kind.name,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = BbqColors.Accent,
                    letterSpacing = 1.sp,
                    maxLines = 1,
                )
                Text(
                    when (key.kind) {
                        AlarmKind.HIGH -> "Buzz when over this & rising"
                        AlarmKind.LOW -> "Buzz when under this & falling"
                        AlarmKind.DONE -> "Buzz when the core gets here"
                    },
                    fontSize = 11.sp,
                    color = BbqColors.Muted,
                    maxLines = 1,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalIconButton(onClick = { onStep(-1) }) { Text("−", fontSize = 22.sp) }
                    Text(
                        "$value°",
                        fontSize = 42.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        modifier = Modifier.width(104.dp),
                    )
                    FilledTonalIconButton(onClick = { onStep(1) }) { Text("+", fontSize = 22.sp) }
                }
                Text(
                    warning ?: ("Now " + unit.format(reading?.celsius) + (reading?.trend?.arrowText() ?: "")),
                    fontSize = 12.sp,
                    color = if (warning != null) BbqColors.Warning else BbqColors.Muted,
                    maxLines = 1,
                )
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (isSet) {
                        FilledTonalButton(
                            onClick = onOff,
                            modifier = Modifier.width(66.dp),
                            label = { Text("Off", textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) },
                        )
                    }
                    Button(
                        onClick = onSet,
                        modifier = Modifier.width(if (isSet) 66.dp else 100.dp),
                        label = { Text("Set", textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) },
                    )
                }
            }
        }
    }
}

/** One bezel click on the Watch 5 Pro is well over this; a smooth crown needs a little turn per step. */
private const val ROTARY_STEP_PX = 40f

/**
 * Shown over the watch face when an alarm goes off (full-screen intent) or
 * when its notification is tapped. Live: the temperatures keep updating.
 */
class AlarmAlertActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        BbqRepository.init(this)
        setContent {
            BbqTheme {
                val active by BbqRepository.activeAlarms.collectAsStateWithLifecycle()
                val unit by BbqRepository.unit.collectAsStateWithLifecycle()
                val demo by BbqRepository.demo.collectAsStateWithLifecycle()
                AppScaffold(timeText = { BbqTimeText() }) {
                    AlarmAlertScreen(
                        active, unit, demo,
                        onOk = {
                            BbqRepository.snoozeAlarms()
                            AlarmNotifier.silence(this@AlarmAlertActivity)
                            finish()
                        },
                        onTurnOff = {
                            active.forEach { BbqRepository.setAlarm(it.key, null) }
                            AlarmNotifier.silence(this@AlarmAlertActivity)
                            finish()
                        },
                    )
                }
            }
        }
    }
}

@Composable
fun AlarmAlertScreen(
    active: List<ActiveAlarm>,
    unit: TempUnit,
    demo: Boolean,
    onOk: () -> Unit,
    onTurnOff: () -> Unit,
) {
    val listState = rememberScalingLazyListState(initialCenterItemIndex = 0)
    ScreenScaffold(scrollState = listState) { contentPadding ->
        ScalingLazyColumn(state = listState, contentPadding = contentPadding, modifier = Modifier.fillMaxSize()) {
            if (active.isEmpty()) {
                item {
                    Text(
                        "Back in range",
                        fontSize = 18.sp,
                        color = BbqColors.Accent,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    )
                }
            }
            active.forEach { alarm ->
                item(key = alarm.key.toString()) { AlarmCard(alarm, unit, demo) }
            }
            item {
                Button(
                    onClick = onOk,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("OK") },
                    // Done alarms stay quiet after OK until the probe goes into the next piece of meat.
                    secondaryLabel = { if (active.any { it.key.kind != AlarmKind.DONE }) Text("Quiet for 10 min") },
                )
            }
            if (active.isNotEmpty()) {
                item {
                    FilledTonalButton(
                        onClick = onTurnOff,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(if (active.size == 1) "Turn alarm off" else "Turn alarms off") },
                    )
                }
            }
        }
    }
}

@Composable
private fun AlarmCard(alarm: ActiveAlarm, unit: TempUnit, demo: Boolean) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            alarm.key.target.title.uppercase() + if (demo) " · DEMO" else "",
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            color = alarm.key.kind.color,
            letterSpacing = 1.sp,
            maxLines = 1,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(unit.format(alarm.celsius), fontSize = 40.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            TrendArrow(alarm.trend.direction.takeIf { it != Direction.UNKNOWN } ?: Direction.STEADY, 22.dp, fast = alarm.trend.fast)
        }
        Text(
            when (alarm.key.kind) {
                AlarmKind.HIGH -> "Over your ${unit.format(alarm.limitC)} high"
                AlarmKind.LOW -> "Under your ${unit.format(alarm.limitC)} low"
                AlarmKind.DONE -> "Reached your ${unit.format(alarm.limitC)} done temp"
            } +
                if (alarm.snoozed) " · quiet" else "",
            fontSize = 12.sp,
            color = BbqColors.Label,
            maxLines = 1,
        )
    }
}
