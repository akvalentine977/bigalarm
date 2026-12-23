package com.akvalentine.bigalarm.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate

/**
 * Plan Phase 1, D1: the Wear one-off date picker must let a past draft date stay selectable so the
 * user can move month-first and then change the year, instead of the picker coercing the draft to
 * today and blocking the past month. Driven through semantics/accessibility actions on an injected
 * December-2026 clock, never screen coordinates.
 *
 * The Wear [androidx.wear.compose.material3.DatePicker] confirms through a single button whose
 * content description is the localized "Confirm" (resource
 * `wear_m3c_picker_confirm_button_content_description`) once the wheels have been driven; "Next"
 * (`wear_m3c_picker_next_button_content_description`) is only the pre-interaction state. Wheel
 * labels come from `wear_m3c_date_picker_content_description` = "%1$s, %2$d" ("Day, 10",
 * "Year, 2026"); the month wheel is labelled with the month name. Option indices are value-1, with
 * the year using the stable 1900-based offset (year - 1900). [OnceDateScreen] writes the confirmed
 * date back into [EditDraft] from its `onDatePicked`, so the test reads the draft to observe it.
 * Those labels are English, so the screen runs [InEnglish] under [EnglishLocaleRule] whatever the
 * device language, and the global [EditDraft] is cleared after each test.
 */
class OnceDatePickerTest {

    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val english = EnglishLocaleRule()

    // Injected clock: the plan's "December 2026". A Jan 2026 draft is therefore in the past.
    private val clock = LocalDate.of(2026, 12, 22)
    private val draftDate = LocalDate.of(2026, 1, 10)

    @Before
    fun seedDraft() {
        EditDraft.start(
            Alarm(
                id = 0,
                name = "Dentist",
                hour = 8,
                minute = 0,
                repeat = Repeat(RepeatType.ONCE, anchorEpochDay = draftDate.toEpochDay()),
            ),
        )
    }

    @After
    fun clearDraft() {
        EditDraft.clear()
    }

    // ---- D1: month first works; the past draft is not coerced, and the year can then be changed ----

    @Test
    fun d1PastDraftStaysSelectableMonthFirstThenYearChange() {
        compose.setContent { InEnglish { OnceDateScreen(onDone = {}, today = clock) } }
        compose.waitForIdle()

        // Month first: the January draft must still be what the picker shows — not coerced to
        // December (today). This is the exact interaction the original picker fails.
        compose.onNodeWithContentDescription("January").assertIsDisplayed()
        // The day of the draft is preserved too (the coercion also clobbered it to today's day).
        compose.onNodeWithContentDescription("Day, 10").assertIsDisplayed()

        // Drive all three wheels to the target date (Jan 10 2027). Scrolling every wheel is the
        // canonical confirm flow; each index is value-1 (year uses the 1900-based offset).
        compose.onNodeWithContentDescription("Day, 10").performScrollToIndex(10 - 1)
        compose.onNodeWithContentDescription("January").performScrollToIndex(1 - 1)
        compose.onNodeWithContentDescription("Year, 2026").performScrollToIndex(2027 - 1900)
        compose.waitForIdle()

        // Drive the picker's single action button until the date is confirmed. The button reads
        // "Next" while fewer than all pickers are selected and becomes "Confirm" (which fires
        // onDatePicked) once the last picker is reached, so click whichever is present.
        val target = LocalDate.of(2027, 1, 10)
        var guard = 0
        while (guard < 6) {
            compose.waitForIdle()
            if (EditDraft.alarm.value?.repeat?.anchorEpochDay?.let(LocalDate::ofEpochDay) == target) break
            val confirm = compose.onAllNodesWithContentDescription("Confirm")
            val next = compose.onAllNodesWithContentDescription("Next")
            when {
                confirm.fetchSemanticsNodes().isNotEmpty() -> confirm.onFirst().performClick()
                next.fetchSemanticsNodes().isNotEmpty() -> next.onFirst().performClick()
                else -> break
            }
            guard++
        }
        compose.waitForIdle()

        // OnceDateScreen.onDatePicked wrote the confirmed future date back into the draft.
        val picked = EditDraft.alarm.value?.repeat?.anchorEpochDay?.let(LocalDate::ofEpochDay)
        assertTrue("draft should hold the confirmed date, got $picked", picked != null)
        assertEquals(LocalDate.of(2027, 1, 10), picked)
    }

    // ---- D1 (cont.): returning from the picker keeps January 2026 in the draft, unmodified ----

    @Test
    fun d1ReturningFromPickerKeepsJanuaryInDraft() {
        compose.setContent { InEnglish { OnceDateScreen(onDone = {}, today = clock) } }
        compose.waitForIdle()

        // The draft still holds the past January date; opening the picker did not rewrite it.
        val draft = EditDraft.alarm.value
        assertTrue("draft must survive opening the picker", draft != null)
        assertEquals(draftDate, draft!!.repeat.anchorEpochDay?.let(LocalDate::ofEpochDay))

        // Reopening the picker shows the same January date, unmodified (no coercion to today).
        compose.onNodeWithContentDescription("January").assertIsDisplayed()
        assertEquals(draftDate, EditDraft.alarm.value!!.repeat.anchorEpochDay?.let(LocalDate::ofEpochDay))
    }
}
