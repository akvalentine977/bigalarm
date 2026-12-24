package com.akvalentine.bigalarm.ui

import android.content.Intent
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.AlarmBackup
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.Base64

/**
 * The adb route: JSON handed to the launcher activity in an extra opens the same confirmation
 * screen as Import in Settings. The extra can come from any app, so: nothing is written until
 * Import is tapped on screen; the extra is used once (recreating the activity or starting it
 * again does not prompt again); and a payload that is too large or malformed is refused with a
 * message. Runs the real [MainActivity] over the app's own database and scheduler.
 */
class ImportExtraTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    @get:Rule
    val english = EnglishLocaleRule()

    private val h = BackupTestHarness(compose)

    private val two = listOf(
        Alarm(name = "Extra test one", hour = 6, minute = 40, repeat = Repeat(RepeatType.DAILY), createdAt = 1_700_000_000_011),
        Alarm(name = "Extra test two", hour = 6, minute = 50, repeat = Repeat(RepeatType.WEEKLY, daysMask = Repeat.WEEKEND), createdAt = 1_700_000_000_012),
    )
    private val json = AlarmBackup.encode(two, exportedAt = 1L)
    private val base64 = Base64.getEncoder().encodeToString(json.toByteArray(Charsets.UTF_8))

    @Before
    fun setUp() = h.setUp()

    @After
    fun tearDown() = h.cleanUp()

    private fun withExtra(name: String, value: String): Intent = h.mainIntent().putExtra(name, value)

    @Test
    fun aBase64ExtraOpensTheConfirmationAndNothingIsWrittenUntilImportIsTapped() {
        val before = h.rows()
        h.launch(withExtra(ImportOffers.EXTRA_JSON_BASE64, base64))
        h.waitForTag(IMPORT_SCREEN_TAG)
        h.waitForText("To add: 2")
        Thread.sleep(2_000)
        assertEquals("rows while the confirmation is open", before, h.rows())

        h.scrollToAndClick("Import")
        h.waitForText("Added 2")
        h.waitForPromptClosed()
        h.waitForList()
        val added = h.addedRows()
        assertEquals("added", two, added.map { it.copy(id = 0) })
        assertTrue("registered", added.all { h.registered(it.id) })
    }

    @Test
    fun aJsonExtraDeliveredToTheRunningActivityOpensTheConfirmationAndCancelWritesNothing() {
        val before = h.rows()
        h.launch()
        h.waitForList()
        h.assertNoPrompt("plain launch")
        // singleTask: a second start, as `adb shell am start` makes it, reaches the running
        // activity through onNewIntent.
        h.deliver(withExtra(ImportOffers.EXTRA_JSON, json))
        h.waitForTag(IMPORT_SCREEN_TAG)
        h.waitForText("To add: 2")
        h.scrollToAndClick("Cancel")
        h.waitForPromptClosed()
        h.waitForList()
        assertEquals("rows after Cancel", before, h.rows())
    }

    @Test
    fun recreatingOrStartingTheActivityAgainDoesNotPromptAgain() {
        val scenario = h.launch(withExtra(ImportOffers.EXTRA_JSON_BASE64, base64))
        h.waitForTag(IMPORT_SCREEN_TAG)
        h.scrollToAndClick("Import")
        h.waitForText("Added 2")
        h.waitForPromptClosed()
        h.waitForList()
        val afterImport = h.rows()
        scenario.onActivity { activity ->
            assertFalse("the extra was consumed", activity.intent.hasExtra(ImportOffers.EXTRA_JSON_BASE64))
        }

        // A rotation or any configuration change: the activity is recreated from its saved state.
        scenario.recreate()
        h.waitForList()
        h.assertNoPrompt("after recreate")
        // Started again from the launcher, without an extra.
        h.deliver(h.mainIntent())
        h.assertNoPrompt("after a plain start")
        assertEquals("nothing written twice", afterImport, h.rows())

        // Cancelled prompts are not re-opened either.
        h.deliver(withExtra(ImportOffers.EXTRA_JSON, AlarmBackup.encode(listOf(two[0].copy(name = "Extra test three")), 1L)))
        h.waitForTag(IMPORT_SCREEN_TAG)
        h.scrollToAndClick("Cancel")
        h.waitForPromptClosed()
        h.waitForList()
        scenario.recreate()
        h.waitForList()
        h.assertNoPrompt("after recreate following Cancel")
        assertEquals("rows", afterImport, h.rows())
    }

    @Test
    fun anOversizedExtraIsRefused() {
        val before = h.rows()
        val big = " ".repeat(ImportOffers.MAX_EXTRA_CHARS + 1 - json.length) + json
        h.launch(withExtra(ImportOffers.EXTRA_JSON, big))
        h.waitForTag(IMPORT_SCREEN_TAG)
        h.waitForText("too large", substring = true)
        assertFalse("no Import button", h.exists(hasText("Import")))
        assertEquals("rows", before, h.rows())
    }

    @Test
    fun malformedExtrasAreRefused() {
        val before = h.rows()
        h.launch(withExtra(ImportOffers.EXTRA_JSON_BASE64, "%%% not base64 %%%"))
        h.waitForTag(IMPORT_SCREEN_TAG)
        h.waitForText("not valid base64", substring = true)
        h.scrollToAndClick("Back")
        h.waitForPromptClosed()
        h.waitForList()

        h.deliver(withExtra(ImportOffers.EXTRA_JSON, "{\"format\": \"bigalarm-alarms\", \"version\": 1"))
        h.waitForTag(IMPORT_SCREEN_TAG)
        h.waitForText("This is not a Big Alarm backup", substring = true)
        assertFalse("no Import button", h.exists(hasText("Import")))
        assertEquals("rows", before, h.rows())
    }
}
