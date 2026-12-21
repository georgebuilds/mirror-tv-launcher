package com.georgebuilds.tvhome.core

import com.georgebuilds.tvhome.core.ProfileJsonInput.Token
import kotlin.test.assertEquals
import kotlin.test.assertTrue

internal object ProfileTokenFixtures {
    fun tok(token: Token) = Lexeme(token)
    fun member(text: String) = Lexeme(Token.NAME, text)
    fun word(text: String) = Lexeme(Token.STRING, text)
    fun number(text: String) = Lexeme(Token.NUMBER, text)
    fun bool(value: Boolean) = Lexeme(Token.BOOLEAN, value.toString())
    data class Lexeme(val token: Token, val text: String = "")

    // Scripted token tape isolates profile policy from Android's tokenization.
    class Cursor(private val tokens: List<Lexeme>) : ProfileJsonInput.Tokens {
        private var index = 0

        override fun beginArray() {
            take(Token.BEGIN_ARRAY)
        }

        override fun endArray() {
            take(Token.END_ARRAY)
        }

        override fun beginObject() {
            take(Token.BEGIN_OBJECT)
        }

        override fun endObject() {
            take(Token.END_OBJECT)
        }

        override fun hasNext(): Boolean = peek() != Token.END_OBJECT && peek() != Token.END_ARRAY
        override fun nextName(): String = take(Token.NAME)
        override fun peek(): Token = tokens[index].token

        override fun nextString(): String {
            val token = peek()
            assertTrue(token == Token.STRING || token == Token.NUMBER)
            return take(token)
        }

        override fun nextBoolean(): Boolean = take(Token.BOOLEAN).toBooleanStrict()

        override fun nextNull() {
            take(Token.NULL)
        }

        private fun take(token: Token): String {
            assertEquals(token, peek())
            return tokens[index++].text
        }
    }
}
