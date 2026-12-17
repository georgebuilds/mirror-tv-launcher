package com.georgebuilds.tvhome.core

import java.io.File

/**
 * Writes the pages and editor model that the headless Chrome test serves, using the same code as the
 * TV. Run with `./gradlew :core:writeEditorFixture`.
 */
fun main(args: Array<String>) {
    val directory = File(args.single()).apply { mkdirs() }
    val tokens = WebThemeTokens(
        isDark = true,
        bg = "#0B0F1A",
        surface = "#141A2A",
        art = "#1F2640",
        border = "#1F2640",
        text = "#E4E8F2",
        secondary = "#8A93A8",
        ring = "#9DB2DC",
        accentDeep = "#B5C5E5",
        accentText = "#0B0F1A",
        success = "#88B595",
        danger = "#D17869",
        warning = "#DCB073",
    )
    val host = "127.0.0.1:49152"
    val token = "fixtureFixtureFixture1"

    fun app(name: String) = EditorEntry("tv.example.${name.lowercase().replace(" ", "")}/.Main", name, name, EditorEntryKind.APP)
    fun standard(name: String) = app(name).copy(kind = EditorEntryKind.STANDARD)
    fun input(port: Int) =
        EditorEntry("input:hdmi/$port", "HDMI $port", "HDMI $port", EditorEntryKind.INPUT, badge = "HDMI $port")

    val entries = listOf(
        app("Movies"), app("Series"), app("Kids Videos"), input(1), app("Music"), app("Live TV"),
        standard("Weather"), app("Photos"), app("Games"), app("News"), standard("Browser"), input(2),
    )
    val byName = entries.associate { it.name to it.id }
    val profile = HomeProfile(
        order = entries.map { it.id } + listOf("gone.one/.Main", "gone.two/.Main", "gone.three/.Main"),
        hidden = setOf(byName.getValue("News"), byName.getValue("HDMI 2"), "gone.two/.Main"),
        shown = setOf(byName.getValue("Weather")),
    )
    val base = profileJson(profile)
    val model = EditorModel(entries, base, mapOf("lumen-dark" to tokens))
    val session = LanTransferSession(LanCredentials(token, "K7M4P9W2", "K7M4-P9W2"), "127.0.0.1", 49152, 300_000L)

    File(directory, "model.json").writeText(EditorModelJson.encode(model, session, 0L))
    File(directory, "editor.html").writeText(
        LanTransferHtml.editorPage(host, token, "K7M4-P9W2", tokens, checkNotNull(EditorAssets.bundled)),
    )
    File(directory, "code.html").writeText(LanTransferHtml.unlockPage(host, tokens))
    File(directory, "csp.txt").writeText(LanTransferHttp.HTML_CSP)
}

/** The version 3 fields the TV writes for a profile without labels, panels or rest settings. */
private fun profileJson(profile: HomeProfile): String = JsonText.encode(
    mapOf(
        "version" to 3,
        "order" to profile.order,
        "hidden" to profile.hidden.sorted(),
        "shown" to profile.shown.sorted(),
        "theme" to profile.appearance.theme.value,
        "colorMode" to profile.appearance.colorMode.value,
        "layout" to profile.appearance.layout.value,
        "railPosition" to profile.appearance.railPosition.value,
        "panels" to emptyList<Any>(),
    ),
)
