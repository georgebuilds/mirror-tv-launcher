/*
 * Copyright (C) 2010 The Android Open Source Project
 * SPDX-License-Identifier: Apache-2.0
 * Adapted from AOSP JsonReader for the strict profile token cursor.
 */
package com.georgebuilds.tvhome.core

import com.georgebuilds.tvhome.core.ProfileJsonInput.Token
import com.georgebuilds.tvhome.core.ProfileJsonInput.Tokens
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.Reader

class MalformedProfileJsonException internal constructor(
    message: String,
    val terminalSlash: Boolean = false,
) : IOException(message)

/** Tokenizes the verified source on demand. The cursor owns the character reader. */
internal class StrictProfileJsonTokens(private val source: Reader) : Tokens, Closeable {
    private enum class Scope { DOCUMENT, AFTER_DOCUMENT, ARRAY, ARRAY_ITEMS, OBJECT, OBJECT_MEMBERS, VALUE, CLOSED }

    private val scopes = ArrayDeque(listOf(Scope.DOCUMENT))
    private val buffer = CharArray(1024)
    private var position = 0
    private var limit = 0
    private var firstLine = 1
    private var firstColumn = 1
    private var pending: Token? = null
    private var text = ""

    override fun beginArray() = expect(Token.BEGIN_ARRAY)
    override fun endArray() = expect(Token.END_ARRAY)
    override fun beginObject() = expect(Token.BEGIN_OBJECT)
    override fun endObject() = expect(Token.END_OBJECT)

    override fun hasNext(): Boolean = peek() !in END_TOKENS

    override fun nextName(): String {
        check(peek() == Token.NAME) { "Expected a name but was ${peek()}" }
        return takeText()
    }

    override fun nextString(): String {
        check(peek() in TEXT_TOKENS) { "Expected a string but was ${peek()}" }
        return takeText()
    }

    override fun nextBoolean(): Boolean {
        check(peek() == Token.BOOLEAN) { "Expected a boolean but was ${peek()}" }
        return takeText() == "true"
    }

    override fun nextNull() {
        check(peek() == Token.NULL) { "Expected null but was ${peek()}" }
        takeText()
    }

    private fun expect(expected: Token) {
        check(peek() == expected) { "Expected $expected but was ${peek()}" }
        takeText()
    }

    private fun takeText(): String {
        val consumed = text
        text = ""
        pending = null
        return consumed
    }

    override fun peek(): Token = pending ?: scan().also { pending = it }

    private fun scan(): Token = when (scopes.last()) {
        Scope.DOCUMENT -> {
            replaceScope(Scope.AFTER_DOCUMENT)
            val token = value()
            if (token !in DOCUMENT_TOKENS) {
                throw IOException("Expected JSON document to start with '[' or '{' but was $token")
            }
            token
        }
        Scope.AFTER_DOCUMENT -> try {
            value()
            throw malformed("Expected EOF")
        } catch (_: EOFException) {
            Token.END_DOCUMENT
        }
        Scope.ARRAY -> arrayToken(first = true)
        Scope.ARRAY_ITEMS -> arrayToken(first = false)
        Scope.OBJECT -> objectToken(first = true)
        Scope.OBJECT_MEMBERS -> objectToken(first = false)
        Scope.VALUE -> {
            when (nextNonSpace()) {
                ':' -> Unit
                '=' -> throw leniencyError()
                else -> throw malformed("Expected ':'")
            }
            replaceScope(Scope.OBJECT_MEMBERS)
            value()
        }
        Scope.CLOSED -> error("JsonReader is closed")
    }

    private fun arrayToken(first: Boolean): Token {
        if (first) {
            replaceScope(Scope.ARRAY_ITEMS)
        } else when (nextNonSpace()) {
            ']' -> return end(Token.END_ARRAY)
            ',' -> Unit
            ';' -> throw leniencyError()
            else -> throw malformed("Unterminated array")
        }
        return when (nextNonSpace()) {
            ']' -> if (first) end(Token.END_ARRAY) else throw leniencyError()
            ',', ';' -> throw leniencyError()
            else -> {
                rewind()
                value()
            }
        }
    }

    private fun objectToken(first: Boolean): Token {
        val next = nextNonSpace()
        if (next == '}') return end(Token.END_OBJECT)
        // Android accepts a semicolon between object members even in strict mode.
        if (first) rewind() else when (next) {
            ',', ';' -> Unit
            else -> throw malformed("Unterminated object")
        }
        if (nextNonSpace() != '"') throw leniencyError()
        text = quotedString()
        replaceScope(Scope.VALUE)
        return Token.NAME
    }

    private fun value(): Token = when (nextNonSpace()) {
        '{' -> begin(Scope.OBJECT, Token.BEGIN_OBJECT)
        '[' -> begin(Scope.ARRAY, Token.BEGIN_ARRAY)
        '\'' -> throw leniencyError()
        '"' -> {
            text = quotedString()
            Token.STRING
        }
        else -> {
            rewind()
            literal()
        }
    }

    private fun rewind() {
        // Only a final slash can leave the buffer at position zero after returning a character.
        if (position == 0) throw malformed("Unexpected slash at end of input", terminalSlash = true)
        position--
    }

    private fun replaceScope(scope: Scope) {
        scopes[scopes.lastIndex] = scope
    }

    private fun begin(scope: Scope, token: Token): Token {
        scopes.addLast(scope)
        return token
    }

    private fun end(token: Token): Token {
        scopes.removeLast()
        return token
    }

    private fun nextNonSpace(): Char {
        while (position < limit || refill(1)) {
            when (val ch = buffer[position++]) {
                ' ', '\t', '\r', '\n' -> continue
                '#' -> throw leniencyError()
                '/' -> if (position < limit || refill(1)) throw leniencyError() else return ch
                else -> return ch
            }
        }
        throw EOFException("End of input")
    }

    private fun quotedString(): String = buildString {
        while (position < limit || refill(1)) {
            when (val ch = buffer[position++]) {
                '"' -> return@buildString
                '\\' -> append(escapedCharacter())
                else -> append(ch)
            }
        }
        throw malformed("Unterminated string")
    }

    private fun escapedCharacter(): Char {
        if (position == limit && !refill(1)) throw malformed("Unterminated escape sequence")
        return when (val escape = buffer[position++]) {
            'u' -> {
                if (position + 4 > limit && !refill(4)) throw malformed("Unterminated escape sequence")
                val digits = buffer.concatToString(position, position + 4)
                position += 4
                digits.toInt(16).toChar()
            }
            'b' -> '\b'
            'f' -> '\u000c'
            'n' -> '\n'
            'r' -> '\r'
            't' -> '\t'
            else -> escape
        }
    }

    private fun literal(): Token {
        var length = 0
        var tooLong = false
        scan@ while (true) {
            while (position + length < limit) {
                when (buffer[position + length]) {
                    '/', '\\', ';', '#', '=' -> throw leniencyError()
                    '{', '}', '[', ']', ':', ',', ' ', '\t', '\r', '\n', '\u000c' -> break@scan
                }
                length++
            }
            if (length < buffer.size) {
                if (!refill(length + 1)) break
            } else {
                tooLong = true
                position += length
                length = 0
                if (!refill(1)) break
            }
        }
        if (tooLong) {
            position += length
            throw leniencyError()
        }
        if (length == 0) throw malformed("Expected literal value")
        val raw = buffer.concatToString(position, position + length)
        position += length
        return when {
            TRUE.matches(raw) -> {
                text = "true"
                Token.BOOLEAN
            }
            FALSE.matches(raw) -> {
                text = "false"
                Token.BOOLEAN
            }
            NULL.matches(raw) -> Token.NULL
            NUMBER.matches(raw) -> {
                text = raw
                Token.NUMBER
            }
            else -> throw leniencyError()
        }
    }

    private fun refill(minimum: Int): Boolean {
        for (offset in 0 until position) {
            if (buffer[offset] == '\n') {
                firstLine++
                firstColumn = 1
            } else firstColumn++
        }
        limit -= position
        buffer.copyInto(buffer, 0, position, position + limit)
        position = 0
        while (true) {
            val count = source.read(buffer, limit, buffer.size - limit)
            if (count == -1) return false
            limit += count
            if (firstLine == 1 && firstColumn == 1 && limit > 0 && buffer[0] == '\uFEFF') {
                position++
                firstColumn--
            }
            if (limit >= minimum) return true
        }
    }

    private fun leniencyError() = malformed("Use JsonReader.setLenient(true) to accept malformed JSON")

    private fun malformed(message: String, terminalSlash: Boolean = false): MalformedProfileJsonException {
        var line = firstLine
        var column = firstColumn
        for (offset in 0 until position) {
            if (buffer[offset] == '\n') {
                line++
                column = 1
            } else column++
        }
        return MalformedProfileJsonException("$message at line $line column $column", terminalSlash)
    }

    override fun close() {
        scopes.clear()
        scopes.addLast(Scope.CLOSED)
        pending = null
        text = ""
        source.close()
    }

    private companion object {
        val END_TOKENS = setOf(Token.END_ARRAY, Token.END_OBJECT)
        val TEXT_TOKENS = setOf(Token.STRING, Token.NUMBER)
        val DOCUMENT_TOKENS = setOf(Token.BEGIN_ARRAY, Token.BEGIN_OBJECT)
        // Explicit ASCII alternatives also avoid Unicode case folding on Android's regex engine.
        val TRUE = Regex("[tT][rR][uU][eE]")
        val FALSE = Regex("[fF][aA][lL][sS][eE]")
        val NULL = Regex("[nN][uU][lL][lL]")
        // Preserve the Android cursor's empty fractional part and exact numeric text.
        val NUMBER = Regex("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]*)?(?:[eE][+-]?[0-9]+)?")
    }
}
