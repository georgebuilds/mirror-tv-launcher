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
            baseJson = """{"version":1,"home":{"order":[]}}""",
            palettes = mapOf("lumen-light" to tokens),
        )
        val encoded = EditorModelJson.encode(model, session(), 0L)
        assertTrue(encoded.contains(""""entries":[{"id":"a.b/.C","name":"Films \"HD\"","tvName":"Movies","kind":"app","badge":null},"""))
        assertTrue(encoded.contains(""""base":{"version":1,"home":{"order":[]}}"""))
        assertTrue(encoded.contains(""""focusFill":"#7""""))
        assertTrue(encoded.contains(""""font":"inter","tileRadius":"rounded","tileShadow":"none""""))
        assertTrue(encoded.contains("radial-gradient(ellipse 58% 103% at 78% 1%"))
        assertTrue(encoded.contains(""""pageSize":6,"columns":{"grid":3,"list":1},"labelLength":32,"labelCount":256"""))
        assertTrue(encoded.contains(""""maxSections":8,"sectionTitleLength":24,"maxScheduleWindows":6,"maxThumbnails":64,"thumbnailMaxBytes":524288,"thumbnailWidth":480,"thumbnailHeight":270"""))
        assertTrue(encoded.contains("""{"value":"system","label":"System"}"""))
        assertTrue(encoded.contains("""{"value":"sharp","label":"Sharp","outerDp":0,"innerDp":0}"""))
        assertTrue(encoded.contains("""{"value":"none","label":"None","restDp":0,"focusDp":0}"""))
        assertTrue(encoded.contains(""""cardOpacityGuidance":[{"minDimPercent":70,"minCardOpacityPercent":0}"""))
        assertTrue(encoded.contains(""""carried":null,"session":{"remainingMs":300000,"capMs":1200000,"devices":0}"""))
    }

    @Test
    fun emitsAllBackdropTreatmentsAndSupportsPlainPalettes() {
        val model = EditorModel(
            emptyList(), "{}",
            mapOf("plain" to tokens, "hearth-light" to tokens, "glade-dark" to tokens.copy(isDark = true),
                "filament-dark" to tokens.copy(isDark = true)),
        )
        val encoded = EditorModelJson.encode(model, session(), 0L)
        assertTrue(encoded.contains(""""plain":{"isDark":false"""))
        assertTrue(encoded.contains(""""font":"literata","tileRadius":"soft","tileShadow":"subtle""""))
        assertTrue(encoded.contains("linear-gradient(to bottom, #00000700 1%, #0000071a 31%, #00000700 66%)"))
        assertTrue(encoded.contains("#00e5ffff 76%, #00e5ff00) top / 100% 2px no-repeat"))
    }

    @Test
    fun carriesADraftOrSaysThatTheTvChanged() {
        val model = EditorModel(emptyList(), "{}", emptyMap())
        val draft = model.copy(carried = EditorCarried("""{"version":1}""", tvChanged = false))
        assertTrue(
            EditorModelJson.encode(draft, session(), 0L)
                .contains(""""carried":{"draft":{"version":1},"tvChanged":false}"""),
        )
        val changed = model.copy(carried = EditorCarried(null, tvChanged = true))
        assertTrue(
            EditorModelJson.encode(changed, session(), 0L)
                .contains(""""carried":{"draft":null,"tvChanged":true}"""),
        )
    }
}
