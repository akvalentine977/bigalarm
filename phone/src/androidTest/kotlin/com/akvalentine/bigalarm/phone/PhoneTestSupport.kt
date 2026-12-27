package com.akvalentine.bigalarm.phone

import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.akvalentine.bigalarm.core.AttemptKey
import com.akvalentine.bigalarm.data.AlarmDatabase
import com.akvalentine.bigalarm.phone.logic.SystemAlarmClock
import com.akvalentine.bigalarm.phone.logic.SystemSnapshot
import com.akvalentine.bigalarm.phone.ui.PhoneAppContent
import com.akvalentine.bigalarm.phone.ui.PhoneTheme
import com.akvalentine.bigalarm.phone.ui.SystemActions
import com.akvalentine.bigalarm.phone.ui.Tags
import kotlinx.coroutines.runBlocking
import org.junit.rules.ExternalResource
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import java.util.TimeZone

val instrumentation get() = InstrumentationRegistry.getInstrumentation()
val targetContext get() = instrumentation.targetContext

/** The fixed "now" most tests run at: Tuesday 22 December 2026, 10:15, in the device's zone. */
fun fixedNow(zone: ZoneId = ZoneId.systemDefault()): ZonedDateTime = ZonedDateTime.of(2026, 12, 22, 10, 15, 0, 0, zone)

/**
 * A graph over an in-memory database and settings of the test's own (cleared first), with a fixed
 * clock: nothing the phone app itself stored on the device is read or changed. Registrations go to
 * [alarmClock], by default one kept in memory ([MemoryAlarmClock]), so screen tests register
 * nothing with the emulator's AlarmManager; null is the real one. The system's permission state is
 * [system] (everything granted by default), not the emulator's.
 */
fun testGraph(
    clock: () -> ZonedDateTime = { fixedNow() },
    settingsName: String = "settings-test",
    alarmClock: SystemAlarmClock? = MemoryAlarmClock(),
    system: () -> SystemSnapshot = { SystemSnapshot.ALL_GRANTED },
    /** Play services' Wearable side; null is the real one (on the emulator: no watch, no Wear OS app). */
    wear: com.akvalentine.bigalarm.alarm.WearApi? = null,
): PhoneGraph {
    targetContext.deleteSharedPreferences(settingsName)
    val db = Room.inMemoryDatabaseBuilder(targetContext, AlarmDatabase::class.java).build()
    return PhoneGraph(targetContext, clock, db, PhoneSettings(targetContext, settingsName), alarmClock, system, wear)
}

/** Play services' Wearable side in memory: [capable] nodes, and what was [sent] to them. */
class FakeWearApi(@Volatile var capable: List<com.akvalentine.bigalarm.alarm.LinkNode> = emptyList()) : com.akvalentine.bigalarm.alarm.WearApi {
    val sent = java.util.concurrent.CopyOnWriteArrayList<ByteArray>()
    val advertised = java.util.concurrent.CopyOnWriteArrayList<Boolean>()

    override fun services() = com.akvalentine.bigalarm.alarm.Services(com.akvalentine.bigalarm.core.ServicesState.OK, 252_635_000L)
    override suspend fun capableNodes() = capable
    override suspend fun connectedNodes() = capable
    override suspend fun send(nodeId: String, path: String, data: ByteArray) {
        if (capable.none { it.id == nodeId && it.nearby }) throw java.io.IOException("TARGET_NODE_NOT_CONNECTED")
        sent += data
    }
    override suspend fun advertise(on: Boolean) {
        advertised += on
    }
}

/** The system's alarm clock kept in memory: registrations by key; [allowed] is canScheduleExactAlarms. */
class MemoryAlarmClock : SystemAlarmClock {
    @Volatile var allowed = true
    val registered = java.util.concurrent.ConcurrentHashMap<AttemptKey, Long>()

    override fun canScheduleExact(): Boolean = allowed

    override fun setAlarmClock(alarmId: Long, key: AttemptKey, atMillis: Long) {
        registered[key] = atMillis
    }

    override fun cancel(key: AttemptKey) {
        registered.remove(key)
    }
}

/** The whole phone app, as the activity shows it, in US English and at [fontScale]. */
fun ComposeContentTestRule.showPhone(graph: PhoneGraph, is24h: Boolean = false, fontScale: Float? = null, actions: SystemActions = SystemActions.None) {
    setContent { PhoneUnderTest(graph, is24h, fontScale, actions) }
}

@Composable
fun PhoneUnderTest(graph: PhoneGraph, is24h: Boolean = false, fontScale: Float? = null, actions: SystemActions = SystemActions.None) {
    InEnglish {
        val density = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale ?: density.fontScale)) {
            PhoneTheme(graph.settings, is24h) { PhoneAppContent(graph, actions) }
        }
    }
}

/** Runs [content] with US English resources and configuration, so words and dates match. */
@Composable
fun InEnglish(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val config = Configuration(LocalConfiguration.current).apply { setLocale(Locale.US) }
    CompositionLocalProvider(
        LocalContext provides context.createConfigurationContext(config),
        LocalConfiguration provides config,
        content = content,
    )
}

/** Sets the JVM default locale to US English for one test and restores it afterwards. */
class EnglishLocaleRule : ExternalResource() {
    private var saved: Locale? = null

    override fun before() {
        saved = Locale.getDefault()
        Locale.setDefault(Locale.US)
    }

    override fun after() {
        saved?.let(Locale::setDefault)
    }
}

/** Sets the device's default time zone (of this process) for one test and restores it afterwards. */
class TimeZoneRule(private val zone: String) : ExternalResource() {
    private var saved: TimeZone? = null

    override fun before() {
        saved = TimeZone.getDefault()
        TimeZone.setDefault(TimeZone.getTimeZone(zone))
    }

    override fun after() {
        saved?.let(TimeZone::setDefault)
    }
}

/** Scrolls the alarm list until the node tagged [tag] is composed and on screen. */
fun ComposeTestRule.inList(tag: String): SemanticsNodeInteraction {
    onNodeWithTag(Tags.LIST).performScrollToNode(hasTestTag(tag))
    return onNodeWithTag(tag)
}

/** Waits until [condition] (usually a read of the database) holds. */
fun ComposeTestRule.waitFor(what: String, timeoutMillis: Long = 5_000, condition: suspend () -> Boolean) {
    try {
        waitUntil(timeoutMillis) { runBlocking { condition() } }
    } catch (e: Throwable) {
        throw AssertionError("timed out waiting for: $what", e)
    }
}

fun ComposeTestRule.waitForTag(tag: String, timeoutMillis: Long = 5_000) {
    waitUntil(timeoutMillis) { onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty() }
}

fun ComposeTestRule.waitForNode(matcher: SemanticsMatcher, timeoutMillis: Long = 5_000) {
    waitUntil(timeoutMillis) { onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
}

/**
 * Saves a picture of the whole screen (dialogs included) as [fileName] where the test runner
 * collects extra output (`additionalTestOutputDir`, which the Android Gradle plugin passes), if it
 * gave a place.
 */
fun ComposeTestRule.savePicture(fileName: String) {
    val dir = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
    waitForIdle()
    val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return
    File(dir).mkdirs()
    File(dir, fileName).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
}

/** Runs a shell command as the instrumentation (the shell user) and returns its output. */
fun shell(command: String): String {
    val pfd = instrumentation.uiAutomation.executeShellCommand(command)
    return android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().use { it.readText() }.trim()
}
