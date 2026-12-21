package com.georgebuilds.tvhome.core

import com.georgebuilds.tvhome.core.ProfileJsonInput.Field
import com.georgebuilds.tvhome.core.ProfileJsonInput.Token
import java.io.ByteArrayInputStream
import java.nio.charset.MalformedInputException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProfileJsonInputTest {
    @Test fun boundsBytesBeforeDecodingAndDoesNotCloseTheCallerStream() {
        val limit = 512 * 1024
        val exact = "é".repeat(limit / 2)
        val stream = object : ByteArrayInputStream(exact.encodeToByteArray()) {
            var closed = false

            override fun close() {
                closed = true
            }
        }
        assertEquals(exact, ProfileJsonInput.readSource(stream))
        assertFalse(stream.closed)
        val oversized = exact.encodeToByteArray() + byteArrayOf(0xff.toByte())
        assertEquals("File exceeds 512 KiB.", assertFailsWith<IllegalArgumentException> {
            ProfileJsonInput.readSource(oversized.inputStream())
        }.message)
        assertFailsWith<MalformedInputException> {
            ProfileJsonInput.readSource(byteArrayOf(0xc3.toByte(), '('.code.toByte()).inputStream())
        }
    }

    @Test fun validatesRawEscapesBeforeTheTokenReader() {
        val escaped = """{"name":"é 🎬 \" \\ \/ \b \f \n \r \t \uAb09"}"""
        assertEquals(escaped, ProfileJsonInput.readSource(escaped.byteInputStream()))
        val cases = listOf(
            "\"trailing\\" to "Incomplete JSON escape.",
            "\"short\\u1" to "Invalid Unicode escape.",
            "\"wrong\\uABcX\"" to "Invalid Unicode escape.",
            """{"\"":"bad\q"}""" to "Invalid JSON escape.",
            "\"raw\ncontrol\"" to "Unexpected control character.",
        )
        for ((source, message) in cases) {
            assertEquals(message, assertFailsWith<IllegalArgumentException> {
                ProfileJsonInput.readSource(source.byteInputStream())
            }.message)
        }
        // Quotation balance and bytes outside strings are still the token reader's job.
        assertEquals("\"open", ProfileJsonInput.readSource("\"open".byteInputStream()))
    }

    @Test fun walksSchemaMetadataAndDelegatedValuesInSourceOrder() {
        val schema = "https://example.test/profile.json"
        val path = "https://example.test/base.json"
        val cursor = root(
            member("schedule"), word("schedule body"),
            member("\$schema"), word(schema),
            member("meta"), tok(Token.BEGIN_OBJECT),
            member("source"), word(path),
            member("revision"), word("r1"),
            member("name"), word("Den"),
            tok(Token.END_OBJECT),
            member("home"), word("home body"),
            member("version"), number("1"),
            member("items"), word("items body"),
            member("appearance"), word("appearance body"),
            member("panels"), word("panels body"),
            member("screenRest"), word("screenRest body"),
            member("devices"), word("devices body"),
        )
        val consumed = mutableListOf<Pair<Field, String>>()
        assertEquals(
            ProfileJsonInput.Envelope(schema, ProfileMeta("Den", "r1", path)),
            ProfileJsonInput.readEnvelope(cursor) { consumed += it to cursor.nextString() },
        )
        assertEquals(
            listOf(
                Field.SCHEDULE to "schedule body",
                Field.HOME to "home body",
                Field.ITEMS to "items body",
                Field.APPEARANCE to "appearance body",
                Field.PANELS to "panels body",
                Field.SCREEN_REST to "screenRest body",
                Field.DEVICES to "devices body",
            ),
            consumed,
        )
        assertEquals(ProfileJsonInput.Envelope(null, null), read(root(member("version"), number("1"))))
        assertEquals(
            ProfileJsonInput.Envelope(null, ProfileMeta()),
            read(root(member("version"), number("1"), member("meta"), tok(Token.BEGIN_OBJECT), tok(Token.END_OBJECT))),
        )
    }

    @Test fun rejectsSchemaVersionDuplicateCredentialAndUnknownFieldsInPlace() {
        assertRejected("Incomplete profile.", root())
        assertRejected("Incomplete profile.", root(member("version"), number("1"), trailing = Token.BEGIN_OBJECT))
        for (value in listOf(word("1"), number("1.0"), number("1e0"), number("2"))) {
            assertRejected("Expected profile version 1.", root(member("version"), value))
        }
        assertRejected("Expected a schema URL string.", root(member("\$schema"), tok(Token.NULL)))
        assertRejected("Invalid schema URL.", root(member("\$schema"), word("http://example.test/profile.json")))
        assertRejected("Duplicate profile field: version.", root(member("version"), number("1"), member("version")))
        assertRejected("Credential fields are not allowed in profile files.", root(member("ToKeN")))
        assertRejected("Unexpected profile field: unknown.", root(member("unknown")))
    }

    @Test fun rejectsInvalidMetadataWithoutReadingLaterMembers() {
        assertRejected("Expected a meta object.", root(member("meta"), tok(Token.NULL)))
        for (field in listOf("name", "revision", "source")) {
            assertRejected("Expected a meta $field string.", meta(member(field), tok(Token.NULL)))
            assertRejected("Invalid meta $field.", meta(member(field), word(""), member("token")))
        }
        assertRejected("Duplicate meta field: name.", meta(member("name"), word("Den"), member("name")))
        assertRejected("Unexpected meta field: other.", meta(member("other")))
        assertRejected("Credential fields are not allowed in profile files.", meta(member("API_KEY")))
    }

    @Test fun preservesADelegatedValidationErrorBeforeLaterVersionValidation() {
        val cursor = root(member("appearance"), tok(Token.NULL), member("version"), number("4"))
        val failure = IllegalArgumentException("Expected an appearance object.")
        val caught = assertFailsWith<IllegalArgumentException> {
            ProfileJsonInput.readEnvelope(cursor) {
                assertEquals(Field.APPEARANCE, it)
                assertEquals(Token.NULL, cursor.peek())
                throw failure
            }
        }
        assertEquals(failure, caught)
    }

    @Test fun readsScreenRestFieldsWithoutFillingDefaultsOrConsumingTheNextToken() {
        assertEquals(ScreenRestPatch(), ProfileJsonInput.readScreenRestPatch(root()))
        for (minutes in listOf(0, 5, 10, 15, 30)) {
            val cursor = root(
                member("showPanels"), bool(true),
                member("idleMinutes"), number(minutes.toString()),
                member("showClock"), bool(false),
                trailing = Token.NAME,
            )
            assertEquals(ScreenRestPatch(minutes, false, true), ProfileJsonInput.readScreenRestPatch(cursor))
            assertEquals(Token.NAME, cursor.peek())
        }
        assertEquals(
            ScreenRestPatch(showPanels = false),
            ProfileJsonInput.readScreenRestPatch(root(member("showPanels"), bool(false))),
        )
    }

    @Test fun requiresAnObjectAndTheExactScreenRestPrimitiveTypes() {
        assertScreenRestRejected("Expected a screenRest object.", Cursor(listOf(tok(Token.NULL))))
        for (value in listOf(word("5"), number("1"), number("5.0"), number("5e0"), tok(Token.NULL))) {
            assertScreenRestRejected("Unsupported screenRest idleMinutes.", root(member("idleMinutes"), value))
        }
        assertScreenRestRejected(
            "Expected boolean for showClock.",
            root(member("showClock"), word("false"), member("idleMinutes"), number("1")),
        )
        assertScreenRestRejected("Expected boolean for showPanels.", root(member("showPanels"), tok(Token.NULL)))
    }

    @Test fun rejectsDuplicateCredentialAndUnknownScreenRestFieldsBeforeTheirValues() {
        assertScreenRestRejected(
            "Duplicate screenRest field: idleMinutes.",
            root(member("idleMinutes"), number("5"), member("idleMinutes")),
        )
        assertScreenRestRejected("Credential fields are not allowed in profile files.", root(member("ToKeN")))
        assertScreenRestRejected("Unexpected screenRest field: idle.", root(member("idle")))
    }

    private fun assertScreenRestRejected(message: String, cursor: Cursor) {
        assertEquals(message, assertFailsWith<IllegalArgumentException> {
            ProfileJsonInput.readScreenRestPatch(cursor)
        }.message)
    }

    private fun read(cursor: Cursor): ProfileJsonInput.Envelope =
        ProfileJsonInput.readEnvelope(cursor) { error("Unexpected delegated member $it") }

    private fun assertRejected(message: String, cursor: Cursor) {
        assertEquals(message, assertFailsWith<IllegalArgumentException> { read(cursor) }.message)
    }

    private fun meta(vararg tokens: Lexeme): Cursor =
        root(member("meta"), tok(Token.BEGIN_OBJECT), *tokens, tok(Token.END_OBJECT))

    private fun root(vararg tokens: Lexeme, trailing: Token = Token.END_DOCUMENT): Cursor =
        Cursor(listOf(tok(Token.BEGIN_OBJECT), *tokens, tok(Token.END_OBJECT), tok(trailing)))

    private fun tok(token: Token) = Lexeme(token)
    private fun member(text: String) = Lexeme(Token.NAME, text)
    private fun word(text: String) = Lexeme(Token.STRING, text)
    private fun number(text: String) = Lexeme(Token.NUMBER, text)
    private fun bool(value: Boolean) = Lexeme(Token.BOOLEAN, value.toString())
    private data class Lexeme(val token: Token, val text: String = "")

    // Scripted token tape isolates profile policy from Android's tokenization.
    private class Cursor(private val tokens: List<Lexeme>) : ProfileJsonInput.Tokens {
        private var index = 0

        override fun beginObject() {
            take(Token.BEGIN_OBJECT)
        }

        override fun endObject() {
            take(Token.END_OBJECT)
        }

        override fun hasNext(): Boolean = peek() != Token.END_OBJECT
        override fun nextName(): String = take(Token.NAME)
        override fun peek(): Token = tokens[index].token

        override fun nextString(): String {
            val token = peek()
            assertTrue(token == Token.STRING || token == Token.NUMBER)
            return take(token)
        }

        override fun nextBoolean(): Boolean = take(Token.BOOLEAN).toBooleanStrict()

        private fun take(token: Token): String {
            assertEquals(token, peek())
            return tokens[index++].text
        }
    }
}
