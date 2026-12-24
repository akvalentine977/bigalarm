package com.akvalentine.bigalarm.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.lang.reflect.Modifier

/**
 * The backup format carrying identities (plan milestone 3): an export of stored alarms writes each
 * one's uuid, an import reads it back, and the format stays version 1, so files written before it
 * (the owner's backup among them) are read as they always were and a new file is still read by the
 * build that is on the watch, which ignores keys it does not know.
 */
class AlarmBackupIdentityTest {

    private val walk = Alarm(name = "Walk", hour = 7, minute = 30, repeat = Repeat(RepeatType.DAILY), createdAt = 1)
    private val nap = Alarm(name = "Nap", hour = 14, minute = 0, repeat = Repeat(RepeatType.ONCE), createdAt = 2)
    private val walkUuid = "3f2504e0-4f89-41d3-9a0c-0305e82c3301"
    private val napUuid = "6ba7b810-9dad-41d1-80b4-00c04fd430c8"

    private fun decodeOk(text: String): AlarmBackup.Decoded.Ok {
        val decoded = AlarmBackup.decode(text)
        if (decoded !is AlarmBackup.Decoded.Ok) fail("expected a backup to be accepted, was $decoded for:\n$text")
        return decoded as AlarmBackup.Decoded.Ok
    }

    private fun assertRefused(what: String, text: String) {
        val decoded = AlarmBackup.decode(text)
        assertTrue("$what: expected a refusal, was $decoded", decoded is AlarmBackup.Decoded.Refused)
        assertEquals(what, AlarmBackup.Reason.BAD_FIELD, (decoded as AlarmBackup.Decoded.Refused).reason)
        assertTrue("$what: says it is about the uuid: ${decoded.detail}", decoded.detail.contains("uuid"))
    }

    @Test
    fun anExportWithUuidsWritesEachAsTheLastKeyOfItsAlarmAndStaysVersionOne() {
        val text = AlarmBackup.encode(listOf(walk), exportedAt = 5L, uuids = listOf(walkUuid))
        assertTrue("version 1", text.contains("\"version\": 1,"))
        assertTrue(
            "the uuid ends the alarm's line:\n$text",
            text.contains("\"ringUntilDismissed\": false, \"uuid\": \"$walkUuid\"}"),
        )
    }

    @Test
    fun uuidsRoundTripAndAnAlarmWithoutOneReadsAsNull() {
        val text = AlarmBackup.encode(listOf(walk, nap), exportedAt = 5L, uuids = listOf(walkUuid, null))
        val ok = decodeOk(text)
        assertEquals("alarms", listOf(walk, nap), ok.alarms)
        assertEquals("uuids", listOf(walkUuid, null), ok.uuids)
        val explicitNull = text.replace("\"uuid\": \"$walkUuid\"", "\"uuid\": null")
        assertEquals("an explicit null", listOf(null, null), decodeOk(explicitNull).uuids)
    }

    @Test
    fun anExportOfStoredAlarmsHasAKeyForEveryFieldOfAlarmAndRepeatAndTheUuidAndNoOthers() {
        // The guard of AlarmBackupTest, for the identity: the uuid is the one part of it exported.
        val text = AlarmBackup.encode(listOf(walk), exportedAt = 1L, uuids = listOf(walkUuid))
        @Suppress("UNCHECKED_CAST")
        val alarm = ((Json.parse(text) as Map<String, Any?>)["alarms"] as List<Map<String, Any?>>).single()
        val expected = (instanceFields(Alarm::class.java).map { it.name } - "id" - "repeat") +
            (instanceFields(Repeat::class.java).map { it.name } - "type" + "repeatType") + "uuid"
        assertEquals(expected.toSortedSet(), alarm.keys.toSortedSet())
    }

    @Test
    fun aMalformedUuidRefusesTheFile() {
        val good = AlarmBackup.encode(listOf(walk), exportedAt = 1L, uuids = listOf(walkUuid))
        for ((what, value) in listOf(
            "upper case" to "\"${walkUuid.uppercase()}\"",
            "too short" to "\"${walkUuid.dropLast(1)}\"",
            "no dashes" to "\"${walkUuid.replace("-", "")}\"",
            "empty" to "\"\"",
            "a number" to "7",
            "an object" to "{}",
        )) {
            assertRefused(what, good.replace("\"$walkUuid\"", value))
        }
    }

    @Test
    fun aUuidThatAppearsTwiceRefusesTheFile() {
        assertRefused("twice", AlarmBackup.encode(listOf(walk, nap), exportedAt = 1L, uuids = listOf(napUuid, napUuid)))
    }

    @Test
    fun aVersionOneFileWrittenBeforeIdentitiesIsReadInFull() {
        val text = javaClass.getResource("/backup-v1.json")!!.readText()
        val ok = decodeOk(text)
        assertEquals("version", 1, ok.version)
        assertEquals("exportedAt", 1_798_099_200_000L, ok.exportedAt)
        assertEquals(
            listOf(
                Alarm(name = "Feed the cat", hour = 6, minute = 45, repeat = Repeat(RepeatType.DAILY), createdAt = 1_795_000_000_001),
                Alarm(
                    name = "Gym \"legs\" day", hour = 17, minute = 30,
                    repeat = Repeat(RepeatType.WEEKLY, daysMask = 21),
                    vibrate = false, sound = true, createdAt = 1_795_000_000_002, snoozeMinutes = 5, ringUntilDismissed = true,
                ),
                Alarm(
                    name = "Water the ferns", hour = 8, minute = 0,
                    repeat = Repeat(RepeatType.EVERY_N_DAYS, intervalDays = 3, anchorEpochDay = 20_800),
                    createdAt = 1_795_000_000_003,
                ),
                Alarm(
                    name = "Library book due", hour = 9, minute = 15,
                    repeat = Repeat(RepeatType.ONCE, anchorEpochDay = 22_000), createdAt = 1_795_000_000_004,
                ),
                Alarm(name = "Nap \u2615", hour = 14, minute = 0, enabled = false, repeat = Repeat(RepeatType.ONCE), createdAt = 1_795_000_000_005),
                Alarm(
                    name = "", hour = 5, minute = 0, enabled = false, repeat = Repeat(RepeatType.DAILY),
                    snoozedUntil = 1_798_000_000_000, createdAt = 1_795_000_000_006, snoozeMinutes = 9,
                ),
            ),
            ok.alarms,
        )
        assertEquals("no uuids in it", List(6) { null }, ok.uuids)
    }

    private fun instanceFields(type: Class<*>) =
        type.declaredFields.filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic }.onEach { it.isAccessible = true }
}
