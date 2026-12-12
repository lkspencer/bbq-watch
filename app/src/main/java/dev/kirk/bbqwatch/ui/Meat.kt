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
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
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
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import dev.kirk.bbqwatch.data.BbqRepository
import dev.kirk.bbqwatch.data.Cut
import dev.kirk.bbqwatch.data.Meat
import kotlin.math.abs

/**
 * Pick the cut, then its weight. For a probe ([EXTRA_SLOT]) it stays on that
 * probe and sets its done temp; for a saved cook ([EXTRA_COOK]) it labels
 * that cook after the fact.
 */
class MeatActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        BbqRepository.init(this)
        val slot = intent.getIntExtra(EXTRA_SLOT, 0)
        val cookId = intent.getStringExtra(EXTRA_COOK)
        if (slot == 0 && cookId == null) {
            finish()
            return
        }
        setContent {
            BbqTheme {
                val meats by BbqRepository.meats.collectAsStateWithLifecycle()
                val cooks by BbqRepository.pastCooks.collectAsStateWithLifecycle()
                val current = if (cookId != null) cooks.firstOrNull { it.id == cookId }?.meat else meats[slot]
                var cutName by rememberSaveable { mutableStateOf<String?>(null) }
                val cut = cutName?.let { name -> Cut.entries.firstOrNull { it.name == name } }
                fun save(meat: Meat?) {
                    if (cookId != null) BbqRepository.setCookMeat(cookId, meat) else BbqRepository.setMeat(slot, meat)
                    finish()
                }
                AppScaffold(timeText = { BbqTimeText() }) {
                    if (cut == null) {
                        MeatCutScreen(
                            title = if (cookId != null) "Saved cook" else "Probe $slot",
                            current = current,
                            onCut = { cutName = it.name },
                            onClear = { save(null) },
                        )
                    } else {
                        var weight by rememberSaveable(cut) {
                            mutableIntStateOf(current?.takeIf { it.cut == cut }?.weightLb ?: cut.defaultLb)
                        }
                        MeatWeightScreen(
                            cut = cut,
                            weightLb = weight,
                            onStep = { weight = (weight + it).coerceIn(Meat.WEIGHT_RANGE) },
                            onSet = { save(Meat(cut, weight)) },
                            onSkip = { save(Meat(cut, null)) },
                        )
                    }
                }
            }
        }
    }

    companion object {
        private const val EXTRA_SLOT = "slot"
        private const val EXTRA_COOK = "cook"

        fun forProbe(context: Context, slot: Int): Intent = Intent(context, MeatActivity::class.java).putExtra(EXTRA_SLOT, slot)

        fun forCook(context: Context, id: String): Intent = Intent(context, MeatActivity::class.java).putExtra(EXTRA_COOK, id)
    }
}

@Composable
fun MeatCutScreen(title: String, current: Meat?, onCut: (Cut) -> Unit = {}, onClear: () -> Unit = {}) {
    val listState = rememberScalingLazyListState()
    ScreenScaffold(scrollState = listState) { contentPadding ->
        ScalingLazyColumn(state = listState, contentPadding = contentPadding, modifier = Modifier.fillMaxSize()) {
            item {
                ListHeader {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(title, maxLines = 1)
                        Text("What's on it?", fontSize = 12.sp, color = BbqColors.Muted, maxLines = 1)
                    }
                }
            }
            Cut.entries.forEach { cut ->
                item(key = cut.name) {
                    FilledTonalButton(
                        onClick = { onCut(cut) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = if (current?.cut == cut) ButtonDefaults.filledVariantButtonColors() else ButtonDefaults.filledTonalButtonColors(),
                        label = { Text(cut.label) },
                        secondaryLabel = {
                            Text(
                                when {
                                    current?.cut == cut -> "Current" + (current.weightLb?.let { " · $it lb" } ?: "")
                                    cut.doneF != null -> "Done at ${cut.doneF}°F"
                                    else -> "Keeps your done temp"
                                },
                                maxLines = 1,
                            )
                        },
                    )
                }
            }
            if (current != null) {
                item {
                    FilledTonalButton(
                        onClick = onClear,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Clear") },
                    )
                }
            }
        }
    }
}

@Composable
fun MeatWeightScreen(cut: Cut, weightLb: Int, onStep: (Int) -> Unit = {}, onSet: () -> Unit = {}, onSkip: () -> Unit = {}) {
    val focusRequester = remember { FocusRequester() }
    var rotaryAccum by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    ScreenScaffold {
        Box(
            Modifier
                .fillMaxSize()
                .onRotaryScrollEvent { event ->
                    rotaryAccum += event.verticalScrollPixels
                    if (abs(rotaryAccum) > 40f) {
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
                    cut.label.uppercase() + " · WEIGHT",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = BbqColors.Accent,
                    letterSpacing = 1.sp,
                    maxLines = 1,
                )
                Text("Raw, before trimming", fontSize = 11.sp, color = BbqColors.Muted, maxLines = 1)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalIconButton(onClick = { onStep(-1) }) { Text("−", fontSize = 22.sp) }
                    Text(
                        "$weightLb lb",
                        fontSize = 36.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        modifier = Modifier.width(104.dp),
                    )
                    FilledTonalIconButton(onClick = { onStep(1) }) { Text("+", fontSize = 22.sp) }
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilledTonalButton(
                        onClick = onSkip,
                        modifier = Modifier.width(76.dp),
                        label = { Text("Skip", textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) },
                    )
                    Button(
                        onClick = onSet,
                        modifier = Modifier.width(76.dp),
                        label = { Text("Set", textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) },
                    )
                }
            }
        }
    }
}
