package com.akvalentine.bigalarm.phone

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.akvalentine.bigalarm.phone.ui.PhoneTheme
import com.akvalentine.bigalarm.phone.ui.RingScreen
import com.akvalentine.bigalarm.phone.ui.Tags
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/**
 * The ringing screen's content (plan milestone 4, item 2: "large Dismiss/Snooze"): the time, the
 * alarm's name large, Dismiss and Snooze as large buttons that each call their own action, and how
 * many more are waiting. How the screen opens over the lock screen is shown by the real rings on
 * the emulator, not here.
 */
class RingScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private val graph = testGraph(settingsName = "settings-test-ring")
    private var dismissed = 0
    private var snoozed = 0

    @After
    fun close() {
        graph.database.close()
    }

    @Test
    fun theNameTimeAndTwoLargeButtonsEachDoTheirOwnThing() {
        compose.setContent {
            InEnglish {
                PhoneTheme(graph.settings, is24h = false) {
                    RingScreen(name = "FEED THE CAT", time = "7:30 AM", snoozeMinutes = 10, queued = 1, onDismiss = { dismissed++ }, onSnooze = { snoozed++ })
                }
            }
        }
        compose.onNodeWithTag(Tags.RING_NAME, useUnmergedTree = true).assertIsDisplayed().assertTextEquals("FEED THE CAT")
        compose.onNodeWithTag(Tags.RING_TIME, useUnmergedTree = true).assertTextEquals("7:30 AM")
        compose.onNodeWithTag(Tags.RING_DISMISS).assertIsDisplayed().assertHeightIsAtLeast(96.dp)
        compose.onNodeWithTag(Tags.RING_SNOOZE).assertIsDisplayed().assertHeightIsAtLeast(80.dp)
        compose.onNodeWithText("Snooze 10 min", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("+1 more waiting", useUnmergedTree = true).assertExists()
        compose.savePicture("ring-screen-content.png")
        compose.onNodeWithTag(Tags.RING_DISMISS).performClick()
        assertEquals(1 to 0, dismissed to snoozed)
        compose.onNodeWithTag(Tags.RING_SNOOZE).performClick()
        assertEquals(1 to 1, dismissed to snoozed)
    }
}
