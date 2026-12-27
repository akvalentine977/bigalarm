package com.akvalentine.bigalarm.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.compose.ui.semantics.getOrNull
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.ScreenScaffold
import com.akvalentine.bigalarm.alarm.AlarmActions
import com.akvalentine.bigalarm.alarm.LinkReport
import com.akvalentine.bigalarm.alarm.NodeReport
import com.akvalentine.bigalarm.alarm.Services
import com.akvalentine.bigalarm.appGraph
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.LinkState
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.core.ServicesState
import com.akvalentine.bigalarm.data.AlarmDatabase
import com.akvalentine.bigalarm.data.AlarmRepository
import com.akvalentine.bigalarm.data.Settings
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * The sync's screens on the watch (plan milestone 5, part B), every state at the normal text size
 * and at the largest (the system font at 2x): Settings' switch, state and Confirm / Not now; the
 * details screen; the one word per alarm in the list, after the time and repeat, never beside the
 * name. Pictures go to the run's additional test output. Also the real Settings screen: the switch
 * is off on a fresh install, turns on (the state then comes from Play services on this emulator)
 * and off again.
 */
class SyncScreensTest {

    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val english = EnglishLocaleRule()

    private val zone = ZoneId.systemDefault()
    private val now = ZonedDateTime.of(2026, 12, 26, 15, 0, 0, 0, zone).toInstant().toEpochMilli()
    private val candidate = "cccccccc-3333-4333-8333-333333333333"

    private val states = listOf(
        "off" to LinkState.Off,
        "looking" to LinkState.Looking,
        "connected" to LinkState.Connected,
        "not-in-range" to LinkState.NotInRange(3, now - 2 * 60 * 60_000L),
        "confirm" to LinkState.NeedsConfirm(candidate),
        "services-missing" to LinkState.ServicesProblem(ServicesState.MISSING),
        "services-old" to LinkState.ServicesProblem(ServicesState.TOO_OLD),
        "other-app" to LinkState.OtherAppMissing,
    )

    private var view by mutableStateOf(SyncView(false, LinkState.Off, LinkReport(), now))
    private var notNow by mutableStateOf(false)
    private val toggles = mutableListOf<Boolean>()
    private val confirmed = mutableListOf<String>()
    private var details = 0

    private fun showSettings(fontScale: Float) {
        compose.setContent {
            InEnglish {
                BigAlarmTheme {
                    AppScaffold {
                        val density = LocalDensity.current
                        CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                            val listState = rememberTransformingLazyColumnState()
                            ScreenScaffold(scrollState = listState) { padding ->
                                TransformingLazyColumn(state = listState, contentPadding = padding) {
                                    syncItems(
                                        view, is24h = true, notNow = notNow, onToggle = { toggles += it }, onConfirm = { confirmed += it },
                                        onNotNow = { notNow = true }, onDetails = { details++ },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun notCutOff(tag: String) {
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(results)
        assertFalse("$tag is cut off", results.single().hasVisualOverflow)
    }

    /** Scrolls to [tag]; it is on screen, at least 48 dp each way, its middle inside the round screen. */
    private fun reachable(tag: String) {
        compose.onNode(hasScrollAction()).performScrollToNode(hasTestTag(tag))
        val node = compose.onNodeWithTag(tag).assertIsDisplayed()
        val root = compose.onRoot().getUnclippedBoundsInRoot()
        val radius = minOf(root.width, root.height).value / 2
        val b = node.getUnclippedBoundsInRoot()
        assertTrue("$tag at least 48 dp: $b", b.width >= 47.5.dp && b.height >= 47.5.dp)
        val x = (b.left + b.right).value / 2 - (root.left + root.right).value / 2
        val y = (b.top + b.bottom).value / 2 - (root.top + root.bottom).value / 2
        assertTrue("$tag's middle is inside the round screen: $b", x * x + y * y < radius * radius)
    }

    private fun everyState(fontScale: Float, suffix: String) {
        showSettings(fontScale)
        for ((name, state) in states) {
            notNow = false
            view = SyncView(state != LinkState.Off, state, LinkReport(), now)
            compose.waitForIdle()
            compose.onNodeWithTag(SYNC_STATE_TAG).assertTextEquals(syncTitle(view, true, zone))
            notCutOff(SYNC_STATE_TAG)
            compose.savePicture("watch-sync-$name-$suffix.png")
            reachable(SYNC_SWITCH_TAG)
            reachable(SYNC_DETAILS_TAG)
            val confirmShown = compose.onAllNodesWithTag(SYNC_CONFIRM_TAG).fetchSemanticsNodes().isNotEmpty()
            assertEquals("Confirm and Not now only for a newcomer ($name)", state is LinkState.NeedsConfirm, confirmShown)
        }
    }

    @Test
    fun everyStateAtTheNormalTextSize() {
        everyState(1f, "normal")
        assertEquals("Looking for the phone", syncTitle(SyncView(true, LinkState.Looking, LinkReport(), now), true, zone))
        assertEquals("Phone not in range. 3 changes waiting. Last contact 13:00", syncTitle(SyncView(true, LinkState.NotInRange(3, now - 2 * 60 * 60_000L), LinkReport(), now), true, zone))
    }

    @Test
    fun everyStateAtTheLargestTextSize() {
        everyState(2f, "largest")
    }

    @Test
    fun confirmAndNotNowDoWhatTheySay() {
        showSettings(2f)
        view = SyncView(true, LinkState.NeedsConfirm(candidate), LinkReport(), now)
        compose.waitForIdle()
        reachable(SYNC_CONFIRM_TAG)
        compose.onNodeWithTag(SYNC_CONFIRM_TAG).performClick()
        assertEquals(listOf(candidate), confirmed)
        reachable(SYNC_NOT_NOW_TAG)
        compose.onNodeWithTag(SYNC_NOT_NOW_TAG).performClick()
        compose.waitForIdle()
        assertTrue("Not now hides the buttons", compose.onAllNodesWithTag(SYNC_CONFIRM_TAG).fetchSemanticsNodes().isEmpty())
        reachable(SYNC_SWITCH_TAG)
        compose.onNodeWithTag(SYNC_SWITCH_TAG).performClick()
        assertEquals(listOf(false), toggles)
        reachable(SYNC_DETAILS_TAG)
        compose.onNodeWithTag(SYNC_DETAILS_TAG).performClick()
        assertEquals(1, details)
    }

    private val report = LinkReport(
        enabled = true,
        services = Services(ServicesState.OK, 252_635_000L),
        nodes = listOf(NodeReport("4f2a9c1e77d0", "Phone", nearby = true, capable = true), NodeReport("91bb03aa5e6f", "Other", nearby = false, capable = false)),
        target = "4f2a9c1e77d0",
        lastSentAt = now - 60_000L, lastSentBytes = 412, lastReceivedAt = now - 30_000L, lastReceivedBytes = 233,
        lastError = "Not sent (233 bytes): no nearby node with the capability", lastErrorAt = now - 3 * 60 * 60_000L,
        lastContact = now - 30_000L, waiting = 1,
    )

    private fun details(fontScale: Float, suffix: String) {
        compose.setContent {
            InEnglish {
                BigAlarmTheme {
                    AppScaffold {
                        val density = LocalDensity.current
                        CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                            SyncDetailsContent(SyncView(true, LinkState.Connected, report, now), "12345678-aaaa-4bbb-8ccc-dddddddddddd", true, zone)
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.savePicture("watch-sync-details-top-$suffix.png")
        for ((label, value) in listOf(
            "This watch" to "12345678",
            "Node 4f2a9c1e" to "Phone; nearby: yes; Big Alarm sync: yes",
            "Node 91bb03aa" to "Other; nearby: no; Big Alarm sync: no",
            "Play services" to "252635000, OK",
            "Last sent" to "14:59, 412 bytes",
            "Changes waiting" to "1",
        )) {
            compose.onNode(hasScrollAction()).performScrollToNode(hasTestTag("sync-line-$label"))
            compose.onNodeWithTag("sync-line-$label").assertTextEquals(value)
            notCutOff("sync-line-$label")
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasTestTag("sync-line-Last error"))
        compose.savePicture("watch-sync-details-bottom-$suffix.png")
    }

    @Test
    fun theDetailsScreenAtTheNormalTextSize() = details(1f, "normal")

    @Test
    fun theDetailsScreenAtTheLargestTextSize() = details(2f, "largest")

    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun eachAlarmShowsOneWordAfterItsTimeNeverBesideItsName() {
        val db = Room.inMemoryDatabaseBuilder(context, AlarmDatabase::class.java).build()
        try {
            val repository = AlarmRepository(db.alarmDao())
            val words = listOf("on both", "waiting", "local", "problem", "paused")
            val ids = words.mapIndexed { i, _ ->
                runBlocking { repository.upsert(Alarm(name = "Alarm number ${i + 1}", hour = 6, minute = i, repeat = Repeat(RepeatType.DAILY))) }
            }
            var scale by mutableStateOf(1f)
            var shown by mutableStateOf(ids.zip(words).toMap())
            compose.setContent {
                InEnglish {
                    BigAlarmTheme {
                        AppScaffold {
                            val density = LocalDensity.current
                            CompositionLocalProvider(LocalDensity provides Density(density.density, scale)) {
                                AlarmListScreen(
                                    onAdd = {}, onEdit = {}, onEditDate = {}, onSettings = {},
                                    repository = repository,
                                    actions = AlarmActions(repository, RecordingSystemAlarms(), origin = { "test-origin" }),
                                    syncWords = shown,
                                )
                            }
                        }
                    }
                }
            }
            compose.waitUntil(5_000) { compose.onAllNodesWithTag(ROW_SUBTITLE_TAG, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            compose.savePicture("watch-sync-list-normal.png")
            fun subtitle(i: Int) = compose.onAllNodesWithTag(ROW_SUBTITLE_TAG, useUnmergedTree = true)[i].fetchSemanticsNode()
                .config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString()
            assertTrue(subtitle(0), subtitle(0).endsWith("· Every day · on both"))
            compose.onAllNodesWithTag(ROW_NAME_TAG, useUnmergedTree = true)[0].assertTextEquals("ALARM NUMBER 1")
            // Every word, in the first row, at the largest text.
            scale = 2f
            for (word in words) {
                shown = mapOf(ids[0] to word)
                compose.waitForIdle()
                assertTrue(subtitle(0), subtitle(0).endsWith("· Every day · $word"))
                val layouts = mutableListOf<TextLayoutResult>()
                compose.onAllNodesWithTag(ROW_SUBTITLE_TAG, useUnmergedTree = true)[0].fetchSemanticsNode()
                    .config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
                assertFalse("the row's second line is cut off", layouts.single().hasVisualOverflow)
                compose.onAllNodesWithTag(ROW_NAME_TAG, useUnmergedTree = true)[0].assertTextEquals("ALARM NUMBER 1")
            }
            shown = ids.zip(words).toMap()
            compose.waitForIdle()
            compose.savePicture("watch-sync-list-largest.png")
            assertTrue(words.all { it.length <= 7 })
        } finally {
            db.close()
        }
    }

    @Test
    fun theRealSwitchIsOffOnAFreshInstallAndTurnsOnAndOff() {
        val graph = context.appGraph
        assertFalse("off on a fresh install", graph.settings.syncEnabled.value)
        // Not in InEnglish: Settings asks for the microphone through the activity's result registry.
        compose.setContent { BigAlarmTheme { AppScaffold { SettingsScreen({}, {}, {}, {}, {}, {}) } } }
        compose.waitForIdle()
        reachable(SYNC_SWITCH_TAG)
        compose.onNodeWithTag(SYNC_STATE_TAG).assertTextEquals("Off. The alarms on this watch stay on this watch.")
        try {
            compose.onNodeWithTag(SYNC_SWITCH_TAG).performClick()
            compose.waitUntil(5_000) { graph.settings.syncEnabled.value }
            // From Play services on this emulator: no phone is paired, so none is found.
            compose.waitUntil(10_000) {
                compose.onAllNodesWithTag(SYNC_STATE_TAG).fetchSemanticsNodes().any { node ->
                    node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.Text)?.joinToString() != "Off. The alarms on this watch stay on this watch."
                }
            }
            Thread.sleep(2_000)
            val shown = compose.onNodeWithTag(SYNC_STATE_TAG).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString()
            android.util.Log.i("SyncScreensTest", "Real Play services on this emulator: $shown")
            assertTrue(shown, shown != "Connected to the phone directly")
            compose.savePicture("watch-sync-real-on.png")
            compose.onNodeWithTag(SYNC_SWITCH_TAG).performClick()
            compose.waitUntil(5_000) { !graph.settings.syncEnabled.value }
        } finally {
            graph.link.turn(false)
        }
    }
}
