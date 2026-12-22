package com.georgebuilds.tvhome.core

import com.georgebuilds.tvhome.core.ProfileJsonInput.Token
import java.io.EOFException
import java.io.IOException
import java.io.StringReader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StrictProfileJsonTokensTest {
    @Test fun readsNestedTokensAndRetainsNumericText() {
        val text = "\uFEFF\r\n" + """{"na\u006de":[TrUe,FALSE,nUlL,-0,1.,1.E+2,"a\"\\\/\b\f\n\r\t\uD83D\uDCFA"];"empty":{},"arr":[]}"""
        tokens(text).use { cursor ->
            assertEquals(Token.BEGIN_OBJECT, cursor.peek())
            assertEquals(Token.BEGIN_OBJECT, cursor.peek())
            cursor.beginObject()
            assertTrue(cursor.hasNext())
            assertEquals("name", cursor.nextName())
            cursor.beginArray()
            assertTrue(cursor.nextBoolean())
            assertFalse(cursor.nextBoolean())
            cursor.nextNull()
            assertEquals(Token.NUMBER, cursor.peek())
            assertEquals("-0", cursor.nextString())
            assertEquals("1.", cursor.nextString())
            assertEquals("1.E+2", cursor.nextString())
            assertEquals("a\"\\/\b\u000c\n\r\t📺", cursor.nextString())
            assertFalse(cursor.hasNext())
            cursor.endArray()
            assertEquals("empty", cursor.nextName())
            cursor.beginObject()
            assertFalse(cursor.hasNext())
            cursor.endObject()
            assertEquals("arr", cursor.nextName())
            cursor.beginArray()
            assertFalse(cursor.hasNext())
            cursor.endArray()
            cursor.endObject()
            assertEquals(Token.END_DOCUMENT, cursor.peek())
        }
    }

    @Test fun aWrongReadKeepsTheLookedAheadToken() {
        tokens("[true]").use { cursor ->
            assertEquals("Expected BEGIN_OBJECT but was BEGIN_ARRAY", assertFailsWith<IllegalStateException> { cursor.beginObject() }.message)
            cursor.beginArray()
            assertEquals("Expected a name but was BOOLEAN", assertFailsWith<IllegalStateException> { cursor.nextName() }.message)
            assertEquals("Expected a string but was BOOLEAN", assertFailsWith<IllegalStateException> { cursor.nextString() }.message)
            assertEquals("Expected null but was BOOLEAN", assertFailsWith<IllegalStateException> { cursor.nextNull() }.message)
            assertTrue(cursor.nextBoolean())
            assertEquals("Expected a boolean but was END_ARRAY", assertFailsWith<IllegalStateException> { cursor.nextBoolean() }.message)
            cursor.endArray()
        }
    }

    @Test fun theCursorClosesTheCharacterReader() {
        val reader = object : StringReader("[]") {
            var closed = false
            override fun close() {
                closed = true
                super.close()
            }
        }
        val cursor = StrictProfileJsonTokens(reader)
        cursor.peek()
        cursor.close()
        assertTrue(reader.closed)
        assertEquals("JsonReader is closed", assertFailsWith<IllegalStateException> { cursor.peek() }.message)
    }

    @Test fun stringEscapesAndNumbersCrossReaderRefills() {
        val body = "[\"" + "x".repeat(1021) + "\\u0041\"," + "9".repeat(1023) + "]"
        tokens(body).use { cursor ->
            cursor.beginArray()
            assertEquals("x".repeat(1021) + "A", cursor.nextString())
            assertEquals("9".repeat(1023), cursor.nextString())
            cursor.endArray()
        }
        val chunks = object : StringReader("[\"\\u0041\",1]") {
            override fun read(buffer: CharArray, offset: Int, length: Int): Int = super.read(buffer, offset, minOf(length, 2))
        }
        StrictProfileJsonTokens(chunks).use { cursor ->
            cursor.beginArray()
            assertEquals("A", cursor.nextString())
            assertEquals("1", cursor.nextString())
            cursor.endArray()
        }
        val message = "x".repeat(1100)
        tokens("[\"$message\"]").use { cursor ->
            cursor.beginArray()
            assertEquals(message, cursor.nextString())
            cursor.endArray()
        }
        val emptyRead = object : StringReader("[]") {
            var first = true
            override fun read(buffer: CharArray, offset: Int, length: Int): Int {
                if (!first) return super.read(buffer, offset, length)
                first = false
                return 0
            }
        }
        StrictProfileJsonTokens(emptyRead).use { cursor ->
            cursor.beginArray()
            cursor.endArray()
        }
    }

    @Test fun rejectsMalformedSyntaxAtTheAndroidCursorPosition() {
        val strict = "Use JsonReader.setLenient(true) to accept malformed JSON"
        malformed("# comment", "$strict at line 1 column 2") { peek() }
        malformed("/ comment", "$strict at line 1 column 2") { peek() }
        malformed(" ".repeat(1023) + "/x", "$strict at line 1 column 1025") { peek() }
        malformed("['x']", "$strict at line 1 column 3") { beginArray(); peek() }
        malformed("[,1]", "$strict at line 1 column 3") { beginArray(); peek() }
        malformed("[1;2]", "$strict at line 1 column 2") { beginArray(); peek() }
        malformed("[1 ; 2]", "$strict at line 1 column 5") { beginArray(); nextString(); peek() }
        malformed("[1,]", "$strict at line 1 column 5") { beginArray(); nextString(); peek() }
        malformed("[1 2]", "Unterminated array at line 1 column 5") { beginArray(); nextString(); peek() }
        malformed("{\"name\"=1}", "$strict at line 1 column 9") { beginObject(); nextName(); peek() }
        malformed("{\"name\" 1}", "Expected ':' at line 1 column 10") { beginObject(); nextName(); peek() }
        malformed("{\"n\":0 \"m\":0}", "Unterminated object at line 1 column 9") { beginObject(); nextName(); nextString(); peek() }
        malformed("{\"n\":0,}", "$strict at line 1 column 9") { beginObject(); nextName(); nextString(); peek() }
        malformed("{}\n[]", "Expected EOF at line 2 column 2") { beginObject(); endObject(); peek() }
        malformed("[\n" + " ".repeat(1100) + "01]", "$strict at line 2 column 1103") { beginArray(); peek() }
        malformed("[" + "1".repeat(1024) + "]", "$strict at line 1 column 1026") { beginArray(); peek() }
        malformed("[" + "1".repeat(1024), "$strict at line 1 column 1026") { beginArray(); peek() }
        malformed("[\"unterminated", "Unterminated string at line 1 column 15") { beginArray(); peek() }
        malformed("[\"\\", "Unterminated escape sequence at line 1 column 4") { beginArray(); peek() }
        malformed("[\"\\u1", "Unterminated escape sequence at line 1 column 5") { beginArray(); peek() }
        malformed("\uFEFF", "Expected literal value at line 1 column 1") { peek() }
        malformed("[\u000c]", "Expected literal value at line 1 column 2") { beginArray(); peek() }
        malformed("[1 /", "Unterminated array at line 1 column 5") { beginArray(); nextString(); peek() }
        malformed("[falſe]", "$strict at line 1 column 7") { beginArray(); peek() }
    }

    @Test fun documentAndIntakeErrorsKeepTheirPrecedence() {
        assertEquals("End of input", assertFailsWith<EOFException> { tokens("").use { it.peek() } }.message)
        assertEquals(
            "Expected JSON document to start with '[' or '{' but was NUMBER",
            assertFailsWith<IOException> { tokens("1").use { it.peek() } }.message,
        )
        assertEquals(ProfileImport(), ProfileJsonReader.read("\uFEFF{\"version\":1}".byteInputStream()))
        assertEquals(
            "Unexpected profile field: unexpected.",
            assertFailsWith<IllegalArgumentException> { ProfileJsonReader.read("""{"unexpected":[""".byteInputStream()) }.message,
        )
        assertEquals(
            "Invalid JSON escape.",
            assertFailsWith<IllegalArgumentException> { ProfileJsonReader.read("""{"unexpected":["\q"]}""".byteInputStream()) }.message,
        )
    }

    @Test fun finalSlashIsReportedWithoutRewindingAnEmptyBuffer() {
        val sources = listOf("/", "{/", "{\"version\":/", "{\"home\":{\"order\":[/")
        for (source in sources) {
            val error = assertFailsWith<MalformedProfileJsonException>(source) {
                ProfileJsonReader.read(source.byteInputStream())
            }
            assertTrue(error.terminalSlash)
            assertEquals("Unexpected slash at end of input at line 1 column ${source.length + 1}", error.message)
        }
    }

    private fun tokens(text: String) = StrictProfileJsonTokens(text.reader())

    private fun malformed(text: String, message: String, read: StrictProfileJsonTokens.() -> Unit) {
        assertEquals(message, assertFailsWith<MalformedProfileJsonException>(text.take(40)) { tokens(text).use(read) }.message)
    }
}
