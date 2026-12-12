package dev.kirk.bbqwatch.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import dev.kirk.bbqwatch.data.AlarmKind
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.MaterialTheme

object BbqColors {
    val Accent = Color(0xFFFFB74D)   // ember orange
    val Rising = Color(0xFFFF7043)   // warm: heating up
    val Falling = Color(0xFF4FC3F7)  // cool: dropping
    val Steady = Color(0xFFB0BEC5)
    val Label = Color(0xFFBDBDBD)
    val Muted = Color(0xFF8A8A8A)
    val Stale = Color(0xFF6E6E6E)
    val Divider = Color(0xFF3A3A3A)
    val Warning = Color(0xFFFFD54F)
    val Danger = Color(0xFFFF5252)
    val Cold = Color(0xFF448AFF)     // low alarm: as bright as Danger, but blue
    val Done = Color(0xFF81C784)     // core reached its done temp
}

/** High alarms read red (too hot), low alarms blue (too cold), done green. */
val AlarmKind.color: Color get() = when (this) {
    AlarmKind.HIGH -> BbqColors.Danger
    AlarmKind.LOW -> BbqColors.Cold
    AlarmKind.DONE -> BbqColors.Done
}

@Composable
fun BbqTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ColorScheme(
            primary = BbqColors.Accent,
            onPrimary = Color(0xFF2B1600),
            primaryContainer = Color(0xFF4A2A12),
            onPrimaryContainer = Color(0xFFFFDDB8),
        ),
        content = content,
    )
}
