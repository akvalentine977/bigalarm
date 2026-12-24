package com.akvalentine.bigalarm.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.lang.reflect.Modifier

/**
 * The backup format ([AlarmBackup]): what an export writes and what an import accepts. A round
 * trip must keep every field of [Alarm] and [Repeat] except the row id, and a file that is not a
 * whole, valid backup is refused as a whole with a reason, never read in part.
 */
class AlarmBackupTest {

    /** Every field set to something other than its default, so a field the codec drops shows. */
    private val everyFieldSet = Alarm(
        name = "Pills, after lunch",
        hour = 21,
        minute = 45,
        enabled = false,
        repeat = Repeat(
            type = RepeatType.EVERY_N_DAYS,
            daysMask = 0b1010101,
            intervalDays = 3,
            anchorEpochDay = 20_444L,
        ),
        vibrate = false,
        sound = true,
        snoozedUntil = 1_798_000_000_123L,
        createdAt = 1_790_000_000_456L,
        snoozeMinutes = 7,
        ringUntilDismissed = true,
    )

    private fun decodeOk(text: String): AlarmBackup.Decoded.Ok {
        val decoded = AlarmBackup.decode(text)
        if (decoded !is AlarmBackup.Decoded.Ok) fail("expected a backup to be accepted, was $decoded for:\n$text")
        return decoded as AlarmBackup.Decoded.Ok
    }

    private fun assertRefused(what: String, reason: AlarmBackup.Reason, text: String) {
        val decoded = AlarmBackup.decode(text)
        assertTrue("$what: expected a refusal, was $decoded", decoded is AlarmBackup.Decoded.Refused)
        assertEquals("$what: reason (${(decoded as AlarmBackup.Decoded.Refused).detail})", reason, decoded.reason)
        assertTrue("$what: the refusal says why", decoded.detail.isNotBlank())
    }

    // ---- The wire format, pinned literally: the README shows this example ----

    private val exampleText = """
        {
          "format": "bigalarm-alarms",
          "version": 1,
          "exportedAt": 1798012800000,
          "alarms": [
            {"name": "Take meds", "hour": 8, "minute": 30, "enabled": true, "repeatType": "WEEKLY", "daysMask": 31, "intervalDays": 2, "anchorEpochDay": null, "vibrate": true, "sound": false, "snoozedUntil": null, "createdAt": 1795000000000, "snoozeMinutes": 5, "ringUntilDismissed": false}
          ]
        }
    """.trimIndent() + "\n"

    private val exampleAlarm = Alarm(
        name = "Take meds",
        hour = 8,
        minute = 30,
        repeat = Repeat(RepeatType.WEEKLY, daysMask = Repeat.MON_TO_FRI),
        createdAt = 1_795_000_000_000L,
        snoozeMinutes = 5,
    )

    @Test
    fun encodeWritesTheDocumentedFormatExactly() {
        assertEquals(exampleText, AlarmBackup.encode(listOf(exampleAlarm.copy(id = 42)), exportedAt = 1_798_012_800_000L))
    }

    @Test
    fun theDocumentedExampleDecodesToItsAlarm() {
        val ok = decodeOk(exampleText)
        assertEquals("alarms", listOf(exampleAlarm), ok.alarms)
        assertEquals("version", 1, ok.version)
        assertEquals("exportedAt", 1_798_012_800_000L, ok.exportedAt)
    }

    // ---- Round trips ----

    @Test
    fun roundTripKeepsEveryFieldSetToANonDefaultValue() {
        val ok = decodeOk(AlarmBackup.encode(listOf(everyFieldSet), exportedAt = 5L))
        assertEquals(listOf(everyFieldSet), ok.alarms)
        assertEquals("exportedAt", 5L, ok.exportedAt)
    }

    @Test
    fun theRoundTripSampleReallyHasEveryFieldAwayFromItsDefault() {
        // Guards the test above: a field left at its default would round-trip even if dropped.
        val default = Alarm()
        for (field in instanceFields(Alarm::class.java).filter { it.name != "id" }) {
            assertNotEquals("Alarm.${field.name} of the sample", field.get(default), field.get(everyFieldSet))
        }
        for (field in instanceFields(Repeat::class.java)) {
            assertNotEquals("Repeat.${field.name} of the sample", field.get(Repeat()), field.get(everyFieldSet.repeat))
        }
    }

    @Test
    fun roundTripKeepsNullsAndDropsTheRowId() {
        val nulls = everyFieldSet.copy(
            id = 42,
            repeat = everyFieldSet.repeat.copy(anchorEpochDay = null),
            snoozedUntil = null,
            snoozeMinutes = null,
        )
        assertEquals(listOf(nulls.copy(id = 0)), decodeOk(AlarmBackup.encode(listOf(nulls), exportedAt = 1L)).alarms)
    }

    @Test
    fun anEmptyListIsAValidBackup() {
        val text = AlarmBackup.encode(emptyList(), exportedAt = 9L)
        val ok = decodeOk(text)
        assertEquals(emptyList<Alarm>(), ok.alarms)
        assertEquals(9L, ok.exportedAt)
    }

    @Test
    fun everyRepeatTypeRoundTripsAndIsWrittenByName() {
        val alarms = RepeatType.entries.map { Alarm(name = it.name.lowercase(), repeat = Repeat(type = it)) }
        val text = AlarmBackup.encode(alarms, exportedAt = 1L)
        assertEquals(alarms, decodeOk(text).alarms)
        for (type in RepeatType.entries) {
            assertTrue("$type written by name", text.contains("\"repeatType\": \"${type.name}\""))
        }
    }

    @Test
    fun namesWithQuotesBackslashesControlsEmojiAndOtherScriptsRoundTrip() {
        val names = listOf(
            "Say \"hello\"",
            "C:\\back\\slash\\",
            "two\nlines\r\nand\ttab",
            "bell\u0007 and nul\u0000",
            "Coffee \u2615 and \uD83D\uDC8A pills",
            "Таблетки",
            "薬を飲む",
            "دواء",
            "",
            "   ",
            "/slash/ and \u2028 separator",
            "lone \uD83D surrogate",
        )
        val alarms = names.mapIndexed { i, n -> Alarm(name = n, hour = i) }
        val text = AlarmBackup.encode(alarms, exportedAt = 1L)
        assertEquals(alarms, decodeOk(text).alarms)
        // Seven lines of envelope and one per alarm: no name broke its line.
        assertEquals("lines", 7 + alarms.size, text.trimEnd().lines().size)
    }

    // ---- The guard against a field added to Alarm or Repeat and forgotten here ----

    @Test
    fun everyFieldOfAlarmAndRepeatHasAKeyAndThereAreNoOthers() {
        val text = AlarmBackup.encode(listOf(everyFieldSet), exportedAt = 1L)
        @Suppress("UNCHECKED_CAST")
        val alarm = ((Json.parse(text) as Map<String, Any?>)["alarms"] as List<Map<String, Any?>>).single()
        // The row id is not exported, and the repeat is written flat with its type as "repeatType".
        val expected = (instanceFields(Alarm::class.java).map { it.name } - "id" - "repeat") +
            (instanceFields(Repeat::class.java).map { it.name } - "type" + "repeatType")
        assertEquals(
            "keys of an exported alarm; a new field of Alarm or Repeat needs a key in AlarmBackup",
            expected.toSortedSet(),
            alarm.keys.toSortedSet(),
        )
        // Today: Alarm has 12 stored properties and Repeat 4, giving 14 keys. If this number
        // changes, the set comparison above has already said which field is missing.
        assertEquals("number of keys", 14, alarm.size)
    }

    // ---- Refusals: the file is read whole or not at all ----

    /** One alarm's members as raw JSON values, in the order the encoder writes them. */
    private fun validMembers(): LinkedHashMap<String, String> = linkedMapOf(
        "name" to "\"Walk\"",
        "hour" to "7",
        "minute" to "30",
        "enabled" to "true",
        "repeatType" to "\"DAILY\"",
        "daysMask" to "0",
        "intervalDays" to "2",
        "anchorEpochDay" to "null",
        "vibrate" to "true",
        "sound" to "false",
        "snoozedUntil" to "null",
        "createdAt" to "1",
        "snoozeMinutes" to "null",
        "ringUntilDismissed" to "false",
    )

    private fun obj(members: Map<String, String>): String =
        members.entries.joinToString(", ", "{", "}") { (k, v) -> "\"$k\": $v" }

    private fun document(
        alarms: List<Map<String, String>> = listOf(validMembers()),
        format: String? = "\"bigalarm-alarms\"",
        version: String? = "1",
        exportedAt: String? = "1",
        alarmsValue: String? = alarms.joinToString(", ", "[", "]") { obj(it) },
    ): String = obj(
        linkedMapOf<String, String>().apply {
            format?.let { put("format", it) }
            version?.let { put("version", it) }
            exportedAt?.let { put("exportedAt", it) }
            alarmsValue?.let { put("alarms", it) }
        },
    )

    private fun with(key: String, value: String) = validMembers().apply { put(key, value) }

    @Test
    fun theHandBuiltValidDocumentIsAccepted() {
        // The refusal tests below change one thing each in this document.
        assertEquals(
            listOf(Alarm(name = "Walk", hour = 7, minute = 30, repeat = Repeat(RepeatType.DAILY), createdAt = 1)),
            decodeOk(document()).alarms,
        )
    }

    @Test
    fun textThatIsNotJsonIsRefused() {
        val bad = listOf(
            "" to "empty",
            "   " to "blank",
            "hello" to "a word",
            document().dropLast(1) to "cut off",
            document() + " x" to "trailing text",
            document().replace("\"Walk\"", "'Walk'") to "single quotes",
            document().replace("\"Walk\"", "\"Wa\nlk\"") to "raw newline in a string",
            document().replace("\"Walk\"", "\"Wa\\qlk\"") to "unknown escape",
            document().replace(", \"hour\"", ",, \"hour\"") to "double comma",
            document().replace("\"hour\": 7", "\"hour\": 07") to "leading zero",
            "[".repeat(100_000) to "deep nesting",
        )
        for ((text, what) in bad) assertRefused(what, AlarmBackup.Reason.NOT_JSON, text)
    }

    @Test
    fun aDocumentThatIsNotABigAlarmBackupIsRefused() {
        assertRefused("no format name", AlarmBackup.Reason.WRONG_FORMAT, document(format = null))
        assertRefused("another format name", AlarmBackup.Reason.WRONG_FORMAT, document(format = "\"contacts\""))
        assertRefused("format name not a string", AlarmBackup.Reason.WRONG_FORMAT, document(format = "1"))
        assertRefused("a top-level array", AlarmBackup.Reason.WRONG_FORMAT, "[${obj(validMembers())}]")
        assertRefused("a top-level string", AlarmBackup.Reason.WRONG_FORMAT, "\"bigalarm-alarms\"")
    }

    @Test
    fun aNewerVersionIsRefused() {
        assertRefused("version 2", AlarmBackup.Reason.NEWER_VERSION, document(version = "2"))
    }

    @Test
    fun aMissingOrBrokenEnvelopeFieldIsRefused() {
        assertRefused("no version", AlarmBackup.Reason.BAD_FIELD, document(version = null))
        assertRefused("version 0", AlarmBackup.Reason.BAD_FIELD, document(version = "0"))
        assertRefused("version as text", AlarmBackup.Reason.BAD_FIELD, document(version = "\"1\""))
        assertRefused("version 1.5", AlarmBackup.Reason.BAD_FIELD, document(version = "1.5"))
        assertRefused("no exportedAt", AlarmBackup.Reason.BAD_FIELD, document(exportedAt = null))
        assertRefused("no alarms", AlarmBackup.Reason.BAD_FIELD, document(alarmsValue = null))
        assertRefused("alarms not a list", AlarmBackup.Reason.BAD_FIELD, document(alarmsValue = "{}"))
        assertRefused("an alarm that is not an object", AlarmBackup.Reason.BAD_FIELD, document(alarmsValue = "[1]"))
        assertRefused("a duplicated key", AlarmBackup.Reason.NOT_JSON, document().replace("{\"format\"", "{\"version\": 1, \"format\""))
    }

    @Test
    fun eachMissingAlarmFieldIsRefused() {
        for (key in validMembers().keys) {
            assertRefused("without $key", AlarmBackup.Reason.BAD_FIELD, document(listOf(validMembers().apply { remove(key) })))
        }
    }

    @Test
    fun outOfRangeAndWrongTypeValuesAreRefused() {
        val bad = listOf(
            "hour" to "24", "hour" to "-1", "minute" to "60", "minute" to "-1",
            "daysMask" to "128", "daysMask" to "-1", "intervalDays" to "0",
            "repeatType" to "\"MONTHLY\"", "repeatType" to "\"weekly\"", "repeatType" to "1", "repeatType" to "null",
            "snoozeMinutes" to "0",
            "name" to "null", "name" to "5",
            "enabled" to "\"true\"", "vibrate" to "1", "sound" to "null", "ringUntilDismissed" to "null",
            "hour" to "7.5", "hour" to "7e0", "hour" to "\"7\"", "hour" to "null",
            "createdAt" to "null", "createdAt" to "99999999999999999999",
            "anchorEpochDay" to "\"x\"", "snoozedUntil" to "true",
        )
        for ((key, value) in bad) {
            assertRefused("$key = $value", AlarmBackup.Reason.BAD_FIELD, document(listOf(with(key, value))))
        }
    }

    @Test
    fun theEdgesOfEachRangeAreAccepted() {
        val edges = listOf(
            "hour" to "0", "hour" to "23", "minute" to "0", "minute" to "59",
            "daysMask" to "0", "daysMask" to "127", "intervalDays" to "1", "intervalDays" to "3650",
            "snoozeMinutes" to "1", "anchorEpochDay" to "-1", "snoozedUntil" to "0", "createdAt" to "0",
        )
        for ((key, value) in edges) decodeOk(document(listOf(with(key, value))))
    }

    @Test
    fun oneBadAlarmRefusesTheWholeFile() {
        val decoded = AlarmBackup.decode(document(listOf(validMembers(), with("minute", "75"), validMembers())))
        assertTrue("refused, was $decoded", decoded is AlarmBackup.Decoded.Refused)
        assertTrue(
            "the reason names the alarm and the field: ${(decoded as AlarmBackup.Decoded.Refused).detail}",
            decoded.detail.contains("2") && decoded.detail.contains("minute"),
        )
    }

    @Test
    fun unknownExtraKeysAndWhitespaceAreTolerated() {
        // A later version 1 writer may add a key; this reader ignores what it does not know.
        val text = "\uFEFF \n" + document(listOf(with("note", "\"hi\""))).replace(", ", " ,\t") + "\n\n"
        assertEquals(1, decodeOk(text).alarms.size)
    }

    private fun instanceFields(type: Class<*>) =
        type.declaredFields.filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic }.onEach { it.isAccessible = true }
}
