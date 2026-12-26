package com.akvalentine.bigalarm.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import androidx.wear.compose.material3.AppScaffold
import com.akvalentine.bigalarm.alarm.AlarmActions
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.data.AlarmDatabase
import com.akvalentine.bigalarm.data.AlarmRepository
import com.akvalentine.bigalarm.data.Settings
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * "Every N days": the Interval screen's number can be changed (it once showed "Every 2 days" with no
 * minus or plus at all), stays within 1 to 90, reads in the singular at 1, keeps its buttons on the
 * round screen at the largest text, and the chosen number is what Save stores.
 */
class IntervalScreenTest {

    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val english = EnglishLocaleRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = Room.inMemoryDatabaseBuilder(context, AlarmDatabase::class.java).build()
    private val repository = AlarmRepository(db.alarmDao())
    private val today = LocalDate.of(2026, 12, 22)
    private val now = ZonedDateTime.of(2026, 12, 22, 10, 15, 0, 0, ZoneId.systemDefault())

    @After
    fun tearDown() {
        EditDraft.clear()
        db.close()
    }

    private fun everyNDays(n: Int) = Alarm(
        name = "Water plants",
        hour = 8,
        minute = 0,
        repeat = Repeat(RepeatType.EVERY_N_DAYS, intervalDays = n, anchorEpochDay = today.toEpochDay()),
    )

    private fun interval(): Int = EditDraft.alarm.value!!.repeat.intervalDays

    private val more get() = compose.onNode(hasContentDescription("More days") or hasText("+"))
    private val fewer get() = compose.onNode(hasContentDescription("Fewer days") or hasText("−"))

    private fun show(content: @Composable () -> Unit) {
        // As MainActivity hosts its screens: the app's theme and the Wear app scaffold (black background).
        compose.setContent { BigAlarmTheme { AppScaffold { InEnglish(content) } } }
        compose.waitForIdle()
    }

    @Test
    fun theIntervalCanBeRaisedAndLoweredFromItsScreen() {
        EditDraft.start(everyNDays(2))
        show { IntervalScreen(onAnchor = {}, onDone = {}) }
        compose.savePicture("interval.png")
        more.assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals("after +", 3, interval())
        compose.onNodeWithText("Every 3 days").assertIsDisplayed()
        fewer.assertIsDisplayed().performClick()
        fewer.performClick()
        compose.waitForIdle()
        assertEquals("after - -", 1, interval())
        compose.onNodeWithText("Every day").assertIsDisplayed()
    }

    @Test
    fun theEndsAreOneAndNinetyAndGoNoFurther() {
        EditDraft.start(everyNDays(2))
        show { IntervalScreen(onAnchor = {}, onDone = {}) }
        fewer.performClick()
        compose.waitForIdle()
        assertEquals(1, interval())
        fewer.assertIsNotEnabled()
        more.assertIsEnabled()
        fewer.performClick()
        compose.waitForIdle()
        assertEquals("not below 1", 1, interval())

        EditDraft.update { it.copy(repeat = it.repeat.copy(intervalDays = 89)) }
        compose.waitForIdle()
        more.performClick()
        compose.waitForIdle()
        assertEquals(90, interval())
        compose.onNodeWithText("Every 90 days").assertIsDisplayed()
        more.assertIsNotEnabled()
        fewer.assertIsEnabled()
        more.performClick()
        compose.waitForIdle()
        assertEquals("not above 90", 90, interval())
    }

    @Test
    fun atTheLargestTextTheButtonsStayOnTheRoundScreenAndWork() {
        EditDraft.start(everyNDays(2))
        show {
            val density = LocalDensity.current
            // The largest of the app's own name sizes and a large system font, together.
            CompositionLocalProvider(
                LocalTextScale provides Settings.TEXT_SCALES.max(),
                LocalDensity provides Density(density.density, fontScale = 2f),
            ) {
                IntervalScreen(onAnchor = {}, onDone = {})
            }
        }
        compose.savePicture("interval-largest-text.png")
        val root = compose.onRoot().getUnclippedBoundsInRoot()
        val radius = minOf(root.width, root.height).value / 2
        val cx = (root.left + root.right).value / 2
        val cy = (root.top + root.bottom).value / 2
        for (button in listOf(more, fewer)) {
            button.assertIsDisplayed()
            val b = button.getUnclippedBoundsInRoot()
            assertTrue("at least 48 dp: $b", b.width >= 48.dp && b.height >= 48.dp)
            val x = (b.left + b.right).value / 2 - cx
            val y = (b.top + b.bottom).value / 2 - cy
            assertTrue("its middle is inside the round screen: $b", x * x + y * y < radius * radius)
        }
        more.performClick()
        compose.waitForIdle()
        assertEquals(3, interval())
        fewer.performClick()
        compose.waitForIdle()
        assertEquals(2, interval())
    }

    @Test
    fun theChosenIntervalIsWhatSaveStores() {
        val system = RecordingSystemAlarms()
        val id = runBlocking { repository.upsert(everyNDays(2)) }
        EditDraft.start(runBlocking { repository.getAll() }.single())
        var editing by mutableStateOf(false)
        var done = 0
        show {
            if (!editing) {
                IntervalScreen(onAnchor = {}, onDone = { editing = true })
            } else {
                EditAlarmScreen({}, {}, {}, {}, onOnceDate = {}, onDone = { done++ }, actions = AlarmActions(repository, system, origin = { "test-origin" }) { now })
            }
        }
        repeat(5) { more.performClick() }
        compose.waitForIdle()
        assertEquals(7, interval())
        compose.runOnIdle { editing = true }
        compose.waitForIdle()
        var swipes = 0
        while (!(compose.onAllNodes(hasText("Save")).fetchSemanticsNodes().isNotEmpty() && compose.onNodeWithText("Save").isDisplayed()) && swipes < 12) {
            compose.onAllNodes(hasScrollAction()).onFirst().performTouchInput { swipeUp() }
            compose.waitForIdle()
            swipes++
        }
        compose.onNodeWithText("Save").performClick()
        compose.waitUntil(5_000) { done >= 1 }
        val stored = runBlocking { repository.getAll() }.single()
        assertEquals(id, stored.id)
        assertEquals("stored interval", 7, stored.repeat.intervalDays)
        assertEquals(RepeatType.EVERY_N_DAYS, stored.repeat.type)
    }
}
