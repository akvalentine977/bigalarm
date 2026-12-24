package com.akvalentine.bigalarm.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * No source file of any app or of this module asks Room for a destructive migration. With one, a
 * database Room cannot migrate would be emptied instead of refusing to open, and the owner's alarms
 * would be gone. The emulator test `AlarmMigrationTest` checks the same thing on a real database;
 * this one also catches the variants that apply only to some versions.
 */
class NoDestructiveMigrationTest {

    @Test
    fun noSourceFileMentionsADestructiveFallback() {
        // Unit tests run in the module's directory.
        val roots = listOf("src/main", "../app/src/main", "../phone/src/main").map(::File)
        val scanned = roots.filter { it.isDirectory }.flatMap { root -> root.walk().filter { it.isFile && it.extension == "kt" }.toList() }
        assertTrue("the scan found the sources (${scanned.size} files)", scanned.any { it.name == "AlarmDatabase.kt" })
        val offending = scanned.filter { "fallbackToDestructive" in it.readText() }.map { it.path }
        assertEquals("files that ask for a destructive migration", emptyList<String>(), offending)
    }
}
