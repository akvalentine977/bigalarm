package com.akvalentine.bigalarm.phone

import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.phone.logic.AlarmDraft
import com.akvalentine.bigalarm.phone.logic.NewAlarmDefaults
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.phone.logic.SaveOutcome
import com.akvalentine.bigalarm.phone.ui.Tags
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The "Extra info" setting and the list: off (as installed) a row has its name, its time and the
 * day it rings next; on, it also has its repeat, the time of the next ring and its status.
 */
@RunWith(AndroidJUnit4::class)
class ExtraInfoTest {

    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val english = EnglishLocaleRule()

    private val graph = testGraph(settingsName = "settings-test-extra")

    @After
    fun close() {
        graph.database.close()
    }

    private fun seed(alarm: Alarm): Long = runBlocking {
        val draft = AlarmDraft.new(fixedNow(), NewAlarmDefaults(true, false, false)).update { alarm }
        (graph.writes.save(draft) as SaveOutcome.Saved).id
    }

    private fun none(tag: String) = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isEmpty()

    @Test
    fun asInstalledARowHasOnlyItsNameItsTimeAndTheDayItRingsNext() {
        val id = seed(Alarm(name = "Stretch", hour = 6, minute = 0, repeat = Repeat(RepeatType.DAILY)))
        val off = seed(Alarm(name = "Call the bakery", hour = 7, minute = 0, enabled = false, repeat = Repeat(RepeatType.ONCE)))
        assertEquals("off unless turned on", false, graph.settings.extraInfo.value)
        compose.showPhone(graph, is24h = false)
        compose.waitForTag(Tags.ROW + id)

        compose.onNodeWithTag(Tags.ROW_NAME + id, useUnmergedTree = true).assertTextEquals("STRETCH")
        compose.onNodeWithText("6:00 AM", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag(Tags.ROW_NEXT + id, useUnmergedTree = true).assertTextEquals("Wed 23 Dec 2026")
        compose.onNodeWithTag(Tags.ROW_NEXT + off, useUnmergedTree = true).assertTextEquals("Off")
        assertTrue("no repeat line", compose.onAllNodesWithText("Every day", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        // Given a moment: the status is read a little after the row appears.
        Thread.sleep(2_500)
        compose.waitForIdle()
        assertTrue("no status line", none(Tags.ROW_STATUS + id))
        assertTrue("no sync line", none(Tags.ROW_SYNC + id))
        compose.savePicture("02b-list-without-extra-info.png")
    }

    @Test
    fun turnedOnARowHasItsRepeatTheTimeOfItsNextRingAndItsStatusAndOffAgainItDoesNot() {
        val id = seed(Alarm(name = "Stretch", hour = 6, minute = 0, repeat = Repeat(RepeatType.DAILY)))
        compose.showPhone(graph, is24h = false)
        compose.waitForTag(Tags.ROW + id)
        compose.runOnIdle { graph.settings.setExtraInfo(true) }
        compose.waitUntil(5_000) { !none(Tags.ROW_STATUS + id) }
        compose.onNodeWithTag(Tags.ROW_NEXT + id, useUnmergedTree = true).assertTextEquals("Next ring Wed 23 Dec 2026, 6:00 AM")
        compose.onNodeWithText("Every day", useUnmergedTree = true).assertExists()

        compose.runOnIdle { graph.settings.setExtraInfo(false) }
        compose.waitUntil(5_000) { none(Tags.ROW_STATUS + id) }
        compose.onNodeWithTag(Tags.ROW_NEXT + id, useUnmergedTree = true).assertTextEquals("Wed 23 Dec 2026")
    }
}
