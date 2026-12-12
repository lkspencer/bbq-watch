package dev.kirk.bbqwatch.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.core.app.NotificationCompat
import dev.kirk.bbqwatch.R
import dev.kirk.bbqwatch.data.ActiveAlarm
import dev.kirk.bbqwatch.data.AlarmKey
import dev.kirk.bbqwatch.data.AlarmKind
import dev.kirk.bbqwatch.data.BbqRepository
import dev.kirk.bbqwatch.data.TempUnit
import dev.kirk.bbqwatch.data.arrowText
import dev.kirk.bbqwatch.ui.AlarmAlertActivity

/**
 * The noisy half of the alarms: buzzes the watch and keeps an alarm
 * notification up while anything un-snoozed is going off. [BbqRepository]
 * decides *when*; this only acts on it.
 *
 * The buzz is our own vibration with alarm usage (so it gets through like a
 * clock alarm and isn't treated as a background app's buzz); the notification
 * channel itself is silent so the two don't double up. A new alarm also
 * carries a full-screen intent, which wakes the screen into the alert.
 */
class AlarmNotifier(private val context: Context) {

    private val manager = context.getSystemService(NotificationManager::class.java)
    private var shown: Set<AlarmKey> = emptySet()

    init {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.alarm_channel_name), NotificationManager.IMPORTANCE_HIGH)
                .apply {
                    setSound(null, null)
                    enableVibration(false)
                },
        )
    }

    /** Call after every alarm check with what it returned. */
    fun update(active: List<ActiveAlarm>, buzz: Boolean, unit: TempUnit, demo: Boolean) {
        val loud = active.filterNot { it.snoozed }
        if (loud.isEmpty()) {
            if (shown.isNotEmpty()) manager.cancel(NOTIFICATION_ID)
            shown = emptySet()
            return
        }
        if (buzz) vibrate(context)

        val keys = loud.map { it.key }.toSet()
        val isNew = (keys - shown).isNotEmpty()
        val title = if (loud.size == 1) headline(loud[0], unit) else "${loud.size} temperature alarms"
        val text = loud.joinToString("\n") { line(it, unit) } + if (demo) "\n(demo data)" else ""
        // Re-post on a new alarm and on each repeat buzz (so the text keeps up), not every second.
        if (!isNew && !buzz) return
        shown = keys

        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, AlarmAlertActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val snooze = PendingIntent.getBroadcast(
            context, 0,
            Intent(context, AlarmActionReceiver::class.java).setAction(ACTION_SNOOZE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_flame)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setContentIntent(open)
            .setDeleteIntent(snooze)
            .addAction(0, if (loud.all { it.key.kind == AlarmKind.DONE }) "OK" else "OK · quiet 10 min", snooze)
            .setOnlyAlertOnce(!isNew)
        if (isNew) builder.setFullScreenIntent(open, true)
        try {
            manager.notify(NOTIFICATION_ID, builder.build())
        } catch (e: SecurityException) {
            Log.w(TAG, "can't post alarm notification", e) // notifications denied; the buzz still happened
        }
    }

    /** Monitoring stopped: nothing can go off any more. */
    fun clear() {
        manager.cancel(NOTIFICATION_ID)
        shown = emptySet()
    }

    companion object {
        private const val TAG = "AlarmNotifier"
        private const val CHANNEL_ID = "alarms"
        private const val NOTIFICATION_ID = 2
        const val ACTION_SNOOZE = "dev.kirk.bbqwatch.SNOOZE_ALARMS"

        /**
         * BBQ Watch's own pattern, so it can't be mistaken for a notification:
         * two quick taps, a pause, then two long buzzes (about 2.6 s).
         * Timings alternate off/on, in ms.
         */
        private val TIMINGS = longArrayOf(0, 150, 150, 150, 450, 700, 300, 700)
        private val AMPLITUDES = intArrayOf(0, 255, 0, 255, 0, 255, 0, 255)

        private fun vibrator(context: Context): Vibrator =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                context.getSystemService(VibratorManager::class.java).defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Vibrator::class.java)
            }

        fun vibrate(context: Context) {
            val vibrator = vibrator(context)
            val effect = if (vibrator.hasAmplitudeControl()) {
                VibrationEffect.createWaveform(TIMINGS, AMPLITUDES, -1)
            } else {
                VibrationEffect.createWaveform(TIMINGS, -1)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
            }
        }

        /** OK pressed somewhere: stop the buzz and take the notification down. */
        fun silence(context: Context) {
            vibrator(context).cancel()
            context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
        }

        /** "Smoker left 281°" */
        fun headline(alarm: ActiveAlarm, unit: TempUnit): String =
            "${alarm.key.target.title} ${unit.format(alarm.celsius)}"

        /** "Smoker left 281° ↑ — over 275°", "Probe 2 core 204° ↑ — done (203°)" */
        fun line(alarm: ActiveAlarm, unit: TempUnit): String {
            val what = when (alarm.key.kind) {
                AlarmKind.HIGH -> "over ${unit.format(alarm.limitC)}"
                AlarmKind.LOW -> "under ${unit.format(alarm.limitC)}"
                AlarmKind.DONE -> "done (${unit.format(alarm.limitC)})"
            }
            return "${alarm.key.target.title} ${unit.format(alarm.celsius)} ${alarm.trend.arrowText()} — $what"
        }
    }
}

/** The notification's OK action, and swiping the notification away: snooze. */
class AlarmActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AlarmNotifier.ACTION_SNOOZE) return
        BbqRepository.init(context)
        BbqRepository.snoozeAlarms()
        AlarmNotifier.silence(context)
    }
}
