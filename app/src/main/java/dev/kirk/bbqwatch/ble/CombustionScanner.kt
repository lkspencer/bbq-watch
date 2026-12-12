package dev.kirk.bbqwatch.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.SystemClock
import android.util.Log
import dev.kirk.bbqwatch.protocol.COMBUSTION_VENDOR_ID
import dev.kirk.bbqwatch.protocol.CombustionAdvertisement
import dev.kirk.bbqwatch.protocol.CombustionParser

/** One advertisement and when the radio heard it (elapsedRealtime ms), which can be a while before delivery. */
data class Heard(val ad: CombustionAdvertisement, val elapsedMs: Long)

/**
 * Passive BLE scan for Combustion advertisements. Nothing ever connects: the
 * probes and every MeatNet node (each Giant Grill Gauge included) broadcast the
 * temperatures, so this works alongside the Combustion phone app and doesn't
 * use up any of a probe's connection slots.
 *
 * Two speeds:
 * - **Live** (app on screen): low-latency scan, every packet delivered at once.
 * - **Background**: low-power scan (radio listening ~10% of the time instead
 *   of ~25%), and where the Bluetooth chip supports it, results are batched in
 *   the chip and handed over every [BATCH_MS], so the watch wakes up a few
 *   times a minute instead of several times a second. Each result keeps the
 *   time it was heard, so momentum is still computed on real timing. A smoker
 *   doesn't care about seconds.
 *
 * The hardware filter on vendor ID 0x09C7 keeps the CPU asleep between hits and
 * is also what lets Android keep scanning with the screen off.
 */
class CombustionScanner(
    context: Context,
    private val onHeard: (List<Heard>) -> Unit,
    private val onError: (Int) -> Unit,
) {
    private val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter

    /** Null when stopped; otherwise whether the running scan is the live one. */
    private var runningLive: Boolean? = null
    private var batching = false

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) = deliver(listOf(result))

        override fun onBatchScanResults(results: MutableList<ScanResult>) = deliver(results)

        override fun onScanFailed(errorCode: Int) {
            Log.w(TAG, "scan failed: $errorCode")
            runningLive = null
            onError(errorCode)
        }
    }

    val bluetoothEnabled: Boolean get() = adapter?.isEnabled == true

    /** Start, or restart at the other speed. No-op if already running at this speed. */
    @SuppressLint("MissingPermission") // Callers check BLUETOOTH_SCAN (or location on API 30) first.
    fun start(live: Boolean): Boolean {
        if (runningLive == live) return true
        val scanner = adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner ?: return false
        if (runningLive != null) stopScan()

        val batch = !live && adapter.isOffloadedScanBatchingSupported
        val filter = ScanFilter.Builder()
            .setManufacturerData(COMBUSTION_VENDOR_ID, ByteArray(0))
            .build()
        val settings = ScanSettings.Builder()
            .setScanMode(if (live) ScanSettings.SCAN_MODE_LOW_LATENCY else ScanSettings.SCAN_MODE_LOW_POWER)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .setReportDelay(if (batch) BATCH_MS else 0)
            .build()
        return try {
            scanner.startScan(listOf(filter), settings, callback)
            runningLive = live
            batching = batch
            Log.i(TAG, if (live) "scan: live" else "scan: background, low power" + if (batch) ", batched ${BATCH_MS / 1000} s" else ", unbatched")
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "missing permission", e)
            false
        }
    }

    fun stop() {
        if (runningLive == null) return
        stopScan()
        runningLive = null
    }

    @SuppressLint("MissingPermission")
    private fun stopScan() {
        try {
            val scanner = adapter?.bluetoothLeScanner ?: return
            if (batching) scanner.flushPendingScanResults(callback) // don't drop what the chip is holding
            scanner.stopScan(callback)
        } catch (e: Exception) {
            Log.w(TAG, "stopScan", e)
        }
        batching = false
    }

    private fun deliver(results: List<ScanResult>) {
        val now = SystemClock.elapsedRealtime()
        val heard = results.mapNotNull { result ->
            val data = result.scanRecord?.getManufacturerSpecificData(COMBUSTION_VENDOR_ID) ?: return@mapNotNull null
            val ad = CombustionParser.parse(data) ?: return@mapNotNull null
            // timestampNanos is elapsedRealtimeNanos when the packet was heard; distrust anything odd.
            val at = result.timestampNanos / 1_000_000
            Heard(ad, if (at in (now - MAX_AGE_MS)..now) at else now)
        }.sortedBy { it.elapsedMs }
        if (heard.isNotEmpty()) onHeard(heard)
    }

    companion object {
        private const val TAG = "CombustionScanner"

        /** Background batch interval: alarms and the watch face lag by at most about this much. */
        const val BATCH_MS = 20_000L

        private const val MAX_AGE_MS = 5 * 60_000L
    }
}
