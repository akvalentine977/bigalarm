package com.akvalentine.bigalarm.core

/**
 * The backup file format: every alarm as JSON, so the alarms can be taken off the watch and put
 * back. Pure Kotlin (no Android JSON classes) so the same code is unit-tested on the JVM and runs
 * on the watch.
 *
 * A backup is one object: [FORMAT] under `format`, [VERSION] under `version`, the time of the export
 * (epoch millis) under `exportedAt`, and `alarms`, a list with one object per alarm carrying every
 * field of [Alarm] and [Repeat] except the row id. The repeat is written flat, its type by name
 * (`repeatType`), never by ordinal. One alarm per line, so the file can be read and diffed as text.
 *
 * An alarm may also carry its identity's `uuid` ([AlarmIdentity]), last on its line; the app's
 * export writes it for every alarm, so a restore keeps each alarm's identity. It is optional and
 * the format is still version 1: files written before it are read as they always were, and the
 * build of the app before it, which ignores keys it does not know, still reads files that have it.
 *
 * Decoding is all or nothing: a file that is not JSON, not this format, from a newer version, or
 * has a field missing or out of range is refused as a whole with a [Reason] and a detail, and no
 * alarm of it is returned. So is a malformed uuid, or one that two alarms share. Keys this reader
 * does not know are ignored.
 */
object AlarmBackup {
    const val FORMAT = "bigalarm-alarms"
    const val VERSION = 1

    /** Why a backup was refused. The words shown to the user are chosen by the UI. */
    enum class Reason {
        /** The text is not JSON at all (or is nested deeper than any backup is). */
        NOT_JSON,

        /** JSON, but not an object whose `format` is [FORMAT]. */
        WRONG_FORMAT,

        /** Written by a newer version of the format than this app reads. */
        NEWER_VERSION,

        /** A field is missing, of the wrong type or out of range; the detail names it. */
        BAD_FIELD,
    }

    /** Typed outcome of [decode]. */
    sealed interface Decoded {
        /**
         * The whole file was valid; [alarms] are in file order with id 0, and [uuids] holds each
         * one's uuid, or null where the file has none.
         */
        data class Ok(
            val alarms: List<Alarm>,
            val version: Int,
            val exportedAt: Long,
            val uuids: List<String?> = alarms.map { null },
        ) : Decoded

        /** Nothing of the file may be used. */
        data class Refused(val reason: Reason, val detail: String) : Decoded
    }

    // The keys of one alarm. AlarmBackupTest compares them with the fields of Alarm and Repeat.
    private const val NAME = "name"
    private const val HOUR = "hour"
    private const val MINUTE = "minute"
    private const val ENABLED = "enabled"
    private const val REPEAT_TYPE = "repeatType"
    private const val DAYS_MASK = "daysMask"
    private const val INTERVAL_DAYS = "intervalDays"
    private const val ANCHOR_EPOCH_DAY = "anchorEpochDay"
    private const val VIBRATE = "vibrate"
    private const val SOUND = "sound"
    private const val SNOOZED_UNTIL = "snoozedUntil"
    private const val CREATED_AT = "createdAt"
    private const val SNOOZE_MINUTES = "snoozeMinutes"
    private const val RING_UNTIL_DISMISSED = "ringUntilDismissed"

    // Not a field of Alarm: the identity's uuid, optional. AlarmBackupIdentityTest checks it.
    private const val UUID = "uuid"

    /**
     * [alarms] as a backup made at [exportedAt] (epoch millis). Row ids are not written. [uuids]
     * gives each alarm's uuid, written where it is not null.
     */
    fun encode(alarms: List<Alarm>, exportedAt: Long, uuids: List<String?> = alarms.map { null }): String = buildString {
        require(uuids.size == alarms.size) { "${uuids.size} uuids for ${alarms.size} alarms" }
        append("{\n")
        append("  \"format\": ").append(Json.quote(FORMAT)).append(",\n")
        append("  \"version\": ").append(VERSION).append(",\n")
        append("  \"exportedAt\": ").append(exportedAt).append(",\n")
        append("  \"alarms\": [\n")
        alarms.forEachIndexed { i, alarm ->
            append("    ").append(encodeAlarm(alarm, uuids[i]))
            append(if (i < alarms.lastIndex) ",\n" else "\n")
        }
        append("  ]\n")
        append("}\n")
    }

    private fun encodeAlarm(alarm: Alarm, uuid: String?): String {
        val members = listOfNotNull(
            NAME to Json.quote(alarm.name),
            HOUR to alarm.hour.toString(),
            MINUTE to alarm.minute.toString(),
            ENABLED to alarm.enabled.toString(),
            REPEAT_TYPE to Json.quote(alarm.repeat.type.name),
            DAYS_MASK to alarm.repeat.daysMask.toString(),
            INTERVAL_DAYS to alarm.repeat.intervalDays.toString(),
            ANCHOR_EPOCH_DAY to alarm.repeat.anchorEpochDay.toString(),
            VIBRATE to alarm.vibrate.toString(),
            SOUND to alarm.sound.toString(),
            SNOOZED_UNTIL to alarm.snoozedUntil.toString(),
            CREATED_AT to alarm.createdAt.toString(),
            SNOOZE_MINUTES to alarm.snoozeMinutes.toString(),
            RING_UNTIL_DISMISSED to alarm.ringUntilDismissed.toString(),
            uuid?.let { UUID to Json.quote(it) },
        )
        // A null Long or Int prints as "null", which is the JSON for it.
        return members.joinToString(", ", "{", "}") { (key, value) -> "${Json.quote(key)}: $value" }
    }

    /** Reads a backup made by [encode] (or by hand in the same format); see [Decoded]. */
    fun decode(text: String): Decoded {
        val root = try {
            Json.parse(text)
        } catch (e: Json.SyntaxError) {
            return Decoded.Refused(Reason.NOT_JSON, e.message ?: "not JSON")
        }
        if (root !is Map<*, *>) return Decoded.Refused(Reason.WRONG_FORMAT, "the text is not a JSON object")
        val format = root["format"]
        if (format != FORMAT) {
            return Decoded.Refused(Reason.WRONG_FORMAT, "format is ${describe(root, "format")}, not \"$FORMAT\"")
        }
        return try {
            val top = Fields(root, "the file")
            val version = top.int("version", 1..Int.MAX_VALUE)
            if (version > VERSION) {
                return Decoded.Refused(Reason.NEWER_VERSION, "version $version is newer than $VERSION, the newest this app reads")
            }
            val exportedAt = top.long("exportedAt")
            val list = root["alarms"] as? List<*> ?: throw BadField("the file: alarms is ${describe(root, "alarms")}, not a list")
            val alarms = mutableListOf<Alarm>()
            val uuids = mutableListOf<String?>()
            val firstWith = HashMap<String, Int>()
            list.forEachIndexed { i, item ->
                val where = "alarm ${i + 1}"
                val fields = Fields(item as? Map<*, *> ?: throw BadField("$where is not an object"), where)
                alarms += decodeAlarm(fields)
                val uuid = decodeUuid(fields)
                if (uuid != null) {
                    firstWith.putIfAbsent(uuid, i + 1)?.let { throw BadField("$where: $UUID $uuid is also alarm $it's") }
                }
                uuids += uuid
            }
            Decoded.Ok(alarms, version, exportedAt, uuids)
        } catch (e: BadField) {
            Decoded.Refused(Reason.BAD_FIELD, e.message!!)
        }
    }

    private fun decodeAlarm(f: Fields): Alarm {
        val typeName = f.string(REPEAT_TYPE)
        val type = RepeatType.entries.firstOrNull { it.name == typeName }
            ?: throw BadField("${f.where}: $REPEAT_TYPE \"$typeName\" is not one of ${RepeatType.entries.joinToString()}")
        return Alarm(
            name = f.string(NAME),
            hour = f.int(HOUR, 0..23),
            minute = f.int(MINUTE, 0..59),
            enabled = f.boolean(ENABLED),
            repeat = Repeat(
                type = type,
                daysMask = f.int(DAYS_MASK, 0..Repeat.ALL_DAYS),
                intervalDays = f.int(INTERVAL_DAYS, 1..Int.MAX_VALUE),
                anchorEpochDay = f.longOrNull(ANCHOR_EPOCH_DAY),
            ),
            vibrate = f.boolean(VIBRATE),
            sound = f.boolean(SOUND),
            snoozedUntil = f.longOrNull(SNOOZED_UNTIL),
            createdAt = f.long(CREATED_AT),
            snoozeMinutes = f.intOrNull(SNOOZE_MINUTES, 1..Int.MAX_VALUE),
            ringUntilDismissed = f.boolean(RING_UNTIL_DISMISSED),
        )
    }

    /** The alarm's uuid: absent or null is none; anything else must be a uuid as this app writes them. */
    private fun decodeUuid(f: Fields): String? {
        val uuid = f.optionalString(UUID) ?: return null
        if (!AlarmIdentity.isUuid(uuid)) throw BadField("${f.where}: $UUID ${Json.quote(uuid)} is not a uuid in lowercase 8-4-4-4-12 form")
        return uuid
    }

    private class BadField(message: String) : Exception(message)

    private fun describe(obj: Map<*, *>, key: String): String = when {
        !obj.containsKey(key) -> "missing"
        else -> when (val v = obj[key]) {
            null -> "null"
            is String -> Json.quote(v)
            is Json.Number -> v.text
            is Boolean -> v.toString()
            is List<*> -> "a list"
            else -> "an object"
        }
    }

    /** Typed, range-checked reads of one object's members; any failure is a [BadField]. */
    private class Fields(private val obj: Map<*, *>, val where: String) {

        private fun present(key: String): Any? {
            if (!obj.containsKey(key)) throw BadField("$where: $key is missing")
            return obj[key]
        }

        private fun wrong(key: String, wanted: String): Nothing =
            throw BadField("$where: $key is ${describe(obj, key)}, not $wanted")

        fun string(key: String): String = present(key) as? String ?: wrong(key, "text")

        /** Absent or null is null; otherwise it must be text. */
        fun optionalString(key: String): String? = if (obj[key] == null) null else string(key)

        fun boolean(key: String): Boolean = present(key) as? Boolean ?: wrong(key, "true or false")

        fun long(key: String): Long = (present(key) as? Json.Number)?.text?.toLongOrNull() ?: wrong(key, "a whole number")

        fun longOrNull(key: String): Long? = if (present(key) == null) null else long(key)

        fun int(key: String, range: IntRange): Int {
            val value = (present(key) as? Json.Number)?.text?.toIntOrNull() ?: wrong(key, "a whole number")
            if (value !in range) {
                val bounds = if (range.last == Int.MAX_VALUE) "at least ${range.first}" else "${range.first} to ${range.last}"
                throw BadField("$where: $key $value is out of range ($bounds)")
            }
            return value
        }

        fun intOrNull(key: String, range: IntRange): Int? = if (present(key) == null) null else int(key, range)
    }
}

/**
 * A small, strict JSON reader and the string quoting [AlarmBackup] writes with. Objects become
 * maps (a repeated key is an error), arrays lists, strings [String], true and false [Boolean],
 * null null, and numbers [Number] holding their text, so the caller decides what a whole number is.
 * Nesting is limited to [MAX_DEPTH], so hostile input cannot exhaust the stack.
 */
internal object Json {
    private const val MAX_DEPTH = 32

    class SyntaxError(message: String) : Exception(message)

    /** A JSON number, kept as written. */
    class Number(val text: String) {
        override fun equals(other: Any?) = other is Number && other.text == text
        override fun hashCode() = text.hashCode()
        override fun toString() = text
    }

    fun parse(text: String): Any? = Parser(text).parseDocument()

    /** [s] as a JSON string literal; control characters and lone surrogates are escaped. */
    fun quote(s: String): String = buildString(s.length + 2) {
        append('"')
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c == '"' -> append("\\\"")
                c == '\\' -> append("\\\\")
                c == '\n' -> append("\\n")
                c == '\r' -> append("\\r")
                c == '\t' -> append("\\t")
                c == '\b' -> append("\\b")
                c == '\u000C' -> append("\\f")
                c < ' ' -> append(unicodeEscape(c))
                c.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate() -> {
                    append(c).append(s[i + 1])
                    i++
                }
                // A lone surrogate cannot be written as UTF-8; escaped, it survives the round trip.
                c.isSurrogate() -> append(unicodeEscape(c))
                else -> append(c)
            }
            i++
        }
        append('"')
    }

    // Not String.format: hex digits must not depend on the default locale.
    private fun unicodeEscape(c: Char): String = "\\u" + Integer.toHexString(c.code).padStart(4, '0')

    private class Parser(private val s: String) {
        private var pos = 0

        fun parseDocument(): Any? {
            if (s.startsWith('\uFEFF')) pos = 1
            val value = parseValue(0)
            skipWhitespace()
            if (pos != s.length) fail("unexpected text after the end")
            return value
        }

        private fun fail(what: String): Nothing = throw SyntaxError("$what at character ${pos + 1}")

        private fun skipWhitespace() {
            while (pos < s.length && (s[pos] == ' ' || s[pos] == '\n' || s[pos] == '\r' || s[pos] == '\t')) pos++
        }

        private fun parseValue(depth: Int): Any? {
            skipWhitespace()
            if (pos >= s.length) fail("unexpected end")
            return when (val c = s[pos]) {
                '{' -> parseObject(depth + 1)
                '[' -> parseArray(depth + 1)
                '"' -> parseString()
                't' -> literal("true", true)
                'f' -> literal("false", false)
                'n' -> literal("null", null)
                else -> if (c == '-' || c in '0'..'9') parseNumber() else fail("unexpected '$c'")
            }
        }

        private fun literal(word: String, value: Any?): Any? {
            if (!s.startsWith(word, pos)) fail("unexpected text")
            pos += word.length
            return value
        }

        private fun parseObject(depth: Int): Map<String, Any?> {
            if (depth > MAX_DEPTH) fail("nested too deeply")
            pos++ // {
            val result = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (pos < s.length && s[pos] == '}') {
                pos++
                return result
            }
            while (true) {
                skipWhitespace()
                if (pos >= s.length || s[pos] != '"') fail("expected a key")
                val key = parseString()
                if (result.containsKey(key)) fail("repeated key \"$key\"")
                skipWhitespace()
                if (pos >= s.length || s[pos] != ':') fail("expected ':'")
                pos++
                result[key] = parseValue(depth)
                skipWhitespace()
                if (pos >= s.length) fail("unexpected end")
                when (s[pos++]) {
                    ',' -> continue
                    '}' -> return result
                    else -> {
                        pos--
                        fail("expected ',' or '}'")
                    }
                }
            }
        }

        private fun parseArray(depth: Int): List<Any?> {
            if (depth > MAX_DEPTH) fail("nested too deeply")
            pos++ // [
            val result = ArrayList<Any?>()
            skipWhitespace()
            if (pos < s.length && s[pos] == ']') {
                pos++
                return result
            }
            while (true) {
                result += parseValue(depth)
                skipWhitespace()
                if (pos >= s.length) fail("unexpected end")
                when (s[pos++]) {
                    ',' -> continue
                    ']' -> return result
                    else -> {
                        pos--
                        fail("expected ',' or ']'")
                    }
                }
            }
        }

        private fun parseString(): String {
            pos++ // opening quote
            val out = StringBuilder()
            while (true) {
                if (pos >= s.length) fail("unterminated string")
                val c = s[pos++]
                when {
                    c == '"' -> return out.toString()
                    c == '\\' -> {
                        if (pos >= s.length) fail("unterminated string")
                        when (val e = s[pos++]) {
                            '"' -> out.append('"')
                            '\\' -> out.append('\\')
                            '/' -> out.append('/')
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                if (pos + 4 > s.length) fail("short \\u escape")
                                val code = s.substring(pos, pos + 4).toIntOrNull(16) ?: fail("bad \\u escape")
                                out.append(code.toChar())
                                pos += 4
                            }
                            else -> {
                                pos--
                                fail("unknown escape '\\$e'")
                            }
                        }
                    }
                    c < ' ' -> {
                        pos--
                        fail("control character in a string")
                    }
                    else -> out.append(c)
                }
            }
        }

        private fun parseNumber(): Number {
            val start = pos
            if (s[pos] == '-') pos++
            when {
                pos < s.length && s[pos] == '0' -> pos++
                pos < s.length && s[pos] in '1'..'9' -> while (pos < s.length && s[pos] in '0'..'9') pos++
                else -> fail("bad number")
            }
            if (pos < s.length && s[pos] == '.') {
                pos++
                if (pos >= s.length || s[pos] !in '0'..'9') fail("bad number")
                while (pos < s.length && s[pos] in '0'..'9') pos++
            }
            if (pos < s.length && (s[pos] == 'e' || s[pos] == 'E')) {
                pos++
                if (pos < s.length && (s[pos] == '+' || s[pos] == '-')) pos++
                if (pos >= s.length || s[pos] !in '0'..'9') fail("bad number")
                while (pos < s.length && s[pos] in '0'..'9') pos++
            }
            // "07" is not JSON: after a leading 0 only '.', 'e' or the end of the number may follow.
            if (pos < s.length && s[pos] in '0'..'9') fail("bad number")
            return Number(s.substring(start, pos))
        }
    }
}
