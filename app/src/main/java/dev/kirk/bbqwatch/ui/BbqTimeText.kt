package dev.kirk.bbqwatch.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.wear.compose.foundation.CurvedTextStyle
import androidx.wear.compose.material3.TimeText
import androidx.wear.compose.material3.timeTextCurvedText
import androidx.wear.compose.material3.timeTextSeparator

data class BatteryState(val percent: Int, val charging: Boolean)

fun batteryFrom(intent: Intent?): BatteryState? {
    intent ?: return null
    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
    if (level < 0 || scale <= 0) return null
    val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
    val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
    return BatteryState(level * 100 / scale, charging)
}

/** Watch battery colour: green while charging, amber at 20 % and below, red at 10 % and below. */
fun batteryColor(state: BatteryState): Color? = when {
    state.charging -> Color(0xFF81C784)
    state.percent <= 10 -> BbqColors.Danger
    state.percent <= 20 -> BbqColors.Warning
    else -> null
}

/** The clock along the top edge, followed by the watch's battery percentage ("9:32 · 78%"). */
@Composable
fun BbqTimeText() {
    val context = LocalContext.current
    var battery by remember { mutableStateOf<BatteryState?>(null) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                battery = batteryFrom(intent)
            }
        }
        // ACTION_BATTERY_CHANGED is sticky: registering returns the current state at once.
        val sticky = ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        battery = batteryFrom(sticky)
        onDispose { context.unregisterReceiver(receiver) }
    }
    val state = battery
    TimeText { time ->
        timeTextCurvedText(time)
        if (state != null) {
            timeTextSeparator()
            val color = batteryColor(state)
            if (color != null) {
                timeTextCurvedText("${state.percent}%", CurvedTextStyle(color = color))
            } else {
                timeTextCurvedText("${state.percent}%")
            }
        }
    }
}
