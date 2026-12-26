package com.akvalentine.bigalarm.phone

import android.content.Intent
import android.content.pm.ActivityInfo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.data.AlarmDatabase
import com.akvalentine.bigalarm.phone.logic.AlarmDraft
import com.akvalentine.bigalarm.phone.logic.NewAlarmDefaults
import com.akvalentine.bigalarm.phone.logic.RepeatChoice
import com.akvalentine.bigalarm.phone.logic.SaveOutcome
import com.akvalentine.bigalarm.phone.ui.Tags
import com.akvalentine.bigalarm.phone.ui.Texts
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.time.DayOfWeek

/**
 * The real activity, on the emulator: a rotation and a recreation keep a half-filled draft, the
 * alarms outlive the activity (in the phone's own database file, opened through the shared
 * AlarmDatabase.build), the list says whether alarms ring here, and times follow the phone's 12/24-hour
 * setting. The notification permission is granted first, so the app does not stop to ask for it.
 */
class ActivityTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    @get:Rule
    val english = EnglishLocaleRule()

    private val app get() = targetContext.applicationContext as PhoneApp
    private val graphs = mutableListOf<PhoneGraph>()

    @After
    fun cleanUp() {
        app.replaceGraph(null)
        graphs.forEach { runCatching { it.database.close() } }
    }

    @org.junit.Before
    fun grantNotifications() {
        instrumentation.uiAutomation.grantRuntimePermission(targetContext.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun install(graph: PhoneGraph): PhoneGraph = graph.also {
        graphs += it
        app.replaceGraph(it)
    }

    private fun launch(): ActivityScenario<MainActivity> =
        ActivityScenario.launch(Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    @Test
    fun theActivitySaysWhetherAlarmsRingHereAndNoLongerThatItDoesNotRing() {
        install(testGraph())
        launch().use {
            compose.waitForTag(Tags.STATUS_SUMMARY)
            compose.onNodeWithTag(Tags.STATUS_SUMMARY, useUnmergedTree = true).assertIsDisplayed().assertTextContains(Texts.STATUS_ALL_GOOD)
            compose.onNodeWithText("does not ring", substring = true).assertDoesNotExist()
        }
    }

    @Test
    fun aRotationAndARecreationKeepAHalfFilledDraft() {
        val graph = install(testGraph())
        launch().use { scenario ->
            compose.waitForTag(Tags.ADD)
            compose.onNodeWithTag(Tags.ADD).performClick()
            compose.waitForTag(Tags.NAME_FIELD)
            compose.onNodeWithTag(Tags.NAME_FIELD).performTextReplacement("Half-written note")
            compose.onNodeWithTag(Tags.REPEAT + RepeatChoice.WEEKLY.name).performScrollTo().performClick()
            compose.onNodeWithTag(Tags.DAY + DayOfWeek.SUNDAY.value).performScrollTo().performClick()
            compose.onNodeWithTag(Tags.SOUND).performScrollTo().performClick()

            scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            compose.waitForTag(Tags.NAME_FIELD, 10_000)
            checkDraft()
            compose.onNodeWithTag(Tags.NAME_FIELD).performScrollTo().performImeAction()
            compose.onNodeWithTag(Tags.BACK).performScrollTo()
            compose.savePicture("09-editor-landscape.png")

            scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
            compose.waitForTag(Tags.NAME_FIELD, 10_000)
            scenario.recreate()
            compose.waitForTag(Tags.NAME_FIELD, 10_000)
            checkDraft()

            compose.onNodeWithTag(Tags.SAVE).performClick()
            compose.waitFor("stored") { graph.repository.getAll().size == 1 }
            val stored = runBlocking { graph.repository.getAll().single() }
            assertEquals("Half-written note", stored.name)
            assertEquals(Repeat.MON_TO_FRI or Repeat.bit(DayOfWeek.SUNDAY), stored.repeat.daysMask)
            assertEquals(true, stored.sound)
        }
    }

    private fun checkDraft() {
        compose.onNodeWithTag(Tags.NAME_FIELD).performScrollTo().assertTextContains("Half-written note")
        compose.onNodeWithTag(Tags.REPEAT + RepeatChoice.WEEKLY.name).performScrollTo().assertIsSelected()
        compose.onNodeWithTag(Tags.DAY + DayOfWeek.SUNDAY.value).performScrollTo().assertIsSelected()
        compose.onNodeWithTag(Tags.SOUND).performScrollTo().assertIsOn()
    }

    @Test
    fun alarmsOutliveTheActivityInThePhonesOwnDatabaseFile() {
        targetContext.deleteDatabase(AlarmDatabase.NAME)
        try {
            val first = install(PhoneGraph(targetContext, clock = { fixedNow() }, settings = PhoneSettings(targetContext, "settings-test-file"), alarmClock = MemoryAlarmClock()))
            launch().use {
                compose.waitForTag(Tags.ADD)
                compose.onNodeWithTag(Tags.ADD).performClick()
                compose.waitForTag(Tags.NAME_FIELD)
                compose.onNodeWithTag(Tags.NAME_FIELD).performTextReplacement("Kept across restarts")
                compose.onNodeWithTag(Tags.REPEAT + RepeatChoice.DAILY.name).performScrollTo().performClick()
                compose.onNodeWithTag(Tags.SAVE).performClick()
                compose.waitFor("stored") { first.repository.getAll().size == 1 }
            }
            first.database.close()

            // A new graph opens the same file afresh, as a new process would.
            val second = install(PhoneGraph(targetContext, clock = { fixedNow() }, settings = PhoneSettings(targetContext, "settings-test-file"), alarmClock = MemoryAlarmClock()))
            launch().use {
                compose.waitForNode(hasText("KEPT ACROSS RESTARTS"))
                compose.onNode(hasText("KEPT ACROSS RESTARTS")).assertIsDisplayed()
            }
            val stored = runBlocking { second.repository.getAllStored().single() }
            assertEquals(RepeatType.DAILY, stored.alarm.repeat.type)
            assertEquals(1L, stored.identity.revision)
        } finally {
            graphs.forEach { runCatching { it.database.close() } }
            targetContext.deleteDatabase(AlarmDatabase.NAME)
        }
    }

    @Test
    fun timesFollowThePhones12And24HourSetting() {
        val graph = install(testGraph())
        val id = runBlocking {
            val draft = AlarmDraft.new(fixedNow(), NewAlarmDefaults(true, false, false))
                .update { Alarm(name = "Evening walk", hour = 18, minute = 30, repeat = Repeat(RepeatType.DAILY)) }
            (graph.writes.save(draft) as SaveOutcome.Saved).id
        }
        val saved = shell("settings get system time_12_24")
        try {
            shell("settings put system time_12_24 24")
            launch().use {
                compose.waitForTag(Tags.ROW + id)
                compose.waitForNode(hasText("18:30"))
            }
            shell("settings put system time_12_24 12")
            launch().use {
                compose.waitForTag(Tags.ROW + id)
                compose.waitForNode(hasText("6:30 PM"))
            }
        } finally {
            if (saved == "null" || saved.isBlank()) shell("settings delete system time_12_24") else shell("settings put system time_12_24 $saved")
        }
    }
}
