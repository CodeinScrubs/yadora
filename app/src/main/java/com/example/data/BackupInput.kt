package com.example.data

import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONObject
import java.io.Reader

/** Limits are per restore. The two-year regression fixture has 2,432 topics, 26,033 reviews,
 * 52,085 events and ~14.3 million characters in record values. Counts alone miss large notes.
 * The budget is an admission limit, not a measurement of ART heap usage. */
internal class BackupInput {
    companion object {
        const val LIMIT_MESSAGE = "Backup exceeds safe restore limits"
    }

    class Limit : IllegalArgumentException(LIMIT_MESSAGE)

    private val sections = HashSet<String>()
    private val limits = Limits()

    /** The serializer and the restore parser must charge the same fields and rows. Manual archive
     * export can run past the limit, but may not advertise the result as a recoverable backup. */
    class Limits(private val archive: Boolean = false) {
        private var remaining = 96L * 1024 * 1024
        var withinLimits = true
            private set

        private fun charge(bytes: Long, oversized: Boolean) {
            remaining -= bytes
            if (oversized || remaining < 0) {
                withinLimits = false
                if (!archive) throw Limit()
            }
        }

        fun text(name: String, value: String?) {
            if (value == null) return
            val limit = when (name) {
                "notes", "recallPrompt", "source", "detail" -> 128 * 1024
                else -> 16 * 1024
            }
            charge(value.length * 2L, value.length > limit)
        }

        fun rows(section: String, total: Int, added: Int = total) {
            when (section) {
                "subjects", "systems" -> charge(added * 256L, total > 4096)
                "studyUnits" -> charge(added * 896L, total > 20_000)
                "reviewLogs" -> charge(added * 768L, total > 100_000)
                "eventLogs" -> charge(added * 256L, total > 200_000)
                "memoryParameterSets" -> charge(added * 384L, total > 4096)
                else -> error("Unexpected backup section")
            }
        }
    }

    // Android JSONObject.optInt/optLong silently truncate fractions, coerce strings and wrap large
    // Longs. Validate integer fields before these conversions. Older versions can omit optional keys.
    private fun integerField(name: String): Boolean = when (name) {
        "id", "unitId", "studyUnitId", "subjectId", "systemId", "parameterSetId", "comparedWithSetId",
        "createdAt", "updatedAt", "studiedAt", "lastReviewedAt", "nextReviewAt", "deferredUntil", "modelDueAt",
        "deletedAt", "understandingDueAt", "activatedAt", "retiredAt", "reviewedAt", "loggedAt", "at", "reviewDurationMs",
        "exam_date" -> true
        else -> false
    }

    private fun countField(name: String): Boolean = when (name) {
        "studyMinutes", "reviewCount", "lapseCount", "questionsCorrect", "questionsTotal", "keyPointsTotal",
        "keyPointsRecalled", "wasImportantAtReview", "availableReviews", "trainReviews", "testReviews",
        "reminder_hour", "reminder_minute" -> true
        else -> false
    }

    private fun scalar(reader: JsonReader, name: String): Any {
        val count = countField(name)
        if ((!count && !integerField(name)) || reader.peek() == JsonToken.NULL) {
            return with(JsonStreams) { reader.readValue() }
        }
        val value = integer(reader, name)
        if (count) require(value in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) { "Count out of range in $name" }
        return value
    }

    fun integer(reader: JsonReader, name: String): Long {
        require(reader.peek() == JsonToken.NUMBER) { "Invalid number in backup field $name" }
        val raw = reader.nextString()
        raw.toLongOrNull()?.let { return it }
        // Accept equivalent spellings such as 20.0 without rounding through Double. A nonzero
        // Long has at most 19 digits and Guard bounds the entire number token to 128 characters.
        val decimal = java.math.BigDecimal(raw)
        if (decimal.signum() == 0) return 0L
        require(decimal.scale() in -18..128) { "Invalid exponent in backup field $name" }
        return try {
            decimal.longValueExact()
        } catch (e: ArithmeticException) {
            throw IllegalArgumentException("Expected an integer in backup field $name", e)
        }
    }

    fun section(reader: JsonReader): String {
        val name = reader.nextName()
        if (name.length > 128 || sections.size >= 64) throw Limit()
        require(sections.add(name)) { "Duplicate backup section" }
        return name
    }

    fun record(reader: JsonReader): JSONObject {
        // All Yadora backup rows, including preferences, have scalar fields. Do not materialize
        // unknown subtrees into a JSONObject. Unknown top-level sections are streamed past.
        val row = JSONObject()
        reader.beginObject()
        while (reader.hasNext()) {
            val name = reader.nextName()
            if (name.length > 128 || row.length() >= 128) throw Limit()
            require(!row.has(name)) { "Duplicate backup field" }
            require(reader.peek() != JsonToken.BEGIN_ARRAY && reader.peek() != JsonToken.BEGIN_OBJECT) {
                "Nested backup field"
            }
            val value = scalar(reader, name)
            if (value is String) limits.text(name, value)
            row.put(name, value)
        }
        reader.endObject()
        return row
    }

    fun records(reader: JsonReader, section: String, consume: (Int, JSONObject) -> Unit) {
        reader.beginArray()
        var index = 0
        while (reader.hasNext()) {
            limits.rows(section, total = index + 1, added = 1)
            consume(index++, record(reader))
        }
        reader.endArray()
    }

    /** Bound a token before JsonReader can allocate a string for it, even in a skipped section.
     * JSON syntax is still checked by JsonReader. State survives buffer boundaries and escaped quotes. */
    class Guard(private val source: Reader) : Reader() {
        private var quoted = false
        private var escaped = false
        private var depth = 0
        private var length = 0

        override fun read(buffer: CharArray, offset: Int, count: Int): Int {
            val n = source.read(buffer, offset, count)
            if (n <= 0) return n
            for (i in offset until offset + n) {
                val c = buffer[i]
                if (quoted) {
                    if (escaped) escaped = false
                    else if (c == '\\') escaped = true
                    else if (c == '"') { quoted = false; length = 0 }
                    // Six encoded characters per UTF-16 code unit is the longest JSON escape.
                    if (++length > 6 * 128 * 1024 + 1) throw Limit()
                } else when (c) {
                    '"' -> { quoted = true; length = 0 }
                    '[', '{' -> { if (++depth > 12) throw Limit(); length = 0 }
                    ']', '}' -> { depth--; length = 0 }
                    ' ', '\r', '\n', '\t', ':', ',' -> length = 0
                    else -> if (++length > 128) throw Limit()
                }
            }
            return n
        }

        override fun close() = source.close()
    }
}
