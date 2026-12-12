package dev.kirk.bbqwatch.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import dev.kirk.bbqwatch.R
import dev.kirk.bbqwatch.complication.Complications
import dev.kirk.bbqwatch.data.BbqRepository
import dev.kirk.bbqwatch.data.DemoFeed
import dev.kirk.bbqwatch.data.TempUnit
import dev.kirk.bbqwatch.protocol.CombustionParser
import dev.kirk.bbqwatch.ui.MainActivity
import dev.kirk.bbqwatch.ui.hasScanPermission
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Foreground service that keeps the BLE scan (and so the trend history) going
 * while the app isn't on screen, and shows up on the watch face as an ongoing
 * activity. Scans live while the app is visible, low-power and batched otherwise.
 *
 * Stops itself after [IDLE_STOP_MS] with nothing heard, so forgetting to stop
 * it after a cook doesn't drain the battery all week.
 */
class MonitorService : LifecycleService() {

    private lateinit var scanner: dev.kirk.bbqwatch.ble.CombustionScanner
    private var ongoingStatus: String? = null
    private var lastStatusUpdateMs = 0L
    private var demoJob: Job? = null
    private lateinit var alarmNotifier: AlarmNotifier
    private var lastAlarmCheckMs: Long? = null

    override fun onCreate() {
        super.onCreate()
        BbqRepository.init(this)
        alarmNotifier = AlarmNotifier(this)
        scanner = dev.kirk.bbqwatch.ble.CombustionScanner(
            this,
            onHeard = { heard ->
                val now = BbqRepository.now()
                val wallNow = BbqRepository.wallNow()
                // Background results come in batches up to 20 s old: file each under when it was heard.
                heard.forEach { BbqRepository.ingest(it.ad, it.elapsedMs, wallMs = wallNow - (now - it.elapsedMs)) }
                // With the screen off the CPU sleeps and the ticker below stalls; a batch
                // arriving is what wakes us, so alarms are checked here too.
                checkAlarms(now, refresh = true)
            },
            onError = { BbqRepository.scanError.value = it },
        )
        createChannel()
        try {
            startForegroundWithOngoingActivity()
        } catch (e: Exception) {
            // No Bluetooth permission (required for the connectedDevice type on
            // API 34+), or a sticky restart the system won't let into the foreground.
            Log.w(TAG, "can't start in foreground", e)
            stopSelf()
            return
        }
        BbqRepository.monitoring.value = true

        // Scan mode follows screen visibility (debounced so quick app switches
        // don't trip Android's 5-starts-per-30s scan throttle).
        lifecycleScope.launch {
            BbqRepository.uiVisible.combine(BbqRepository.demo) { visible, demo -> visible to demo }
                .collectLatest { (_, demo) ->
                    delay(1_500)
                    if (demo) {
                        scanner.stop()
                        startDemo()
                    } else {
                        stopDemo()
                        if (hasScanPermission(this@MonitorService) && scanner.start(live = BbqRepository.uiVisible.value)) {
                            BbqRepository.scanError.value = null
                        }
                    }
                }
        }

        // Once a second: recompute trends/staleness, push complication and
        // ongoing-activity updates, and check for idle.
        lifecycleScope.launch {
            val started = BbqRepository.now()
            var lastStartAttempt = started
            var lastSave = started
            while (isActive) {
                val now = BbqRepository.now()
                BbqRepository.refresh(now)
                checkAlarms(now, refresh = false)
                if (now - lastSave >= HISTORY_SAVE_MS) {
                    lastSave = now
                    withContext(Dispatchers.IO) {
                        BbqRepository.saveHistory()
                        BbqRepository.saveCooks()
                    }
                }
                Complications.maybeUpdate(this@MonitorService, now)
                updateOngoingStatus(now)

                val lastHeard = BbqRepository.snapshot.value.lastPacketMs ?: started
                if (!BbqRepository.uiVisible.value && now - lastHeard > IDLE_STOP_MS) {
                    stopSelf()
                    break
                }
                // Bluetooth may have been off, or the scan may have failed: retry
                // every 30 s (a no-op while the scan is running in this mode).
                if (now - lastStartAttempt >= RETRY_MS && !BbqRepository.demo.value &&
                    hasScanPermission(this@MonitorService)
                ) {
                    lastStartAttempt = now
                    if (scanner.start(live = BbqRepository.uiVisible.value)) BbqRepository.scanError.value = null
                }
                // Background data only changes every batch, so there's nothing to do every second.
                delay(if (BbqRepository.uiVisible.value) 1_000 else 5_000)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        return START_STICKY
    }

    override fun onDestroy() {
        scanner.stop()
        stopDemo()
        if (::alarmNotifier.isInitialized) alarmNotifier.clear()
        BbqRepository.stopAlarms()
        BbqRepository.saveHistory()
        BbqRepository.saveCooks()
        BbqRepository.monitoring.value = false
        Complications.updateNow(this)
        super.onDestroy()
    }

    /** At most once a second, whichever of packets and the ticker gets here first. */
    private fun checkAlarms(now: Long, refresh: Boolean) {
        val last = lastAlarmCheckMs
        if (last != null && now - last in 0 until ALARM_CHECK_MS) return
        lastAlarmCheckMs = now
        if (refresh) BbqRepository.refresh(now)
        val buzz = BbqRepository.checkAlarms(now)
        if (buzz) Log.i(TAG, "alarm: " + BbqRepository.activeAlarms.value.joinToString { it.key.toString() })
        alarmNotifier.update(BbqRepository.activeAlarms.value, buzz, BbqRepository.unit.value, BbqRepository.demo.value)
    }

    private fun startDemo() {
        if (demoJob != null) return
        demoJob = lifecycleScope.launch {
            val start = BbqRepository.now()
            while (isActive) {
                // Pretend the demo cook has been going for a while so arrows show at once.
                val elapsed = BbqRepository.now() - start + 10 * 60_000L
                DemoFeed.packets(elapsed).forEach { packet ->
                    CombustionParser.parse(packet)?.let { BbqRepository.ingest(it, fromDemo = true) }
                }
                delay(1_000)
            }
        }
    }

    private fun stopDemo() {
        demoJob?.cancel()
        demoJob = null
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW),
        )
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this,
        0,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun notificationBuilder(text: String) = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_flame)
        .setContentTitle(getString(R.string.app_name))
        .setContentText(text)
        .setContentIntent(openAppIntent())
        .setCategory(NotificationCompat.CATEGORY_WORKOUT)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setSilent(true)

    private fun buildNotification(text: String): android.app.Notification {
        val builder = notificationBuilder(text)
        OngoingActivity.Builder(this, NOTIFICATION_ID, builder)
            .setStaticIcon(R.drawable.ic_flame)
            .setTouchIntent(openAppIntent())
            .setStatus(Status.Builder().addTemplate(text).build())
            .build()
            .apply(this)
        return builder.build()
    }

    private fun startForegroundWithOngoingActivity() {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        } else {
            0
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(getString(R.string.status_listening)), type)
    }

    private fun updateOngoingStatus(now: Long) {
        val snap = BbqRepository.snapshot.value
        val unit: TempUnit = BbqRepository.unit.value
        val text = if (snap.left == null && snap.right == null) {
            getString(R.string.status_listening)
        } else {
            "L ${unit.format(snap.left?.temp?.celsius)}  R ${unit.format(snap.right?.temp?.celsius)}"
        }
        if (text == ongoingStatus || now - lastStatusUpdateMs < STATUS_MIN_INTERVAL_MS) return
        if (!BbqRepository.uiVisible.value && now - lastStatusUpdateMs < STATUS_BACKGROUND_INTERVAL_MS) return
        ongoingStatus = text
        lastStatusUpdateMs = now
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(text))
    }

    companion object {
        private const val TAG = "MonitorService"
        private const val CHANNEL_ID = "monitor"
        private const val NOTIFICATION_ID = 1
        private const val STATUS_MIN_INTERVAL_MS = 10_000L
        /** The watch-face chip only needs to keep up with a smoker. */
        private const val STATUS_BACKGROUND_INTERVAL_MS = 60_000L
        private const val IDLE_STOP_MS = 30 * 60_000L
        private const val RETRY_MS = 30_000L
        private const val HISTORY_SAVE_MS = 60_000L
        private const val ALARM_CHECK_MS = 1_000L

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, MonitorService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, MonitorService::class.java))
        }
    }
}
