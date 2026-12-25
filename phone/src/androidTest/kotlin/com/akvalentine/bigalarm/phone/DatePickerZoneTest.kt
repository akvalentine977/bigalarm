package com.akvalentine.bigalarm.phone

import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import com.akvalentine.bigalarm.phone.logic.RepeatChoice
import com.akvalentine.bigalarm.phone.ui.Tags
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * The day tapped in the Material date picker is the day stored, with the phone's zone west of UTC
 * (America/Denver, where midnight UTC is still the day before) and east of it (Pacific/Auckland,
 * where it is already the day after), and the picker shows the stored day selected again.
 */
abstract class DatePickerZoneTest(private val zone: String) {

    private val compose = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(TimeZoneRule(zone)).around(EnglishLocaleRule()).around(compose)

    private fun dayMatcher(date: String) =
        (hasText(date, substring = true) or hasContentDescription(date, substring = true)) and hasClickAction()

    @Test
    fun theDayTappedIsTheDayStoredAndShownAgain() {
        val graph = testGraph(clock = { ZonedDateTime.of(2026, 12, 22, 10, 15, 0, 0, ZoneId.of(zone)) })
        try {
            compose.showPhone(graph)
            compose.waitForTag(Tags.ADD)
            compose.onNodeWithTag(Tags.ADD).performClick()
            compose.waitForTag(Tags.NAME_FIELD)
            compose.onNodeWithTag(Tags.NAME_FIELD).performTextReplacement("Library books")
            compose.onNodeWithTag(Tags.REPEAT + RepeatChoice.ONCE_ON_DATE.name).performScrollTo().performClick()
            compose.waitForNode(dayMatcher("December 30, 2026"))
            compose.onNode(dayMatcher("December 30, 2026")).performClick()
            compose.onNodeWithTag(Tags.DIALOG_CONFIRM).performClick()
            compose.waitUntil(5_000) { compose.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithTag(Tags.DATE).performScrollTo().assertTextContains("Wed 30 Dec 2026", substring = true)

            compose.onNodeWithTag(Tags.SAVE).performClick()
            compose.waitFor("stored") { graph.repository.getAll().size == 1 }
            val stored = runBlocking { graph.repository.getAll().single() }
            assertEquals("in $zone", LocalDate.of(2026, 12, 30), LocalDate.ofEpochDay(stored.repeat.anchorEpochDay!!))

            // Reopened, the picker shows the stored day selected.
            compose.waitForTag(Tags.ROW + stored.id)
            compose.inList(Tags.ROW + stored.id)
            compose.onNodeWithTag(Tags.ROW_NAME + stored.id, useUnmergedTree = true).performClick()
            compose.waitForTag(Tags.DATE)
            compose.onNodeWithTag(Tags.DATE).performScrollTo().assertTextContains("Wed 30 Dec 2026", substring = true).performClick()
            compose.waitForNode(dayMatcher("December 30, 2026"))
            compose.onNode(dayMatcher("December 30, 2026")).assertIsSelected()
        } finally {
            graph.database.close()
        }
    }
}

class DatePickerWestOfUtcTest : DatePickerZoneTest("America/Denver")

class DatePickerEastOfUtcTest : DatePickerZoneTest("Pacific/Auckland")
