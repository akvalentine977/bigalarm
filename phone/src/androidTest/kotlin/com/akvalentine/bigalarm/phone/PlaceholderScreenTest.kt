package com.akvalentine.bigalarm.phone

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.akvalentine.bigalarm.phone.ui.Tags
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain

/**
 * The app as the launcher starts it shows the list, the line saying whether alarms ring here and
 * the way to the status screen. (Part A showed a banner that it did not ring.)
 * This file held the placeholder's test; it keeps its name because the builder's copy of `phone/`
 * keeps every file ever sent to it, so a removed file would still be compiled there.
 */
class PlaceholderScreenTest {

    private val compose = createAndroidComposeRule<MainActivity>()

    /** An in-memory graph is in place before the rule starts the activity, and removed after. */
    private val graph = object : ExternalResource() {
        private var installed: PhoneGraph? = null

        override fun before() {
            instrumentation.uiAutomation.grantRuntimePermission(targetContext.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
            installed = testGraph().also { (targetContext.applicationContext as PhoneApp).replaceGraph(it) }
        }

        override fun after() {
            (targetContext.applicationContext as PhoneApp).replaceGraph(null)
            installed?.database?.close()
        }
    }

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(graph).around(compose)

    @Test
    fun launchesAndSaysWhetherAlarmsRingHere() {
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag(Tags.STATUS_SUMMARY)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(Tags.STATUS_SUMMARY).assertIsDisplayed()
        compose.onNodeWithTag(Tags.OPEN_STATUS).assertIsDisplayed()
        compose.onNodeWithTag(Tags.ADD).assertIsDisplayed()
    }
}
