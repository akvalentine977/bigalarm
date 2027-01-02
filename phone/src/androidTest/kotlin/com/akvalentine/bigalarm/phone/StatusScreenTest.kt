package com.akvalentine.bigalarm.phone

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.phone.logic.AlarmDraft
import com.akvalentine.bigalarm.phone.logic.NewAlarmDefaults
import com.akvalentine.bigalarm.phone.logic.Requirement
import com.akvalentine.bigalarm.phone.logic.SaveOutcome
import com.akvalentine.bigalarm.phone.logic.SystemSnapshot
import com.akvalentine.bigalarm.phone.ui.SystemActions
import com.akvalentine.bigalarm.phone.ui.Tags
import com.akvalentine.bigalarm.phone.ui.Texts
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/**
 * The status the owner can see (plan milestone 4, item 3): the list's top line says whether alarms
 * ring on this phone; the status screen lists every requirement (exact alarms, notifications, the
 * alarm channels, full-screen access, battery), each met or not, with a button to the right system
 * screen for each that is not, and says plainly that alarms do not ring before the first unlock
 * after a restart; and each alarm's row says whether it is scheduled on this phone or needs
 * permission. The system's state is given to the graph, not read from the emulator.
 */
class StatusScreenTest {

    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val english = EnglishLocaleRule()

    private var snapshot = SystemSnapshot.ALL_GRANTED
    private val alarmClock = MemoryAlarmClock()
    private val graph = testGraph(settingsName = "settings-test-status", alarmClock = alarmClock, system = { snapshot })
    private val fixes = mutableListOf<Requirement>()
    private val actions = SystemActions { fixes += it }

    @After
    fun close() {
        graph.database.close()
    }

    private fun openStatus() {
        compose.showPhone(graph, actions = actions)
        compose.waitForTag(Tags.OPEN_STATUS)
        compose.onNodeWithTag(Tags.OPEN_STATUS).performClick()
        compose.waitForTag(Tags.STATUS)
    }

    private fun row(r: Requirement) = compose.onNodeWithTag(Tags.STATUS_ROW + r.name, useUnmergedTree = true).performScrollTo()

    @Test
    fun withEverythingGrantedEveryRequirementIsMetAndNoFixIsOffered() {
        openStatus()
        for (r in Requirement.entries) {
            row(r).assertIsDisplayed()
            compose.onNodeWithTag(Tags.STATUS_FIX + r.name).assertDoesNotExist()
        }
        compose.onNodeWithTag(Tags.BEFORE_UNLOCK, useUnmergedTree = true).performScrollTo().assertTextContains(Texts.BEFORE_UNLOCK)
        compose.onNodeWithTag(Tags.BACK).performScrollTo()
        compose.savePicture("status-granted.png")
    }

    @Test
    fun refusedExactAlarmsAndNotificationsAreShownEachWithItsFix() {
        snapshot = snapshot.copy(exactAlarms = false, notificationsPermission = false)
        graph.refreshSystem()
        compose.showPhone(graph, actions = actions)
        compose.waitForTag(Tags.STATUS_SUMMARY)
        compose.onNodeWithTag(Tags.STATUS_SUMMARY, useUnmergedTree = true).assertTextContains(Texts.STATUS_PROBLEMS, substring = true)
        compose.onNodeWithTag(Tags.OPEN_STATUS).performClick()
        compose.waitForTag(Tags.STATUS)
        compose.savePicture("status-refused.png")
        compose.onNodeWithTag(Tags.STATUS_FIX + Requirement.EXACT_ALARMS.name).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(Tags.STATUS_FIX + Requirement.NOTIFICATIONS.name).performScrollTo().performClick()
        assertEquals(listOf(Requirement.NOTIFICATIONS), fixes)
        compose.onNodeWithTag(Tags.STATUS_FIX + Requirement.FULL_SCREEN.name).assertDoesNotExist()
    }

    @Test
    fun anAlarmTheSystemRefusedSaysNeedsPermissionUntilItIsScheduled() {
        alarmClock.allowed = false
        val id = runBlocking {
            val draft = AlarmDraft.new(fixedNow(), NewAlarmDefaults(true, false, false))
                .update { Alarm(name = "Needs a grant", hour = 6, minute = 0, repeat = Repeat(RepeatType.DAILY)) }
            (graph.writes.save(draft) as SaveOutcome.Saved).id
        }
        compose.showPhone(graph, actions = actions)
        compose.waitForTag(Tags.ROW + id)
        compose.onNodeWithTag(Tags.ROW_STATUS + id, useUnmergedTree = true).assertTextContains(Texts.NEEDS_PERMISSION, substring = true)
        compose.savePicture("list-needs-permission.png")
        alarmClock.allowed = true
        runBlocking { graph.scheduler.rescheduleAll() }
        // The warning showed without the extra information; "Scheduled" is part of it.
        compose.waitUntil(5_000) { compose.onAllNodesWithTag(Tags.ROW_STATUS + id, useUnmergedTree = true).fetchSemanticsNodes().isEmpty() }
        compose.runOnIdle { graph.settings.setExtraInfo(true) }
        compose.waitUntil(5_000) {
            runCatching {
                compose.onNodeWithTag(Tags.ROW_STATUS + id, useUnmergedTree = true).assertTextContains(Texts.SCHEDULED, substring = true)
            }.isSuccess
        }
    }
}
