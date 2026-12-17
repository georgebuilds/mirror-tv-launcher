package com.georgebuilds.tvhome.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EditorModelJsonTest {
    private val creds = LanCredentials("k9Xm2vQp8Lz4wR7nJ3cB1A", "K7M4P9W2", "K7M4-P9W2")
    private val tokens = WebThemeTokens(
        isDark = false,
        bg = "#1",
        surface = "#2",
        art = "#3",
        border = "#4",
        text = "#5",
        secondary = "#6",
        ring = "#7",
        accentDeep = "#8",
        accentText = "#9",
        success = "#a",
        danger = "#b",
    )

    private fun session() = LanTransferSession(creds, "192.168.1.42", 49152, 300_000L)

    @Test
    fun encodesEntriesBasePalettesLimitsAndSession() {
        val model = EditorModel(
            entries = listOf(
                EditorEntry("a.b/.C", "Films \"HD\"", "Movies", EditorEntryKind.APP),
                EditorEntry("c.d/.E", "Weather", "Weather", EditorEntryKind.STANDARD),
                EditorEntry("input:hdmi/1", "HDMI 1", "HDMI 1", EditorEntryKind.INPUT, badge = "HDMI 1"),
            ),
            baseJson = """{"version":3,"order":[]}""",
            palettes = mapOf("lumen-light" to tokens),
        )
        assertEquals(
            """{"entries":[""" +
                """{"id":"a.b/.C","name":"Films \"HD\"","tvName":"Movies","kind":"app","badge":null},""" +
                """{"id":"c.d/.E","name":"Weather","tvName":"Weather","kind":"standard","badge":null},""" +
                """{"id":"input:hdmi/1","name":"HDMI 1","tvName":"HDMI 1","kind":"input","badge":"HDMI 1"}],""" +
                """"base":{"version":3,"order":[]},""" +
                """"palettes":{"lumen-light":{"isDark":false,"bg":"#1","surface":"#2","art":"#3","border":"#4",""" +
                """"text":"#5","secondary":"#6","ring":"#7","accentDeep":"#8","accentText":"#9","success":"#a",""" +
                """"warning":"#b","danger":"#b"}},""" +
                """"limits":{"pageSize":6,"columns":{"grid":3,"list":1},"labelLength":32,"labelCount":256},""" +
                """"carried":null,""" +
                """"session":{"remainingMs":300000,"capMs":1200000,"devices":0}}""",
            EditorModelJson.encode(model, session(), 0L),
        )
    }

    @Test
    fun carriesADraftOrSaysThatTheTvChanged() {
        val model = EditorModel(emptyList(), "{}", emptyMap())
        val draft = model.copy(carried = EditorCarried("""{"version":3}""", tvChanged = false))
        assertTrue(
            EditorModelJson.encode(draft, session(), 0L)
                .contains(""""carried":{"draft":{"version":3},"tvChanged":false}"""),
        )
        val changed = model.copy(carried = EditorCarried(null, tvChanged = true))
        assertTrue(
            EditorModelJson.encode(changed, session(), 0L)
                .contains(""""carried":{"draft":null,"tvChanged":true}"""),
        )
    }
}
