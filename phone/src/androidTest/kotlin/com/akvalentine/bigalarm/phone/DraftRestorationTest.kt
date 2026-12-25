package com.akvalentine.bigalarm.phone

import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.akvalentine.bigalarm.phone.logic.RepeatChoice
import com.akvalentine.bigalarm.phone.ui.Tags
import org.junit.After
import org.junit.Rule
import org.junit.Test
import java.time.DayOfWeek

/**
 * A half-filled draft survives the activity's saved state being written and read back, which is
 * what a rotation and the system recreating the process both go through. The real activity's
 * rotation is in [ActivityTest].
 */
class DraftRestorationTest {

    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val english = EnglishLocaleRule()

    private val graph = testGraph()

    @After
    fun close() {
        graph.database.close()
    }

    @Test
    fun aHalfFilledDraftAndItsOpenDialogSurviveSavedStateRestore() {
        val restorer = StateRestorationTester(compose)
        restorer.setContent { PhoneUnderTest(graph) }
        compose.waitForTag(Tags.ADD)
        compose.onNodeWithTag(Tags.ADD).performClick()
        compose.waitForTag(Tags.NAME_FIELD)
        compose.onNodeWithTag(Tags.NAME_FIELD).performTextReplacement("Half-written note")
        compose.onNodeWithTag(Tags.REPEAT + RepeatChoice.WEEKLY.name).performScrollTo().performClick()
        compose.onNodeWithTag(Tags.DAY + DayOfWeek.SUNDAY.value).performScrollTo().performClick()
        compose.onNodeWithTag(Tags.SOUND).performScrollTo().performClick()
        compose.onNodeWithTag(Tags.SNOOZE).performScrollTo().performClick()
        compose.waitForTag(Tags.SNOOZE_CHOICE + 0)

        restorer.emulateSavedInstanceStateRestore()

        // The snooze dialog is still open; choose in it, then check the rest of the draft.
        compose.waitForTag(Tags.SNOOZE_CHOICE + 20)
        compose.onNodeWithTag(Tags.SNOOZE_CHOICE + 20).performScrollTo().performClick()
        compose.onNodeWithTag(Tags.NAME_FIELD).performScrollTo().assertTextContains("Half-written note")
        compose.onNodeWithTag(Tags.REPEAT + RepeatChoice.WEEKLY.name).performScrollTo().assertIsSelected()
        compose.onNodeWithTag(Tags.DAY + DayOfWeek.SUNDAY.value).performScrollTo().assertIsSelected()
        compose.onNodeWithTag(Tags.SOUND).performScrollTo().assertIsOn()
        compose.onNodeWithTag(Tags.SNOOZE).performScrollTo().assertTextContains("20 min", substring = true)
    }
}
