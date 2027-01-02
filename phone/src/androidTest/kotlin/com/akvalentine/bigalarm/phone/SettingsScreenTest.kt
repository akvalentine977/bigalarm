package com.akvalentine.bigalarm.phone

import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
import org.junit.Rule
import org.junit.Test

/** The phone's own settings change what the list, a new alarm and a ring do, and are kept. */
class SettingsScreenTest {

    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val english = EnglishLocaleRule()

    private val graph = testGraph(settingsName = "settings-test-settings")

    @After
    fun close() {
        graph.database.close()
    }

    @Test
    fun settingsChangeTheNamesTheSnoozeAndNewAlarms() {
        val id = runBlocking {
            val draft = AlarmDraft.new(fixedNow(), NewAlarmDefaults(true, false, false))
                .update { Alarm(name = "Morning walk", hour = 7, repeat = Repeat(RepeatType.DAILY)) }
            (graph.writes.save(draft) as SaveOutcome.Saved).id
        }
        compose.showPhone(graph)
        compose.waitForTag(Tags.ROW + id)
        compose.onNodeWithTag(Tags.ROW_NAME + id, useUnmergedTree = true).assertTextEquals("MORNING WALK")

        compose.inList(Tags.OPEN_SETTINGS).performClick()
        compose.waitForTag(Tags.SETTINGS)
        compose.savePicture("07-settings.png")

        compose.onNodeWithTag(Tags.TEXT_LARGER).performScrollTo().performClick()
        compose.onNodeWithTag(Tags.TEXT_SIZE_VALUE).assertTextEquals("1.75x")
        compose.onNodeWithTag(Tags.CAPITALS).performScrollTo().performClick()
        assertEquals("off unless turned on", false, graph.settings.reuseNames.value)
        compose.onNodeWithTag(Tags.REUSE_NAMES).performScrollTo().performClick()
        assertEquals("off unless turned on", false, graph.settings.extraInfo.value)
        compose.onNodeWithTag(Tags.EXTRA_INFO).performScrollTo().performClick()
        compose.onNodeWithTag(Tags.SNOOZE_MORE).performScrollTo().performClick()
        compose.onNodeWithTag(Tags.SNOOZE_VALUE).assertTextEquals("11 min")
        compose.onNodeWithTag(Tags.DEFAULT_SOUND).performScrollTo().performClick()
        compose.onNodeWithTag(Tags.DEFAULT_RING_UNTIL_DISMISSED).performScrollTo().performClick()

        assertEquals(1.75f, graph.settings.textScale.value)
        assertEquals(false, graph.settings.uppercaseNames.value)
        assertEquals(11, graph.settings.snoozeMinutes.value)
        // Kept: a second reader of the same settings file sees them.
        val again = PhoneSettings(targetContext, "settings-test-settings")
        assertEquals(1.75f, again.textScale.value)
        assertEquals(false, again.uppercaseNames.value)
        assertEquals(true, again.reuseNames.value)
        assertEquals(true, again.extraInfo.value)
        assertEquals(11, again.snoozeMinutes.value)
        assertEquals(true, again.defaultSound.value)

        compose.onNodeWithTag(Tags.BACK).performScrollTo().performClick()
        compose.waitForTag(Tags.ROW + id)
        compose.onNodeWithTag(Tags.ROW_NAME + id, useUnmergedTree = true).assertTextEquals("Morning walk")

        // A new alarm starts with the new defaults, and shows the new snooze default.
        compose.onNodeWithTag(Tags.ADD).performClick()
        compose.waitForTag(Tags.SOUND)
        compose.onNodeWithTag(Tags.SOUND).performScrollTo().assertIsOn()
        compose.onNodeWithTag(Tags.RING_UNTIL_DISMISSED).performScrollTo().assertIsOn()
        compose.onNodeWithTag(Tags.VIBRATE).performScrollTo().assertIsOn()
        compose.onNodeWithTag(Tags.SNOOZE).performScrollTo().assertTextEquals("Snooze length: App default (11 min)")
    }

    @Test
    fun howLongARingLastsIsSetHereAndKept() {
        compose.showPhone(graph)
        compose.waitForTag(Tags.OPEN_SETTINGS)
        compose.inList(Tags.OPEN_SETTINGS).performClick()
        compose.waitForTag(Tags.SETTINGS)
        compose.onNodeWithTag(Tags.AUTO_SILENCE_VALUE).performScrollTo().assertTextEquals("5 min")
        compose.onNodeWithTag(Tags.AUTO_SILENCE_MORE).performScrollTo().performClick()
        compose.onNodeWithTag(Tags.AUTO_SILENCE_VALUE).assertTextEquals("6 min")
        assertEquals(6, graph.settings.autoSilenceMinutes.value)
        assertEquals(6, PhoneSettings(targetContext, "settings-test-settings").autoSilenceMinutes.value)
        compose.onNodeWithTag(Tags.ALARM_SOUND, useUnmergedTree = true).performScrollTo().assertTextEquals(Texts.ALARM_SOUND)
    }
}
