package com.akvalentine.bigalarm.core

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * The wire format of the sync records ([SyncMessage]): UTF-8 JSON, versioned, strictly decoded.
 * Pure Kotlin. It reuses the export file's strict JSON reader and string quoting (`Json` in
 * `AlarmBackup.kt`: a repeated key is an error, nesting is bounded) and adds no dependency.
 *
 * A message is one object: `p` (the protocol name [PROTOCOL]), `v` ([VERSION]), `from` and `to`
 * (origin ids; `to` is empty only in a hello to a device not yet known), `kind` (`definition`,
 * `action`, `receipt` or `hello`) and `body`, whose members are fixed by the kind (see the
 * encoders below). Every member must be there (null where a value may be absent), no other member
 * may be, every enum is spelled out by name, and every number is range-checked: a message that
 * breaks any rule is rejected whole with a [Reason], and nothing of it is used.
 *
 * Size: one record per message. The largest definition (a name of [MAX_NAME_CHARS] characters of
 * four UTF-8 bytes each) is under 10 KB, far inside [MAX_MESSAGE_BYTES], which stays under the
 * Wear OS MessageClient limit of about 100 KB. An inventory ([Hello]) lists at most
 * [MAX_DIGEST_ENTRIES] definitions per message (about 45 KB) and is split into numbered parts
 * ([helloParts]); a device with 1,000 alarms sends three. A message over [MAX_MESSAGE_BYTES] is
 * neither sent nor read.
 *
 * Nothing here logs; the log form of every record shows ids, never names.
 */
object SyncCodec {
    const val PROTOCOL = "bigalarm-sync"
    const val VERSION = 1
    const val MAX_MESSAGE_BYTES = 96_000
    const val MAX_NAME_CHARS = 1_000
    const val MAX_DIGEST_ENTRIES = 400
    const val MAX_REASON_CHARS = 200

    /** The largest whole number a JSON reader anywhere keeps exactly (2^53 - 1). */
    const val MAX_COUNTER = 9_007_199_254_740_991L

    /** 1 Jan 2100, UTC: no instant in a record may be later. */
    const val MAX_MILLIS = 4_102_444_800_000L

    /** 1 Jan 2100 as an epoch day. */
    const val MAX_EPOCH_DAY = 47_482L
    const val MAX_INTERVAL_DAYS = 3_650
    const val MAX_SNOOZE_MINUTES = 1_440
    const val MAX_ROUND = 1_000
    const val MAX_PARTS = 63

    /** A snooze ends at most this long after the instant of its occurrence. */
    const val MAX_SNOOZE_SPAN_MILLIS = 7 * 24 * 60 * 60_000L

    enum class Reason { OVERSIZED, NOT_UTF8, NOT_JSON, WRONG_PROTOCOL, UNSUPPORTED_VERSION, BAD_FIELD, UNKNOWN_FIELD, WRONG_ORIGIN }

    sealed interface Decoded {
        data class Ok(val message: SyncMessage) : Decoded
        data class Rejected(val reason: Reason, val detail: String) : Decoded
    }

    // ---- Encoding ----

    /**
     * [message] as bytes. Throws [IllegalArgumentException] for a message this decoder would
     * refuse (a name too long, a value out of range): nothing is sent that the peer would reject.
     */
    fun encode(message: SyncMessage): ByteArray {
        val (kind, body) = when (val r = message.record) {
            is SyncRecord.Definition -> "definition" to definitionBody(r.record, r.schedule, withSchedule = true)
            is SyncRecord.Action -> "action" to actionBody(r.record)
            is SyncRecord.Ack -> "receipt" to receiptBody(r.receipt)
            is SyncRecord.Greeting -> "hello" to helloBody(r.hello)
        }
        val text = "{\"p\":\"$PROTOCOL\",\"v\":$VERSION,\"from\":${Json.quote(message.from)},\"to\":${Json.quote(message.to)},\"kind\":\"$kind\",\"body\":$body}"
        val bytes = text.toByteArray(Charsets.UTF_8)
        val check = decode(bytes)
        require(check is Decoded.Ok && check.message == message) { "not a valid sync message: ${(check as? Decoded.Rejected)?.detail ?: "changed in a round trip"}" }
        return bytes
    }

    private fun rev(r: Revision) = "{\"c\":${r.counter},\"o\":${Json.quote(r.origin)}}"

    private fun nullable(v: Long?) = v?.toString() ?: "null"

    private fun schedule(s: ScheduleReport?): String =
        if (s == null) "null" else "{\"state\":\"${s.state.name}\",\"nextAt\":${nullable(s.nextAt)},\"reason\":${s.reason?.let(Json::quote) ?: "null"}}"

    private fun alarm(a: SyncedAlarm): String =
        "{\"name\":${Json.quote(a.name)},\"hour\":${a.hour},\"minute\":${a.minute},\"enabled\":${a.enabled}," +
            "\"repeatType\":\"${a.repeat.type.name}\",\"daysMask\":${a.repeat.daysMask},\"intervalDays\":${a.repeat.intervalDays}," +
            "\"anchorEpochDay\":${nullable(a.repeat.anchorEpochDay)},\"vibrate\":${a.vibrate},\"sound\":${a.sound}," +
            "\"snoozeMinutes\":${a.snoozeMinutes?.toString() ?: "null"},\"ringUntilDismissed\":${a.ringUntilDismissed}," +
            "\"createdAt\":${a.createdAt},\"generation\":${a.generation},\"pinnedEpochDay\":${nullable(a.pinnedEpochDay)}}"

    private fun definitionBody(d: DefinitionRecord, s: ScheduleReport?, withSchedule: Boolean): String =
        "{\"uuid\":${Json.quote(d.uuid)},\"rev\":${rev(d.revision)},\"deleted\":${d.gone},\"deletedAt\":${nullable(d.deletedAt)}," +
            "\"alarm\":${d.alarm?.let(::alarm) ?: "null"}" + (if (withSchedule) ",\"schedule\":${schedule(s)}" else "") + "}"

    private fun actionBody(a: ActionRecord): String =
        "{\"event\":${Json.quote(a.eventId)},\"stamp\":${rev(a.stamp)},\"kind\":\"${a.kind.name}\",\"uuid\":${Json.quote(a.attempt.alarmUuid)}," +
            "\"generation\":${a.attempt.generation},\"nominalAt\":${a.attempt.root.nominalAt},\"round\":${a.attempt.round}," +
            "\"definition\":${rev(a.definition)},\"until\":${nullable(a.snoozeUntil)}}"

    private fun receiptBody(r: Receipt): String = when (r) {
        is Receipt.ForDefinition ->
            "{\"subject\":\"definition\",\"uuid\":${Json.quote(r.uuid)},\"rev\":${rev(r.revision)},\"outcome\":\"${r.outcome.name}\"," +
                "\"holds\":{\"deleted\":${r.holds.gone},\"rev\":${rev(r.holds.revision)}},\"schedule\":${schedule(r.schedule)}}"
        is Receipt.ForAction -> "{\"subject\":\"action\",\"event\":${Json.quote(r.eventId)},\"outcome\":\"${r.outcome.name}\"}"
    }

    private fun helloBody(h: Hello): String =
        "{\"inventory\":${Json.quote(h.inventoryId)},\"part\":${h.part},\"parts\":${h.parts},\"counter\":${h.counter},\"answer\":${h.answer}," +
            "\"entries\":[" + h.entries.joinToString(",") { "{\"uuid\":${Json.quote(it.uuid)},\"deleted\":${it.rank.gone},\"rev\":${rev(it.rank.revision)}}" } + "]}"

    /** A definition as the staging table keeps it (the body of a definition message, without a schedule). */
    fun encodeDefinition(record: DefinitionRecord): String = definitionBody(record, null, withSchedule = false)

    /** A staged definition read back, or null if the text is not one. */
    fun decodeDefinition(text: String): DefinitionRecord? = try {
        val root = Json.parse(text) as? Map<*, *> ?: throw Bad("not an object")
        definition(Obj(root, "staged", DEFINITION_STORED_KEYS))
    } catch (e: Json.SyntaxError) {
        null
    } catch (e: Bad) {
        null
    } catch (e: Unknown) {
        null
    }

    /** The inventory [entries] of [counter] as hello parts, each within [MAX_DIGEST_ENTRIES]; one empty part for none. */
    fun helloParts(inventoryId: String, counter: Long, entries: List<DigestEntry>, answer: Boolean = false): List<Hello> {
        val chunks = if (entries.isEmpty()) listOf(emptyList()) else entries.chunked(MAX_DIGEST_ENTRIES)
        require(chunks.size <= MAX_PARTS) { "an inventory of ${entries.size} definitions is too large" }
        return chunks.mapIndexed { i, chunk -> Hello(inventoryId, i + 1, chunks.size, counter, chunk, answer) }
    }

    // ---- Decoding ----

    /** [bytes] as a message, checked for form and range; who sent it to whom is [decodeFor]'s. */
    fun decode(bytes: ByteArray): Decoded {
        if (bytes.size > MAX_MESSAGE_BYTES) return Decoded.Rejected(Reason.OVERSIZED, "${bytes.size} bytes")
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: CharacterCodingException) {
            return Decoded.Rejected(Reason.NOT_UTF8, "not UTF-8")
        }
        val root = try {
            Json.parse(text)
        } catch (e: Json.SyntaxError) {
            return Decoded.Rejected(Reason.NOT_JSON, e.message ?: "not JSON")
        }
        if (root !is Map<*, *> || root["p"] != PROTOCOL) return Decoded.Rejected(Reason.WRONG_PROTOCOL, "not a $PROTOCOL message")
        return try {
            val version = (root["v"] as? Json.Number)?.text?.toIntOrNull() ?: throw Bad("v is not a whole number")
            if (version != VERSION) return Decoded.Rejected(Reason.UNSUPPORTED_VERSION, "version $version; this app reads $VERSION")
            val top = Obj(root, "message", setOf("p", "v", "from", "to", "kind", "body"))
            val from = top.uuid("from")
            val to = top.string("to", 36).also { if (it.isNotEmpty() && !AlarmIdentity.isUuid(it)) throw Bad("message: to is not a uuid") }
            val record = when (val kind = top.string("kind", 20)) {
                "definition" -> top.obj("body", DEFINITION_KEYS).let { SyncRecord.Definition(definition(it), it.schedule("schedule")) }
                "action" -> SyncRecord.Action(action(top.obj("body", ACTION_KEYS)))
                "receipt" -> SyncRecord.Ack(receipt(top.anyObj("body")))
                "hello" -> SyncRecord.Greeting(hello(top.obj("body", HELLO_KEYS)))
                else -> throw Bad("message: kind \"${kind.take(20)}\" is not one of definition, action, receipt, hello")
            }
            Decoded.Ok(SyncMessage(from, to, record))
        } catch (e: Bad) {
            Decoded.Rejected(Reason.BAD_FIELD, e.message!!)
        } catch (e: Unknown) {
            Decoded.Rejected(Reason.UNKNOWN_FIELD, e.message!!)
        }
    }

    /**
     * [decode], then the envelope against this device ([self]) and its peer ([peer], null when
     * none is known yet): a message must not be this device's own, must be addressed to it, and,
     * but for a hello (which may come from a new device, and may be addressed to nobody yet), must
     * come from the peer.
     */
    fun decodeFor(bytes: ByteArray, self: String, peer: String?): Decoded {
        val decoded = decode(bytes)
        if (decoded !is Decoded.Ok) return decoded
        val m = decoded.message
        val hello = m.record is SyncRecord.Greeting
        return when {
            m.from == self -> Decoded.Rejected(Reason.WRONG_ORIGIN, "this device's own message")
            m.to != self && !(hello && m.to.isEmpty()) -> Decoded.Rejected(Reason.WRONG_ORIGIN, "addressed to another device")
            !hello && m.from != peer -> Decoded.Rejected(Reason.WRONG_ORIGIN, "not from the peer")
            else -> decoded
        }
    }

    private val ALARM_KEYS = setOf(
        "name", "hour", "minute", "enabled", "repeatType", "daysMask", "intervalDays", "anchorEpochDay", "vibrate", "sound",
        "snoozeMinutes", "ringUntilDismissed", "createdAt", "generation", "pinnedEpochDay",
    )
    private val DEFINITION_STORED_KEYS = setOf("uuid", "rev", "deleted", "deletedAt", "alarm")
    private val DEFINITION_KEYS = DEFINITION_STORED_KEYS + "schedule"
    private val ACTION_KEYS = setOf("event", "stamp", "kind", "uuid", "generation", "nominalAt", "round", "definition", "until")
    private val HELLO_KEYS = setOf("inventory", "part", "parts", "counter", "answer", "entries")
    private val REV_KEYS = setOf("c", "o")
    private val SCHEDULE_KEYS = setOf("state", "nextAt", "reason")

    private fun definition(o: Obj): DefinitionRecord {
        val uuid = o.uuid("uuid")
        val revision = o.revision("rev", allowEmptyOrigin = true)
        val deleted = o.boolean("deleted")
        val deletedAt = o.longOrNull("deletedAt", 0..MAX_MILLIS)
        val alarmObj = o.objOrNull("alarm", ALARM_KEYS)
        if (deleted != (alarmObj == null) || deleted != (deletedAt != null)) throw Bad("${o.where}: deleted, deletedAt and alarm disagree")
        val alarm = alarmObj?.let { a ->
            val typeName = a.string("repeatType", 20)
            val type = RepeatType.entries.firstOrNull { it.name == typeName } ?: throw Bad("${a.where}: repeatType is not one of ${RepeatType.entries.joinToString()}")
            SyncedAlarm(
                name = a.string("name", MAX_NAME_CHARS),
                hour = a.int("hour", 0..23),
                minute = a.int("minute", 0..59),
                enabled = a.boolean("enabled"),
                repeat = Repeat(
                    type = type,
                    daysMask = a.int("daysMask", 0..Repeat.ALL_DAYS),
                    intervalDays = a.int("intervalDays", 1..MAX_INTERVAL_DAYS),
                    anchorEpochDay = a.longOrNull("anchorEpochDay", 0..MAX_EPOCH_DAY),
                ),
                vibrate = a.boolean("vibrate"),
                sound = a.boolean("sound"),
                snoozeMinutes = a.intOrNull("snoozeMinutes", 1..MAX_SNOOZE_MINUTES),
                ringUntilDismissed = a.boolean("ringUntilDismissed"),
                createdAt = a.long("createdAt", 0..MAX_MILLIS),
                generation = a.long("generation", 1..MAX_COUNTER),
                pinnedEpochDay = a.longOrNull("pinnedEpochDay", 0..MAX_EPOCH_DAY),
            )
        }
        return DefinitionRecord(uuid, revision, alarm, deletedAt)
    }

    private fun action(o: Obj): ActionRecord {
        val kindName = o.string("kind", 20)
        val kind = ActionKind.entries.firstOrNull { it.name == kindName } ?: throw Bad("${o.where}: kind is not DISMISS or SNOOZE")
        val nominalAt = o.long("nominalAt", 0..MAX_MILLIS)
        val until = o.longOrNull("until", 0..MAX_MILLIS)
        when (kind) {
            ActionKind.DISMISS -> if (until != null) throw Bad("${o.where}: a dismiss has no until")
            ActionKind.SNOOZE -> if (until == null || until <= nominalAt || until > nominalAt + MAX_SNOOZE_SPAN_MILLIS) {
                throw Bad("${o.where}: a snooze's until must be after its occurrence and within ${MAX_SNOOZE_SPAN_MILLIS / 86_400_000} days of it")
            }
        }
        return ActionRecord(
            eventId = o.uuid("event"),
            stamp = o.revision("stamp", allowEmptyOrigin = false),
            kind = kind,
            attempt = AttemptKey(OccurrenceKey(o.uuid("uuid"), o.long("generation", 1..MAX_COUNTER), nominalAt), o.int("round", 0..MAX_ROUND)),
            definition = o.revision("definition", allowEmptyOrigin = true),
            snoozeUntil = until,
        )
    }

    private val DEFINITION_OUTCOMES = setOf(ReceiptOutcome.APPLIED, ReceiptOutcome.DUPLICATE, ReceiptOutcome.STALE, ReceiptOutcome.DELETED)
    private val ACTION_OUTCOMES = setOf(ReceiptOutcome.APPLIED, ReceiptOutcome.DUPLICATE, ReceiptOutcome.PENDING, ReceiptOutcome.OBSOLETE)

    private fun receipt(any: Obj): Receipt {
        val subject = any.string("subject", 20)
        fun outcome(o: Obj, allowed: Set<ReceiptOutcome>): ReceiptOutcome {
            val name = o.string("outcome", 20)
            return allowed.firstOrNull { it.name == name } ?: throw Bad("${o.where}: outcome is not one of ${allowed.joinToString()}")
        }
        return when (subject) {
            "definition" -> {
                val o = any.restrictedTo(setOf("subject", "uuid", "rev", "outcome", "holds", "schedule"))
                val holds = o.obj("holds", setOf("deleted", "rev"))
                Receipt.ForDefinition(
                    uuid = o.uuid("uuid"),
                    revision = o.revision("rev", allowEmptyOrigin = true),
                    outcome = outcome(o, DEFINITION_OUTCOMES),
                    holds = Rank(holds.boolean("deleted"), holds.revision("rev", allowEmptyOrigin = true)),
                    schedule = o.schedule("schedule"),
                )
            }
            "action" -> {
                val o = any.restrictedTo(setOf("subject", "event", "outcome"))
                Receipt.ForAction(o.uuid("event"), outcome(o, ACTION_OUTCOMES))
            }
            else -> throw Bad("${any.where}: subject is not definition or action")
        }
    }

    private fun hello(o: Obj): Hello {
        val parts = o.int("parts", 1..MAX_PARTS)
        val part = o.int("part", 1..parts)
        val list = o.list("entries")
        if (list.size > MAX_DIGEST_ENTRIES) throw Bad("${o.where}: more than $MAX_DIGEST_ENTRIES entries")
        val seen = HashSet<String>()
        val entries = list.mapIndexed { i, item ->
            val e = Obj(item as? Map<*, *> ?: throw Bad("${o.where}: entry ${i + 1} is not an object"), "entry ${i + 1}", setOf("uuid", "deleted", "rev"))
            val uuid = e.uuid("uuid")
            if (!seen.add(uuid)) throw Bad("${o.where}: a uuid is listed twice")
            DigestEntry(uuid, Rank(e.boolean("deleted"), e.revision("rev", allowEmptyOrigin = true)))
        }
        return Hello(o.uuid("inventory"), part, parts, o.long("counter", 0..MAX_COUNTER), entries, o.boolean("answer"))
    }

    private class Bad(message: String) : Exception(message)
    private class Unknown(message: String) : Exception(message)

    /** Typed, range-checked reads of one object whose members must be exactly [keys]. */
    private class Obj(private val map: Map<*, *>, val where: String, keys: Set<String>?) {
        init {
            if (keys != null) {
                val extra = map.keys.filter { it !in keys }
                if (extra.isNotEmpty()) throw Unknown("$where: unknown member ${extra.first().toString().take(30)}")
            }
        }

        fun restrictedTo(keys: Set<String>) = Obj(map, where, keys)

        private fun present(key: String): Any? {
            if (!map.containsKey(key)) throw Bad("$where: $key is missing")
            return map[key]
        }

        fun string(key: String, max: Int): String {
            val s = present(key) as? String ?: throw Bad("$where: $key is not text")
            if (s.length > max) throw Bad("$where: $key is longer than $max characters")
            return s
        }

        fun uuid(key: String): String = string(key, 36).also { if (!AlarmIdentity.isUuid(it)) throw Bad("$where: $key is not a uuid") }

        fun boolean(key: String): Boolean = present(key) as? Boolean ?: throw Bad("$where: $key is not true or false")

        fun long(key: String, range: LongRange): Long {
            val v = (present(key) as? Json.Number)?.text?.toLongOrNull() ?: throw Bad("$where: $key is not a whole number")
            if (v !in range) throw Bad("$where: $key is out of range")
            return v
        }

        fun longOrNull(key: String, range: LongRange): Long? = if (present(key) == null) null else long(key, range)

        fun int(key: String, range: IntRange): Int = long(key, range.first.toLong()..range.last.toLong()).toInt()

        fun intOrNull(key: String, range: IntRange): Int? = if (present(key) == null) null else int(key, range)

        fun obj(key: String, keys: Set<String>): Obj = Obj(present(key) as? Map<*, *> ?: throw Bad("$where: $key is not an object"), key, keys)

        fun anyObj(key: String): Obj = Obj(present(key) as? Map<*, *> ?: throw Bad("$where: $key is not an object"), key, null)

        fun objOrNull(key: String, keys: Set<String>): Obj? = if (present(key) == null) null else obj(key, keys)

        fun list(key: String): List<*> = present(key) as? List<*> ?: throw Bad("$where: $key is not a list")

        fun revision(key: String, allowEmptyOrigin: Boolean): Revision {
            val r = obj(key, REV_KEYS)
            val origin = r.string("o", 36)
            if (!(origin.isEmpty() && allowEmptyOrigin) && !AlarmIdentity.isUuid(origin)) throw Bad("$key: o is not an origin id")
            return Revision(r.long("c", 1..MAX_COUNTER), origin)
        }

        fun schedule(key: String): ScheduleReport? {
            val s = objOrNull(key, SCHEDULE_KEYS) ?: return null
            val name = s.string("state", 20)
            val state = ScheduleReport.State.entries.firstOrNull { it.name == name } ?: throw Bad("$key: state is not one of ${ScheduleReport.State.entries.joinToString()}")
            val nextAt = s.longOrNull("nextAt", 0..MAX_MILLIS)
            val reason = if (s.present("reason") == null) null else s.string("reason", MAX_REASON_CHARS)
            val fits = when (state) {
                ScheduleReport.State.SCHEDULED -> nextAt != null && reason == null
                ScheduleReport.State.DENIED -> nextAt == null && reason != null
                ScheduleReport.State.OFF, ScheduleReport.State.NONE -> nextAt == null && reason == null
            }
            if (!fits) throw Bad("$key: nextAt and reason do not fit state $name")
            return ScheduleReport(state, nextAt, reason)
        }
    }
}
