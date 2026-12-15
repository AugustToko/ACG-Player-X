package top.geek_studio.chenlongcould.musicplayer.sources

import android.util.JsonReader
import android.util.JsonToken
import java.io.StringReader
import org.json.JSONArray
import org.json.JSONObject

/** Stored documents are replaced as a whole. Never discard trailing data or unknown fields. */
internal fun storedSourceDocument(raw: String): JSONObject {
    checkSourceJsonDepth(raw)
    return JsonReader(StringReader(raw)).use { reader ->
        val root = reader.readStoredValue() as? JSONObject ?: error("Missing document")
        require(reader.peek() == JsonToken.END_DOCUMENT)
        root
    }
}

// JSONTokener silently replaces duplicate object members on Android. For example, a second
// "sources" array could hide all configured services and the next edit would discard them.
// These local schemas contain integers only. Read their tokens exactly, without coercing text,
// floating-point values or overflowing longs to valid IDs, versions, durations or positions.
private fun JsonReader.readStoredValue(): Any = when (peek()) {
    JsonToken.BEGIN_OBJECT -> {
        val result = JSONObject()
        beginObject()
        while (hasNext()) {
            val key = nextName()
            require(!result.has(key))
            result.put(key, readStoredValue())
        }
        endObject()
        result
    }
    JsonToken.BEGIN_ARRAY -> {
        val result = JSONArray()
        beginArray()
        while (hasNext()) result.put(readStoredValue())
        endArray()
        result
    }
    JsonToken.NUMBER -> nextString().let { it.toIntOrNull() ?: it.toLong() }
    JsonToken.STRING -> nextString()
    JsonToken.BOOLEAN -> nextBoolean()
    JsonToken.NULL -> {
        nextNull()
        JSONObject.NULL
    }
    else -> error("Missing value")
}

internal fun JSONObject.requireStoredKeys(expected: Set<String>) {
    require(length() == expected.size && expected.all(::has))
}
