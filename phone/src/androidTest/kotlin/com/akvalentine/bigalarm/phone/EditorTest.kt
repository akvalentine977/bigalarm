package com.akvalentine.bigalarm.phone

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.phone.logic.AlarmDraft
import com.akvalentine.bigalarm.phone.logic.NewAlarmDefaults
import com.akvalentine.bigalarm.phone.logic.RepeatChoice
import com.akvalentine.bigalarm.phone.logic.SaveOutcome
import com.akvalentine.bigalarm.phone.ui.Tags
import com.akvalentine.bigalarm.phone.ui.Texts
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate

/**
 * The editor, driven through the screen and read back from Room (in memory), at a fixed clock of
 * Tuesday 22 Dec 2026, 10:15: every repeat type created, an edit of every setting, Duplicate,
 * Delete with and without confirming, and a refused Save that says why and keeps the draft.
 */
class EditorTest {

    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val english = EnglishLocaleRule()

    private val graph = testGraph()

    @After
    fun close() {
        graph.database.close()
    }

    private fun day(y: Int, m: Int, d: Int) = LocalDate.of(y, m, d).toEpochDay()

    private fun seed(alarm: Alarm): Long = runBlocking {
        val draft = AlarmDraft.new(fixedNow(), NewAlarmDefaults(true, false, false)).update { alarm }
        (graph.writes.save(draft) as SaveOutcome.Saved).id
    }

    private fun tap(tag: String) {
        compose.onNodeWithTag(tag).performScrollTo().performClick()
    }

    private fun startNew(name: String) {
        compose.waitForTag(Tags.ADD)
        compose.onNodeWithTag(Tags.ADD).performClick()
        compose.waitForTag(Tags.NAME_FIELD)
        compose.onNodeWithTag(Tags.NAME_FIELD).performScrollTo().performTextReplacement(name)
    }

    private fun open(id: Long) {
        compose.waitForTag(Tags.ROW + id)
        compose.inList(Tags.ROW + id)
        compose.onNodeWithTag(Tags.ROW_NAME + id, useUnmergedTree = true).performClick()
        compose.waitForTag(Tags.NAME_FIELD)
    }

    /** Taps the day in the open date picker whose description holds [date], e.g. "December 30, 2026", then OK. */
    private fun pickDay(date: String) {
        val day = (hasText(date, substring = true) or hasContentDescription(date, substring = true)) and hasClickAction()
        compose.waitForNode(day)
        compose.onNode(day).performClick()
        compose.onNodeWithTag(Tags.DIALOG_CONFIRM).performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
    }

    private fun save() {
        compose.onNodeWithTag(Tags.SAVE).performClick()
    }

    private fun storedNamed(name: String): Alarm? = runBlocking { graph.repository.getAll().singleOrNull { it.name == name } }

    private fun saveAndRead(name: String): Alarm {
        save()
        compose.waitFor("$name stored") { storedNamed(name) != null }
        compose.waitForTag(Tags.ADD)
        return storedNamed(name)!!
    }

    @Test
    fun eachRepeatTypeIsCreatedThroughTheScreenAndStored() {
        compose.showPhone(graph)

        startNew("Morning stretch")
        tap(Tags.REPEAT + RepeatChoice.ONCE.name)
        val once = saveAndRead("Morning stretch")
        assertEquals(Repeat(RepeatType.ONCE, anchorEpochDay = null), once.repeat)
        assertEquals("a new alarm starts an hour from now, on a five-minute step", 11 to 15, once.hour to once.minute)
        assertTrue(once.enabled)

        startNew("Library books")
        tap(Tags.REPEAT + RepeatChoice.ONCE_ON_DATE.name)
        pickDay("December 30, 2026")
        compose.onNodeWithTag(Tags.DATE).performScrollTo().assertTextContains("Wed 30 Dec 2026", substring = true)
        val dated = saveAndRead("Library books")
        assertEquals(RepeatType.ONCE, dated.repeat.type)
        assertEquals(day(2026, 12, 30), dated.repeat.anchorEpochDay)

        startNew("Feed the cat")
        tap(Tags.REPEAT + RepeatChoice.DAILY.name)
        assertEquals(RepeatType.DAILY, saveAndRead("Feed the cat").repeat.type)

        startNew("Choir practice")
        tap(Tags.REPEAT + RepeatChoice.WEEKLY.name)
        tap(Tags.DAY + DayOfWeek.SATURDAY.value)
        tap(Tags.DAY + DayOfWeek.MONDAY.value)
        val weekly = saveAndRead("Choir practice")
        assertEquals(RepeatType.WEEKLY, weekly.repeat.type)
        assertEquals("Tuesday to Saturday", Repeat.MON_TO_FRI - Repeat.bit(DayOfWeek.MONDAY) + Repeat.bit(DayOfWeek.SATURDAY), weekly.repeat.daysMask)

        startNew("Water the ferns")
        tap(Tags.REPEAT + RepeatChoice.EVERY_N_DAYS.name)
        tap(Tags.INTERVAL_MORE)
        tap(Tags.INTERVAL_MORE)
        compose.onNodeWithTag(Tags.INTERVAL_VALUE).assertTextContains("Every 4 days")
        tap(Tags.DATE)
        pickDay("December 28, 2026")
        val everyN = saveAndRead("Water the ferns")
        assertEquals(RepeatType.EVERY_N_DAYS, everyN.repeat.type)
        assertEquals(4, everyN.repeat.intervalDays)
        assertEquals(day(2026, 12, 28), everyN.repeat.anchorEpochDay)

        assertEquals(5, runBlocking { graph.repository.getAll().size })
    }

    @Test
    fun anEditOfEverySettingIsStored() {
        val id = seed(Alarm(name = "Tea break", hour = 16, minute = 0, repeat = Repeat(RepeatType.DAILY), vibrate = true, sound = false))
        compose.showPhone(graph)
        open(id)

        compose.onNodeWithTag(Tags.NAME_FIELD).performScrollTo().performTextReplacement("Tea break, later")
        tap(Tags.SNOOZE)
        compose.onNodeWithTag(Tags.SNOOZE_CHOICE + 15).performScrollTo().performClick()
        tap(Tags.SOUND)
        tap(Tags.VIBRATE)
        tap(Tags.RING_UNTIL_DISMISSED)
        compose.onNodeWithTag(Tags.SOUND).assertIsOn()
        compose.onNodeWithTag(Tags.VIBRATE).assertIsOff()
        compose.onNodeWithTag(Tags.NAME_FIELD).performScrollTo().performImeAction()
        compose.onNodeWithTag(Tags.BACK).performScrollTo()
        compose.savePicture("03-editor.png")
        save()

        compose.waitFor("edit stored") { graph.repository.get(id)?.name == "Tea break, later" }
        val stored = runBlocking { graph.repository.getStored(id)!! }
        assertEquals(15, stored.alarm.snoozeMinutes)
        assertEquals(true, stored.alarm.sound)
        assertEquals(false, stored.alarm.vibrate)
        assertEquals(true, stored.alarm.ringUntilDismissed)
        assertEquals(RepeatType.DAILY, stored.alarm.repeat.type)
        assertEquals("one user change", 2L, stored.identity.revision)
    }

    @Test
    fun theTimeIsChangedInTheTimeDialog() {
        val id = seed(Alarm(name = "Tea break", hour = 16, minute = 0, repeat = Repeat(RepeatType.DAILY)))
        compose.showPhone(graph, is24h = true)
        open(id)
        tap(Tags.TIME)
        compose.waitForTag(Tags.TIME_MODE)
        compose.onNodeWithTag(Tags.TIME_MODE).performScrollTo().performClick()
        val fields = hasSetTextAction() and hasAnyAncestor(isDialog())
        compose.waitForNode(fields)
        val nodes = compose.onAllNodes(fields)
        nodes[0].performTextReplacement("17")
        nodes[1].performTextReplacement("05")
        compose.onNodeWithTag(Tags.DIALOG_CONFIRM).performClick()
        compose.onNodeWithTag(Tags.TIME).performScrollTo().assertTextContains("17:05")
        save()
        compose.waitFor("time stored") { graph.repository.get(id)?.let { it.hour == 17 && it.minute == 5 } == true }
    }

    @Test
    fun namesAlreadyUsedAreOfferedOnlyWhenTheSettingIsOn() {
        seed(Alarm(name = "Water the ferns", hour = 6, repeat = Repeat(RepeatType.DAILY)))
        assertEquals("off unless turned on", false, graph.settings.reuseNames.value)
        compose.showPhone(graph)
        startNew("Something new")
        compose.waitForIdle()
        compose.onNodeWithTag(Tags.REUSE_NAME + "Water the ferns").assertDoesNotExist()
        compose.onNode(hasText("Use a name again")).assertDoesNotExist()

        compose.runOnIdle { graph.settings.setReuseNames(true) }
        compose.waitForTag(Tags.REUSE_NAME + "Water the ferns")
        tap(Tags.REUSE_NAME + "Water the ferns")
        compose.onNodeWithTag(Tags.NAME_FIELD).assertTextContains("Water the ferns")
    }

    @Test
    fun duplicateMakesAnIndependentCopyWithItsOwnIdentity() {
        val id = seed(Alarm(name = "Stretch", hour = 6, repeat = Repeat(RepeatType.DAILY)))
        val source = runBlocking { graph.repository.getStored(id)!! }
        compose.showPhone(graph)
        open(id)
        tap(Tags.DUPLICATE)
        compose.waitFor("a copy") { graph.repository.getAll().size == 2 }
        compose.waitForTag(Tags.ADD)

        val all = runBlocking { graph.repository.getAllStored() }
        val copy = all.single { it.alarm.id != id }
        assertEquals("Stretch", copy.alarm.name)
        assertNotEquals(source.identity.uuid, copy.identity.uuid)
        assertEquals("the source is untouched", source, all.single { it.alarm.id == id })

        // Switching the copy off leaves the source on.
        compose.inList(Tags.ROW_SWITCH + copy.alarm.id).performClick()
        compose.waitFor("copy off") { graph.repository.get(copy.alarm.id)?.enabled == false }
        assertEquals(true, runBlocking { graph.repository.get(id)!!.enabled })
    }

    @Test
    fun deleteWithoutConfirmingKeepsTheAlarm() {
        val id = seed(Alarm(name = "Old reminder", hour = 6, repeat = Repeat(RepeatType.DAILY)))
        compose.showPhone(graph)
        open(id)
        tap(Tags.DELETE)
        compose.waitForTag(Tags.DIALOG_CONFIRM)
        compose.onNodeWithTag(Tags.DIALOG_CONFIRM).assertIsDisplayed()
        compose.savePicture("05-delete-confirmation.png")
        // Nothing is deleted by asking.
        assertEquals("Old reminder", runBlocking { graph.repository.get(id)?.name })

        compose.onNodeWithTag(Tags.DIALOG_CANCEL).performClick()
        compose.waitForIdle()
        compose.onNodeWithTag(Tags.NAME_FIELD).assertExists()
        assertEquals("Old reminder", runBlocking { graph.repository.get(id)?.name })
        assertTrue(runBlocking { graph.repository.tombstones() }.isEmpty())
    }

    @Test
    fun deleteWithConfirmingRemovesTheAlarm() {
        val id = seed(Alarm(name = "Old reminder", hour = 6, repeat = Repeat(RepeatType.DAILY)))
        val uuid = runBlocking { graph.repository.getStored(id)!!.identity.uuid }
        compose.showPhone(graph)
        open(id)
        tap(Tags.DELETE)
        compose.waitForTag(Tags.DIALOG_CONFIRM)
        compose.onNodeWithTag(Tags.DIALOG_CONFIRM).performClick()
        compose.waitFor("deleted") { graph.repository.get(id) == null }
        compose.waitForTag(Tags.EMPTY)
        assertEquals(listOf(uuid), runBlocking { graph.repository.tombstones().map { it.uuid } })
    }

    @Test
    fun aRefusedSaveSaysWhyKeepsTheDraftAndLeadsToTheDate() {
        compose.showPhone(graph)
        startNew("Yesterday's errand")
        tap(Tags.REPEAT + RepeatChoice.ONCE_ON_DATE.name)
        compose.waitForTag(Tags.DIALOG_CONFIRM)
        compose.savePicture("04-date-picker.png")
        pickDay("December 1, 2026")
        save()

        compose.waitForNode(hasText(Texts.PAST_DATE))
        compose.onNode(hasText(Texts.PAST_DATE)).assertIsDisplayed()
        assertTrue("nothing stored", runBlocking { graph.repository.getAll() }.isEmpty())

        compose.onNodeWithTag(Tags.DIALOG_CANCEL).performClick()
        compose.onNodeWithTag(Tags.NAME_FIELD).performScrollTo().assertTextContains("Yesterday's errand")

        // Save again, then take the dialog's way to the date and pick a future one.
        save()
        compose.waitForTag(Tags.EDIT_DATE)
        compose.onNodeWithTag(Tags.EDIT_DATE).performClick()
        pickDay("December 30, 2026")
        val stored = saveAndRead("Yesterday's errand")
        assertEquals(day(2026, 12, 30), stored.repeat.anchorEpochDay)
    }

    @Test
    fun anUnchangedSaveOfAnOpenedAlarmWritesNothing() {
        val id = seed(Alarm(name = "Stretch", hour = 6, repeat = Repeat(RepeatType.DAILY)))
        val before = runBlocking { graph.repository.getStored(id)!! }
        compose.showPhone(graph)
        open(id)
        save()
        compose.waitForTag(Tags.ADD)
        assertEquals(before, runBlocking { graph.repository.getStored(id) })
        assertNull(runBlocking { graph.repository.getAll().firstOrNull { it.id != id } })
    }
}
