package com.akvalentine.bigalarm.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import kotlin.random.Random

/**
 * The sync wire format (plan milestone 5, "Validate payload version, expected peer, IDs, lengths,
 * enums and numeric bounds; reject malformed/unsupported data"): every record kind survives a
 * round trip; every field out of range, a missing or unknown field, a truncated, oversized or
 * non-UTF-8 message, an unknown version and a message from the wrong device are rejected whole;
 * random bytes never decode; the largest definition and an inventory of many alarms fit the
 * transport's message limit; no name appears in a record's log form.
 */
class SyncCodecTest {

    private val watch = "11111111-1111-4111-8111-111111111111"
    private val phone = "22222222-2222-4222-8222-222222222222"
    private val stranger = "33333333-3333-4333-8333-333333333333"
    private val alarmUuid = "44444444-4444-4444-8444-444444444444"
    private val eventUuid = "55555555-5555-4555-8555-555555555555"
    private val inventory = "66666666-6666-4666-8666-666666666666"

    private val nominal = 1_798_000_000_000L

    private val synced = SyncedAlarm(
        name = "Take the \"blue\" pills \u2615 \uD83D\uDC8A",
        hour = 7,
        minute = 30,
        enabled = true,
        repeat = Repeat(RepeatType.WEEKLY, daysMask = 0b0011111),
        vibrate = true,
        sound = false,
        snoozeMinutes = 9,
        ringUntilDismissed = true,
        createdAt = 1_700_000_000_000,
        generation = 3,
        pinnedEpochDay = null,
    )

    private fun message(record: SyncRecord, from: String = watch, to: String = phone) = SyncMessage(from, to, record)

    private val live = DefinitionRecord(alarmUuid, Revision(12, watch), synced)
    private val tomb = DefinitionRecord(alarmUuid, Revision(13, phone), null, deletedAt = nominal)
    private val dismiss = ActionRecord(eventUuid, Revision(14, watch), ActionKind.DISMISS, AttemptKey(OccurrenceKey(alarmUuid, 3, nominal), 0), Revision(12, watch), null)
    private val snooze = dismiss.copy(kind = ActionKind.SNOOZE, attempt = AttemptKey(OccurrenceKey(alarmUuid, 3, nominal), 2), snoozeUntil = nominal + 600_000)

    private val everyKind: List<SyncMessage> = listOf(
        message(SyncRecord.Definition(live, ScheduleReport(ScheduleReport.State.SCHEDULED, nominal))),
        message(SyncRecord.Definition(live.copy(alarm = synced.copy(repeat = Repeat(RepeatType.EVERY_N_DAYS, intervalDays = 3, anchorEpochDay = 20_000), pinnedEpochDay = null, snoozeMinutes = null)), null)),
        message(SyncRecord.Definition(live.copy(alarm = synced.copy(repeat = Repeat(RepeatType.ONCE), pinnedEpochDay = 20_800, name = "")), ScheduleReport(ScheduleReport.State.NONE))),
        message(SyncRecord.Definition(live.copy(revision = Revision(1, "")), ScheduleReport(ScheduleReport.State.DENIED, reason = "exact alarms not allowed"))),
        message(SyncRecord.Definition(tomb, ScheduleReport(ScheduleReport.State.OFF))),
        message(SyncRecord.Action(dismiss)),
        message(SyncRecord.Action(snooze)),
        message(SyncRecord.Ack(Receipt.ForDefinition(alarmUuid, Revision(12, watch), ReceiptOutcome.APPLIED, Rank(false, Revision(12, watch)), ScheduleReport(ScheduleReport.State.SCHEDULED, nominal))), from = phone, to = watch),
        message(SyncRecord.Ack(Receipt.ForDefinition(alarmUuid, Revision(12, watch), ReceiptOutcome.DELETED, Rank(true, Revision(13, phone)), null)), from = phone, to = watch),
        message(SyncRecord.Ack(Receipt.ForAction(eventUuid, ReceiptOutcome.PENDING)), from = phone, to = watch),
        message(SyncRecord.Greeting(Hello(inventory, 1, 2, 40, listOf(DigestEntry(alarmUuid, Rank(false, Revision(12, watch))), DigestEntry(eventUuid, Rank(true, Revision(2, ""))))))),
        message(SyncRecord.Greeting(Hello(inventory, 1, 1, 0, emptyList())), to = ""),
    )

    private fun text(m: SyncMessage) = String(SyncCodec.encode(m), Charsets.UTF_8)

    private fun decode(text: String) = SyncCodec.decode(text.toByteArray(Charsets.UTF_8))

    private fun assertRejected(why: String, text: String, reason: SyncCodec.Reason? = null) {
        val decoded = decode(text)
        assertTrue("$why: rejected, was $decoded", decoded is SyncCodec.Decoded.Rejected)
        if (reason != null) assertEquals(why, reason, (decoded as SyncCodec.Decoded.Rejected).reason)
    }

    // ---- Round trip ----

    @Test
    fun everyRecordKindSurvivesARoundTrip() {
        for (m in everyKind) {
            val bytes = SyncCodec.encode(m)
            assertTrue("encoded something for ${m.record::class.simpleName}", bytes.isNotEmpty())
            assertEquals(SyncCodec.Decoded.Ok(m), SyncCodec.decode(bytes))
        }
    }

    @Test
    fun aStagedDefinitionSurvivesARoundTripAndARefusedTextIsNull() {
        for (record in listOf(live, tomb)) assertEquals(record, SyncCodec.decodeDefinition(SyncCodec.encodeDefinition(record)))
        assertEquals(null, SyncCodec.decodeDefinition("{\"uuid\":1}"))
    }

    // ---- Every field out of range ----

    /** Replaces the first occurrence of [key]'s value in [text] by [value] (raw JSON). */
    private fun replaceValue(text: String, key: String, value: String): String {
        val at = text.indexOf("\"$key\":")
        check(at >= 0) { "no $key in $text" }
        val start = at + key.length + 3
        var depth = 0
        var i = start
        var inString = false
        while (i < text.length) {
            val c = text[i]
            if (inString) {
                if (c == '\\') i++ else if (c == '"') inString = false
            } else when (c) {
                '"' -> inString = true
                '{', '[' -> depth++
                '}', ']' -> if (depth == 0) break else depth--
                ',' -> if (depth == 0) break
            }
            i++
        }
        return text.substring(0, start) + value + text.substring(i)
    }

    @Test
    fun everyDefinitionFieldOutOfRangeIsRejected() {
        val good = text(everyKind[0])
        assertTrue("the base is valid", decode(good) is SyncCodec.Decoded.Ok)
        val bad = listOf(
            "hour" to "24", "hour" to "-1", "hour" to "\"7\"", "minute" to "60", "minute" to "1.5",
            "daysMask" to "128", "daysMask" to "-1", "intervalDays" to "0", "intervalDays" to "3651",
            "snoozeMinutes" to "0", "snoozeMinutes" to "1441", "generation" to "0", "generation" to "9007199254740992",
            "createdAt" to "-1", "createdAt" to "4102444800001", "anchorEpochDay" to "47483", "anchorEpochDay" to "-1",
            "pinnedEpochDay" to "99999", "repeatType" to "\"HOURLY\"", "repeatType" to "1", "enabled" to "1",
            "vibrate" to "null", "sound" to "\"true\"", "ringUntilDismissed" to "0", "name" to "7",
            "name" to "\"${"x".repeat(SyncCodec.MAX_NAME_CHARS + 1)}\"", "uuid" to "\"not-a-uuid\"",
            "uuid" to "\"44444444-4444-4444-8444-44444444444A\"", "c" to "0", "c" to "-5", "o" to "\"nobody\"",
            "deleted" to "true", "deletedAt" to "5", "state" to "\"BUSY\"", "nextAt" to "null", "alarm" to "null",
            "alarm" to "[]", "schedule" to "7",
        )
        for ((key, value) in bad) assertRejected("$key = ${value.take(20)}", replaceValue(good, key, value))
    }

    @Test
    fun everyActionReceiptAndHelloFieldOutOfRangeIsRejected() {
        val act = text(message(SyncRecord.Action(snooze)))
        for ((key, value) in listOf(
            "event" to "\"x\"", "kind" to "\"STOP\"", "round" to "-1", "round" to "1001", "nominalAt" to "-1",
            "until" to "null", "until" to "$nominal", "until" to "${nominal + 7 * 86_400_000L + 1}", "generation" to "0",
            "definition" to "{\"c\":1}", "stamp" to "null",
        )) assertRejected("action $key = $value", replaceValue(act, key, value))
        val dis = text(message(SyncRecord.Action(dismiss)))
        assertRejected("a dismiss with an end", replaceValue(dis, "until", "${nominal + 1}"))
        val ack = text(everyKind[7])
        for ((key, value) in listOf("outcome" to "\"DONE\"", "subject" to "\"alarm\"", "holds" to "null", "outcome" to "\"PENDING\"")) {
            assertRejected("receipt $key = $value", replaceValue(ack, key, value))
        }
        val actAck = text(everyKind[9])
        assertRejected("an action receipt cannot be STALE", replaceValue(actAck, "outcome", "\"STALE\""))
        val hello = text(everyKind[10])
        for ((key, value) in listOf(
            "part" to "0", "part" to "3", "parts" to "0", "parts" to "64", "counter" to "-1", "inventory" to "\"\"",
            "entries" to "{}", "deleted" to "\"no\"",
        )) assertRejected("hello $key = $value", replaceValue(hello, key, value))
        assertRejected(
            "the same uuid twice in one inventory",
            replaceValue(hello, "entries", "[{\"uuid\":\"$alarmUuid\",\"deleted\":false,\"rev\":{\"c\":1,\"o\":\"\"}},{\"uuid\":\"$alarmUuid\",\"deleted\":false,\"rev\":{\"c\":2,\"o\":\"\"}}]"),
        )
    }

    @Test
    fun aMissingOrUnknownFieldIsRejected() {
        val good = text(everyKind[0])
        assertRejected("unknown field", good.replaceFirst("{\"p\"", "{\"extra\":1,\"p\""), SyncCodec.Reason.UNKNOWN_FIELD)
        assertRejected("unknown field inside", good.replaceFirst("\"hour\"", "\"colour\":1,\"hour\""), SyncCodec.Reason.UNKNOWN_FIELD)
        assertRejected("missing field", good.replaceFirst("\"hour\":7,", ""), SyncCodec.Reason.BAD_FIELD)
        assertRejected("a repeated key", good.replaceFirst("\"hour\":7,", "\"hour\":7,\"hour\":8,"), SyncCodec.Reason.NOT_JSON)
        assertRejected("not JSON", "hello", SyncCodec.Reason.NOT_JSON)
        assertRejected("not an object", "[1,2]", SyncCodec.Reason.WRONG_PROTOCOL)
        assertRejected("another protocol", good.replaceFirst("bigalarm-sync", "bigalarm-alarms"), SyncCodec.Reason.WRONG_PROTOCOL)
        assertRejected("unknown kind", replaceValue(good, "kind", "\"ring\""), SyncCodec.Reason.BAD_FIELD)
    }

    @Test
    fun anUnknownVersionIsRejected() {
        val good = text(everyKind[0])
        assertRejected("newer", replaceValue(good, "v", "2"), SyncCodec.Reason.UNSUPPORTED_VERSION)
        assertRejected("zero", replaceValue(good, "v", "0"), SyncCodec.Reason.UNSUPPORTED_VERSION)
        assertRejected("text", replaceValue(good, "v", "\"1\""), SyncCodec.Reason.BAD_FIELD)
    }

    @Test
    fun everyTruncationIsRejected() {
        for (m in everyKind) {
            val bytes = SyncCodec.encode(m)
            for (n in 0 until bytes.size) {
                val decoded = SyncCodec.decode(bytes.copyOf(n))
                assertTrue("${m.record::class.simpleName} cut to $n bytes: rejected", decoded is SyncCodec.Decoded.Rejected)
            }
        }
    }

    @Test
    fun anOversizedOrNonUtf8MessageIsRejected() {
        val big = ByteArray(SyncCodec.MAX_MESSAGE_BYTES + 1) { ' '.code.toByte() }
        val good = SyncCodec.encode(everyKind[0])
        good.copyInto(big)
        assertEquals(SyncCodec.Reason.OVERSIZED, (SyncCodec.decode(big) as SyncCodec.Decoded.Rejected).reason)
        val broken = good.copyOf().also { it[it.indexOf('"'.code.toByte()) + 1] = 0xC3.toByte() }
        assertEquals(SyncCodec.Reason.NOT_UTF8, (SyncCodec.decode(broken) as SyncCodec.Decoded.Rejected).reason)
        // A lone surrogate cannot be written as UTF-8: it is escaped, as the export file does, and survives.
        val lone = message(SyncRecord.Definition(live.copy(alarm = synced.copy(name = "half \uD83D")), null))
        assertEquals(SyncCodec.Decoded.Ok(lone), SyncCodec.decode(SyncCodec.encode(lone)))
    }

    @Test
    fun aMessageFromTheWrongDeviceIsRejected() {
        fun envelope(m: SyncMessage, self: String, peer: String?) = SyncCodec.decodeFor(SyncCodec.encode(m), self, peer)
        val def = everyKind[0]
        assertTrue("from the peer to me", envelope(def, phone, watch) is SyncCodec.Decoded.Ok)
        val wrong = listOf(
            "my own message back" to envelope(def, watch, phone),
            "addressed to another device" to envelope(def.copy(to = stranger), phone, watch),
            "from a device that is not the peer" to envelope(def.copy(from = stranger), phone, watch),
            "a definition before any peer is known" to envelope(def, phone, null),
            "an empty recipient outside a hello" to envelope(def.copy(to = ""), phone, watch),
        )
        for ((why, decoded) in wrong) {
            assertTrue("$why: rejected, was $decoded", decoded is SyncCodec.Decoded.Rejected)
            assertEquals(why, SyncCodec.Reason.WRONG_ORIGIN, (decoded as SyncCodec.Decoded.Rejected).reason)
        }
        // An action taken on a third device (a phone since replaced) may be passed on by the peer.
        assertTrue(envelope(message(SyncRecord.Action(snooze.copy(stamp = Revision(14, stranger)))), phone, watch) is SyncCodec.Decoded.Ok)
        // A hello from a stranger is let through: the engine decides what a new device means.
        assertTrue(envelope(everyKind[11].copy(from = stranger), phone, watch) is SyncCodec.Decoded.Ok)
        assertTrue(envelope(everyKind[11], phone, null) is SyncCodec.Decoded.Ok)
    }

    @Test
    fun randomBytesAndRandomCorruptionsNeverDecodeOrThrow() {
        val random = Random(20261226)
        repeat(5_000) {
            val bytes = random.nextBytes(random.nextInt(0, 400))
            assertTrue(SyncCodec.decode(bytes) is SyncCodec.Decoded.Rejected)
        }
        // A flipped byte in a valid message is either still a whole valid message or rejected; it never throws.
        for (m in everyKind) {
            val good = SyncCodec.encode(m)
            repeat(400) {
                val bytes = good.copyOf()
                bytes[random.nextInt(bytes.size)] = random.nextInt(256).toByte()
                when (val d = SyncCodec.decode(bytes)) {
                    is SyncCodec.Decoded.Ok -> assertTrue("re-encodes to what was read", SyncCodec.decode(SyncCodec.encode(d.message)) == d)
                    is SyncCodec.Decoded.Rejected -> Unit
                }
            }
        }
    }

    // ---- Size ----

    @Test
    fun theLargestDefinitionFitsOneMessage() {
        val longest = live.copy(alarm = synced.copy(name = "\uD83D\uDC8A".repeat(SyncCodec.MAX_NAME_CHARS / 2)))
        val bytes = SyncCodec.encode(message(SyncRecord.Definition(longest, ScheduleReport(ScheduleReport.State.DENIED, reason = "r".repeat(200)))))
        assertTrue("${bytes.size} bytes", bytes.size <= SyncCodec.MAX_MESSAGE_BYTES)
        try {
            SyncCodec.encode(message(SyncRecord.Definition(live.copy(alarm = synced.copy(name = "x".repeat(SyncCodec.MAX_NAME_CHARS + 1))), null)))
            fail("a name over the limit was encoded")
        } catch (expected: IllegalArgumentException) {
            // The encoder refuses what the decoder would refuse.
        }
    }

    @Test
    fun anInventoryOfManyAlarmsIsSplitIntoPartsThatEachFit() {
        val entries = (1..1_000).map { i -> DigestEntry("%08x-0000-4000-8000-%012x".format(i, i), Rank(i % 7 == 0, Revision(i.toLong() * 1_000_000_000L, watch))) }
        val parts = SyncCodec.helloParts(inventory, 99, entries)
        assertEquals("ceil(1000 / ${SyncCodec.MAX_DIGEST_ENTRIES})", 3, parts.size)
        assertEquals(entries, parts.flatMap { it.entries })
        parts.forEachIndexed { i, hello ->
            assertEquals(i + 1, hello.part)
            assertEquals(3, hello.parts)
            val bytes = SyncCodec.encode(message(SyncRecord.Greeting(hello)))
            assertTrue("part ${i + 1}: ${bytes.size} bytes", bytes.size <= SyncCodec.MAX_MESSAGE_BYTES)
        }
        assertEquals("an empty inventory is one empty part", listOf(Hello(inventory, 1, 1, 5, emptyList())), SyncCodec.helloParts(inventory, 5, emptyList()))
    }

    // ---- No names in logs ----

    @Test
    fun noRecordShowsANameInItsLogForm() {
        for (m in everyKind) assertFalse(m.toString(), m.toString().contains("pills"))
    }
}
