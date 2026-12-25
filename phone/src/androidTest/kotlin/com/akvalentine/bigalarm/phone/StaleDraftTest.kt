package com.akvalentine.bigalarm.phone

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.akvalentine.bigalarm.core.Alarm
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
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test

/**
 * A draft whose alarm was changed or deleted while it was open is not saved over it: Save is
 * refused with a choice, nothing is written, and keeping the changes is a second, explicit step.
 * The change "underneath" is made the way another writer would: through the shared write path.
 */
class StaleDraftTest {

    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val english = EnglishLocaleRule()

    private val graph = testGraph()

    @After
    fun close() {
        graph.database.close()
    }

    private fun seed(name: String): Long = runBlocking {
        val draft = AlarmDraft.new(fixedNow(), NewAlarmDefaults(true, false, false))
            .update { Alarm(name = name, hour = 8, repeat = Repeat(RepeatType.DAILY)) }
        (graph.writes.save(draft) as SaveOutcome.Saved).id
    }

    /** Opens alarm [id] in the editor and types [mine] as its name, without saving. */
    private fun openAndType(id: Long, mine: String) {
        compose.showPhone(graph)
        compose.waitForTag(Tags.ROW + id)
        compose.inList(Tags.ROW + id)
        compose.onNodeWithTag(Tags.ROW_NAME + id, useUnmergedTree = true).performClick()
        compose.waitForTag(Tags.NAME_FIELD)
        compose.onNodeWithTag(Tags.NAME_FIELD).performScrollTo().performTextReplacement(mine)
    }

    private fun changeUnderneath(id: Long, theirs: String) = runBlocking {
        val outcome = graph.writes.save(graph.writes.open(id)!!.update { it.copy(name = theirs, hour = 9) })
        assertEquals(SaveOutcome.Saved(id), outcome)
    }

    @Test
    fun aChangedAlarmIsNotSavedOverAndReloadShowsTheirs() {
        val id = seed("Call the plumber")
        openAndType(id, "Call the plumber, mine")
        changeUnderneath(id, "Call the plumber, theirs")

        compose.onNodeWithTag(Tags.SAVE).performClick()
        compose.waitForNode(hasText(Texts.CHANGED_TITLE))
        compose.onNode(hasText(Texts.CHANGED_TITLE)).assertIsDisplayed()
        compose.savePicture("06-stale-draft-choice.png")
        assertEquals("nothing written", "Call the plumber, theirs", runBlocking { graph.repository.get(id)!!.name })

        compose.onNodeWithTag(Tags.RELOAD).performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(Texts.CHANGED_TITLE)).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag(Tags.NAME_FIELD).performScrollTo().assertTextContains("Call the plumber, theirs")
        assertEquals("still theirs after reloading", "Call the plumber, theirs", runBlocking { graph.repository.get(id)!!.name })

        // The reloaded draft is at the current revision, so it saves.
        compose.onNodeWithTag(Tags.NAME_FIELD).performTextReplacement("Call the plumber, agreed")
        compose.onNodeWithTag(Tags.SAVE).performClick()
        compose.waitFor("saved after reload") { graph.repository.get(id)?.name == "Call the plumber, agreed" }
    }

    @Test
    fun aChangedAlarmIsSavedOverOnlyWhenTheUserKeepsTheirChanges() {
        val id = seed("Water the roses")
        openAndType(id, "Water the roses, mine")
        changeUnderneath(id, "Water the roses, theirs")

        compose.onNodeWithTag(Tags.SAVE).performClick()
        compose.waitForTag(Tags.KEEP_MINE)
        // Dismissing the question writes nothing and keeps the draft.
        compose.onNodeWithTag(Tags.DIALOG_CANCEL).performClick()
        compose.onNodeWithTag(Tags.NAME_FIELD).performScrollTo().assertTextContains("Water the roses, mine")
        assertEquals("Water the roses, theirs", runBlocking { graph.repository.get(id)!!.name })

        compose.onNodeWithTag(Tags.SAVE).performClick()
        compose.waitForTag(Tags.KEEP_MINE)
        compose.onNodeWithTag(Tags.KEEP_MINE).performClick()
        compose.waitFor("mine saved") { graph.repository.get(id)?.name == "Water the roses, mine" }
        val stored = runBlocking { graph.repository.getStored(id)!! }
        assertEquals("their change, then mine", 3L, stored.identity.revision)
    }

    @Test
    fun aDeletedAlarmIsNotBroughtBackUnlessSavedAsANewOne() {
        val id = seed("Pick up parcel")
        val uuid = runBlocking { graph.repository.getStored(id)!!.identity.uuid }
        openAndType(id, "Pick up parcel at noon")
        runBlocking { graph.writes.delete(id) }

        compose.onNodeWithTag(Tags.SAVE).performClick()
        compose.waitForNode(hasText(Texts.DELETED_TITLE))
        assertEquals("nothing brought back", 0, runBlocking { graph.repository.getAll().size })

        compose.onNodeWithTag(Tags.SAVE_AS_NEW).performClick()
        compose.waitFor("saved as new") { graph.repository.getAll().size == 1 }
        val again = runBlocking { graph.repository.getAllStored().single() }
        assertEquals("Pick up parcel at noon", again.alarm.name)
        assertNotEquals(id, again.alarm.id)
        assertNotEquals(uuid, again.identity.uuid)
    }

    @Test
    fun aDraftOfADeletedAlarmCanBeDiscarded() {
        val id = seed("Pick up parcel")
        openAndType(id, "Pick up parcel at noon")
        runBlocking { graph.writes.delete(id) }
        compose.onNodeWithTag(Tags.SAVE).performClick()
        compose.waitForTag(Tags.DISCARD)
        compose.onNodeWithTag(Tags.DISCARD).performClick()
        compose.waitForTag(Tags.EMPTY)
        assertEquals(0, runBlocking { graph.repository.getAll().size })
    }
}
