package com.akvalentine.bigalarm.phone

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.akvalentine.bigalarm.alarm.LinkNode
import com.akvalentine.bigalarm.alarm.LinkReport
import com.akvalentine.bigalarm.alarm.NodeReport
import com.akvalentine.bigalarm.alarm.Services
import com.akvalentine.bigalarm.core.Alarm
import com.akvalentine.bigalarm.core.Hello
import com.akvalentine.bigalarm.core.LinkState
import com.akvalentine.bigalarm.core.Rank
import com.akvalentine.bigalarm.core.Receipt
import com.akvalentine.bigalarm.core.ReceiptOutcome
import com.akvalentine.bigalarm.core.Repeat
import com.akvalentine.bigalarm.core.RepeatType
import com.akvalentine.bigalarm.core.Revision
import com.akvalentine.bigalarm.core.ScheduleReport
import com.akvalentine.bigalarm.core.ServicesState
import com.akvalentine.bigalarm.core.SyncCodec
import com.akvalentine.bigalarm.core.SyncMessage
import com.akvalentine.bigalarm.core.SyncRecord
import com.akvalentine.bigalarm.phone.logic.AlarmDraft
import com.akvalentine.bigalarm.phone.logic.NewAlarmDefaults
import com.akvalentine.bigalarm.phone.logic.SaveOutcome
import com.akvalentine.bigalarm.phone.ui.PhoneTheme
import com.akvalentine.bigalarm.phone.ui.SyncDetailsScreen
import com.akvalentine.bigalarm.phone.ui.SyncSection
import com.akvalentine.bigalarm.phone.ui.SyncView
import com.akvalentine.bigalarm.phone.ui.Tags
import com.akvalentine.bigalarm.phone.ui.Texts
import com.akvalentine.bigalarm.phone.ui.syncTitle
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.ZoneId
import java.util.UUID

/**
 * The sync's screens on the phone (plan milestone 5, part B), every state at the normal text size
 * and at the largest (the system font at 2x): Settings' switch, state and Confirm / Not now; the
 * details screen; each alarm's sync status in the list; the state on the status screen. The list
 * and status checks run the app's own graph with Play services replaced by a node in memory and
 * a made-up watch that answers through the sync: "On both" appears only after its receipt. Also
 * the real Play services of this emulator (no Wear OS app, no watch): turning sync on finds no
 * watch. Pictures go to the run's additional test output.
 */
class SyncScreensTest {

    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val english = EnglishLocaleRule()

    private val zone = ZoneId.systemDefault()
    private val now = fixedNow().toInstant().toEpochMilli()
    private val candidate = "cccccccc-3333-4333-8333-333333333333"
    private val watch = "dddddddd-4444-4444-8444-444444444444"
    private val graphs = mutableListOf<PhoneGraph>()

    @After
    fun close() {
        graphs.forEach { it.link.turn(false); it.database.close() }
    }

    private val states = listOf(
        "off" to LinkState.Off,
        "looking" to LinkState.Looking,
        "connected" to LinkState.Connected,
        "not-in-range" to LinkState.NotInRange(3, now - 2 * 60 * 60_000L),
        "confirm" to LinkState.NeedsConfirm(candidate),
        "services-missing" to LinkState.ServicesProblem(ServicesState.MISSING),
        "services-old" to LinkState.ServicesProblem(ServicesState.TOO_OLD),
        "no-wear-link" to LinkState.ServicesProblem(ServicesState.NO_WEAR_LINK),
        "other-app" to LinkState.OtherAppMissing,
    )

    private var view by mutableStateOf(SyncView(false, LinkState.Off, LinkReport(), 0L))
    private var notNow by mutableStateOf(false)

    private fun notCutOff(tag: String) {
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(results)
        val r = results.single()
        val last = r.lineCount - 1
        assertTrue(
            "$tag is cut off: lines=${r.lineCount} end=${r.getLineEnd(last, true)}/${r.layoutInput.text.length} " +
                "ow=${r.didOverflowWidth} oh=${r.didOverflowHeight} size=${r.size} content=${r.multiParagraph.width}x${r.multiParagraph.height} " +
                "constraints=${r.layoutInput.constraints}",
            !r.hasVisualOverflow,
        )
    }

    private fun bigEnough(tag: String) {
        val node = compose.onNodeWithTag(tag).performScrollTo().assertIsDisplayed()
        val size = node.fetchSemanticsNode().size
        with(compose.density) { assertTrue("$tag at least 48 dp", size.width.toDp() >= 47.5.dp && size.height.toDp() >= 47.5.dp) }
    }

    private fun everyState(fontScale: Float, suffix: String) {
        val confirmed = mutableListOf<String>()
        val toggles = mutableListOf<Boolean>()
        var details = 0
        val graph = testGraph().also { graphs += it }
        compose.setContent {
            InEnglish {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                    PhoneTheme(graph.settings, false) {
                        Scaffold(containerColor = Color.Black) { padding ->
                            Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp)) {
                                SyncSection(view, false, notNow, { toggles += it }, { confirmed += it }, { notNow = true }, { details++ })
                            }
                        }
                    }
                }
            }
        }
        for ((name, state) in states) {
            notNow = false
            view = SyncView(state != LinkState.Off, state, LinkReport(), now)
            compose.waitForIdle()
            compose.onNodeWithTag(Tags.SYNC_STATE).assertTextEquals(syncTitle(view, false, zone))
            notCutOff(Tags.SYNC_STATE)
            bigEnough(Tags.SYNC_SWITCH)
            bigEnough(Tags.SYNC_DETAILS)
            compose.savePicture("phone-sync-$name-$suffix.png")
            val confirmShown = compose.onAllNodesWithTag(Tags.SYNC_CONFIRM).fetchSemanticsNodes().isNotEmpty()
            assertEquals("Confirm only for a newcomer ($name)", state is LinkState.NeedsConfirm, confirmShown)
            if (state is LinkState.NeedsConfirm) {
                bigEnough(Tags.SYNC_CONFIRM)
                bigEnough(Tags.SYNC_NOT_NOW)
                compose.onNodeWithTag(Tags.SYNC_CONFIRM).performClick()
                assertEquals(listOf(candidate), confirmed.takeLast(1))
                compose.onNodeWithTag(Tags.SYNC_NOT_NOW).performClick()
                compose.waitForIdle()
                assertTrue(compose.onAllNodesWithTag(Tags.SYNC_CONFIRM).fetchSemanticsNodes().isEmpty())
            }
        }
        compose.onNodeWithTag(Tags.SYNC_SWITCH).performScrollTo().performClick()
        compose.onNodeWithTag(Tags.SYNC_DETAILS).performScrollTo().performClick()
        assertEquals(1, toggles.size)
        assertEquals(1, details)
    }

    @Test
    fun everyStateAtTheNormalTextSize() {
        everyState(1f, "normal")
        assertEquals("Watch not in range. 3 changes waiting. Last contact 8:15 AM", syncTitle(SyncView(true, LinkState.NotInRange(3, now - 2 * 60 * 60_000L), LinkReport(), now), false, zone))
    }

    @Test
    fun everyStateAtTheLargestTextSize() = everyState(2f, "largest")

    private fun details(fontScale: Float, suffix: String) {
        val report = LinkReport(
            enabled = true,
            services = Services(ServicesState.OK, 252_635_000L),
            nodes = listOf(NodeReport("4f2a9c1e77d0", "Watch", nearby = true, capable = true)),
            target = "4f2a9c1e77d0",
            lastSentAt = now - 60_000L, lastSentBytes = 412, lastReceivedAt = now - 30_000L, lastReceivedBytes = 233,
            lastError = null, lastContact = now - 30_000L, waiting = 0,
        )
        val graph = testGraph().also { graphs += it }
        compose.setContent {
            InEnglish {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                    PhoneTheme(graph.settings, false) {
                        SyncDetailsScreen(SyncView(true, LinkState.Connected, report, now), "12345678-aaaa-4bbb-8ccc-dddddddddddd", false, {}, zone)
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.savePicture("phone-sync-details-$suffix.png")
        for ((label, value) in listOf(
            "This phone" to "12345678",
            "Node 4f2a9c1e" to "Watch; nearby: yes; Big Alarm sync: yes",
            "Sending to" to "4f2a9c1e",
            "Last sent" to "10:14 AM, 412 bytes",
            "Last received" to "10:14 AM, 233 bytes",
            "Changes waiting" to "0",
            "Last error" to "none",
        )) {
            compose.onNodeWithTag(Tags.SYNC_LINE + label).performScrollTo().assertTextEquals(value)
            notCutOff(Tags.SYNC_LINE + label)
        }
        compose.savePicture("phone-sync-details-bottom-$suffix.png")
    }

    @Test
    fun theDetailsScreenAtTheNormalTextSize() = details(1f, "normal")

    @Test
    fun theDetailsScreenAtTheLargestTextSize() = details(2f, "largest")

    // ---- The app's own screens over its own graph, with a made-up watch answering through the sync ----

    private fun seed(graph: PhoneGraph, name: String, hour: Int): Long = runBlocking {
        val draft = AlarmDraft.new(fixedNow(), NewAlarmDefaults(true, false, false)).update { Alarm(name = name, hour = hour, minute = 0, repeat = Repeat(RepeatType.DAILY)) }
        (graph.writes.save(draft) as SaveOutcome.Saved).id
    }

    private fun text(tag: String): String =
        compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString()

    private fun receiveFromWatch(graph: PhoneGraph, record: SyncRecord, to: String = graph.origin.id(), from: String = watch) = runBlocking {
        graph.sync.receive(SyncCodec.encode(SyncMessage(from, to, record)))
    }

    /** A phone graph whose watch is one nearby node in memory, met, with three alarms in each status. */
    private fun metGraph(): Triple<PhoneGraph, FakeWearApi, List<Long>> {
        val wear = FakeWearApi(listOf(LinkNode("node-watch-1", "Watch", nearby = true)))
        val graph = testGraph(wear = wear).also { graphs += it }
        // The sync line of each row is part of the extra information.
        graph.settings.setExtraInfo(true)
        val ids = listOf(seed(graph, "On both alarm", 6), seed(graph, "Refused alarm", 7), seed(graph, "Waiting alarm", 8))
        assertFalse("off by default", graph.settings.syncEnabled.value)
        graph.link.turn(true)
        compose.waitUntil(5_000) { graph.settings.syncEnabled.value }
        runBlocking { graph.link.refresh() }
        compose.waitUntil(5_000) { wear.sent.isNotEmpty() }
        receiveFromWatch(graph, SyncRecord.Greeting(Hello(UUID.randomUUID().toString(), 1, 1, 0, emptyList())), to = "")
        val stored = runBlocking { graph.repository.getAllStored() }.associateBy { it.alarm.id }
        fun receipt(id: Long, schedule: ScheduleReport) {
            val identity = stored.getValue(id).identity
            val rev = Revision(identity.revision, identity.origin)
            receiveFromWatch(graph, SyncRecord.Ack(Receipt.ForDefinition(identity.uuid, rev, ReceiptOutcome.APPLIED, Rank(false, rev), schedule)))
        }
        receipt(ids[0], ScheduleReport(ScheduleReport.State.SCHEDULED, now + 60 * 60_000L))
        receipt(ids[1], ScheduleReport(ScheduleReport.State.DENIED, reason = "exact alarms not allowed on the watch"))
        return Triple(graph, wear, ids)
    }

    private fun theListAndStatus(fontScale: Float, suffix: String) {
        val (graph, _, ids) = metGraph()
        compose.showPhone(graph, fontScale = fontScale)
        compose.waitUntil(5_000) { runCatching { text(Tags.ROW_SYNC + ids[0]).startsWith("On both") }.getOrDefault(false) }
        assertEquals("On both (as of 10:15 AM)", text(Tags.ROW_SYNC + ids[0]))
        compose.savePicture("phone-sync-list-$suffix.png")
        // Lower rows are composed only once scrolled to (at the largest text they are off screen).
        compose.inList(Tags.ROW + ids[1])
        compose.waitUntil(5_000) { runCatching { text(Tags.ROW_SYNC + ids[1]).isNotEmpty() }.getOrDefault(false) }
        assertEquals("The watch could not schedule it: exact alarms not allowed on the watch", text(Tags.ROW_SYNC + ids[1]))
        notCutOff(Tags.ROW_SYNC + ids[1])
        compose.inList(Tags.ROW + ids[2])
        compose.waitUntil(5_000) { runCatching { text(Tags.ROW_SYNC + ids[2]).isNotEmpty() }.getOrDefault(false) }
        assertEquals("Waiting for the watch", text(Tags.ROW_SYNC + ids[2]))
        compose.savePicture("phone-sync-list-end-$suffix.png")
        compose.inList(Tags.OPEN_STATUS).performClick()
        compose.waitForTag(Tags.STATUS)
        compose.waitUntil(5_000) { runCatching { text(Tags.STATUS_SYNC) == "Connected to the watch directly" }.getOrDefault(false) }
        compose.onNodeWithTag(Tags.STATUS_SYNC).performScrollTo()
        notCutOff(Tags.STATUS_SYNC)
        compose.savePicture("phone-sync-status-$suffix.png")

        // Another watch says hello in this one's place: sync stops until the owner confirms it.
        val newcomer = "ffffffff-6666-4666-8666-666666666666"
        receiveFromWatch(graph, SyncRecord.Greeting(Hello(UUID.randomUUID().toString(), 1, 1, 0, emptyList())), to = "", from = newcomer)
        compose.waitUntil(5_000) { runCatching { text(Tags.STATUS_SYNC) == "A new watch needs confirming" }.getOrDefault(false) }
        compose.onNodeWithTag(Tags.BACK).performScrollTo().performClick()
        compose.waitUntil(5_000) { runCatching { text(Tags.ROW_SYNC + ids[0]) == "Paused: a new watch needs confirming" }.getOrDefault(false) }
        compose.savePicture("phone-sync-list-paused-$suffix.png")
        compose.inList(Tags.OPEN_SETTINGS).performClick()
        compose.waitForTag(Tags.SETTINGS)
        compose.onNodeWithTag(Tags.SYNC_CONFIRM).performScrollTo()
        compose.savePicture("phone-sync-settings-confirm-$suffix.png")
        compose.onNodeWithTag(Tags.SYNC_CONFIRM).performClick()
        compose.waitUntil(5_000) { runBlocking { graph.sync.summary().candidate == null && graph.sync.summary().phase != com.akvalentine.bigalarm.core.PeerPhase.STOPPED } }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag(Tags.SYNC_CONFIRM).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag(Tags.SYNC_DETAILS).performScrollTo().performClick()
        compose.waitForTag(Tags.SYNC_DETAILS_SCREEN)
        compose.waitUntil(5_000) { runCatching { text(Tags.SYNC_LINE + "Node node-wat") == "Watch; nearby: yes; Big Alarm sync: yes" }.getOrDefault(false) }
        compose.savePicture("phone-sync-details-live-$suffix.png")
    }

    @Test
    fun theListAndTheStatusScreenAtTheNormalTextSize() = theListAndStatus(1f, "normal")

    @Test
    fun theListAndTheStatusScreenAtTheLargestTextSize() = theListAndStatus(2f, "largest")

    @Test
    fun offByDefaultTheListAndSettingsAreAsBefore() {
        val graph = testGraph(wear = FakeWearApi()).also { graphs += it }
        val id = seed(graph, "Plain alarm", 6)
        compose.showPhone(graph)
        compose.waitForTag(Tags.ROW + id)
        Thread.sleep(1_500)
        assertTrue("no sync line while off", compose.onAllNodesWithTag(Tags.ROW_SYNC + id, useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        compose.inList(Tags.OPEN_SETTINGS).performClick()
        compose.waitForTag(Tags.SETTINGS)
        compose.onNodeWithTag(Tags.SYNC_STATE).performScrollTo().assertTextEquals(Texts.SYNC_OFF)
        compose.savePicture("phone-sync-settings-off.png")
    }

    @Test
    fun withThisEmulatorsPlayServicesNoWatchIsFound() {
        val graph = testGraph().also { graphs += it }
        compose.showPhone(graph)
        compose.inList(Tags.OPEN_SETTINGS).performClick()
        compose.waitForTag(Tags.SETTINGS)
        compose.onNodeWithTag(Tags.SYNC_SWITCH).performScrollTo().performClick()
        compose.waitUntil(5_000) { graph.settings.syncEnabled.value }
        compose.waitUntil(15_000) { runCatching { text(Tags.SYNC_STATE) != Texts.SYNC_OFF }.getOrDefault(false) }
        Thread.sleep(2_000)
        val shown = text(Tags.SYNC_STATE)
        android.util.Log.i("SyncScreensTest", "Real Play services on this emulator: $shown")
        assertNotEquals("Connected to the watch directly", shown)
        assertTrue(shown, shown in setOf("No Wear OS link on this device", "Looking for the watch", "Google Play services too old", "Google Play services missing"))
        compose.onNodeWithTag(Tags.SYNC_STATE).performScrollTo()
        compose.savePicture("phone-sync-real-play-services.png")
    }
}
