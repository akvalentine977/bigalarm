package com.akvalentine.bigalarm.phone.logic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Since part B the phone registers alarms, and in one way only: the shared AlarmScheduler hands
 * every registration to the phone's [ExactRegistry], whose one Android call is
 * `AlarmManager.setAlarmClock`. This reads the phone's own sources and fails if any of them
 * registers an inexact, windowed or repeating alarm (no silent inexact fallback), asks for the
 * overlay grant or Do Not Disturb access, starts an activity from the ringing path (no background
 * activity launch), posts a ringing or missed notification that is not local-only, or still names
 * part A's do-nothing registry. The merged manifest is checked on a device by `ManifestTest`.
 */
class NoSchedulingTest {

    // Gradle runs unit tests in the module's directory.
    private val sources = File("src/main/kotlin").walk().filter { it.isFile && it.extension == "kt" }.toList()
    private val ringing = sources.filter { it.parentFile.name == "alarm" }

    /** The lines of [file] that are code, not comments. */
    private fun code(file: File): List<IndexedValue<String>> = file.readLines().withIndex()
        .filter { (_, line) -> line.trimStart().let { !it.startsWith("//") && !it.startsWith("*") && !it.startsWith("/*") } }

    /** Code lines of [files] that hold one of [words] as a whole word, as "file:line: word". */
    private fun hits(words: List<String>, files: List<File> = sources): List<String> = files.flatMap { file ->
        code(file).flatMap { (i, line) ->
            words.filter { Regex("\\b${Regex.escape(it)}\\b").containsMatchIn(line) }.map { "${file.name}:${i + 1}: $it" }
        }
    }

    @Test
    fun foundThePhonesSources() {
        assertTrue("found the phone's sources (${File(".").absolutePath})", sources.size >= 10)
        assertTrue("found the ringing sources", ringing.size >= 4)
    }

    @Test
    fun theOneRegistrationCallIsSetAlarmClockInOneFile() {
        val calls = hits(listOf("AlarmClockInfo"))
        assertEquals("one setAlarmClock call: $calls", 1, calls.size)
    }

    @Test
    fun nothingInexactWindowedOrRepeatingIsEverRegistered() {
        val forbidden = listOf(
            "setExact", "setExactAndAllowWhileIdle", "setAndAllowWhileIdle", "setInexactRepeating",
            "setRepeating", "setWindow", "RTC_WAKEUP", "ELAPSED_REALTIME_WAKEUP", "RTC", "ELAPSED_REALTIME",
        )
        assertEquals(emptyList<String>(), hits(forbidden))
    }

    @Test
    fun noOverlayGrantNoDoNotDisturbAccessAndNoBackgroundActivityLaunch() {
        val forbidden = listOf(
            "SYSTEM_ALERT_WINDOW", "canDrawOverlays", "ACTION_MANAGE_OVERLAY_PERMISSION",
            "ACCESS_NOTIFICATION_POLICY", "setBypassDnd", "isNotificationPolicyAccessGranted",
            "ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS", "setInterruptionFilter",
        )
        assertEquals(emptyList<String>(), hits(forbidden))
        assertEquals("the ringing path starts no activity", emptyList<String>(), hits(listOf("startActivity"), ringing))
    }

    @Test
    fun everyNotificationOfTheRingingPathIsLocalOnly() {
        val builders = ringing.sumOf { f -> code(f).count { it.value.contains("Notification.Builder(") } }
        val localOnly = ringing.sumOf { f -> code(f).count { it.value.contains(".setLocalOnly(true)") } }
        assertTrue("there are notifications to check", builders > 0)
        assertEquals("one setLocalOnly(true) for each Notification.Builder", builders, localOnly)
    }

    @Test
    fun partAsDoNothingRegistryIsGone() {
        assertFalse(sources.any { it.name == "NotScheduling.kt" })
        assertEquals(emptyList<String>(), hits(listOf("NotScheduling")))
    }
}
