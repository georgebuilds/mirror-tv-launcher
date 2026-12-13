package com.georgebuilds.tvhome.pilot

import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer

internal object LayoutProfile {
    private const val MAX_BYTES = 512 * 1024
    private fun isComponent(id: String): Boolean {
        val parts = id.split('/')
        return parts.size == 2 && parts.all { part ->
            part.split('.').all { segment ->
                segment.isNotEmpty() && Character.isJavaIdentifierStart(segment.codePointAt(0)) &&
                    segment.codePoints().allMatch { Character.isJavaIdentifierPart(it) && !Character.isIdentifierIgnorable(it) }
            }
        }
    }

    fun encode(apps: List<Target>): ByteArray {
        val profile = JSONObject().put("version", 1).put("order", JSONArray(apps.map { it.key }))
        return (profile.toString(2) + "\n").toByteArray(Charsets.UTF_8)
    }

    // Android JsonReader accepts some invalid escapes even in strict mode.
    private fun checkStrings(source: String) {
        var quoted = false
        var i = 0
        while (i < source.length) {
            val ch = source[i++]
            if (ch == '"') quoted = !quoted
            else if (quoted && ch == '\\') {
                require(i < source.length) { "Incomplete JSON escape." }
                val escape = source[i++]
                if (escape == 'u') {
                    require(i + 4 <= source.length && source.substring(i, i + 4).all { it in "0123456789abcdefABCDEF" }) {
                        "Invalid Unicode escape."
                    }
                    i += 4
                } else require(escape in "\"\\/bfnrt") { "Invalid JSON escape." }
            } else if (quoted) require(ch >= ' ') { "Unexpected control character." }
        }
    }

    fun read(stream: InputStream): List<String> {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            require(bytes.size() + count <= MAX_BYTES) { "File exceeds 512 KiB." }
            bytes.write(buffer, 0, count)
        }
        val source = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
        checkStrings(source)
        val ids = linkedSetOf<String>()
        var version = false
        var order = false
        JsonReader(source.reader()).use { reader ->
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "version" -> {
                        require(!version && reader.peek() == JsonToken.NUMBER && reader.nextString() == "1") {
                            "Expected profile version 1."
                        }
                        version = true
                    }
                    "order" -> {
                        require(!order) { "Duplicate order field." }
                        order = true
                        reader.beginArray()
                        while (reader.hasNext()) {
                            require(reader.peek() == JsonToken.STRING) { "Expected a component ID." }
                            val id = reader.nextString()
                            require(isComponent(id) && ids.add(id)) { "Invalid or duplicate component ID." }
                        }
                        reader.endArray()
                    }
                    else -> throw IllegalArgumentException("Unexpected profile field.")
                }
            }
            reader.endObject()
            require(version && order && reader.peek() == JsonToken.END_DOCUMENT) { "Incomplete profile." }
        }
        return ids.toList()
    }
}

internal data class Preview(val before: List<Target>, val after: List<Target>, val missing: List<String>) {
    companion object {
        fun build(current: List<Target>, ids: List<String>): Preview {
            val catalog = current.associateBy { it.key }
            val included = ids.toHashSet()
            return Preview(current, ids.mapNotNull(catalog::get) + current.filter { it.key !in included },
                ids.filter { it !in catalog })
        }
    }

    fun description(): String {
        val ranks = before.mapIndexed { index, app -> app.key to index + 1 }.toMap()
        val duplicateLabels = before.groupingBy { it.label }.eachCount()
        return buildString {
            appendLine("Proposed order")
            after.forEachIndexed { index, app ->
                append("${index + 1}. ${app.label}")
                if (duplicateLabels[app.label] != 1) append(" (${app.key})")
                if (ranks[app.key] != index + 1) append("  (was ${ranks[app.key]})")
                appendLine()
            }
            if (after.isEmpty()) appendLine("No TV apps installed.")
            if (missing.isNotEmpty()) append("\nUnavailable, skipped:\n" + missing.joinToString("\n"))
        }.trimEnd()
    }
}
