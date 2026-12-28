package com.akvalentine.bigalarm.phone

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.phone.logic.AlarmDraft
import com.akvalentine.bigalarm.phone.logic.NewAlarmDefaults
import com.akvalentine.bigalarm.phone.logic.PhoneSettingsRules
import com.akvalentine.bigalarm.phone.logic.RepeatChoice
import com.akvalentine.bigalarm.phone.logic.SaveOutcome
import com.akvalentine.bigalarm.phone.ui.Tags
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.DayOfWeek

/**
 * The largest text: the system font size at 2x (Android's largest) and the app's own name size at
 * its largest (3x). Nothing is cut off and every control can be scrolled to and used.
 */
class LargeFontTest {

    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val english = EnglishLocaleRule()

    private val graph = testGraph().also { it.settings.setTextScale(PhoneSettingsRules.TEXT_SCALES.last()) }

    @After
    fun close() {
        graph.database.close()
    }

    private fun seed(alarm: Alarm): Long = runBlocking {
        val draft = AlarmDraft.new(fixedNow(), NewAlarmDefaults(true, false, false)).update { alarm }
        (graph.writes.save(draft) as SaveOutcome.Saved).id
    }

    private fun seedFive(): List<Long> = listOf(
        seed(Alarm(name = "Stretch", hour = 6, minute = 0, repeat = Repeat(RepeatType.DAILY))),
        seed(Alarm(name = "Bins out", hour = 6, minute = 15, repeat = Repeat(RepeatType.WEEKLY, daysMask = Repeat.bit(DayOfWeek.THURSDAY)))),
        seed(Alarm(name = "Water the ferns on the balcony", hour = 6, minute = 30, repeat = Repeat(RepeatType.EVERY_N_DAYS, intervalDays = 3))),
        seed(Alarm(name = "Dentist appointment", hour = 6, minute = 45, repeat = Repeat(RepeatType.ONCE))),
        seed(Alarm(name = "Call the bakery", hour = 7, minute = 0, enabled = false, repeat = Repeat(RepeatType.DAILY))),
    )

    /** Scrolls to [tag] and checks it is on screen, can be clicked and is at least 48 dp each way. */
    private fun reachable(tag: String, inLazyList: Boolean = false) {
        val node = when {
            inLazyList -> compose.inList(tag)
            // The bottom bar's buttons do not scroll: they are always on screen.
            tag == Tags.ADD || tag == Tags.SAVE -> compose.onNodeWithTag(tag)
            else -> compose.onNodeWithTag(tag).performScrollTo()
        }
        node.assertIsDisplayed().assertHasClickAction()
        val size = node.fetchSemanticsNode().size
        with(compose.density) {
            assertTrue("$tag is ${size.width.toDp()} x ${size.height.toDp()}", size.width.toDp() >= 47.5.dp && size.height.toDp() >= 47.5.dp)
        }
    }

    private fun notCutOff(tag: String) {
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(results)
        assertFalse("$tag is cut off", results.single().hasVisualOverflow)
    }

    @Test
    fun theListIsReadableAndUsableAtTheLargestText() {
        val ids = seedFive()
        compose.showPhone(graph, fontScale = 2f)
        compose.waitForTag(Tags.ROW + ids.first())
        compose.onNodeWithTag(Tags.STATUS_SUMMARY, useUnmergedTree = true).assertIsDisplayed()
        compose.savePicture("08-list-largest-font.png")

        for (id in ids) {
            compose.inList(Tags.ROW_NAME + id)
            notCutOff(Tags.ROW_NAME + id)
            reachable(Tags.ROW_SWITCH + id, inLazyList = true)
        }
        reachable(Tags.ADD)
        reachable(Tags.OPEN_SETTINGS, inLazyList = true)

        // The last switch still switches.
        compose.inList(Tags.ROW_SWITCH + ids.last()).performClick()
        compose.waitFor("switched on") { graph.repository.get(ids.last())?.enabled == true }
    }

    @Test
    fun theEditorIsUsableAtTheLargestText() {
        val id = seed(Alarm(name = "Water the ferns on the balcony", hour = 6, repeat = Repeat(RepeatType.DAILY)))
        compose.showPhone(graph, fontScale = 2f)
        compose.waitForTag(Tags.ROW + id)
        compose.inList(Tags.ROW_NAME + id).performClick()
        compose.waitForTag(Tags.NAME_FIELD)

        notCutOff(Tags.NAME_PREVIEW)
        for (tag in listOf(Tags.BACK, Tags.TIME, Tags.SNOOZE, Tags.RING_UNTIL_DISMISSED, Tags.VIBRATE, Tags.SOUND, Tags.DUPLICATE, Tags.DELETE, Tags.SAVE)) {
            reachable(tag)
        }
        for (choice in RepeatChoice.entries) reachable(Tags.REPEAT + choice.name)
        compose.onNodeWithTag(Tags.NAME_FIELD).performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag(Tags.NEXT_HINT).performScrollTo().assertIsDisplayed()
        notCutOff(Tags.NEXT_HINT)

        compose.onNodeWithTag(Tags.REPEAT + RepeatChoice.WEEKLY.name).performScrollTo().performClick()
        for (day in DayOfWeek.entries) reachable(Tags.DAY + day.value)
        reachable(Tags.WEEKDAYS)
        reachable(Tags.ALL_DAYS)

        compose.onNodeWithTag(Tags.REPEAT + RepeatChoice.EVERY_N_DAYS.name).performScrollTo().performClick()
        reachable(Tags.INTERVAL_LESS)
        reachable(Tags.INTERVAL_MORE)
        reachable(Tags.DATE)

        compose.onNodeWithTag(Tags.SAVE).performClick()
        compose.waitFor("saved") { graph.repository.get(id)?.repeat?.type == RepeatType.EVERY_N_DAYS }
    }

    @Test
    fun settingsAreUsableAtTheLargestText() {
        compose.showPhone(graph, fontScale = 2f)
        compose.waitForTag(Tags.OPEN_SETTINGS)
        compose.inList(Tags.OPEN_SETTINGS).performClick()
        compose.waitForTag(Tags.SETTINGS)
        for (tag in listOf(Tags.BACK, Tags.TEXT_SMALLER, Tags.CAPITALS, Tags.REUSE_NAMES, Tags.SNOOZE_LESS, Tags.SNOOZE_MORE, Tags.DEFAULT_VIBRATE, Tags.DEFAULT_SOUND, Tags.DEFAULT_RING_UNTIL_DISMISSED)) {
            reachable(tag)
        }
        // At the largest name size "larger" is the end of the range and disabled, but still on screen.
        compose.onNodeWithTag(Tags.TEXT_LARGER).performScrollTo().assertIsDisplayed()
    }
}
