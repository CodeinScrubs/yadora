package com.example.data

import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONObject
import java.io.Reader

/**
 * Reads a backup's records and refuses, before anything is replaced, a file this phone could not hold.
 *
 * What a restore can hold depends on the PHONE, so the budget is a share of the memory Android gives the app
 * ([heapBudget]), not one number for every phone. The fixed 96 MiB of 2026-12-12 would have been reached by the
 * learner's own history: a review with its two events costs about 2.4 KB by that count, so about 40,000 reviews, one to
 * three years of study. From then on no backup restored, and because the writer shared the limit, the automatic backup
 * and the copy made before a restore refused too: the phone was left without any backup exactly when it held the most.
 * So only READING is limited. A backup is always written ([BackupManager.writeBackup]): a file this phone cannot
 * restore still restores on one with more memory, and no file restores nowhere.
 */
internal class BackupInput(private val limits: Limits = Limits()) {
    companion object {
        /**
         * The most text one record may carry, in UTF-8 bytes. SQLite hands Android its rows through a 2 MB window, and a
         * row that does not fit crashes every screen that lists topics: such a row must never get into the database.
         */
        const val MAX_RECORD_TEXT_BYTES = 1_500_000

        /**
         * What the reader allows on top of [MAX_RECORD_TEXT_BYTES] for the app's OWN words in a record (its state, model,
         * study type). The limit is on what the learner wrote, and the reader counted these too: a topic saved exactly at
         * the limit made a backup that no phone would restore (an outside audit, 2026-12-27).
         */
        const val APP_WORDS_BYTES = 4_096

        /** The share of the app's memory a restore may fill; the rest is the app itself and the replacement. */
        fun heapBudget(maxMemory: Long = Runtime.getRuntime().maxMemory()): Long = maxMemory / 100 * 60

        /** Bytes [text] takes as UTF-8, which is how SQLite stores it. */
        fun utf8Size(text: String?): Long {
            var bytes = 0L
            for (c in text ?: return 0L) bytes += if (c.code < 0x80) 1 else if (c.code < 0x800 || c.isSurrogate()) 2 else 3
            return bytes
        }
    }

    /** Too LARGE for this phone. A file that is merely malformed is an ordinary [IllegalArgumentException]: "invalid backup". */
    class Limit : IllegalArgumentException("Backup exceeds what this phone can restore")

    private val sections = HashSet<String>()

    /** The section names read so far. */
    val seen: Set<String> get() = sections

    /**
     * The first record that lacks a field the current writer always writes, or holds the wrong kind of value there
     * ([BackupSchema]). Judged by [BackupManager] once the file's version is known: older formats had fewer fields.
     */
    var damage: String? = null
        private set

    /**
     * The same few words fill every review ("Good", "FSRS-6", "RECALL"): one copy of each, not one per row. It starts
     * empty in each section, or a library of thousands of topics fills it with their titles and sources and leaves no
     * room for the words of the reviews (seen on an emulator, 2026-12-22: a file that fits was refused).
     */
    private val words = HashMap<String, String>()

    /**
     * What a restore of these records keeps in memory, against [budget] bytes: Android stores ASCII text in one byte a
     * character and other text in two, and a row costs its object, its boxed numbers and its place in the id checks.
     * [enforce] false only counts, so that an export can say whether this phone could read the file back.
     */
    class Limits(private var budget: Long = heapBudget(), private val enforce: Boolean = true) {
        var withinLimits = true
            private set

        private fun refuse() {
            withinLimits = false
            if (enforce) throw Limit()
        }

        private fun charge(bytes: Long) {
            budget -= bytes
            if (budget < 0) refuse()
        }

        fun text(value: String) = charge(40L + if (value.all { it.code in 1..0x7F }) value.length.toLong() else value.length * 2L)

        /** [utf8Bytes]: the learner's own texts in one record; a reader that also counts the app's words says so. */
        fun recordText(utf8Bytes: Long, withAppWords: Boolean = false) {
            if (utf8Bytes > MAX_RECORD_TEXT_BYTES + if (withAppWords) APP_WORDS_BYTES else 0) refuse()
        }

        fun rows(section: String, added: Int) = charge(
            added * when (section) {
                "studyUnits" -> 480L
                "reviewLogs" -> 360L
                "eventLogs" -> 160L
                "subjects", "systems", "memoryParameterSets" -> 256L
                else -> error("Unexpected backup section")
            }
        )
    }

    // Android JSONObject.optInt/optLong silently truncate fractions, coerce strings and wrap large
    // Longs. Validate integer fields before these conversions. Older versions can omit optional keys.
    private fun integerField(name: String): Boolean = when (name) {
        "id", "unitId", "studyUnitId", "subjectId", "systemId", "parameterSetId", "comparedWithSetId",
        "createdAt", "updatedAt", "studiedAt", "lastReviewedAt", "nextReviewAt", "deferredUntil", "modelDueAt",
        "deletedAt", "understandingDueAt", "activatedAt", "retiredAt", "reviewedAt", "loggedAt", "at", "reviewDurationMs" -> true
        else -> false
    }

    private fun countField(name: String): Boolean = when (name) {
        "studyMinutes", "reviewCount", "lapseCount", "questionsCorrect", "questionsTotal", "keyPointsTotal",
        "keyPointsRecalled", "wasImportantAtReview", "availableReviews", "trainReviews", "testReviews" -> true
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
        require(name.length <= 128 && sections.size < 64) { "Not a Yadora backup: unexpected sections" }
        require(sections.add(name)) { "Duplicate backup section" }
        return name
    }

    /**
     * The preferences, each value as the file holds it: one that is not of its setting's kind goes back to that setting's
     * default (BackupManager), and must not cost the learner their whole restore. The reminder time and the exam date were
     * still checked here as if they were a topic's dates, and refused the file (found 2027-01-01).
     */
    fun settings(reader: JsonReader): JSONObject = record(reader, strictNumbers = false)

    fun record(reader: JsonReader, strictNumbers: Boolean = true): JSONObject {
        // All Yadora backup rows, including preferences, have scalar fields. Do not materialize
        // unknown subtrees into a JSONObject. Unknown top-level sections are streamed past.
        val row = JSONObject()
        var textBytes = 0L
        reader.beginObject()
        while (reader.hasNext()) {
            val name = reader.nextName()
            require(name.length <= 128 && row.length() < 128) { "Not a Yadora backup: unexpected fields" }
            require(!row.has(name)) { "Duplicate backup field" }
            require(reader.peek() != JsonToken.BEGIN_ARRAY && reader.peek() != JsonToken.BEGIN_OBJECT) {
                "Nested backup field"
            }
            var value = if (strictNumbers) scalar(reader, name) else with(JsonStreams) { reader.readValue() }
            if (value is String) {
                textBytes += utf8Size(value)
                limits.recordText(textBytes, withAppWords = true)
                val known = words[value]
                if (known != null) value = known
                else {
                    limits.text(value)
                    if (value.length <= 24 && words.size < 4096) words[value] = value
                }
            }
            row.put(name, value)
        }
        reader.endObject()
        return row
    }

    fun records(reader: JsonReader, section: String, consume: (Int, JSONObject) -> Unit) {
        reader.beginArray()
        words.clear()
        var index = 0
        while (reader.hasNext()) {
            limits.rows(section, added = 1)
            val row = record(reader)
            if (damage == null) BackupSchema.damagedField(section, row)?.let { damage = "$section ${index + 1}: $it" }
            consume(index++, row)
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
                    if (++length > 6 * MAX_RECORD_TEXT_BYTES + 1) throw Limit()
                } else when (c) {
                    '"' -> { quoted = true; length = 0 }
                    '[', '{' -> { require(++depth <= 12) { "Not a Yadora backup: nested too deeply" }; length = 0 }
                    ']', '}' -> { depth--; length = 0 }
                    ' ', '\r', '\n', '\t', ':', ',' -> length = 0
                    else -> require(++length <= 128) { "Not a Yadora backup: not JSON" }
                }
            }
            return n
        }

        override fun close() = source.close()
    }
}
