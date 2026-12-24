package com.akvalentine.bigalarm.ui

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import androidx.wear.compose.material3.AppScaffold
import com.akvalentine.bigalarm.alarm.AlarmActions
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.data.AlarmDatabase
import com.akvalentine.bigalarm.data.AlarmRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * The layout of a row in the alarm list: the name has the whole first line, and the on/off switch
 * sits below it, in the line with the time. Also checks that the switch still switches and that a
 * tap on the name opens the alarm and does not toggle it. Runs against an in-memory database and a
 * [SystemAlarms] that registers nothing. When the test runner passes `additionalTestOutputDir`
 * (the Android Gradle plugin does), a picture of the list is saved there as `alarm-list.png`.
 */
class AlarmListRowTest {

    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val english = EnglishLocaleRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = Room.inMemoryDatabaseBuilder(context, AlarmDatabase::class.java).build()
    private val repository = AlarmRepository(db.alarmDao())
    private val now = ZonedDateTime.of(2026, 12, 22, 10, 15, 0, 0, ZoneId.systemDefault())
    private val system = RecordingSystemAlarms()
    private val opened = mutableListOf<Long>()

    @After
    fun closeDatabase() {
        db.close()
    }

    private fun show() {
        compose.setContent {
            InEnglish {
                BigAlarmTheme {
                    AppScaffold {
                        AlarmListScreen(
                            onAdd = {},
                            onEdit = { opened += it },
                            onEditDate = {},
                            onSettings = {},
                            repository = repository,
                            actions = AlarmActions(repository, system, origin = { "test-origin" }) { now },
                        )
                    }
                }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag(ROW_SWITCH_TAG).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun nameHasTheWholeFirstLineAndTheSwitchSitsBelowIt() {
        runBlocking {
            // The list is in time order: short names earliest, so the saved picture shows whole rows, one on and one off.
            repository.upsert(Alarm(name = "Walk", hour = 6, minute = 0, repeat = Repeat(RepeatType.DAILY)))
            repository.upsert(Alarm(name = "Dentist", hour = 6, minute = 30, enabled = false, repeat = Repeat(RepeatType.DAILY)))
            repository.upsert(Alarm(name = "Take the long morning medicine", hour = 7, minute = 25, repeat = Repeat(RepeatType.DAILY)))
        }
        show()

        val name = compose.onAllNodesWithTag(ROW_NAME_TAG, useUnmergedTree = true).onFirst().getUnclippedBoundsInRoot()
        val switch = compose.onAllNodesWithTag(ROW_SWITCH_TAG).onFirst().getUnclippedBoundsInRoot()
        // The switch is wholly below the name, so it takes nothing from the name's line.
        assertTrue("switch top ${switch.top} should be at or below name bottom ${name.bottom}", switch.top >= name.bottom - 1.dp)
        // The name runs to the row's right side: its right edge reaches past the middle of the switch.
        val switchMiddle = (switch.left + switch.right) / 2
        assertTrue("name right edge ${name.right} should pass the switch's middle $switchMiddle", name.right > switchMiddle)
        // The switch keeps a touch area of the size Wear OS asks for.
        val touchWidth = switch.right - switch.left
        val touchHeight = switch.bottom - switch.top
        assertTrue("switch touch area $touchWidth x $touchHeight, expected at least 48 dp each way", touchWidth >= 48.dp && touchHeight >= 48.dp)

        savePicture("alarm-list.png")
    }

    @Test
    fun switchStillSwitchesAndATapOnTheNameOpensTheAlarm() {
        val id = runBlocking { repository.upsert(Alarm(name = "Walk", hour = 18, minute = 0, repeat = Repeat(RepeatType.DAILY))) }
        show()

        compose.onAllNodesWithTag(ROW_SWITCH_TAG).onFirst().assertIsOn()
        compose.onAllNodesWithTag(ROW_SWITCH_TAG).onFirst().performClick()
        compose.waitUntil(5_000) { !runBlocking { repository.get(id)!!.enabled } }
        compose.onAllNodesWithTag(ROW_SWITCH_TAG).onFirst().assertIsOff()
        assertEquals("opened by the switch tap", emptyList<Long>(), opened)

        compose.onAllNodesWithTag(ROW_NAME_TAG, useUnmergedTree = true).onFirst().performClick()
        compose.waitForIdle()
        assertEquals("opened by the name tap", listOf(id), opened)
        assertEquals("still off after the name tap", false, runBlocking { repository.get(id)!!.enabled })
    }

    /** Saves the screen as [fileName] where the test runner collects extra output, if it gave a place. */
    private fun savePicture(fileName: String) {
        val dir = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
        compose.waitForIdle()
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir).mkdirs()
        File(dir, fileName).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
