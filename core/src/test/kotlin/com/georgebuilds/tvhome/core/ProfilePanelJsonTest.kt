package com.georgebuilds.tvhome.core

import com.georgebuilds.tvhome.core.ProfileJsonInput.Token
import com.georgebuilds.tvhome.core.ProfilePanelJson.plain
import com.georgebuilds.tvhome.core.ProfileTokenFixtures.Cursor
import com.georgebuilds.tvhome.core.ProfileTokenFixtures.Lexeme
import com.georgebuilds.tvhome.core.ProfileTokenFixtures.bool
import com.georgebuilds.tvhome.core.ProfileTokenFixtures.member
import com.georgebuilds.tvhome.core.ProfileTokenFixtures.number
import com.georgebuilds.tvhome.core.ProfileTokenFixtures.tok
import com.georgebuilds.tvhome.core.ProfileTokenFixtures.word
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ProfilePanelJsonTest {
    @Test fun readsOrderedPanelsAndStopsAtTheNextMember() {
        val cursor = Cursor(array(
            panel(
                field("source", word(SOURCE)),
                field("refreshSeconds", number("30")),
                field("template", word("agenda")),
                field("title", word(" Today ")),
                field("id", word("today")),
            ),
            panel(id = "chips-2", title = "X".repeat(32), template = "chips", interval = number("900")),
        ) + member("devices"))
        assertEquals(
            listOf(
                HookPanel("today", " Today ", PanelTemplate.AGENDA, SOURCE, 30),
                HookPanel("chips-2", "X".repeat(32), PanelTemplate.CHIPS, SOURCE, 900),
            ),
            ProfilePanelJson.readPanels(cursor),
        )
        assertEquals("devices", cursor.nextName())
        assertEquals(emptyList(), read())
    }

    @Test fun checksCountAndUniqueIdsBeforeLaterValues() {
        val error = "Failed requirement."
        reject(error, panel(id = "Today", interval = number("29")))
        reject(error, panel(), panel(interval = number("29")))
        reject("Use at most two panels.", panel(), panel(id = "another"), listOf(tok(Token.NULL)))
    }

    @Test fun checksMemberNamesAndTypesBeforeDecodingValues() {
        reject("Unknown or duplicate panel field.", panel(field("other", tok(Token.NULL))))
        reject("Unknown or duplicate panel field.", panel(
            field("title", word("first")), field("title", bool(true)),
        ))
        reject("Credential fields are not allowed in profile files.", panel(field("ToKeN", bool(true))))
        reject("Failed requirement.", panel(field("title", number("32"))))
        reject("Failed requirement.", panel(interval = word("30")))
        reject("Failed requirement.", panel(interval = tok(Token.NULL)))
        reject("Failed requirement.", panel(id = "Invalid", title = " ", interval = number("29")))
    }

    @Test fun retainsRequiredMemberAndSemanticValidationOrder() {
        assertEquals("Key id is missing in the map.", assertFailsWith<NoSuchElementException> {
            read(panel(field("source", word("not a URL"))))
        }.message)
        assertEquals("Key refreshSeconds is missing in the map.", assertFailsWith<NoSuchElementException> {
            read(panel(field("id", word("today"))))
        }.message)
        assertEquals("Key title is missing in the map.", assertFailsWith<NoSuchElementException> {
            read(panel(field("id", word("today")), field("refreshSeconds", number("30"))))
        }.message)
        reject("Unknown panel template.", panel(
            field("id", word("today")), field("refreshSeconds", number("30")), field("title", word("Good")),
        ))
        reject("Failed requirement.", panel(interval = number("29"), title = " "))
        reject("Failed requirement.", panel(interval = number("901")))
        for (invalid in listOf("30.0", "3e1", "2147483648")) {
            assertFailsWith<NumberFormatException> { read(panel(interval = number(invalid))) }
        }
        reject("Invalid panel text.", panel(title = " ", template = "bad"))
        reject("Invalid panel text.", panel(title = "X".repeat(33)))
        reject("Invalid panel text.", panel(title = "Two\u202ELines"))
        reject("Unknown panel template.", panel(template = "bad", source = "http://127.0.0.1/local"))
        reject("Use a private IPv4 address.", panel(source = "http://127.0.0.1/local"))
    }

    @Test fun sharedFeedFieldsUseStringsAndPreservePlainText() {
        val cursor = Cursor(panel(field("value", word(" 42 ")), field("label", word("Count"))) + member("next"))
        val decoded = ProfilePanelJson.readFields(cursor, setOf("label", "value"))
        assertEquals(listOf("value", "label"), decoded.keys.toList())
        assertEquals(" 42 ", decoded.plain("value", 4))
        assertEquals("next", cursor.nextName())
        assertFailsWith<IllegalArgumentException> {
            ProfilePanelJson.readFields(Cursor(panel(field("value", number("42")))), setOf("value"))
        }
    }

    private fun read(vararg entries: List<Lexeme>) = ProfilePanelJson.readPanels(Cursor(array(*entries)))

    private fun reject(message: String, vararg entries: List<Lexeme>) {
        assertEquals(message, assertFailsWith<IllegalArgumentException> { read(*entries) }.message)
    }

    private fun panel(
        id: String = "today",
        title: String = "Today",
        template: String = "agenda",
        interval: Lexeme = number("60"),
        source: String = SOURCE,
    ) = panel(
        field("id", word(id)),
        field("title", word(title)),
        field("template", word(template)),
        field("source", word(source)),
        field("refreshSeconds", interval),
    )

    private fun panel(vararg fields: List<Lexeme>) =
        listOf(tok(Token.BEGIN_OBJECT)) + fields.flatMap { it } + tok(Token.END_OBJECT)

    private fun array(vararg entries: List<Lexeme>) =
        listOf(tok(Token.BEGIN_ARRAY)) + entries.flatMap { it } + tok(Token.END_ARRAY)

    private fun field(name: String, value: Lexeme) = listOf(member(name), value)

    private companion object {
        const val SOURCE = "http://192.168.1.2:8000/agenda"
    }
}
