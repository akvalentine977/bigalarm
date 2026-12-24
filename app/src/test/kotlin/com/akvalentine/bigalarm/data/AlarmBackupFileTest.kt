package com.akvalentine.bigalarm.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/**
 * The export file on disk ([AlarmBackupFile]), against a temporary directory standing in for the
 * app's external files directory: one file of a fixed name, replaced whole by each write through a
 * temporary file and a rename, read back as written, and never read when it is larger than any
 * real backup.
 */
class AlarmBackupFileTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val text = "{\"name\": \"Таблетки \uD83D\uDC8A\"}\n"

    @Test
    fun writeThenReadGivesBackTheTextUnderTheFixedName() {
        val dir = temp.newFolder()
        val file = AlarmBackupFile { dir }
        file.write(text)
        assertEquals("file name", listOf("bigalarm-alarms.json"), dir.list()!!.toList())
        assertEquals("bytes on disk are UTF-8", text, File(dir, "bigalarm-alarms.json").readText(Charsets.UTF_8))
        assertEquals("read", text, file.read())
    }

    @Test
    fun aSecondWriteReplacesTheFirstAndLeavesNoTemporaryFile() {
        val dir = temp.newFolder()
        val file = AlarmBackupFile { dir }
        file.write("a much longer first text that the second one must not leave a tail of")
        file.write("short")
        assertEquals("short", file.read())
        assertEquals("files in the directory", listOf("bigalarm-alarms.json"), dir.list()!!.toList())
    }

    @Test
    fun aMissingFileReadsAsNull() {
        assertNull(AlarmBackupFile { temp.newFolder() }.read())
    }

    @Test
    fun aMissingDirectoryIsCreated() {
        val dir = File(temp.root, "not/yet")
        AlarmBackupFile { dir }.write(text)
        assertEquals(text, File(dir, "bigalarm-alarms.json").readText())
    }

    @Test
    fun noDirectoryFailsWithAnIOException() {
        val file = AlarmBackupFile { null }
        try {
            file.write(text)
            fail("write without a directory should fail")
        } catch (expected: IOException) {
            assertTrue("says why: ${expected.message}", !expected.message.isNullOrBlank())
        }
        try {
            file.read()
            fail("read without a directory should fail")
        } catch (expected: IOException) {
            assertTrue("says why: ${expected.message}", !expected.message.isNullOrBlank())
        }
    }

    @Test
    fun aFileLargerThanTheLimitIsNotRead() {
        val dir = temp.newFolder()
        File(dir, "bigalarm-alarms.json").writeBytes(ByteArray((AlarmBackupFile.MAX_BYTES + 1).toInt()) { ' '.code.toByte() })
        try {
            AlarmBackupFile { dir }.read()
            fail("an oversized file should not be read")
        } catch (expected: IOException) {
            assertTrue("says it is too large: ${expected.message}", expected.message!!.contains("large"))
        }
    }
}
