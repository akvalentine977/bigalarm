package com.akvalentine.bigalarm.data

import com.akvalentine.bigalarm.core.AlarmIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * This install's origin id ([DeviceOrigin], plan milestone 3 item 1): made the first time it is
 * asked for, a well-formed random uuid, kept in its own file and read back unchanged by every later
 * reader, including after the app is restarted (a new instance over the same directory).
 */
class DeviceOriginTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun file(dir: File) = File(dir, DeviceOrigin.FILE_NAME)

    @Test
    fun nothingIsWrittenUntilTheIdIsFirstAskedFor() {
        val dir = temp.newFolder("nobackup")
        DeviceOrigin { dir }
        assertFalse("no file yet", file(dir).exists())
    }

    @Test
    fun theIdIsMadeOnceAndThenReused() {
        val dir = temp.newFolder("nobackup")
        val origin = DeviceOrigin { dir }
        val first = origin.id()
        assertTrue("a well-formed uuid, was $first", AlarmIdentity.isUuid(first))
        assertEquals("asked again", first, origin.id())
        assertEquals("stored in the file", first, file(dir).readText().trim())
        assertEquals("after a restart", first, DeviceOrigin { dir }.id())
        assertEquals("the file is not rewritten", first, file(dir).readText().trim())
    }

    @Test
    fun anotherInstallMakesItsOwnId() {
        val here = DeviceOrigin { temp.newFolder("a") }.id()
        val there = DeviceOrigin { temp.newFolder("b") }.id()
        assertNotEquals(here, there)
    }

    @Test
    fun aMissingDirectoryIsCreated() {
        val dir = File(temp.root, "not/yet/there")
        val id = DeviceOrigin { dir }.id()
        assertEquals(id, file(dir).readText().trim())
    }

    @Test
    fun aDamagedFileIsReplacedByANewId() {
        val dir = temp.newFolder("nobackup")
        file(dir).writeText("not a uuid")
        val id = DeviceOrigin { dir }.id()
        assertTrue(AlarmIdentity.isUuid(id))
        assertEquals(id, file(dir).readText().trim())
    }
}
