package com.akvalentine.bigalarm.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import androidx.wear.compose.material3.AppScaffold
import com.akvalentine.bigalarm.appGraph
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.data.AlarmDatabase
import com.akvalentine.bigalarm.data.AlarmRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * "Reuse names": the Name screen offers the names of the stored alarms only when the setting is
 * on, the setting is off unless turned on, its switch in Settings turns it on, and a tap on an
 * offered name puts it in the draft. The app's real setting is used and put back afterwards.
 */
class NameReuseTest {

    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val english = EnglishLocaleRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val settings = context.appGraph.settings
    private val before = settings.reuseNames.value
    private val db = Room.inMemoryDatabaseBuilder(context, AlarmDatabase::class.java).build()
    private val repository = AlarmRepository(db.alarmDao())

    @After
    fun tearDown() {
        settings.setReuseNames(before)
        EditDraft.clear()
        db.close()
    }

    private fun show(content: @Composable () -> Unit) {
        // Not in InEnglish: these screens open system input through the activity's result registry.
        compose.setContent { BigAlarmTheme { AppScaffold { content() } } }
        compose.waitForIdle()
    }

    /** Scrolls the list to [text]; false if the list has no such item. */
    private fun scrollTo(text: String): Boolean = try {
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(text, ignoreCase = true))
        compose.waitForIdle()
        compose.onNode(hasText(text, ignoreCase = true)).isDisplayed()
    } catch (e: AssertionError) {
        false
    }

    private fun seedAndOpen() {
        runBlocking { repository.upsert(Alarm(name = "Water plants", hour = 8, repeat = Repeat(RepeatType.DAILY))) }
        EditDraft.start(Alarm(name = "Something new", hour = 9))
        show { NameScreen(onDone = {}, repository = repository) }
    }

    @Test
    fun withTheSettingOffNoNameIsOffered() {
        settings.setReuseNames(false)
        seedAndOpen()
        // Swiped to the list's end by hand: a scroll to a node the list does not have never returns here.
        repeat(3) {
            compose.onNode(hasScrollAction()).performTouchInput { swipeUp() }
            compose.waitForIdle()
            assertTrue("no heading", compose.onAllNodes(hasText("Reuse a name")).fetchSemanticsNodes().isEmpty())
            assertTrue("the stored name is not offered", compose.onAllNodes(hasText("Water plants", ignoreCase = true)).fetchSemanticsNodes().isEmpty())
        }
        compose.savePicture("name-reuse-off.png")
    }

    @Test
    fun withTheSettingOnAStoredNameIsOfferedAndATapUsesIt() {
        settings.setReuseNames(true)
        seedAndOpen()
        compose.savePicture("name-reuse-on.png")
        assertTrue("the stored name is offered", scrollTo("Water plants"))
        compose.onNode(hasText("Water plants", ignoreCase = true)).performClick()
        compose.waitForIdle()
        assertEquals("Water plants", EditDraft.alarm.value!!.name)
    }

    @Test
    fun theSwitchInSettingsTurnsItOnAndOff() {
        settings.setReuseNames(false)
        show { SettingsScreen({}, {}, {}, {}, {}, {}) }
        assertTrue("the switch is in Settings", scrollTo("Reuse names"))
        compose.onNode(hasText("Reuse names")).performClick()
        compose.waitForIdle()
        assertTrue("on after a tap", settings.reuseNames.value)
        compose.onNode(hasText("Reuse names")).performClick()
        compose.waitForIdle()
        assertFalse("off after another", settings.reuseNames.value)
    }
}
