package com.akvalentine.bigalarm.ui

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import com.akvalentine.bigalarm.core.AlarmBackup
import com.akvalentine.bigalarm.core.ImportRule
import com.akvalentine.bigalarm.data.AlarmBackupFile
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * Export and import from Settings, through the real [MainActivity], database, scheduler and
 * export file: Export writes a file that decodes to the stored alarms; Import offers exactly the
 * alarms that are missing and writes only on the Import tap, after which the restored alarm is
 * registered with AlarmManager; Cancel, a missing file and a corrupt file write nothing. Pictures
 * of the Settings rows, the export result and the confirmation screen are saved where the test
 * runner collects extra output.
 */
class BackupFlowTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    @get:Rule
    val english = EnglishLocaleRule()

    private val h = BackupTestHarness(compose)

    @Before
    fun setUp() = h.setUp()

    @After
    fun tearDown() = h.cleanUp()

    @Test
    fun exportFromSettingsWritesAFileThatDecodesToTheStoredAlarms() {
        h.seedSix()
        h.launch()
        h.waitForText("Alarms")
        h.scrollToAndClick("Settings")
        h.waitForText("Text size")
        h.scrollTo("Import alarms")
        h.savePicture("settings-backup-rows.png")
        h.scrollToAndClick("Export alarms")

        h.waitForTag(EXPORT_SCREEN_TAG)
        val stored = h.rows()
        h.waitForText("Saved ${stored.size} alarms")
        assertTrue("the file's name is shown", h.exists(hasText(AlarmBackupFile.FILE_NAME, substring = true)))
        h.savePicture("export-result.png")

        assertTrue("file written", h.backupFile.exists())
        val decoded = AlarmBackup.decode(h.backupFile.readText())
        assertTrue("file decodes, was $decoded", decoded is AlarmBackup.Decoded.Ok)
        assertEquals("the file holds the stored alarms", stored.map { it.copy(id = 0) }, (decoded as AlarmBackup.Decoded.Ok).alarms)
        assertEquals("rows unchanged by the export", stored, h.rows())
    }

    @Test
    fun importFromSettingsOffersOnlyTheDeletedAlarmAndImportRestoresAndRegistersIt() {
        val six = h.seedSix()
        h.writeBackup(h.rows())
        val water = h.rows().single { it.name == "Backup test water" }
        kotlinx.coroutines.runBlocking { h.graph.actions.delete(water.id) }
        val before = h.rows()

        h.launch()
        h.waitForText("Alarms")
        h.openSettingsRow("Import alarms")
        h.waitForTag(IMPORT_SCREEN_TAG)
        h.waitForText("To add: 1")
        assertTrue("backup count", h.exists(hasText("In the backup: ${before.size + 1}")))
        assertTrue("present count", h.exists(hasText("Already on the watch: ${before.size}")))
        val names = compose.onAllNodesWithTag(IMPORT_NAME_TAG, useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals("names listed", 1, names.size)
        assertTrue("the name listed is the deleted alarm's", h.exists(hasTestTag(IMPORT_NAME_TAG) and hasText(h.graph.settings.displayName(water))))
        h.savePicture("import-confirm.png")
        assertEquals("nothing written before Import is tapped", before, h.rows())

        h.scrollToAndClick("Import")
        h.waitForText("Added 1")
        h.waitForPromptClosed()
        h.waitForList()
        val restored = h.rows().filter { r -> before.none { it.id == r.id } }
        assertEquals("one row added", 1, restored.size)
        assertTrue("it is the deleted alarm", ImportRule.equivalent(water, restored.single()))
        assertEquals("with its fields and createdAt", water.copy(id = 0), restored.single().copy(id = 0))
        // A new id, never used before, so its fire PendingIntent can only exist if it was registered.
        assertTrue("registered with AlarmManager", h.registered(restored.single().id))
        assertEquals("the other rows untouched", before, h.rows().filter { r -> before.any { it.id == r.id } })
        assertEquals("six seeded", 6, six.size)
    }

    @Test
    fun cancelOnTheConfirmationWritesNothing() {
        h.seedSix()
        h.writeBackup(h.rows())
        val walk = h.rows().single { it.name == "Backup test walk" }
        kotlinx.coroutines.runBlocking { h.graph.actions.delete(walk.id) }
        val before = h.rows()

        h.launch()
        h.waitForText("Alarms")
        h.openSettingsRow("Import alarms")
        h.waitForText("To add: 1")
        h.scrollToAndClick("Cancel")
        h.waitForPromptClosed()
        assertTrue("back in Settings", h.exists(hasText("Import alarms")))
        assertEquals("rows after Cancel", before, h.rows())
    }

    @Test
    fun aMissingFileShowsAMessageAndWritesNothing() {
        h.seedSix()
        val before = h.rows()
        h.launch()
        h.waitForText("Alarms")
        h.openSettingsRow("Import alarms")
        h.waitForTag(IMPORT_SCREEN_TAG)
        h.waitForText("No backup file found", substring = true)
        assertFalse("no Import button", h.exists(hasText("Import")))
        assertEquals("rows", before, h.rows())
        assertFalse("no file created", h.backupFile.exists())
    }

    @Test
    fun aCorruptFileShowsAMessageAndWritesNothing() {
        h.seedSix()
        h.writeBackup(h.rows())
        h.backupFile.writeText(h.backupFile.readText().replace("\"minute\": 10", "\"minute\": 99"))
        kotlinx.coroutines.runBlocking { h.addedRows().forEach { h.graph.actions.delete(it.id) } }
        val before = h.rows()
        h.launch()
        h.waitForText("Alarms")
        h.openSettingsRow("Import alarms")
        h.waitForTag(IMPORT_SCREEN_TAG)
        h.waitForText("The backup is damaged", substring = true)
        assertTrue("says which field", h.exists(hasText("minute", substring = true)))
        assertFalse("no Import button", h.exists(hasText("Import")))
        assertEquals("rows", before, h.rows())

        h.backupFile.writeText("{ this is not json")
        h.scrollToAndClick("Back")
        h.waitForPromptClosed()
        h.scrollToAndClick("Import alarms")
        h.waitForText("This is not a Big Alarm backup", substring = true)
        assertEquals("rows", before, h.rows())
    }
}
