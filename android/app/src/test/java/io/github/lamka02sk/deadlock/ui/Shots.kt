package io.github.lamka02sk.deadlock.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import io.github.lamka02sk.deadlock.ui.theme.DeadlockTheme
import io.github.lamka02sk.deadlock.ui.theme.Dl

const val SHOTS = "build/outputs/roborazzi"

/** Renders each named state in light and dark in one composition (a rule takes one setContent) and writes a PNG per image. */
fun ComposeContentTestRule.shots(vararg states: Pair<String, @Composable () -> Unit>) {
    var current by mutableStateOf<Triple<String, Boolean, @Composable () -> Unit>?>(null)
    setContent {
        current?.let { (name, dark, content) ->
            key(name, dark) {
                DeadlockTheme(dark) { Box(Modifier.fillMaxSize().background(Dl.colors.bg)) { content() } }
            }
        }
    }
    for ((name, content) in states) for (dark in listOf(false, true)) {
        current = Triple(name, dark, content)
        waitForIdle()
        onRoot().captureRoboImage("$SHOTS/${name}_${if (dark) "dark" else "light"}.png")
    }
}

/** Where the keyboard would be: there is none in a screenshot test. */
@Composable
fun KeyboardPlaceholder() {
    Box(
        Modifier.fillMaxWidth().height(androidx.compose.ui.unit.Dp(300f)).background(Dl.colors.line2),
        contentAlignment = androidx.compose.ui.Alignment.Center,
    ) { androidx.compose.material3.Text("Keyboard", style = Dl.type.body, color = Dl.colors.tx2) }
}
