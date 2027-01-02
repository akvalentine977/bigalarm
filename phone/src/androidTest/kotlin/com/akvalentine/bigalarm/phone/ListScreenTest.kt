package com.akvalentine.bigalarm.phone

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AlarmIdentity
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.phone.logic.AlarmDraft
import com.akvalentine.bigalarm.phone.logic.NewAlarmDefaults
import com.akvalentine.bigalarm.phone.logic.SaveOutcome
import com.akvalentine.bigalarm.phone.ui.Tags
import com.akvalentine.bigalarm.phone.ui.Texts
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate

/**
 * The alarm list on the phone, against an in-memory database and a fixed clock (Tuesday 22 Dec
 * 2026, 10:15): the line saying whether alarms ring here, the empty state, the rows (name, time, repeat, switch, next ring) in
 * the watch's order, the switch through the shared rule and the 12/24-hour display.
 */
class ListScreenTest {

    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val english = EnglishLocaleRule()

    // These tests read the full rows.
    private val graph = testGraph().also { it.settings.setExtraInfo(true) }

    @After
    fun close() {
        graph.database.close()
    }

    private fun day(y: Int, m: Int, d: Int) = LocalDate.of(y, m, d).toEpochDay()

    private fun seed(alarm: Alarm): Long = runBlocking {
        val draft = AlarmDraft.new(fixedNow(), NewAlarmDefaults(true, false, false)).update { alarm }
        (graph.writes.save(draft) as SaveOutcome.Saved).id
    }

    /** Five invented alarms, one of each repeat type, early in the day so they fit the first screen. */
    private fun seedFive(): List<Long> = listOf(
        seed(Alarm(name = "Stretch", hour = 6, minute = 0, repeat = Repeat(RepeatType.DAILY))),
        seed(Alarm(name = "Bins out", hour = 6, minute = 15, repeat = Repeat(RepeatType.WEEKLY, daysMask = Repeat.bit(DayOfWeek.THURSDAY)))),
        seed(Alarm(name = "Water the ferns", hour = 6, minute = 30, repeat = Repeat(RepeatType.EVERY_N_DAYS, intervalDays = 3, anchorEpochDay = day(2026, 12, 21)))),
        seed(Alarm(name = "Dentist appointment", hour = 6, minute = 45, repeat = Repeat(RepeatType.ONCE, anchorEpochDay = day(2027, 1, 10)))),
        seed(Alarm(name = "Call the bakery", hour = 7, minute = 0, enabled = false, repeat = Repeat(RepeatType.ONCE))),
    )

    @Test
    fun anEmptyListSaysSoAndItsTopSaysWhetherAlarmsRingHere() {
        compose.showPhone(graph)
        compose.waitForTag(Tags.EMPTY)
        compose.onNodeWithTag(Tags.EMPTY).assertIsDisplayed().assertTextEquals(Texts.EMPTY)
        compose.onNodeWithTag(Tags.STATUS_SUMMARY, useUnmergedTree = true).assertIsDisplayed().assertTextEquals(Texts.STATUS_ALL_GOOD)
        compose.onNodeWithText("does not ring", substring = true).assertDoesNotExist()
        compose.onNodeWithTag(Tags.ADD).assertIsDisplayed()
        compose.savePicture("01-empty-list.png")
    }

    @Test
    fun rowsShowNameTimeRepeatSwitchAndNextRingInTheWatchesOrder() {
        val ids = seedFive()
        compose.showPhone(graph)
        compose.waitForTag(Tags.ROW + ids.first())

        compose.onNodeWithTag(Tags.STATUS_SUMMARY, useUnmergedTree = true).assertIsDisplayed()
        fun row(i: Int) = compose.inList(Tags.ROW + ids[i])
        row(0)
        compose.onNodeWithTag(Tags.ROW_NAME + ids[0], useUnmergedTree = true).assertTextEquals("STRETCH")
        compose.onNodeWithTag(Tags.ROW_NEXT + ids[0], useUnmergedTree = true).assertTextEquals("Next ring Wed 23 Dec 2026, 6:00 AM")
        compose.onNodeWithTag(Tags.ROW_SWITCH + ids[0]).assertIsOn()
        row(1)
        compose.onNodeWithTag(Tags.ROW_NEXT + ids[1], useUnmergedTree = true).assertTextEquals("Next ring Thu 24 Dec 2026, 6:15 AM")
        compose.onNodeWithText("Thu", useUnmergedTree = true).assertExists()
        row(2)
        compose.onNodeWithTag(Tags.ROW_NEXT + ids[2], useUnmergedTree = true).assertTextEquals("Next ring Thu 24 Dec 2026, 6:30 AM")
        compose.onNodeWithText("Every 3 days", useUnmergedTree = true).assertExists()
        row(3)
        compose.onNodeWithTag(Tags.ROW_NAME + ids[3], useUnmergedTree = true).assertTextEquals("DENTIST APPT")
        compose.onNodeWithTag(Tags.ROW_NEXT + ids[3], useUnmergedTree = true).assertTextEquals("Next ring Sun 10 Jan 2027, 6:45 AM")
        compose.onNodeWithText("Once on Sun 10 Jan 2027", useUnmergedTree = true).assertExists()
        row(4)
        compose.onNodeWithTag(Tags.ROW_NEXT + ids[4], useUnmergedTree = true).assertTextEquals("Off")
        compose.onNodeWithTag(Tags.ROW_SWITCH + ids[4]).assertIsOff()

        // In the database's order, time then name: top to bottom on the screen (the rows composed now).
        compose.onNodeWithTag(Tags.LIST).performScrollToNode(hasTestTag(Tags.OPEN_SETTINGS))
        val tops = ids.mapNotNull { id ->
            compose.onAllNodesWithTag(Tags.ROW + id).fetchSemanticsNodes().firstOrNull()?.positionInRoot?.y
        }
        assertTrue("at least three rows on the first screen, saw ${tops.size}", tops.size >= 3)
        assertEquals("rows in time order", tops.sorted(), tops)
        compose.savePicture("02-list-five-alarms.png")
    }

    @Test
    fun theSwitchSwitchesOffAndOnThroughTheSharedRule() {
        val id = seed(Alarm(name = "Feed the fish", hour = 18, minute = 0, repeat = Repeat(RepeatType.DAILY)))
        val before = runBlocking { graph.repository.getStored(id)!!.identity }
        compose.showPhone(graph)
        compose.waitForTag(Tags.ROW_SWITCH + id)

        compose.inList(Tags.ROW_SWITCH + id).performClick()
        compose.waitFor("switched off") { graph.repository.get(id)?.enabled == false }
        compose.onNodeWithTag(Tags.ROW_SWITCH + id).assertIsOff()
        compose.onNodeWithTag(Tags.ROW_NEXT + id, useUnmergedTree = true).assertTextEquals("Off")

        compose.onNodeWithTag(Tags.ROW_SWITCH + id).performClick()
        compose.waitFor("switched on") { graph.repository.get(id)?.enabled == true }
        compose.onNodeWithTag(Tags.ROW_SWITCH + id).assertIsOn()
        val after = runBlocking { graph.repository.getStored(id)!!.identity }
        assertEquals("two user changes", before.revision + 2, after.revision)
        assertEquals("same alarm", before.uuid, after.uuid)
    }

    @Test
    fun switchingOnAOneOffWhoseDateHasPassedIsRefusedAndSaysWhy() {
        val id = runBlocking {
            graph.repository.store(
                Alarm(name = "Old errand", hour = 9, enabled = false, repeat = Repeat(RepeatType.ONCE, anchorEpochDay = day(2026, 12, 1))),
                AlarmIdentity.first("123e4567-e89b-42d3-a456-426614170001", "test", null),
            )
        }
        compose.showPhone(graph)
        compose.waitForTag(Tags.ROW_SWITCH + id)
        compose.inList(Tags.ROW_SWITCH + id).performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasText(Texts.ROW_PAST_DATE), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag(Tags.ROW_SWITCH + id).assertIsOff()
        assertEquals(false, runBlocking { graph.repository.get(id)!!.enabled })

        // A tap on the row opens the editor at the date picker.
        compose.onNodeWithTag(Tags.ROW_NAME + id, useUnmergedTree = true).performClick()
        compose.waitForTag(Tags.DIALOG_CONFIRM)
        compose.onNodeWithTag(Tags.DIALOG_CONFIRM).assertIsDisplayed()
    }

    @Test
    fun timesFollowThe12HourSetting() {
        val id = seed(Alarm(name = "Evening walk", hour = 18, minute = 30, repeat = Repeat(RepeatType.DAILY)))
        compose.showPhone(graph, is24h = false)
        compose.waitForTag(Tags.ROW + id)
        compose.onNodeWithText("6:30 PM", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag(Tags.ROW_NEXT + id, useUnmergedTree = true).assertTextEquals("Next ring Tue 22 Dec 2026, 6:30 PM")
    }

    @Test
    fun timesFollowThe24HourSetting() {
        val id = seed(Alarm(name = "Evening walk", hour = 18, minute = 30, repeat = Repeat(RepeatType.DAILY)))
        compose.showPhone(graph, is24h = true)
        compose.waitForTag(Tags.ROW + id)
        compose.onNodeWithText("18:30", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag(Tags.ROW_NEXT + id, useUnmergedTree = true).assertTextEquals("Next ring Tue 22 Dec 2026, 18:30")
        assertTrue(compose.onAllNodes(androidx.compose.ui.test.hasText("PM", substring = true), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }
}
