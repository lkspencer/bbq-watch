package dev.kirk.bbqwatch.ui

import android.bluetooth.BluetoothManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.wear.compose.foundation.pager.HorizontalPager
import androidx.wear.compose.foundation.pager.rememberPagerState
import androidx.wear.compose.material3.AnimatedPage
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.HorizontalPagerScaffold
import androidx.wear.compose.material3.TimeText
import dev.kirk.bbqwatch.data.ActiveAlarm
import dev.kirk.bbqwatch.data.AlarmSettings
import dev.kirk.bbqwatch.data.AlarmTarget
import dev.kirk.bbqwatch.data.BbqRepository
import dev.kirk.bbqwatch.data.BbqSnapshot
import dev.kirk.bbqwatch.data.CookStatus
import dev.kirk.bbqwatch.data.GraphTarget
import dev.kirk.bbqwatch.data.Meat
import dev.kirk.bbqwatch.data.PROBE_SLOTS
import dev.kirk.bbqwatch.data.TempUnit
import dev.kirk.bbqwatch.service.MonitorService

class MainActivity : ComponentActivity() {

    private val permissionGranted = mutableStateOf(false)

    /** Ask automatically once per launch; after a denial only the Setup button asks again. */
    private var askedForPermission = false

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            permissionGranted.value = hasScanPermission(this)
            startMonitoring()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BbqRepository.init(this)
        permissionGranted.value = hasScanPermission(this)

        setContent {
            BbqTheme {
                val snapshot by BbqRepository.snapshot.collectAsStateWithLifecycle()
                val unit by BbqRepository.unit.collectAsStateWithLifecycle()
                val monitoring by BbqRepository.monitoring.collectAsStateWithLifecycle()
                val demo by BbqRepository.demo.collectAsStateWithLifecycle()
                val scanError by BbqRepository.scanError.collectAsStateWithLifecycle()
                val alarms by BbqRepository.alarmSettings.collectAsStateWithLifecycle()
                val activeAlarms by BbqRepository.activeAlarms.collectAsStateWithLifecycle()
                val cooks by BbqRepository.cooks.collectAsStateWithLifecycle()
                val pastCooks by BbqRepository.pastCooks.collectAsStateWithLifecycle()
                val meats by BbqRepository.meats.collectAsStateWithLifecycle()
                val problem = when {
                    !permissionGranted.value -> "Bluetooth permission needed — tap Start monitoring"
                    getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled != true -> "Bluetooth is off"
                    scanError != null -> "Bluetooth scan error $scanError — retrying"
                    else -> null
                }
                BbqPager(
                    snapshot = snapshot,
                    unit = unit,
                    monitoring = monitoring,
                    demo = demo,
                    problem = problem,
                    alarms = alarms,
                    activeAlarms = activeAlarms,
                    cooks = cooks,
                    meats = meats,
                    pastCookCount = pastCooks.size,
                    onOpenProbe = { slot -> startActivity(ProbeMenuActivity.intent(this, slot)) },
                    onDevices = { startActivity(Intent(this, DevicesActivity::class.java)) },
                    onPastCooks = { startActivity(Intent(this, CooksActivity::class.java)) },
                    onOpenAlarms = { target -> startActivity(AlarmsActivity.intent(this, target)) },
                    onOpenGraph = { target -> startActivity(GraphActivity.intent(this, target)) },
                    onSwap = { BbqRepository.updateAssignments { it.swappedGauges() } },
                    onToggleUnit = {
                        BbqRepository.setUnit(if (unit == TempUnit.FAHRENHEIT) TempUnit.CELSIUS else TempUnit.FAHRENHEIT)
                    },
                    onToggleDemo = {
                        BbqRepository.setDemo(!demo)
                        startMonitoring(askIfNeeded = true)
                    },
                    onToggleMonitoring = {
                        if (monitoring) MonitorService.stop(this) else startMonitoring(askIfNeeded = true)
                    },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        BbqRepository.uiVisible.value = true
        startMonitoring(askIfNeeded = !askedForPermission)
    }

    override fun onStop() {
        BbqRepository.uiVisible.value = false
        super.onStop()
    }

    private fun startMonitoring(askIfNeeded: Boolean = false) {
        permissionGranted.value = hasScanPermission(this)
        if (permissionGranted.value) {
            MonitorService.start(this)
        } else if (askIfNeeded) {
            askedForPermission = true
            permissionLauncher.launch(requiredPermissions())
        }
    }
}

/**
 * Page order: All temps (one swipe right of where the app opens), Smoker,
 * Probe 1–4, Setup. The app opens on Smoker.
 */
const val PAGE_ALL = 0
const val PAGE_SMOKER = 1
fun probePage(slot: Int) = PAGE_SMOKER + slot
const val PAGE_SETUP = PAGE_SMOKER + PROBE_SLOTS + 1

@Composable
fun BbqPager(
    snapshot: BbqSnapshot,
    unit: TempUnit,
    monitoring: Boolean,
    demo: Boolean,
    problem: String?,
    alarms: AlarmSettings = AlarmSettings(),
    activeAlarms: List<ActiveAlarm> = emptyList(),
    cooks: List<CookStatus?> = emptyList(),
    meats: Map<Int, Meat> = emptyMap(),
    onDevices: () -> Unit = {},
    onOpenProbe: (Int) -> Unit = {},
    onPastCooks: () -> Unit = {},
    onOpenAlarms: (AlarmTarget?) -> Unit = {},
    onOpenGraph: (GraphTarget) -> Unit = {},
    onSwap: () -> Unit = {},
    onToggleUnit: () -> Unit = {},
    onToggleDemo: () -> Unit = {},
    onToggleMonitoring: () -> Unit = {},
    initialPage: Int = PAGE_SMOKER,
    pastCookCount: Int = 0,
) {
    AppScaffold(timeText = { BbqTimeText() }) {
        val pagerState = rememberPagerState(initialPage = initialPage) { PAGE_SETUP + 1 }
        HorizontalPagerScaffold(pagerState = pagerState) {
            HorizontalPager(state = pagerState) { page ->
                AnimatedPage(pageIndex = page, pagerState = pagerState) {
                    when (page) {
                        PAGE_ALL -> AllPage(
                            snapshot, unit, demo, activeAlarms,
                            onOpenGraph = onOpenGraph,
                            onOpenAlarms = onOpenAlarms,
                            onOpenProbe = onOpenProbe,
                        )
                        PAGE_SMOKER -> GrillPage(
                            snapshot, unit, monitoring, demo, alarms, activeAlarms,
                            onOpenGraph = { onOpenGraph(GraphTarget.Grill) },
                            onOpenAlarms = { onOpenAlarms(AlarmTarget.LEFT_GRILL) },
                        )
                        in probePage(1)..probePage(PROBE_SLOTS) -> ProbePage(
                            slot = page - PAGE_SMOKER,
                            probe = snapshot.probes[page - PAGE_SMOKER - 1],
                            assignedSerial = snapshot.assignments.probeSlots[page - PAGE_SMOKER - 1],
                            snapshot = snapshot,
                            unit = unit,
                            demo = demo,
                            alarms = alarms,
                            activeAlarms = activeAlarms,
                            onOpenGraph = { onOpenGraph(GraphTarget.Probe(page - PAGE_SMOKER)) },
                            cook = cooks.getOrNull(page - PAGE_SMOKER - 1),
                            meat = meats[page - PAGE_SMOKER],
                            onOpenAlarms = { onOpenProbe(page - PAGE_SMOKER) },
                        )
                        else -> SetupPage(
                            snapshot, unit, monitoring, demo, problem, alarms.count, pastCookCount,
                            onDevices, { onOpenAlarms(null) }, onPastCooks, onSwap, onToggleUnit, onToggleDemo, onToggleMonitoring,
                        )
                    }
                }
            }
        }
    }
}
