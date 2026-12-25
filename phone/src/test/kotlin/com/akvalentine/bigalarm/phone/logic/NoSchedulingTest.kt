package com.akvalentine.bigalarm.phone.logic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Part A of the phone app registers nothing with the system: no code of its own names AlarmManager,
 * the shared AlarmScheduler (which registers through it), the ringing decisions or the exact-alarm
 * classes. The writes reach the system only through [NotScheduling], which part B replaces. The
 * merged manifest is checked on a device by the instrumented `ManifestTest`.
 */
class NoSchedulingTest {

    private val forbidden = listOf(
        "AlarmManager",
        "AlarmScheduler",
        "AlarmManagerExactAlarms",
        "ExactAlarms",
        "RingCoordinator",
        "setAlarmClock",
        "setExact",
        "android.app.AlarmManager",
    )

    @Test
    fun noPhoneSourceNamesTheSystemAlarmRegistry() {
        // Gradle runs unit tests in the module's directory.
        val sources = File("src/main/kotlin").walk().filter { it.isFile && it.extension == "kt" }.toList()
        assertTrue("found the phone's sources (${File(".").absolutePath})", sources.size >= 5)
        val hits = sources.flatMap { file ->
            file.readLines().withIndex()
                .filter { (_, line) -> !line.trimStart().startsWith("//") && !line.trimStart().startsWith("*") }
                .flatMap { (i, line) -> forbidden.filter { Regex("\\b$it\\b").containsMatchIn(line) }.map { "${file.name}:${i + 1}: $it" } }
        }
        assertEquals(emptyList<String>(), hits)
    }

    @Test
    fun theSeamDoesNothing() = kotlinx.coroutines.test.runTest {
        // Calls are accepted and ignored: nothing to observe but that they return.
        NotScheduling.rescheduleAll()
        NotScheduling.cancel(1)
    }
}
