package com.example.data

import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONObject
import java.io.Reader

/** Limits are per restore. The two-year regression fixture has 2,432 topics, 26,033 reviews,
 * 52,085 events and ~14.3 million characters in record values. Counts alone miss large notes.
 * The budget is an admission limit, not a measurement of ART heap usage. */
internal class BackupInput {
    class Limit : IllegalArgumentException("Backup exceeds safe restore limits")

    private val sections = HashSet<String>()
    private var budget = 96L * 1024 * 1024

    private fun charge(bytes: Long) {
        budget -= bytes
        if (budget < 0) throw Limit()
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
            val value = with(JsonStreams) { reader.readValue() }
            if (value is String) {
                val limit = when (name) {
                    "notes", "recallPrompt", "source", "detail" -> 128 * 1024
                    else -> 16 * 1024
                }
                if (value.length > limit) throw Limit()
                charge(value.length * 2L)
            }
            row.put(name, value)
        }
        reader.endObject()
        return row
    }

    fun records(reader: JsonReader, section: String, consume: (Int, JSONObject) -> Unit) {
        val (limit, cost) = when (section) {
            "subjects", "systems" -> 4096 to 256L
            "studyUnits" -> 20_000 to 896L
            "reviewLogs" -> 100_000 to 768L
            "eventLogs" -> 200_000 to 256L
            "memoryParameterSets" -> 4096 to 384L
            else -> error("Unexpected backup section")
        }
        reader.beginArray()
        var index = 0
        while (reader.hasNext()) {
            if (index >= limit) throw Limit()
            charge(cost)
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
