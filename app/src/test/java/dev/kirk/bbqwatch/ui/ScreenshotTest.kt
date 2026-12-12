package dev.kirk.bbqwatch.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.TimeText
import dev.kirk.bbqwatch.data.BbqModel
import dev.kirk.bbqwatch.data.BbqSnapshot
import dev.kirk.bbqwatch.data.DemoFeed
import dev.kirk.bbqwatch.data.GraphTarget
import dev.kirk.bbqwatch.data.HistoryLog
import dev.kirk.bbqwatch.data.TempUnit
import dev.kirk.bbqwatch.protocol.CombustionParser
import dev.kirk.bbqwatch.trend.Direction
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Renders each page at Galaxy Watch 5 Pro size (450×450 px, 225 dp, round) to
 * build/screenshots/ so layouts can be eyeballed without a watch. Not an
 * assertion test; it fails only if a page throws while composing.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w225dp-h225dp-round-watch-xhdpi")
class ScreenshotTest {

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @org.junit.Before
    fun battery() {
        @Suppress("DEPRECATION")
        org.robolectric.RuntimeEnvironment.getApplication().sendStickyBroadcast(
            android.content.Intent(android.content.Intent.ACTION_BATTERY_CHANGED)
                .putExtra(android.os.BatteryManager.EXTRA_LEVEL, 78)
                .putExtra(android.os.BatteryManager.EXTRA_SCALE, 100),
        )
    }

    private fun demoSnapshot(): BbqSnapshot {
        val model = BbqModel()
        var t = 0L
        while (t <= 240_000) {
            DemoFeed.packets(t).forEach { model.ingest(CombustionParser.parse(it)!!, t) }
            t += 1_000
        }
        return model.snapshot(240_000)
    }

    /**
     * Compose and draw the activity window into a bitmap (software draw; the
     * test rule's captureToImage waits for a hardware frame Robolectric never
     * delivers), black out the corners like the round screen, save as PNG.
     */
    private fun capture(name: String, content: @Composable () -> Unit) {
        compose.setContent { BbqTheme { content() } }
        // TimeText's clock ticks forever, so step the test clock instead of waiting for idle.
        compose.mainClock.autoAdvance = false
        repeat(20) { compose.mainClock.advanceTimeBy(100) }
        compose.runOnUiThread {
            val view = compose.activity.window.decorView
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            view.draw(canvas)
            val outside = Path().apply {
                fillType = Path.FillType.INVERSE_WINDING
                addCircle(view.width / 2f, view.height / 2f, view.width / 2f, Path.Direction.CW)
            }
            canvas.drawPath(outside, Paint().apply { color = 0xFF202020.toInt() })
            val dir = File("build/screenshots").apply { mkdirs() }
            File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private fun shoot(name: String, page: Int, snapshot: BbqSnapshot, monitoring: Boolean = true) =
        capture(name) {
            BbqPager(snapshot, TempUnit.FAHRENHEIT, monitoring, demo = false, problem = null, initialPage = page)
        }

    @Test fun grill() = shoot("1-grill", PAGE_SMOKER, demoSnapshot())
    @Test fun probe1() = shoot("2-probe1", probePage(1), demoSnapshot())
    @Test fun probe2Stall() = shoot("3-probe2", probePage(2), demoSnapshot())
    @Test fun probe4() = shoot("5-probe4", probePage(4), demoSnapshot())
    @Test fun probe3Celsius() = capture("4-probe3-celsius-demo") {
        BbqPager(demoSnapshot(), TempUnit.CELSIUS, true, demo = true, problem = null, initialPage = probePage(3))
    }
    @Test fun setup() = shoot("6-setup", PAGE_SETUP, demoSnapshot())
    @Test fun empty() = shoot("0-empty-grill", PAGE_SMOKER, BbqSnapshot.EMPTY)
    @Test fun oneGaugeMissing() {
        val snap = demoSnapshot()
        shoot("1-smoker-left-missing", PAGE_SMOKER, snap.copy(left = null))
    }
    @Test fun unassignedProbe() = shoot("0-empty-probe", probePage(3), BbqSnapshot.EMPTY)

    private fun shootGraph(name: String, target: GraphTarget, range: GraphRange, withHistory: Boolean = true) {
        val snap = demoSnapshot()
        val now = 1_765_000_000_000L
        val log = HistoryLog().also { if (withHistory) DemoFeed.fillHistory(it, now) }
        capture(name) {
            AppScaffold(timeText = { BbqTimeText() }) {
                GraphScreen(
                    target = target,
                    snapshot = snap,
                    range = range,
                    unit = TempUnit.FAHRENHEIT,
                    is24h = false,
                    demo = false,
                    nowWallMs = now,
                    query = { lines, t -> graphWindow(log, lines, range, t) },
                    onCycleRange = {},
                )
            }
        }
    }

    @Test fun graphGrillCook() = shootGraph("8-graph-grill-cook", GraphTarget.Grill, GraphRange.COOK)
    @Test fun graphGrill30() = shootGraph("8-graph-grill-30min", GraphTarget.Grill, GraphRange.THIRTY_MIN)
    @Test fun graphProbe1Cook() = shootGraph("9-graph-probe1-cook", GraphTarget.Probe(1), GraphRange.COOK)
    @Test fun graphProbe4TwoHours() = shootGraph("9-graph-probe4-2h", GraphTarget.Probe(4), GraphRange.TWO_HOURS)
    @Test fun graphEmpty() = shootGraph("9-graph-empty", GraphTarget.Probe(2), GraphRange.COOK, withHistory = false)

    @Test
    fun probeNumberPicker() {
        val snap = demoSnapshot()
        capture("7-probe-picker") {
            AppScaffold(timeText = { BbqTimeText() }) { ProbeNumberScreen(0xDE000003, snap, TempUnit.FAHRENHEIT) {} }
        }
    }

    @Test
    fun devicesProbes() {
        val snap = demoSnapshot()
        capture("7-devices-probes") {
            AppScaffold(timeText = { BbqTimeText() }) {
                // Start scrolled down to the probe section.
                val state = androidx.wear.compose.foundation.lazy.rememberScalingLazyListState(initialCenterItemIndex = 6)
                DevicesScreen(snap, TempUnit.FAHRENHEIT, state)
            }
        }
    }

    // --- alarms ---

    private val leftHigh = dev.kirk.bbqwatch.data.AlarmKey(dev.kirk.bbqwatch.data.AlarmTarget.LEFT_GRILL, dev.kirk.bbqwatch.data.AlarmKind.HIGH)

    private fun demoAlarms() = dev.kirk.bbqwatch.data.AlarmSettings()
        .with(leftHigh, TempUnit.FAHRENHEIT.toCelsius(260.0))
        .with(dev.kirk.bbqwatch.data.AlarmKey(dev.kirk.bbqwatch.data.AlarmTarget.LEFT_GRILL, dev.kirk.bbqwatch.data.AlarmKind.LOW), TempUnit.FAHRENHEIT.toCelsius(225.0))
        .with(dev.kirk.bbqwatch.data.AlarmKey(dev.kirk.bbqwatch.data.AlarmTarget.RIGHT_GRILL, dev.kirk.bbqwatch.data.AlarmKind.HIGH), TempUnit.FAHRENHEIT.toCelsius(275.0))
        .with(dev.kirk.bbqwatch.data.AlarmKey(dev.kirk.bbqwatch.data.AlarmTarget.PROBE2_AMBIENT, dev.kirk.bbqwatch.data.AlarmKind.HIGH), TempUnit.FAHRENHEIT.toCelsius(280.0))

    private fun firing(snap: BbqSnapshot, settings: dev.kirk.bbqwatch.data.AlarmSettings) =
        dev.kirk.bbqwatch.data.AlarmEngine().apply { evaluate(snap, settings, snap.nowMs) }.active

    @Test fun allTemps() = shoot("0-all", PAGE_ALL, demoSnapshot())

    @Test
    fun allTempsAlarmingScrolled() {
        val snap = demoSnapshot()
        val alarms = demoAlarms()
        capture("0-all-alarm-scrolled") {
            AppScaffold(timeText = { BbqTimeText() }) {
                val state = androidx.wear.compose.foundation.lazy.rememberScalingLazyListState(initialCenterItemIndex = 5)
                AllPage(snap, TempUnit.FAHRENHEIT, demo = false, activeAlarms = firing(snap, alarms), listState = state)
            }
        }
    }

    @Test
    fun grillAlarming() {
        val snap = demoSnapshot()
        val alarms = demoAlarms()
        capture("a1-grill-alarm") {
            BbqPager(snap, TempUnit.FAHRENHEIT, true, demo = false, problem = null, alarms = alarms, activeAlarms = firing(snap, alarms))
        }
    }

    @Test
    fun probeWithAlarm() {
        val snap = demoSnapshot()
        val alarms = demoAlarms()
        capture("a2-probe2-alarm-set") {
            BbqPager(snap, TempUnit.FAHRENHEIT, true, demo = false, problem = null, alarms = alarms, activeAlarms = firing(snap, alarms), initialPage = probePage(2))
        }
    }

    @Test
    fun alarmList() {
        val snap = demoSnapshot()
        capture("a3-alarm-list") {
            AppScaffold(timeText = { BbqTimeText() }) { AlarmsScreen(demoAlarms(), snap, TempUnit.FAHRENHEIT) }
        }
    }

    @Test
    fun alarmListProbe2() {
        val snap = demoSnapshot()
        capture("a3-alarm-list-probe2") {
            AppScaffold(timeText = { BbqTimeText() }) {
                val state = androidx.wear.compose.foundation.lazy.rememberScalingLazyListState(
                    initialCenterItemIndex = alarmListCenter(dev.kirk.bbqwatch.data.AlarmTarget.PROBE2_AMBIENT),
                )
                AlarmsScreen(demoAlarms(), snap, TempUnit.FAHRENHEIT, state)
            }
        }
    }

    @Test
    fun alarmValue() {
        val snap = demoSnapshot()
        capture("a4-alarm-value") {
            AppScaffold(timeText = { BbqTimeText() }) {
                AlarmValueScreen(leftHigh, 260, TempUnit.FAHRENHEIT, snap.left!!.temp, isSet = true, warning = null, {}, {}, {})
            }
        }
    }

    @Test
    fun alarmValueNew() {
        val snap = demoSnapshot()
        capture("a4-alarm-value-new") {
            AppScaffold(timeText = { BbqTimeText() }) {
                AlarmValueScreen(leftHigh, 220, TempUnit.FAHRENHEIT, snap.left!!.temp, isSet = false, warning = "At or below your low (225°)", {}, {}, {})
            }
        }
    }

    @Test
    fun alarmAlert() {
        val snap = demoSnapshot()
        val active = firing(snap, demoAlarms())
        capture("a5-alarm-alert") {
            AppScaffold(timeText = { BbqTimeText() }) { AlarmAlertScreen(active.take(1), TempUnit.FAHRENHEIT, demo = false, {}, {}) }
        }
    }

    /** Left gauge too cold (blue), right too hot (red), probe 2 ambient too cold (blue). */
    private fun mixedAlarms(snap: BbqSnapshot): List<dev.kirk.bbqwatch.data.ActiveAlarm> {
        val falling = dev.kirk.bbqwatch.trend.Trend(Direction.FALLING, -2.0)
        val rising = dev.kirk.bbqwatch.trend.Trend(Direction.RISING, 2.0)
        fun alarm(target: dev.kirk.bbqwatch.data.AlarmTarget, kind: dev.kirk.bbqwatch.data.AlarmKind, offsetF: Double): dev.kirk.bbqwatch.data.ActiveAlarm {
            val c = target.reading(snap)!!.celsius!!
            return dev.kirk.bbqwatch.data.ActiveAlarm(
                dev.kirk.bbqwatch.data.AlarmKey(target, kind), c, c + offsetF / 1.8,
                if (kind == dev.kirk.bbqwatch.data.AlarmKind.HIGH) rising else falling, snap.nowMs, snoozed = false,
            )
        }
        return listOf(
            alarm(dev.kirk.bbqwatch.data.AlarmTarget.LEFT_GRILL, dev.kirk.bbqwatch.data.AlarmKind.LOW, 5.0),
            alarm(dev.kirk.bbqwatch.data.AlarmTarget.RIGHT_GRILL, dev.kirk.bbqwatch.data.AlarmKind.HIGH, -5.0),
            alarm(dev.kirk.bbqwatch.data.AlarmTarget.PROBE2_AMBIENT, dev.kirk.bbqwatch.data.AlarmKind.LOW, 5.0),
        )
    }

    private fun settingsFor(active: List<dev.kirk.bbqwatch.data.ActiveAlarm>) =
        active.fold(dev.kirk.bbqwatch.data.AlarmSettings()) { s, a -> s.with(a.key, a.limitC) }

    @Test
    fun smokerLowAndHigh() {
        val snap = demoSnapshot()
        val active = mixedAlarms(snap)
        capture("a1-smoker-low-high") {
            BbqPager(snap, TempUnit.FAHRENHEIT, true, demo = false, problem = null, alarms = settingsFor(active), activeAlarms = active)
        }
    }

    @Test
    fun probeLow() {
        val snap = demoSnapshot()
        val active = mixedAlarms(snap)
        capture("a2-probe2-low") {
            BbqPager(snap, TempUnit.FAHRENHEIT, true, demo = false, problem = null, alarms = settingsFor(active), activeAlarms = active, initialPage = probePage(2))
        }
    }

    @Test
    fun allTempsLowAndHigh() {
        val snap = demoSnapshot()
        capture("0-all-low-high") {
            AppScaffold(timeText = { BbqTimeText() }) {
                AllPage(snap, TempUnit.FAHRENHEIT, demo = false, activeAlarms = mixedAlarms(snap))
            }
        }
    }

    @Test
    fun alarmAlertLow() {
        val snap = demoSnapshot()
        capture("a5-alarm-alert-low") {
            AppScaffold(timeText = { BbqTimeText() }) { AlarmAlertScreen(mixedAlarms(snap).take(1), TempUnit.FAHRENHEIT, demo = false, {}, {}) }
        }
    }

    // --- cooks: done temps, stall, estimates, past cooks ---

    private val wallNow = 1_765_000_000_000L
    private val doneTemps = (1..4).fold(dev.kirk.bbqwatch.data.AlarmSettings()) { s, slot ->
        s.with(dev.kirk.bbqwatch.data.AlarmKey(dev.kirk.bbqwatch.data.AlarmTarget.coreOf(slot), dev.kirk.bbqwatch.data.AlarmKind.DONE), TempUnit.FAHRENHEIT.toCelsius(203.0))
    }

    /** The demo cook's analysis, as the repository would publish it. */
    private fun demoCooks(): List<dev.kirk.bbqwatch.data.CookStatus?> {
        val log = HistoryLog().also { DemoFeed.fillHistory(it, wallNow) }
        return (1..4).map { slot ->
            val serial = 0xDE000000 + slot
            dev.kirk.bbqwatch.data.CookAnalyzer.current(
                log.points(dev.kirk.bbqwatch.data.HistoryKeys.probeCore(serial), 0, Long.MAX_VALUE),
                log.points(dev.kirk.bbqwatch.data.HistoryKeys.probeSurface(serial), 0, Long.MAX_VALUE),
                log.points(dev.kirk.bbqwatch.data.HistoryKeys.probeAmbient(serial), 0, Long.MAX_VALUE),
                TempUnit.FAHRENHEIT.toCelsius(203.0),
            )
        }
    }

    private fun shootCook(name: String, slot: Int, cooks: List<dev.kirk.bbqwatch.data.CookStatus?>, active: List<dev.kirk.bbqwatch.data.ActiveAlarm> = emptyList()) {
        val snap = demoSnapshot()
        capture(name) {
            AppScaffold(timeText = { BbqTimeText() }) {
                ProbePage(
                    slot, snap.probes[slot - 1], snap.assignments.probeSlots[slot - 1], snap, TempUnit.FAHRENHEIT,
                    alarms = doneTemps, activeAlarms = active, cook = cooks[slot - 1], nowWallMs = wallNow,
                )
            }
        }
    }

    @Test fun cookStall() = shootCook("c1-probe2-stall", 2, demoCooks())
    @Test fun cookStallZone() = shootCook("c2-probe1-stall-zone", 1, demoCooks())

    @Test fun cookEta() {
        val cooks = demoCooks().toMutableList()
        cooks[0] = cooks[0]!!.copy(
            phase = dev.kirk.bbqwatch.data.CookPhase.PUSH, inStallZone = false,
            etaMs = wallNow + 3 * 3_600_000L + 22 * 60_000L, etaTempC = TempUnit.FAHRENHEIT.toCelsius(203.0),
        )
        shootCook("c3-probe1-eta", 1, cooks)
    }

    @Test fun cookStallBreaking() {
        val cooks = demoCooks().toMutableList()
        cooks[1] = cooks[1]!!.copy(stallBreaking = true)
        shootCook("c3-probe2-stall-breaking", 2, cooks)
    }

    private fun doneAlarm(): List<dev.kirk.bbqwatch.data.ActiveAlarm> {
        val snap = demoSnapshot()
        val key = dev.kirk.bbqwatch.data.AlarmKey(dev.kirk.bbqwatch.data.AlarmTarget.PROBE4_CORE, dev.kirk.bbqwatch.data.AlarmKind.DONE)
        return listOf(
            dev.kirk.bbqwatch.data.ActiveAlarm(key, snap.probes[3]!!.core.celsius!!, TempUnit.FAHRENHEIT.toCelsius(203.0), snap.probes[3]!!.core.trend, 0, snoozed = false),
        )
    }

    @Test fun cookDoneAlarm() = shootCook("c4-probe4-done-alarm", 4, demoCooks(), doneAlarm())

    @Test fun doneAlert() {
        val active = doneAlarm()
        capture("c6-done-alert") {
            AppScaffold(timeText = { BbqTimeText() }) { AlarmAlertScreen(active, TempUnit.FAHRENHEIT, demo = false, {}, {}) }
        }
    }

    @Test
    fun doneValue() {
        val snap = demoSnapshot()
        val key = dev.kirk.bbqwatch.data.AlarmKey(dev.kirk.bbqwatch.data.AlarmTarget.PROBE2_CORE, dev.kirk.bbqwatch.data.AlarmKind.DONE)
        capture("c5-done-value") {
            AppScaffold(timeText = { BbqTimeText() }) {
                AlarmValueScreen(key, 203, TempUnit.FAHRENHEIT, snap.probes[1]!!.core, isSet = false, warning = null, {}, {}, {})
            }
        }
    }

    @Test
    fun alarmListProbe2Done() {
        val snap = demoSnapshot()
        capture("c5-alarm-list-probe2") {
            AppScaffold(timeText = { BbqTimeText() }) {
                val state = androidx.wear.compose.foundation.lazy.rememberScalingLazyListState(
                    initialCenterItemIndex = alarmListCenter(dev.kirk.bbqwatch.data.AlarmTarget.PROBE2_CORE),
                )
                AlarmsScreen(demoAlarms().with(dev.kirk.bbqwatch.data.AlarmKey(dev.kirk.bbqwatch.data.AlarmTarget.PROBE2_CORE, dev.kirk.bbqwatch.data.AlarmKind.DONE), TempUnit.FAHRENHEIT.toCelsius(203.0)), snap, TempUnit.FAHRENHEIT, state)
            }
        }
    }

    private fun pastCook(): dev.kirk.bbqwatch.data.CookRecord {
        // The demo's resting brisket (probe 4) went from the fridge to done: a cook worth keeping.
        val log = HistoryLog().also { DemoFeed.fillHistory(it, wallNow) }
        val serial = 0xDE000004
        val core = log.points(dev.kirk.bbqwatch.data.HistoryKeys.probeCore(serial), 0, Long.MAX_VALUE)
        val surface = log.points(dev.kirk.bbqwatch.data.HistoryKeys.probeSurface(serial), 0, Long.MAX_VALUE)
        val ambient = log.points(dev.kirk.bbqwatch.data.HistoryKeys.probeAmbient(serial), 0, Long.MAX_VALUE)
        val done = TempUnit.FAHRENHEIT.toCelsius(203.0)
        val status = dev.kirk.bbqwatch.data.CookAnalyzer.analyze(core, surface, ambient, done)
        return dev.kirk.bbqwatch.data.CookLog.record(serial, 4, core, surface, ambient, status, done)
    }

    @Test
    fun pastCooks() {
        val cook = pastCook()
        capture("c7-past-cooks") {
            AppScaffold(timeText = { BbqTimeText() }) { CooksScreen(listOf(cook.copy(meat = dev.kirk.bbqwatch.data.Meat(dev.kirk.bbqwatch.data.Cut.BRISKET, 14)), cook.copy(startMs = cook.startMs - 86_400_000L * 9, endMs = cook.endMs - 86_400_000L * 9, peakAtMs = cook.peakAtMs - 86_400_000L * 9, slot = 2))) }
        }
    }

    @Test fun pastCooksEmpty() = capture("c7-past-cooks-empty") {
        AppScaffold(timeText = { BbqTimeText() }) { CooksScreen(emptyList()) }
    }

    @Test
    fun cookDetail() {
        val cook = pastCook()
        capture("c8-cook-detail") {
            AppScaffold(timeText = { BbqTimeText() }) { CookDetailScreen(cook, TempUnit.FAHRENHEIT, is24h = false) }
        }
    }

    @Test
    fun probeMenu() {
        val snap = demoSnapshot()
        val cook = demoCooks()[1]!!.copy(wrappedAtMs = wallNow - 25 * 60_000L)
        capture("d1-probe-menu") {
            AppScaffold(timeText = { BbqTimeText() }) {
                ProbeMenuScreen(
                    2, snap, TempUnit.FAHRENHEIT, doneTemps,
                    dev.kirk.bbqwatch.data.Meat(dev.kirk.bbqwatch.data.Cut.BRISKET, 14), cook, is24h = false,
                )
            }
        }
    }

    @Test fun meatCuts() = capture("d2-meat-cuts") {
        AppScaffold(timeText = { BbqTimeText() }) {
            MeatCutScreen("Probe 2", dev.kirk.bbqwatch.data.Meat(dev.kirk.bbqwatch.data.Cut.BRISKET, 14))
        }
    }

    @Test fun meatWeight() = capture("d3-meat-weight") {
        AppScaffold(timeText = { BbqTimeText() }) { MeatWeightScreen(dev.kirk.bbqwatch.data.Cut.BRISKET, 14) }
    }

    @Test
    fun probeWithMeatWrapped() {
        val snap = demoSnapshot()
        val cooks = demoCooks().toMutableList()
        cooks[1] = cooks[1]!!.copy(wrappedAtMs = wallNow - 10 * 60_000L)
        capture("d4-probe2-brisket-wrapped") {
            AppScaffold(timeText = { BbqTimeText() }) {
                ProbePage(
                    2, snap.probes[1], snap.assignments.probeSlots[1], snap, TempUnit.FAHRENHEIT,
                    alarms = doneTemps, cook = cooks[1], nowWallMs = wallNow,
                    meat = dev.kirk.bbqwatch.data.Meat(dev.kirk.bbqwatch.data.Cut.PORK_BUTT, 9),
                )
            }
        }
    }

    @Test
    fun cookDetailLabelled() {
        val cook = pastCook().let { it.copy(meat = dev.kirk.bbqwatch.data.Meat(dev.kirk.bbqwatch.data.Cut.BRISKET, 14), wrapMs = it.startMs + 120 * 60_000L) }
        capture("d5-cook-detail-labelled") {
            AppScaffold(timeText = { BbqTimeText() }) { CookDetailScreen(cook, TempUnit.FAHRENHEIT, is24h = false) }
        }
    }

    @Test fun graphProbe2Surface() = shootGraph("9-graph-probe2-cook", GraphTarget.Probe(2), GraphRange.COOK)

    @Test
    fun devices() {
        val snap = demoSnapshot()
        capture("7-devices") { AppScaffold(timeText = { BbqTimeText() }) { DevicesScreen(snap, TempUnit.FAHRENHEIT) } }
    }
}
