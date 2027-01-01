package com.georgebuilds.tvhome.core

enum class EditorEntryKind(val value: String) {
    APP("app"),
    STANDARD("standard"),
    INPUT("input"),
}

/** One installed app or TV input, as the phone editor shows it. */
data class EditorEntry(
    val id: String,
    val name: String,
    val tvName: String,
    val kind: EditorEntryKind,
    val badge: String? = null,
)

/** Phone edits that the TV did not apply. [draftJson] is null when the TV's layout changed since. */
data class EditorCarried(val draftJson: String?, val tvChanged: Boolean)

/**
 * Everything the phone editor renders. [baseJson] and the carried draft are complete unified v1
 * profiles that are already encoded as JSON.
 */
data class EditorModel(
    val entries: List<EditorEntry>,
    val baseJson: String,
    val palettes: Map<String, WebThemeTokens>,
    val carried: EditorCarried? = null,
)

object EditorModelJson {
    fun encode(model: EditorModel, session: LanTransferSession, nowMs: Long): String = JsonText.encode(
        mapOf(
            "entries" to model.entries.map { entry ->
                mapOf(
                    "id" to entry.id,
                    "name" to entry.name,
                    "tvName" to entry.tvName,
                    "kind" to entry.kind.value,
                    "badge" to entry.badge,
                )
            },
            "base" to JsonText.Raw(model.baseJson),
            "palettes" to model.palettes.mapValues { (id, tokens) -> palette(id, tokens) },
            "limits" to mapOf(
                "pageSize" to HomeNavigation.PAGE_SIZE,
                "columns" to HomeLayout.entries.associate { it.value to it.columns },
                "labelLength" to ProfileLabels.MAX_LABEL_LENGTH,
                "labelCount" to ProfileLabels.MAX_ENTRIES,
                "headerTitleLength" to HomeHeader.MAX_TITLE_LENGTH,
                "headerSubtitleLength" to HomeHeader.MAX_SUBTITLE_LENGTH,
                "maxSections" to HomeSections.MAX_SECTIONS,
                "sectionTitleLength" to HomeSections.MAX_TITLE_LENGTH,
                "maxScheduleWindows" to AppearanceSchedule.MAX_WINDOWS,
                "maxThumbnails" to ThumbnailRules.MAX_THUMBNAILS,
                "thumbnailMaxBytes" to ThumbnailRules.MAX_BYTES,
                "thumbnailWidth" to ThumbnailRules.TARGET_WIDTH,
                "thumbnailHeight" to ThumbnailRules.TARGET_HEIGHT,
                "fonts" to HomeFont.entries.map { mapOf("value" to it.value, "label" to it.label) },
                "tileRadii" to TileCornerRadius.entries.map {
                    mapOf("value" to it.value, "label" to it.label, "outerDp" to it.outerDp, "innerDp" to it.innerDp)
                },
                "tileShadows" to TileShadow.entries.map {
                    mapOf("value" to it.value, "label" to it.label, "restDp" to it.restDp, "focusDp" to it.focusDp)
                },
                "cardOpacityGuidance" to HomeWallpaper.cardOpacityGuidance.map { (dimming, opacity) ->
                    mapOf("minDimPercent" to dimming, "minCardOpacityPercent" to opacity)
                },
            ),
            "carried" to model.carried?.let { carried ->
                mapOf(
                    "draft" to carried.draftJson?.let(JsonText::Raw),
                    "tvChanged" to carried.tvChanged,
                )
            },
            "session" to sessionFields(session, nowMs),
        ),
    )

    /** The keepalive response: time left, time left to the hard cap and connected phones. */
    fun sessionStatus(session: LanTransferSession, nowMs: Long): String =
        JsonText.encode(sessionFields(session, nowMs))

    private fun sessionFields(session: LanTransferSession, nowMs: Long): Map<String, Any> = mapOf(
        "remainingMs" to session.remainingMs(nowMs),
        "capMs" to session.capRemainingMs(nowMs),
        "devices" to session.editorCount(),
    )

    private fun palette(id: String, tokens: WebThemeTokens): Map<String, Any> = buildMap {
        putAll(colors(tokens))
        val theme = HomeTheme.entries.firstOrNull { it.value == id.substringBefore('-') } ?: return@buildMap
        val mode = if (tokens.isDark) HomeColorMode.DARK else HomeColorMode.LIGHT
        val ring = 0xFF000000.toInt() or tokens.ring.removePrefix("#").toInt(16)
        put("backdrop", ThemeBackdrop.of(theme, mode, ring).css())
        put("font", theme.defaultFont.value)
        put("tileRadius", theme.defaultCorners.value)
        put("tileShadow", theme.defaultShadow.value)
    }

    private fun colors(tokens: WebThemeTokens): Map<String, Any> = mapOf(
        "isDark" to tokens.isDark,
        "bg" to tokens.bg,
        "surface" to tokens.surface,
        "art" to tokens.art,
        "border" to tokens.border,
        "text" to tokens.text,
        "secondary" to tokens.secondary,
        "ring" to tokens.ring,
        "focusFill" to tokens.focusFill,
        "accentDeep" to tokens.accentDeep,
        "accentText" to tokens.accentText,
        "success" to tokens.success,
        "warning" to tokens.warning,
        "danger" to tokens.danger,
    )
}

private fun ThemeBackdrop.css(): String {
    fun pct(fraction: Float) = "${kotlin.math.round(fraction * 100).toInt()}%"
    fun hex(color: Int, alpha: Int = color ushr 24): String =
        "#${((color shl 8) or alpha).toUInt().toString(16).padStart(8, '0')}"

    return when (this) {
        is ThemeBackdrop.Glow ->
            "radial-gradient(ellipse ${pct(radius)} ${pct(radius * 16 / 9)} at ${pct(x)} ${pct(y)}, ${hex(tint)}, ${hex(tint, 0)})"
        is ThemeBackdrop.Band ->
            "linear-gradient(to bottom, ${hex(tint, 0)} ${pct(start)}, ${hex(tint)} ${pct(peak)}, ${hex(tint, 0)} ${pct(end)})"
        is ThemeBackdrop.Edge ->
            "linear-gradient(to right, ${hex(pink, 0)}, ${hex(pink)} 24%, ${hex(blue)} 76%, ${hex(blue, 0)}) top / 100% ${heightDp}px no-repeat"
    }
}
