package com.georgebuilds.tvhome.core

import java.io.File

/**
 * Writes the pages and editor model that the headless Chrome test serves, using the same code as the
 * TV. Run with `./gradlew :core:writeEditorFixture`.
 */
fun main(args: Array<String>) {
    val (output, paletteSource) = args
    val directory = File(output).apply { mkdirs() }
    val palettes = tvPalettes(File(paletteSource).readText())
    val tokens = palettes.getValue("lumen-dark")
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
    val model = EditorModel(entries, base, palettes)
    val session = LanTransferSession(LanCredentials(token, "K7M4P9W2", "K7M4-P9W2"), "127.0.0.1", 49152, 300_000L)

    File(directory, "model.json").writeText(EditorModelJson.encode(model, session, 0L))
    // The pages come with the TV's own response headers, which decide how a browser treats them.
    for ((name, path) in listOf("code" to "/", "editor" to "/t/$token")) {
        val request = HttpRequestHead("GET", path, "HTTP/1.1", mapOf("host" to host))
        val response = (LanTransferHttp.evaluateHead(request, host, session, tokens, 0L) as RouteAction.Respond).response
        File(directory, "$name.html").writeBytes(response.body)
        File(directory, "$name-headers.json").writeText(JsonText.encode(headersOf(response)))
    }
}

/**
 * The TV's palettes, read from the app's source, so that the browser tests restyle with the real
 * tokens. Core does not depend on the app, and a second copy of the colours would drift.
 */
private fun tvPalettes(source: String): Map<String, WebThemeTokens> {
    val palettes = source.split("private val ").mapNotNull { block ->
        val (theme, mode) = Regex("^(\\w+)_(DARK|LIGHT) = HomePalette\\(").find(block)?.destructured
            ?: return@mapNotNull null
        val colors = Regex("(\\w+) = 0xFF([0-9A-F]{6})").findAll(block)
            .associate { it.groupValues[1] to "#" + it.groupValues[2] }
        "${theme.lowercase()}-${mode.lowercase()}" to WebThemeTokens(
            isDark = mode == "DARK",
            bg = colors.getValue("background"),
            surface = colors.getValue("surface"),
            art = colors.getValue("art"),
            border = colors.getValue("border"),
            text = colors.getValue("text"),
            secondary = colors.getValue("secondaryText"),
            ring = colors.getValue("ring"),
            focusFill = colors["focusFill"] ?: colors.getValue("ring"),
            accentDeep = colors.getValue("accentDeep"),
            accentText = colors.getValue("accentText"),
            success = colors.getValue("success"),
            danger = colors.getValue("danger"),
            warning = colors.getValue("warning"),
        )
    }.toMap()
    val expected = HomeTheme.entries.flatMap { theme -> HomeColorMode.entries.map { "${theme.value}-${it.value}" } }
    check(palettes.keys == expected.toSet()) { "Expected the TV's palettes $expected, found ${palettes.keys}." }
    return palettes
}

private fun headersOf(response: HttpResponse): Map<String, String> =
    LanTransferHttp.serializeResponse(response).toString(Charsets.UTF_8)
        .substringBefore("\r\n\r\n")
        .split("\r\n")
        .drop(1)
        .associate { it.substringBefore(": ") to it.substringAfter(": ") }
        // The fixture server frames its own responses.
        .filterKeys { it != "Content-Length" && it != "Connection" }

/** The unified v1 fields the TV writes for a profile without items, panels, sections, or rest settings. */
private fun profileJson(profile: HomeProfile): String = JsonText.encode(
    mapOf(
        "version" to CANONICAL_PROFILE_VERSION,
        "home" to mapOf(
            "order" to profile.order,
            "hidden" to profile.hidden.sorted(),
            "shown" to profile.shown.sorted(),
        ),
        "appearance" to mapOf(
            "theme" to profile.appearance.theme.value,
            "colorMode" to profile.appearance.colorMode.value,
            "layout" to profile.appearance.layout.value,
            "railPosition" to profile.appearance.railPosition.value,
        ),
    ),
)
