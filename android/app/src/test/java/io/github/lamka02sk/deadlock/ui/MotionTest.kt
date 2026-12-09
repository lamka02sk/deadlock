package io.github.lamka02sk.deadlock.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import io.github.lamka02sk.deadlock.ui.components.BottomSheet
import io.github.lamka02sk.deadlock.ui.components.DlDialog
import io.github.lamka02sk.deadlock.ui.components.ScreenStack
import io.github.lamka02sk.deadlock.ui.theme.DeadlockTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-mdpi")
class MotionTest {
    @get:Rule val rule = createComposeRule()

    /** A tap on the scrim plays the sheet out first, and tells the owner once, when it has gone. */
    @Test
    fun a_dismissed_sheet_leaves_before_its_owner_hears() {
        var dismissed = 0
        var open by mutableStateOf(true)
        rule.setContent {
            DeadlockTheme(false) { if (open) BottomSheet("Order by", { dismissed++; open = false }) { Text("created_at") } }
        }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        rule.onRoot().performTouchInput { click(Offset(20f, 20f)) }
        rule.mainClock.advanceTimeByFrame()
        assertEquals(0, dismissed)
        rule.mainClock.advanceTimeBy(1_000)
        assertEquals(1, dismissed)
        rule.onNodeWithText("Order by").assertDoesNotExist()
    }

    /** Both screens are there while one replaces the other, and only the new one after. */
    @Test
    fun the_screen_left_behind_stays_until_the_new_one_is_in() {
        var stack by mutableStateOf(listOf("connections"))
        rule.setContent { DeadlockTheme(false) { ScreenStack(stack.last(), stack.size) { Text(it) } } }
        rule.waitForIdle()
        rule.mainClock.autoAdvance = false
        rule.runOnUiThread { stack = stack + "browser" }
        rule.onNodeWithText("connections").assertExists() // looking lets the change reach the composition
        repeat(4) { rule.mainClock.advanceTimeByFrame() }
        rule.onNodeWithText("connections").assertExists()
        rule.onNodeWithText("browser").assertExists()
        rule.mainClock.advanceTimeBy(1_000)
        rule.onNodeWithText("connections").assertDoesNotExist()
        rule.onNodeWithText("browser").assertIsDisplayed()
    }

    /** An owner that keeps its dialog open (a busy one) gets it back on screen. */
    @Test
    fun a_dialog_its_owner_keeps_comes_back() {
        var asked = 0
        rule.setContent { DeadlockTheme(false) { DlDialog("Drop orders?", { asked++ }, actions = {}) } }
        rule.onRoot().performTouchInput { click(Offset(20f, 20f)) }
        rule.waitForIdle()
        assertEquals(1, asked)
        rule.onNodeWithText("Drop orders?").assertIsDisplayed()
    }
}
