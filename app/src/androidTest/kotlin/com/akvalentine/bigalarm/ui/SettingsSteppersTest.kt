package com.akvalentine.bigalarm.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.height
import androidx.test.platform.app.InstrumentationRegistry
import androidx.wear.compose.material3.AppScaffold
import com.akvalentine.bigalarm.appGraph
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * The Interval screen's siblings that also use the Wear `Stepper`: Snooze, Ring for and Text size.
 * Each one's plus and minus are on screen and change the setting. The app's real settings are
 * used and put back afterwards.
 */
class SettingsSteppersTest {

    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val english = EnglishLocaleRule()

    private val settings = InstrumentationRegistry.getInstrumentation().targetContext.appGraph.settings
    private val snooze = settings.snoozeMinutes.value
    private val ringFor = settings.autoSilenceMinutes.value
    private val scale = settings.textScale.value

    @After
    fun restore() {
        settings.setSnoozeMinutes(snooze)
        settings.setAutoSilenceMinutes(ringFor)
        settings.setTextScale(scale)
    }

    @Test
    fun snoozeHasWorkingPlusAndMinus() {
        settings.setSnoozeMinutes(10)
        compose.setContent { BigAlarmTheme { AppScaffold { InEnglish { SnoozeMinutesScreen() } } } }
        compose.savePicture("snooze.png")
        compose.onNodeWithText("+").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(11, settings.snoozeMinutes.value)
        compose.onNodeWithText("−").assertIsDisplayed().performClick()
        compose.onNodeWithText("−").performClick()
        compose.waitForIdle()
        assertEquals(9, settings.snoozeMinutes.value)
    }

    @Test
    fun ringForHasWorkingPlusAndMinus() {
        settings.setAutoSilenceMinutes(5)
        compose.setContent { BigAlarmTheme { AppScaffold { InEnglish { AutoSilenceScreen() } } } }
        compose.savePicture("ring-for.png")
        compose.onNodeWithText("+").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(6, settings.autoSilenceMinutes.value)
        compose.onNodeWithText("−").assertIsDisplayed().performClick()
        compose.onNodeWithText("−").performClick()
        compose.waitForIdle()
        assertEquals(4, settings.autoSilenceMinutes.value)
    }

    @Test
    fun textSizeHasWorkingLargerAndSmaller() {
        settings.setTextScale(1.5f)
        compose.setContent { BigAlarmTheme { AppScaffold { InEnglish { TextSizeScreen() } } } }
        compose.savePicture("text-size.png")
        // Both buttons show the letter A, the larger one above.
        val buttons = compose.onAllNodes(hasText("A")).fetchSemanticsNodes().map { it.boundsInRoot }
        assertEquals("two buttons", 2, buttons.size)
        val nodes = compose.onAllNodes(hasText("A"))
        val upper = if (buttons[0].top < buttons[1].top) 0 else 1
        nodes[upper].assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals("larger", 1.75f, settings.textScale.value)
        nodes[1 - upper].assertIsDisplayed().performClick()
        nodes[1 - upper].performClick()
        compose.waitForIdle()
        assertEquals("smaller", 1.25f, settings.textScale.value)
        assertTrue(nodes[upper].getUnclippedBoundsInRoot().height.value > 0)
    }
}
