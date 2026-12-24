package com.akvalentine.bigalarm.phone

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import org.junit.Rule
import org.junit.Test

/** The placeholder launches and says that the phone app is not built yet. */
class PlaceholderScreenTest {

    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun launchesAndSaysThePhoneAppIsNotBuiltYet() {
        compose.onNodeWithText("The phone app is not built yet", substring = true).assertIsDisplayed()
    }
}
