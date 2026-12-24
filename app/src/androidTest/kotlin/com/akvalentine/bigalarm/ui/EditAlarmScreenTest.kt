package com.akvalentine.bigalarm.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.akvalentine.bigalarm.alarm.AlarmActions
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.data.AlarmDatabase
import com.akvalentine.bigalarm.data.AlarmRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * What the date guard looks like to the user (plan milestone 1, D2, D5, D6): the editor keeps the
 * draft and says why after a refused Save, then saves and leaves once the date is corrected; two
 * quick taps store once; leaving without Save writes nothing; the list refuses to switch on an
 * expired one-off. The screens run against a real in-memory Room database, a [SystemAlarms] that
 * registers nothing, and a clock pinned at 22 Dec 2026 10:15 in the device's zone.
 */
class EditAlarmScreenTest {

    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val english = EnglishLocaleRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = Room.inMemoryDatabaseBuilder(context, AlarmDatabase::class.java).build()
    private val repository = AlarmRepository(db.alarmDao())
    private val now = ZonedDateTime.of(2026, 12, 22, 10, 15, 0, 0, ZoneId.systemDefault())

    private fun actions(system: RecordingSystemAlarms) = AlarmActions(repository, system, origin = { "test-origin" }) { now }

    private fun dentist(date: LocalDate, enabled: Boolean = true) = Alarm(
        name = "Dentist",
        hour = 8,
        minute = 0,
        enabled = enabled,
        repeat = Repeat(RepeatType.ONCE, anchorEpochDay = date.toEpochDay()),
    )

    private fun rows(): List<Alarm> = runBlocking { repository.getAll() }

    private fun saveShown(): Boolean =
        compose.onAllNodes(hasText("Save")).fetchSemanticsNodes().isNotEmpty() &&
            compose.onNodeWithText("Save").isDisplayed()

    /** Scrolls the editor to its end, as the user does, where the Save edge button is shown. */
    private fun scrollToSave() {
        var swipes = 0
        while (!saveShown() && swipes < 12) {
            compose.onAllNodes(hasScrollAction()).onFirst().performTouchInput { swipeUp() }
            compose.waitForIdle()
            swipes++
        }
        compose.onNodeWithText("Save").assertIsDisplayed()
    }

    @After
    fun tearDown() {
        EditDraft.clear()
        db.close()
    }

    // ---- D2: refused Save keeps the work and says so; the corrected date saves and leaves ----

    @Test
    fun d2RefusedSaveKeepsDraftAndShowsMessageThenCorrectedDateSavesAndLeaves() {
        val system = RecordingSystemAlarms()
        val id = runBlocking { repository.upsert(dentist(LocalDate.of(2027, 6, 1))) }
        val original = rows().single()
        EditDraft.start(original)
        // The user picks 10 Jan 2026 in the picker (allowed there) and taps Save.
        EditDraft.update { it.copy(repeat = it.repeat.copy(anchorEpochDay = LocalDate.of(2026, 1, 10).toEpochDay())) }
        val draft = EditDraft.alarm.value
        var done = 0
        var editDate = 0
        compose.setContent {
            InEnglish {
                EditAlarmScreen(
                    onName = {},
                    onTime = {},
                    onRepeat = {},
                    onSnooze = {},
                    onOnceDate = { editDate++ },
                    onDone = { done++ },
                    actions = actions(system),
                )
            }
        }

        scrollToSave()
        compose.onNodeWithText("Save").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText(PAST_DATE_MESSAGE).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(PAST_DATE_MESSAGE).assertIsDisplayed()
        assertEquals("onDone calls after the refused Save", 0, done)
        assertEquals("draft after the refused Save", draft, EditDraft.alarm.value)
        assertEquals("EditDraft.original after the refused Save", original, EditDraft.original)
        assertEquals("stored rows after the refused Save", listOf(original), rows())
        assertEquals("reschedules after the refused Save", 0, system.reschedules)

        // "Edit date" leads to the once-date picker and closes the message.
        compose.onNodeWithText("Edit date").performClick()
        compose.waitForIdle()
        assertEquals("Edit date route taken", 1, editDate)
        assertEquals("message still shown after Edit date", 0, compose.onAllNodesWithText(PAST_DATE_MESSAGE).fetchSemanticsNodes().size)
        // The editor underneath was not scrolled away: Save is still on screen without scrolling.
        assertEquals("Save still on screen after the refusal (scroll position kept)", true, saveShown())

        // Back from the picker with the year corrected (the picker itself is OnceDatePickerTest).
        EditDraft.update { it.copy(repeat = it.repeat.copy(anchorEpochDay = LocalDate.of(2027, 1, 10).toEpochDay())) }
        compose.onNodeWithText("Save").performClick()
        // onDone may run twice: the screen also calls it when it finds the draft cleared.
        compose.waitUntil(5_000) { done >= 1 }
        assertNull("draft is cleared only on success", EditDraft.alarm.value)
        val stored = rows()
        assertEquals("rows after the corrected Save", 1, stored.size)
        assertEquals("stored row id", id, stored.single().id)
        assertEquals("stored date", LocalDate.of(2027, 1, 10), LocalDate.ofEpochDay(stored.single().repeat.anchorEpochDay!!))
        assertEquals("reschedules after the corrected Save", 1, system.reschedules)
    }

    // ---- Two quick taps on Save store one alarm ----

    @Test
    fun twoQuickSaveTapsStoreOnce() {
        // Hold the first Save in flight (after its write, before it finishes) until both taps landed.
        val gate = CompletableDeferred<Unit>()
        val system = RecordingSystemAlarms(gate)
        EditDraft.start(dentist(LocalDate.of(2027, 1, 10)))
        var done = 0
        compose.setContent {
            InEnglish {
                EditAlarmScreen({}, {}, {}, {}, onOnceDate = {}, onDone = { done++ }, actions = actions(system))
            }
        }

        scrollToSave()
        compose.onNodeWithText("Save").performClick()
        compose.onNodeWithText("Save").performClick()
        gate.complete(Unit)
        compose.waitUntil(5_000) { done >= 1 }
        compose.waitForIdle()
        assertEquals("rows after two quick Save taps", 1, rows().size)
        assertEquals("reschedules after two quick Save taps", 1, system.reschedules)
    }

    // ---- D6: leaving the editor without Save writes nothing ----

    @Test
    fun d6LeavingTheEditorWithoutSaveWritesNothing() {
        val system = RecordingSystemAlarms()
        EditDraft.start(dentist(LocalDate.of(2026, 1, 10)))
        var shown by mutableStateOf(true)
        compose.setContent {
            InEnglish {
                if (shown) EditAlarmScreen({}, {}, {}, {}, onOnceDate = {}, onDone = {}, actions = actions(system))
            }
        }
        scrollToSave()
        EditDraft.update { it.copy(name = "Changed") }
        compose.waitForIdle()
        // What swipe-back does to this screen: it leaves the composition. Save was never tapped.
        shown = false
        compose.waitForIdle()
        assertEquals("rows after leaving without Save", emptyList<Alarm>(), rows())
        assertEquals("reschedules after leaving without Save", 0, system.reschedules)
        assertEquals("cancels after leaving without Save", emptyList<Long>(), system.cancels)
    }

    // ---- D5: the list refuses to switch on an expired one-off and says so in its row ----

    @Test
    fun d5ListSwitchOnOfExpiredOneOffRefusedAndRowSaysWhy() {
        val system = RecordingSystemAlarms()
        val id = runBlocking { repository.upsert(dentist(LocalDate.of(2026, 1, 10), enabled = false)) }
        val before = rows()
        var editDate: Long? = null
        compose.setContent {
            InEnglish {
                AlarmListScreen(
                    onAdd = {},
                    onEdit = {},
                    onEditDate = { editDate = it },
                    onSettings = {},
                    repository = repository,
                    actions = actions(system),
                )
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription("Alarm enabled").fetchSemanticsNodes().isNotEmpty() }

        compose.onNodeWithContentDescription("Alarm enabled").performClick()
        val refusal = "Date has passed. Tap to choose a future date."
        compose.waitUntil(5_000) { compose.onAllNodesWithText(refusal).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(refusal).assertIsDisplayed()
        compose.onNodeWithContentDescription("Alarm enabled").assertIsOff()
        assertEquals("rows after the refused switch-on", before, rows())
        assertFalse("row still off", rows().single().enabled)
        assertEquals("reschedules after the refused switch-on", 0, system.reschedules)

        // Tapping the row now goes to that alarm's date.
        compose.onNodeWithText(refusal).performClick()
        compose.waitForIdle()
        assertEquals("Edit date opened for", id, editDate)
    }
}
