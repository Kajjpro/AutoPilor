package com.autopilot.app.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.autopilot.core.engine.LogLevel
import com.autopilot.core.engine.RunState

/** Cockpit-instrument palette: near-black panels, amber for what you can act on, sky and earth for the horizon. */
object Cockpit {
    val Background = Color(0xFF0C1013)
    val Panel = Color(0xFF141A1F)
    val PanelHigh = Color(0xFF1C242A)
    val Line = Color(0xFF2B353D)
    val Ink = Color(0xFFE8EDF0)
    val InkDim = Color(0xFFA0ACB4)
    val Amber = Color(0xFFFFB547)
    val Sky = Color(0xFF6BB8D6)
    val Earth = Color(0xFF6B4A2B)
    val Green = Color(0xFF7FD48B)
    val Red = Color(0xFFFF7A6B)
}

private val colors = darkColorScheme(
    primary = Cockpit.Amber,
    onPrimary = Color(0xFF2A1A00),
    primaryContainer = Color(0xFF4A3410),
    onPrimaryContainer = Color(0xFFFFDDAE),
    secondary = Cockpit.Sky,
    onSecondary = Color(0xFF04222E),
    secondaryContainer = Color(0xFF1E3A46),
    onSecondaryContainer = Color(0xFFC5E8F5),
    tertiary = Cockpit.Green,
    onTertiary = Color(0xFF07260D),
    background = Cockpit.Background,
    onBackground = Cockpit.Ink,
    surface = Cockpit.Background,
    onSurface = Cockpit.Ink,
    surfaceVariant = Cockpit.PanelHigh,
    onSurfaceVariant = Cockpit.InkDim,
    surfaceContainerLowest = Cockpit.Background,
    surfaceContainerLow = Cockpit.Panel,
    surfaceContainer = Cockpit.Panel,
    surfaceContainerHigh = Cockpit.PanelHigh,
    surfaceContainerHighest = Color(0xFF242E35),
    outline = Color(0xFF63717B),
    outlineVariant = Cockpit.Line,
    error = Cockpit.Red,
    onError = Color(0xFF3A0600),
    errorContainer = Color(0xFF4A1C17),
    onErrorContainer = Color(0xFFFFDAD4),
)

private val type = Typography().run {
    copy(
        headlineMedium = headlineMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp),
        headlineSmall = headlineSmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp),
        titleLarge = titleLarge.copy(fontWeight = FontWeight.SemiBold),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
    )
}

/** Fixed-width digits so counters do not jitter. */
val Readout = TextStyle(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Medium, fontSize = 22.sp, lineHeight = 26.sp)
val LogText = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp)

@Composable
fun AutoPilotTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = colors,
    typography = type,
    shapes = Shapes(small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(14.dp), large = RoundedCornerShape(20.dp)),
    content = content,
)

fun RunState.color(): Color = when (this) {
    RunState.IDLE -> Cockpit.InkDim
    RunState.RUNNING -> Cockpit.Sky
    RunState.PAUSED -> Cockpit.Amber
    RunState.RECOVERING -> Cockpit.Amber
    RunState.COMPLETED -> Cockpit.Green
    RunState.STOPPED -> Cockpit.InkDim
    RunState.FAILED -> Cockpit.Red
}

fun RunState.label(): String = when (this) {
    RunState.IDLE -> "Ready"
    RunState.RUNNING -> "Running"
    RunState.PAUSED -> "Paused"
    RunState.RECOVERING -> "Recovering"
    RunState.COMPLETED -> "Finished"
    RunState.STOPPED -> "Stopped"
    RunState.FAILED -> "Failed"
}

fun LogLevel.color(): Color = when (this) {
    LogLevel.INFO -> Cockpit.InkDim
    LogLevel.ACTION -> Cockpit.Sky
    LogLevel.SUCCESS -> Cockpit.Green
    LogLevel.WARNING -> Cockpit.Amber
    LogLevel.ERROR -> Cockpit.Red
}
