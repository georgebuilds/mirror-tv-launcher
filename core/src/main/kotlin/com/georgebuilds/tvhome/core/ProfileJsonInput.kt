package com.georgebuilds.tvhome.core

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer

/** Intake and top-level policy for external v1 profile documents. */
object ProfileJsonInput {
    private const val MAX_BYTES = 512 * 1024

    enum class Token { BEGIN_ARRAY, END_ARRAY, BEGIN_OBJECT, END_OBJECT, NAME, STRING, NUMBER, BOOLEAN, NULL, END_DOCUMENT }

    enum class Field { HOME, ITEMS, APPEARANCE, PANELS, SCREEN_REST, SCHEDULE, DEVICES }

    /** The cursor preserves member order, duplicates and the text of numeric tokens. */
    interface Tokens {
        fun beginArray()
        fun endArray()
        fun beginObject()
        fun endObject()
        fun hasNext(): Boolean
        fun nextName(): String
        fun peek(): Token
        fun nextString(): String
        fun nextBoolean(): Boolean
        fun nextNull()
    }

    data class Envelope(val schemaUrl: String?, val meta: ProfileMeta?)

    /** Buffer at most 512 KiB, decode with strict UTF-8, and check string escapes before parsing. */
    fun readSource(stream: InputStream): String {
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
        return source
    }

    fun checkStrings(source: String) {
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

    fun rejectCredentialKey(field: String) {
        require(!FleetProfile.isCredentialKey(field)) {
            "Credential fields are not allowed in profile files."
        }
    }

    /** Consume members in source order. [readField] consumes the current value on the same cursor. */
    fun readEnvelope(reader: Tokens, readField: (Field) -> Unit): Envelope {
        var version = 0
        var schemaUrl: String? = null
        var meta: ProfileMeta? = null
        val fields = mutableSetOf<String>()

        reader.beginObject()
        while (reader.hasNext()) {
            val field = reader.nextName()
            rejectCredentialKey(field)
            require(fields.add(field)) { "Duplicate profile field: $field." }
            when (field) {
                "\$schema" -> {
                    require(reader.peek() == Token.STRING) { "Expected a schema URL string." }
                    val value = reader.nextString()
                    require(FleetProfile.isValidSchemaUrl(value)) { "Invalid schema URL." }
                    schemaUrl = value
                }
                "version" -> {
                    require(reader.peek() == Token.NUMBER) { "Expected profile version 1." }
                    require(reader.nextString() == "1") { "Expected profile version 1." }
                    version = CANONICAL_PROFILE_VERSION
                }
                "meta" -> meta = readMeta(reader)
                "home" -> readField(Field.HOME)
                "items" -> readField(Field.ITEMS)
                "appearance" -> readField(Field.APPEARANCE)
                "panels" -> readField(Field.PANELS)
                "screenRest" -> readField(Field.SCREEN_REST)
                "schedule" -> readField(Field.SCHEDULE)
                "devices" -> readField(Field.DEVICES)
                else -> throw IllegalArgumentException("Unexpected profile field: $field.")
            }
        }
        reader.endObject()
        require(version == CANONICAL_PROFILE_VERSION && reader.peek() == Token.END_DOCUMENT) {
            "Incomplete profile."
        }
        return Envelope(schemaUrl, meta)
    }

    /** Read the explicit Screen Rest fields. The caller handles defaults and any enclosing rule. */
    fun readScreenRestPatch(reader: Tokens): ScreenRestPatch {
        require(reader.peek() == Token.BEGIN_OBJECT) { "Expected a screenRest object." }
        var idleMinutes: Int? = null
        var showClock: Boolean? = null
        var showPanels: Boolean? = null
        val seen = mutableSetOf<String>()
        reader.beginObject()
        while (reader.hasNext()) {
            val field = reader.nextName()
            rejectCredentialKey(field)
            require(seen.add(field)) { "Duplicate screenRest field: $field." }
            when (field) {
                "idleMinutes" -> {
                    require(reader.peek() == Token.NUMBER) { "Unsupported screenRest idleMinutes." }
                    idleMinutes = when (reader.nextString()) {
                        "0" -> 0
                        "5" -> 5
                        "10" -> 10
                        "15" -> 15
                        "30" -> 30
                        else -> throw IllegalArgumentException("Unsupported screenRest idleMinutes.")
                    }
                }
                "showClock" -> {
                    require(reader.peek() == Token.BOOLEAN) { "Expected boolean for showClock." }
                    showClock = reader.nextBoolean()
                }
                "showPanels" -> {
                    require(reader.peek() == Token.BOOLEAN) { "Expected boolean for showPanels." }
                    showPanels = reader.nextBoolean()
                }
                else -> throw IllegalArgumentException("Unexpected screenRest field: $field.")
            }
        }
        reader.endObject()
        return ScreenRestPatch(idleMinutes = idleMinutes, showClock = showClock, showPanels = showPanels)
    }

    private fun readMeta(reader: Tokens): ProfileMeta {
        require(reader.peek() == Token.BEGIN_OBJECT) { "Expected a meta object." }
        var name: String? = null
        var revision: String? = null
        var source: String? = null
        val seen = mutableSetOf<String>()
        reader.beginObject()
        while (reader.hasNext()) {
            val field = reader.nextName()
            rejectCredentialKey(field)
            require(seen.add(field)) { "Duplicate meta field: $field." }
            when (field) {
                "name" -> {
                    require(reader.peek() == Token.STRING) { "Expected a meta name string." }
                    val value = reader.nextString()
                    require(FleetProfile.isValidMetaText(value)) { "Invalid meta name." }
                    name = value
                }
                "revision" -> {
                    require(reader.peek() == Token.STRING) { "Expected a meta revision string." }
                    val value = reader.nextString()
                    require(FleetProfile.isValidMetaText(value)) { "Invalid meta revision." }
                    revision = value
                }
                "source" -> {
                    require(reader.peek() == Token.STRING) { "Expected a meta source string." }
                    val value = reader.nextString()
                    require(FleetProfile.isValidMetaSource(value)) { "Invalid meta source." }
                    source = value
                }
                else -> throw IllegalArgumentException("Unexpected meta field: $field.")
            }
        }
        reader.endObject()
        return ProfileMeta(name = name, revision = revision, source = source)
    }
}
