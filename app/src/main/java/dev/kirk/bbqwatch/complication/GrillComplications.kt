package dev.kirk.bbqwatch.complication

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.LongTextComplicationData
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService
import dev.kirk.bbqwatch.data.BbqRepository
import dev.kirk.bbqwatch.data.GaugeView
import dev.kirk.bbqwatch.data.TempUnit
import dev.kirk.bbqwatch.data.arrowText
import dev.kirk.bbqwatch.trend.Direction
import dev.kirk.bbqwatch.ui.MainActivity

private fun text(s: String) = PlainComplicationText.Builder(s).build()

private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
    context,
    0,
    Intent(context, MainActivity::class.java),
    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
)

/** Current snapshot for a complication request; gauges are dropped when nothing is monitoring. */
private fun currentGauges(context: Context): Pair<GaugeView?, GaugeView?> {
    BbqRepository.init(context.applicationContext)
    if (!BbqRepository.monitoring.value) return null to null
    BbqRepository.refresh() // staleness is time-based; don't serve a value from a minute ago as fresh
    val snap = BbqRepository.snapshot.value
    return snap.left to snap.right
}

/** "225°↑"; "--" when the gauge is unknown, lost, stale or has no sensor. */
internal fun gaugeText(gauge: GaugeView?, unit: TempUnit): String {
    val reading = gauge?.temp
    if (reading?.celsius == null || reading.stale) return "--"
    return unit.format(reading.celsius) + reading.trend.arrowText()
}

private fun describe(side: String, gauge: GaugeView?, unit: TempUnit): String {
    val reading = gauge?.temp
    if (reading?.celsius == null || reading.stale) return "Smoker ${side.lowercase()}: no reading"
    val trend = when (reading.trend.direction) {
        Direction.RISING -> if (reading.trend.fast) ", rising fast" else ", rising"
        Direction.FALLING -> if (reading.trend.fast) ", falling fast" else ", falling"
        Direction.STEADY -> ", steady"
        Direction.UNKNOWN -> ""
    }
    return "Smoker ${side.lowercase()} ${unit.format(reading.celsius)}$trend"
}

/** Watch-face complication for one Giant Grill Gauge (short text: "225°↑" over "LEFT"). */
abstract class GaugeComplicationService(private val left: Boolean) : SuspendingComplicationDataSourceService() {
    private val label get() = if (left) "LEFT" else "RIGHT"
    private val side get() = if (left) "Left" else "Right"

    override fun getPreviewData(type: ComplicationType): ComplicationData? =
        if (type == ComplicationType.SHORT_TEXT) shortText(if (left) "225°↑" else "231°↓", "Smoker ${side.lowercase()}") else null

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData? {
        if (request.complicationType != ComplicationType.SHORT_TEXT) return null
        val (l, r) = currentGauges(this)
        val unit = BbqRepository.unit.value
        val gauge = if (left) l else r
        return shortText(gaugeText(gauge, unit), describe(side, gauge, unit))
    }

    private fun shortText(value: String, description: String) =
        ShortTextComplicationData.Builder(text(value), text(description))
            .setTitle(text(label))
            .setTapAction(openApp(this))
            .build()
}

class LeftGaugeComplicationService : GaugeComplicationService(left = true)

class RightGaugeComplicationService : GaugeComplicationService(left = false)

/** Both gauges in one slot: long text "L 225°↑  R 231°↓", or short "225 | 231". */
class BothGaugesComplicationService : SuspendingComplicationDataSourceService() {
    override fun getPreviewData(type: ComplicationType): ComplicationData? = build(type, "225°↑", "231°↓", "Smoker temperatures")

    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData? {
        val (l, r) = currentGauges(this)
        val unit = BbqRepository.unit.value
        val description = describe("Left", l, unit) + ", " + describe("Right", r, unit)
        return build(request.complicationType, gaugeText(l, unit), gaugeText(r, unit), description)
    }

    private fun build(type: ComplicationType, left: String, right: String, description: String): ComplicationData? =
        when (type) {
            ComplicationType.LONG_TEXT ->
                LongTextComplicationData.Builder(text("L $left  R $right"), text(description))
                    .setTitle(text("SMOKER"))
                    .setTapAction(openApp(this))
                    .build()
            ComplicationType.SHORT_TEXT ->
                ShortTextComplicationData.Builder(
                    text("${left.trimEnd('↑', '↓', '→')}|${right.trimEnd('↑', '↓', '→')}"),
                    text(description),
                )
                    .setTitle(text("L | R"))
                    .setTapAction(openApp(this))
                    .build()
            else -> null
        }
}

/** Pushes new values to the watch face when the displayed text changes (at most every 15 s). */
object Complications {
    private const val MIN_INTERVAL_MS = 60_000L
    private var lastText: String? = null
    private var lastUpdateMs = 0L

    fun maybeUpdate(context: Context, nowMs: Long) {
        val snap = BbqRepository.snapshot.value
        val unit = BbqRepository.unit.value
        val shown = gaugeText(snap.left, unit) + "/" + gaugeText(snap.right, unit)
        if (shown == lastText || nowMs - lastUpdateMs < MIN_INTERVAL_MS) return
        lastText = shown
        lastUpdateMs = nowMs
        updateNow(context)
    }

    fun updateNow(context: Context) {
        listOf(
            LeftGaugeComplicationService::class.java,
            RightGaugeComplicationService::class.java,
            BothGaugesComplicationService::class.java,
        ).forEach {
            ComplicationDataSourceUpdateRequester
                .create(context, ComponentName(context, it))
                .requestUpdateAll()
        }
    }
}
