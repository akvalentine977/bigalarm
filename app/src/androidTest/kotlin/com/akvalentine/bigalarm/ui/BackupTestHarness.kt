package com.akvalentine.bigalarm.ui

import android.Manifest
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.view.WindowManager
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.akvalentine.bigalarm.appGraph
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AlarmBackup
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.data.AlarmBackupFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.io.File
import java.time.LocalDate

/**
 * Shared set-up for the tests that drive the real [MainActivity] over the app's own database,
 * scheduler and export file: grants the notification permission (so its request does not cover
 * the screen), remembers which rows and which export file were there before, and in [cleanUp]
 * deletes every row a test added (which also cancels its system alarm) and puts the file back as
 * it was.
 *
 * Passing the instrumentation argument `bigalarmKeepBackupTestAlarms=true` leaves the rows and the
 * export file in place instead; that is only for trying the adb route by hand afterwards.
 */
class BackupTestHarness(private val compose: ComposeTestRule) {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    val graph = context.appGraph
    val backupFile: File = File(context.getExternalFilesDir(null)!!, AlarmBackupFile.FILE_NAME)

    private var savedBackup: ByteArray? = null
    private var idsBefore: Set<Long> = emptySet()
    private val scenarios = mutableListOf<ActivityScenario<MainActivity>>()

    private val keep: Boolean =
        InstrumentationRegistry.getArguments().getString("bigalarmKeepBackupTestAlarms") == "true"

    fun setUp() {
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        // A dimmed or sleeping screen pauses the activity, and a paused one cannot be closed cleanly.
        instrumentation.uiAutomation.executeShellCommand("input keyevent KEYCODE_WAKEUP").close()
        PendingImport.clearAll()
        savedBackup = backupFile.takeIf { it.exists() }?.readBytes()
        backupFile.delete()
        idsBefore = rows().map { it.id }.toSet()
    }

    fun cleanUp() {
        scenarios.forEach { it.close() }
        PendingImport.clearAll()
        if (keep) return
        runBlocking { rows().filter { it.id !in idsBefore }.forEach { graph.actions.delete(it.id) } }
        backupFile.delete()
        savedBackup?.let { backupFile.writeBytes(it) }
    }

    fun rows(): List<Alarm> = runBlocking { graph.repository.getAll() }

    /** Rows this test added, without ids, in the table's order. */
    fun addedRows(): List<Alarm> = rows().filter { it.id !in idsBefore }

    /** Six alarms of every kind, stored through the repository and registered as the app does. */
    fun seedSix(): List<Alarm> {
        val year = LocalDate.now().year + 1
        val six = listOf(
            Alarm(name = "Backup test walk", hour = 6, minute = 10, repeat = Repeat(RepeatType.DAILY), createdAt = 1_700_000_000_001),
            Alarm(
                name = "Backup test \"meds\" \\ am",
                hour = 7,
                minute = 20,
                repeat = Repeat(RepeatType.WEEKLY, daysMask = Repeat.MON_TO_FRI),
                vibrate = false,
                sound = true,
                snoozeMinutes = 4,
                createdAt = 1_700_000_000_002,
            ),
            Alarm(
                name = "Backup test water",
                hour = 9,
                minute = 5,
                repeat = Repeat(RepeatType.EVERY_N_DAYS, intervalDays = 3, anchorEpochDay = LocalDate.now().minusDays(1).toEpochDay()),
                ringUntilDismissed = true,
                createdAt = 1_700_000_000_003,
            ),
            Alarm(
                name = "Backup test flight \u2708",
                hour = 5,
                minute = 45,
                repeat = Repeat(RepeatType.ONCE, anchorEpochDay = LocalDate.of(year, 3, 1).toEpochDay()),
                createdAt = 1_700_000_000_004,
            ),
            Alarm(name = "Backup test nap", hour = 13, minute = 30, repeat = Repeat(RepeatType.ONCE), createdAt = 1_700_000_000_005),
            Alarm(name = "Backup test off", hour = 22, minute = 0, enabled = false, repeat = Repeat(RepeatType.DAILY), createdAt = 1_700_000_000_006),
        )
        runBlocking {
            six.forEach { graph.repository.upsert(it) }
            graph.scheduler.rescheduleAll()
        }
        return six
    }

    /** Writes [alarms] as the export file, the way Export does. */
    fun writeBackup(alarms: List<Alarm>) {
        graph.backupFile.write(AlarmBackup.encode(alarms, exportedAt = System.currentTimeMillis()))
    }

    fun launch(intent: Intent? = null): ActivityScenario<MainActivity> {
        // Always an explicit intent: after launch(Class) (a launcher-style intent) and a second
        // start from outside, ActivityScenario could not close the activity, although the system
        // showed one MainActivity, resumed, in one task.
        val scenario = ActivityScenario.launch<MainActivity>(intent ?: mainIntent())
        scenarios += scenario
        scenario.onActivity { it.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        return scenario
    }

    fun mainIntent(): Intent = Intent(context, MainActivity::class.java)

    /** Starts [intent] in a new task from outside the activity, the way `adb shell am start` does. */
    fun deliver(intent: Intent) {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun exists(matcher: SemanticsMatcher): Boolean =
        compose.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    fun waitForText(text: String, substring: Boolean = false) {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty() }
    }

    fun waitForTag(tag: String) {
        compose.waitUntil(10_000) { compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    }

    /** Waits until the confirmation screen has gone, back to the screen that opened it. */
    fun waitForPromptClosed() {
        compose.waitUntil(10_000) { !tagShown(IMPORT_SCREEN_TAG) }
    }

    /** Waits until the alarm list is showing: a row's switch, or its header (it may be scrolled). */
    fun waitForList() {
        compose.waitUntil(10_000) {
            tagShown(ROW_SWITCH_TAG) || compose.onAllNodesWithText("Alarms").fetchSemanticsNodes().isNotEmpty()
        }
    }

    fun tagShown(tag: String): Boolean = compose.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    /** Swipes the list up, as the user does, until a node with [text] is on screen; then taps it. */
    fun scrollToAndClick(text: String) {
        scrollTo(text)
        compose.onAllNodes(hasText(text)).onFirst().performClick()
        compose.waitForIdle()
    }

    fun scrollTo(text: String) {
        val matcher = hasText(text)
        var swipes = 0
        while (!(compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() && compose.onAllNodes(matcher).onFirst().isDisplayed()) && swipes < 20) {
            compose.onAllNodes(hasScrollAction()).onFirst().performTouchInput { swipeUp() }
            compose.waitForIdle()
            swipes++
        }
        assertTrue("\"$text\" reached by scrolling", compose.onAllNodes(matcher).onFirst().isDisplayed())
    }

    /** From the alarm list to Settings, then to the row [row] there, and tap it. */
    fun openSettingsRow(row: String) {
        scrollToAndClick("Settings")
        waitForText("Text size")
        scrollToAndClick(row)
    }

    /** Waits a moment and asserts the confirmation screen did not open. */
    fun assertNoPrompt(what: String) {
        Thread.sleep(1_500)
        compose.waitForIdle()
        assertEquals("$what: confirmation screen shown", false, tagShown(IMPORT_SCREEN_TAG))
    }

    /**
     * Whether the fire PendingIntent of the attempt alarm [alarmId] is recorded as registered for
     * exists, built from literals only: since part B of milestone 3 a registration's identity is
     * its attempt's key as data URI (`bigalarm://ring/<uuid>/<generation>/<instant>/<round>`,
     * request code 0), and a cancelled one's PendingIntent is cancelled with it.
     */
    fun registered(alarmId: Long): Boolean {
        val uuid = runBlocking { graph.repository.getStored(alarmId) }?.identity?.uuid ?: return false
        val key = runBlocking { graph.repository.registrations() }[uuid]?.key ?: return false
        return PendingIntent.getBroadcast(
            context,
            0,
            Intent("com.akvalentine.bigalarm.action.FIRE")
                .setComponent(ComponentName(context.packageName, "com.akvalentine.bigalarm.alarm.AlarmReceiver"))
                .setData(Uri.parse("bigalarm://ring/$uuid/${key.root.generation}/${key.root.nominalAt}/${key.round}")),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE,
        ) != null
    }

    /** Saves the screen as [fileName] where the test runner collects extra output, if it gave a place. */
    fun savePicture(fileName: String) {
        val dir = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
        compose.waitForIdle()
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir).mkdirs()
        File(dir, fileName).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
