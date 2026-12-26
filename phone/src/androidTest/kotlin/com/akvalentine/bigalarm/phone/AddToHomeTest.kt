package com.akvalentine.bigalarm.phone

import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.akvalentine.bigalarm.phone.ui.PhoneTheme
import com.akvalentine.bigalarm.phone.ui.SettingsScreen
import com.akvalentine.bigalarm.phone.ui.Tags
import com.akvalentine.bigalarm.phone.ui.Texts
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/**
 * The settings' "Add to home screen" button makes one request per tap and says what the home
 * screen answered. The request itself (the system's confirmation) is not driven here.
 */
class AddToHomeTest {

    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val english = EnglishLocaleRule()

    private val graph = testGraph(settingsName = "add-to-home-settings")

    @After
    fun close() {
        graph.database.close()
    }

    private fun show(answer: Boolean): () -> Int {
        var asked = 0
        compose.setContent {
            InEnglish { PhoneTheme(graph.settings, false) { SettingsScreen(graph.settings, onBack = { }, addToHome = { asked++; answer }) } }
        }
        return { asked }
    }

    @Test
    fun theButtonAsksOnceAndSaysTheHomeScreenTookIt() {
        val asked = show(answer = true)
        compose.onNodeWithTag(Tags.ADD_TO_HOME_RESULT).assertDoesNotExist()
        compose.onNodeWithTag(Tags.ADD_TO_HOME).performScrollTo().assertHasClickAction().performClick()
        assertEquals(1, asked())
        compose.onNodeWithTag(Tags.ADD_TO_HOME_RESULT).performScrollTo().assertTextEquals(Texts.ADD_TO_HOME_ASKED)
    }

    @Test
    fun aHomeScreenThatCannotIsSaidSoWithTheWayToDoItByHand() {
        val asked = show(answer = false)
        compose.onNodeWithTag(Tags.ADD_TO_HOME).performScrollTo().performClick()
        assertEquals(1, asked())
        compose.onNodeWithTag(Tags.ADD_TO_HOME_RESULT).performScrollTo().assertTextEquals(Texts.ADD_TO_HOME_REFUSED)
    }
}
