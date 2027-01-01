package com.autopilot.app.ui

import android.provider.Settings
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.autopilot.core.engine.RunState
import com.autopilot.core.engine.isActive

/**
 * Run status as an aircraft attitude indicator: level when idle, gently banking while it flies,
 * tipped over during recovery, nose-down when a run has failed. The ring shows progress through the passes.
 */
@Composable
fun HorizonDial(state: RunState, progress: Float?, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val motion = remember { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f }
    val loop = rememberInfiniteTransition(label = "flight")
    val sway by loop.animateFloat(
        -1f, 1f, infiniteRepeatable(tween(3200, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "sway",
    )
    val sweep by loop.animateFloat(0f, 360f, infiniteRepeatable(tween(2400, easing = LinearEasing)), label = "sweep")
    val bank by animateFloatAsState(
        when (state) {
            RunState.RECOVERING -> 24f
            RunState.FAILED -> -14f
            else -> 0f
        },
        spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessLow), label = "bank",
    )
    val pitch by animateFloatAsState(
        when (state) {
            RunState.RUNNING -> 0.10f
            RunState.COMPLETED -> 0.22f
            RunState.FAILED -> -0.30f
            else -> 0f
        },
        spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessLow), label = "pitch",
    )
    val activity by animateFloatAsState(if (state == RunState.RUNNING && motion) 1f else 0f, tween(600), label = "activity")
    val lit by animateFloatAsState(if (state.isActive || state == RunState.COMPLETED) 1f else 0.45f, tween(500), label = "lit")
    val accent by animateColorAsState(state.color(), tween(400), label = "accent")
    val fraction by animateFloatAsState(progress ?: 0f, tween(500), label = "progress")

    Canvas(modifier.semantics { contentDescription = "Status: ${state.label()}" }) {
        val ring = 5.dp.toPx()
        val r = size.minDimension / 2 - ring * 2.2f
        val face = Path().apply { addOval(Rect(center, r)) }
        clipPath(face) {
            rotate(bank + sway * 5f * activity) {
                val horizon = center.y + r * (pitch + sway * 0.05f * activity)
                drawRect(Cockpit.Sky.copy(alpha = 0.55f * lit), Offset(center.x - r * 2, center.y - r * 2), Size(r * 4, horizon - center.y + r * 2))
                drawRect(Cockpit.Earth.copy(alpha = 0.9f * lit), Offset(center.x - r * 2, horizon), Size(r * 4, r * 4))
                drawLine(Cockpit.Ink.copy(alpha = lit), Offset(center.x - r * 2, horizon), Offset(center.x + r * 2, horizon), 2.dp.toPx())
                for (i in listOf(-2, -1, 1, 2)) {
                    val w = r * if (i % 2 == 0) 0.30f else 0.16f
                    val y = horizon + i * r * 0.22f
                    drawLine(Cockpit.Ink.copy(alpha = 0.6f * lit), Offset(center.x - w, y), Offset(center.x + w, y), 1.5.dp.toPx())
                }
            }
        }
        // Fixed aircraft symbol.
        val stroke = 4.dp.toPx()
        drawLine(Cockpit.Amber, Offset(center.x - r * 0.62f, center.y), Offset(center.x - r * 0.24f, center.y), stroke, StrokeCap.Round)
        drawLine(Cockpit.Amber, Offset(center.x + r * 0.24f, center.y), Offset(center.x + r * 0.62f, center.y), stroke, StrokeCap.Round)
        drawCircle(Cockpit.Amber, stroke, center)

        val arcTop = Offset(center.x - r - ring * 1.4f, center.y - r - ring * 1.4f)
        val arcSize = Size((r + ring * 1.4f) * 2, (r + ring * 1.4f) * 2)
        drawArc(Cockpit.Line, 0f, 360f, false, arcTop, arcSize, style = Stroke(ring))
        when {
            progress != null -> drawArc(accent, -90f, 360f * fraction, false, arcTop, arcSize, style = Stroke(ring, cap = StrokeCap.Round))
            state == RunState.RUNNING && motion -> drawArc(accent, sweep, 70f, false, arcTop, arcSize, style = Stroke(ring, cap = StrokeCap.Round))
            else -> drawArc(accent.copy(alpha = 0.7f), 0f, 360f, false, arcTop, arcSize, style = Stroke(ring))
        }
    }
}
