package com.georgebuilds.tvhome.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class JsonTextTest {
    @Test
    fun encodesValuesMapsAndListsIncludingEmbeddedJson() {
        assertEquals("null", JsonText.encode(null))
        assertEquals("true", JsonText.encode(true))
        assertEquals("-3", JsonText.encode(-3))
        assertEquals("9000000000", JsonText.encode(9_000_000_000L))
        assertEquals("{}", JsonText.encode(emptyMap<String, Any>()))
        assertEquals("[]", JsonText.encode(emptyList<Any>()))
        assertEquals(
            """{"a":[1,2,null],"b":{"c":false},"raw":{"version":3}}""",
            JsonText.encode(
                mapOf(
                    "a" to listOf(1, 2, null),
                    "b" to mapOf("c" to false),
                    "raw" to JsonText.Raw("""{"version":3}"""),
                ),
            ),
        )
    }

    @Test
    fun escapesQuotesControlCharactersLineSeparatorsAndLoneSurrogates() {
        assertEquals("\"a\\\"b\\\\c\"", JsonText.encode("a\"b\\c"))
        assertEquals("\"\\u0000\\u0009\\u000a\\u001f\\u007f\\u009f\"", JsonText.encode("\u0000\t\n\u001f\u007f\u009f"))
        assertEquals("\"\\u2028\\u2029\"", JsonText.encode("\u2028\u2029"))
        // A surrogate pair is one character and is kept; a lone half is escaped.
        assertEquals("\"\uD83D\uDE00\"", JsonText.encode("\uD83D\uDE00"))
        assertEquals("\"\\ud83dx\"", JsonText.encode("\uD83Dx"))
        assertEquals("\"\\ud83d\"", JsonText.encode("\uD83D"))
        assertEquals("\"\\ude00\"", JsonText.encode("\uDE00"))
        assertEquals("\"<é\u00a0\"", JsonText.encode("<é\u00a0"))
    }

    @Test
    fun rejectsAValueItCannotEncode() {
        assertFailsWith<IllegalArgumentException> { JsonText.encode(1.5) }
    }

    @Test
    fun keepsProfileIndentationAndEscapesIncludingSlashes() {
        val values = mapOf(
            "values" to listOf("\"\\/\b\t\n\u000c\r\u0000é📺", null, emptyMap<String, Any>(), emptyList<Any>()),
            "after" to false,
        )
        assertEquals(
            """
                {
                  "values": [
                    "\"\\\/\b\t\n\f\r\u0000é📺",
                    null,
                    {},
                    []
                  ],
                  "after": false
                }
            """.trimIndent(),
            JsonText.encodeProfile(values),
        )
    }
}
