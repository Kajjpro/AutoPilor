package com.autopilot.app

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.autopilot.app.ui.AutoPilotTheme
import com.autopilot.app.ui.Hint
import kotlinx.coroutines.delay

/** A tiny game with the situations workflows have to handle: loading delays, a pop-up, and a button that is briefly disabled. */
class PracticeActivity : ComponentActivity() {
    private var session by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app is always dark, so the system bar icons must be light even when the phone uses a light theme.
        enableEdgeToEdge(SystemBarStyle.dark(Color.TRANSPARENT), SystemBarStyle.dark(Color.TRANSPARENT))
        setContent {
            AutoPilotTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    androidx.compose.runtime.key(session) { PracticeGame() }
                }
            }
        }
    }

    // Every launch starts a fresh game, so the sample workflow can be run again and again.
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        session++
    }

    override fun onResume() { super.onResume(); inFront = true }
    override fun onPause() { inFront = false; super.onPause() }

    companion object {
        @Volatile var inFront = false
            private set
    }
}

private enum class Stage { START, LOADING, PLAY, DONE }

@Composable
private fun PracticeGame() {
    var stage by remember { mutableStateOf(Stage.START) }
    var coins by remember { mutableIntStateOf(0) }
    var ready by remember { mutableStateOf(true) }
    var popup by remember { mutableStateOf(false) }

    LaunchedEffect(stage) { if (stage == Stage.LOADING) { delay(1_500); stage = Stage.PLAY } }
    LaunchedEffect(coins) {
        if (coins > 0) { ready = false; delay(700); ready = true }
        if (coins == 1) popup = true
    }

    Crossfade(stage, label = "stage") { s ->
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
                when (s) {
                    Stage.START -> {
                        Text("Practice screen", style = MaterialTheme.typography.headlineMedium)
                        Hint("Run the “Practice run” workflow to watch AutoPilot play this.", textAlign = TextAlign.Center)
                        Button(onClick = { stage = Stage.LOADING }) { Text("Start level") }
                    }
                    Stage.LOADING -> { CircularProgressIndicator(); Text("Loading level") }
                    Stage.PLAY -> {
                        Text("$coins of 3 coins", style = MaterialTheme.typography.headlineMedium)
                        Button(onClick = { coins++ }, enabled = ready && coins < 3) { Text("Collect coin") }
                        Button(onClick = { stage = Stage.DONE }, enabled = ready && coins == 3) { Text("Finish") }
                    }
                    Stage.DONE -> Text("Level complete", style = MaterialTheme.typography.headlineMedium)
                }
            }
        }
    }
    if (popup) AlertDialog(
        onDismissRequest = { popup = false },
        title = { Text("Enjoying the practice?") },
        text = { Text("This pop-up is here to get in the way.") },
        confirmButton = { TextButton(onClick = { popup = false }) { Text("Rate") } },
        dismissButton = { TextButton(onClick = { popup = false }) { Text("Not now") } },
    )
}
