package com.georgebuilds.tvhome.pilot

import android.util.JsonReader
import android.util.JsonToken
import com.georgebuilds.tvhome.core.ProfileJsonInput.Token
import com.georgebuilds.tvhome.core.ProfileJsonInput.Tokens
import java.io.Closeable
import java.io.Reader

/** Adapts the existing Android cursor without consuming or buffering any additional tokens. */
internal class AndroidProfileJsonTokens(private val reader: JsonReader) : Tokens, Closeable {
    constructor(source: Reader) : this(JsonReader(source))

    override fun close() = reader.close()

    override fun beginArray() = reader.beginArray()

    override fun endArray() = reader.endArray()

    override fun beginObject() = reader.beginObject()

    override fun endObject() = reader.endObject()

    override fun hasNext(): Boolean = reader.hasNext()

    override fun nextName(): String = reader.nextName()

    override fun peek(): Token = when (reader.peek()) {
        JsonToken.BEGIN_ARRAY -> Token.BEGIN_ARRAY
        JsonToken.END_ARRAY -> Token.END_ARRAY
        JsonToken.BEGIN_OBJECT -> Token.BEGIN_OBJECT
        JsonToken.END_OBJECT -> Token.END_OBJECT
        JsonToken.NAME -> Token.NAME
        JsonToken.STRING -> Token.STRING
        JsonToken.NUMBER -> Token.NUMBER
        JsonToken.BOOLEAN -> Token.BOOLEAN
        JsonToken.NULL -> Token.NULL
        JsonToken.END_DOCUMENT -> Token.END_DOCUMENT
    }

    override fun nextString(): String = reader.nextString()

    override fun nextBoolean(): Boolean = reader.nextBoolean()

    override fun nextNull() = reader.nextNull()
}
