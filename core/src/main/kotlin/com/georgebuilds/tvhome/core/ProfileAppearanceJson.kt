package com.georgebuilds.tvhome.core

import com.georgebuilds.tvhome.core.ProfileJsonInput.Token
import com.georgebuilds.tvhome.core.ProfileJsonInput.Tokens
import com.georgebuilds.tvhome.core.ProfileJsonInput.readScreenRestPatch
import com.georgebuilds.tvhome.core.ProfileJsonInput.rejectCredentialKey

/** Strict appearance and schedule decoding shared by complete profiles and device overlays. */
object ProfileAppearanceJson {
    /** Omitted fields stay null. An explicit overlay reset uses the theme-default enum. */
    data class ParsedAppearance(
        val theme: HomeTheme? = null,
        val colorMode: HomeColorMode? = null,
        val layout: HomeLayout? = null,
        val railPosition: RailPosition? = null,
        val panelPlacement: PanelPlacement? = null,
        val font: HomeFont? = null,
        val tileRadius: TileCornerRadius? = null,
        val tileShadow: TileShadow? = null,
        val tileLabels: Boolean? = null,
        val wallpaper: FieldPatch<HomeWallpaper> = FieldPatch.Inherit,
        val cardOpacityPercent: Int? = null,
    )

    private fun <T> readStyle(reader: Tokens, allowReset: Boolean, reset: T, parse: (String) -> T): T {
        if (allowReset && reader.peek() == Token.NULL) {
            reader.nextNull()
            return reset
        }
        require(reader.peek() == Token.STRING) { "Expected a style name." }
        return parse(reader.nextString())
    }

    fun readAppearance(reader: Tokens, allowReset: Boolean = false): ParsedAppearance {
        require(reader.peek() == Token.BEGIN_OBJECT) { "Expected an appearance object." }
        var theme: HomeTheme? = null
        var colorMode: HomeColorMode? = null
        var layout: HomeLayout? = null
        var rail: RailPosition? = null
        var placement: PanelPlacement? = null
        var font: HomeFont? = null
        var tileRadius: TileCornerRadius? = null
        var tileShadow: TileShadow? = null
        var tileLabels: Boolean? = null
        var wallpaper: FieldPatch<HomeWallpaper> = FieldPatch.Inherit
        var cardOpacityPercent: Int? = null
        val seen = mutableSetOf<String>()
        reader.beginObject()
        while (reader.hasNext()) {
            val field = reader.nextName()
            rejectCredentialKey(field)
            require(seen.add(field)) { "Duplicate appearance field: $field." }
            when (field) {
                "theme" -> {
                    require(reader.peek() == Token.STRING) { "Expected a theme name." }
                    theme = resolveTheme(reader.nextString())
                }
                "colorMode" -> {
                    require(reader.peek() == Token.STRING) { "Expected a color mode name." }
                    colorMode = resolveColorMode(reader.nextString())
                }
                "layout" -> {
                    require(reader.peek() == Token.STRING) { "Expected a layout name." }
                    layout = resolveLayout(reader.nextString())
                }
                "railPosition" -> {
                    require(reader.peek() == Token.STRING) { "Expected a rail position name." }
                    rail = resolveRail(reader.nextString())
                }
                "panelPlacement" -> {
                    require(reader.peek() == Token.STRING) { "Expected a panel placement name." }
                    placement = resolvePanelPlacement(reader.nextString())
                }
                "font" -> {
                    font = readStyle(reader, allowReset, HomeFont.THEME_DEFAULT, ::resolveFont)
                }
                "cardOpacityPercent" -> {
                    require(reader.peek() == Token.NUMBER) { "Expected integer cardOpacityPercent." }
                    cardOpacityPercent = reader.nextString().toIntOrNull()
                        ?: throw IllegalArgumentException("Expected integer cardOpacityPercent.")
                }
                "wallpaper" -> wallpaper = if (allowReset && reader.peek() == Token.NULL) {
                    reader.nextNull()
                    FieldPatch.Clear
                } else {
                    FieldPatch.Set(readWallpaper(reader))
                }
                "tiles" -> {
                    require(reader.peek() == Token.BEGIN_OBJECT) { "Expected a tiles object." }
                    val tileSeen = mutableSetOf<String>()
                    reader.beginObject()
                    while (reader.hasNext()) {
                        val tf = reader.nextName()
                        rejectCredentialKey(tf)
                        require(tileSeen.add(tf)) { "Duplicate tiles field: $tf." }
                        when (tf) {
                            "radius" -> {
                                tileRadius = readStyle(reader, allowReset, TileCornerRadius.THEME_DEFAULT, ::resolveRadius)
                            }
                            "shadow" -> {
                                tileShadow = readStyle(reader, allowReset, TileShadow.THEME_DEFAULT, ::resolveShadow)
                            }
                            "showLabels" -> {
                                require(reader.peek() == Token.BOOLEAN) { "Expected boolean for tiles.showLabels." }
                                tileLabels = reader.nextBoolean()
                            }
                            else -> throw IllegalArgumentException("Unexpected tiles field: $tf.")
                        }
                    }
                    reader.endObject()
                }
                else -> throw IllegalArgumentException("Unexpected appearance field: $field.")
            }
        }
        reader.endObject()
        return ParsedAppearance(
            theme = theme,
            colorMode = colorMode,
            layout = layout,
            railPosition = rail,
            panelPlacement = placement,
            font = font,
            tileRadius = tileRadius,
            tileShadow = tileShadow,
            tileLabels = tileLabels,
            wallpaper = wallpaper,
            cardOpacityPercent = cardOpacityPercent,
        )
    }

    private fun readWallpaper(reader: Tokens): HomeWallpaper {
        require(reader.peek() == Token.BEGIN_OBJECT) { "Expected a wallpaper object." }
        var source: String? = null
        var dimPercent = HomeWallpaper.DEFAULT_DIM_PERCENT
        val seen = mutableSetOf<String>()
        reader.beginObject()
        while (reader.hasNext()) {
            val field = reader.nextName()
            rejectCredentialKey(field)
            require(seen.add(field)) { "Duplicate wallpaper field: $field." }
            when (field) {
                "source" -> {
                    require(reader.peek() == Token.STRING) { "Expected a wallpaper source string." }
                    source = reader.nextString()
                }
                "dimPercent" -> {
                    require(reader.peek() == Token.NUMBER) { "Expected integer wallpaper dimPercent." }
                    dimPercent = reader.nextString().toIntOrNull()
                        ?: throw IllegalArgumentException("Expected integer wallpaper dimPercent.")
                }
                else -> throw IllegalArgumentException("Unexpected wallpaper field: $field.")
            }
        }
        reader.endObject()
        return HomeWallpaper(requireNotNull(source) { "Wallpaper needs a source." }, dimPercent)
    }

    fun readSchedule(reader: Tokens): List<ScheduleWindow> {
        require(reader.peek() == Token.BEGIN_ARRAY) { "Expected a schedule array." }
        val windows = mutableListOf<ScheduleWindow>()
        val seenIds = mutableSetOf<String>()
        reader.beginArray()
        while (reader.hasNext()) {
            require(windows.size < AppearanceSchedule.MAX_WINDOWS) {
                "Use at most ${AppearanceSchedule.MAX_WINDOWS} schedule windows."
            }
            require(reader.peek() == Token.BEGIN_OBJECT) { "Expected a schedule window object." }
            var id: String? = null
            var days: Set<ScheduleDay> = ScheduleDay.ALL
            var fromMin: Int? = null
            var toMin: Int? = null
            var patch: SchedulePatch? = null
            val seen = mutableSetOf<String>()
            reader.beginObject()
            while (reader.hasNext()) {
                val field = reader.nextName()
                rejectCredentialKey(field)
                require(seen.add(field)) { "Duplicate schedule field: $field." }
                when (field) {
                    "id" -> {
                        require(reader.peek() == Token.STRING) { "Expected a schedule window ID." }
                        val value = reader.nextString()
                        require(HomeSections.isValidSectionId(value) && seenIds.add(value)) {
                            "Invalid or duplicate schedule window ID."
                        }
                        id = value
                    }
                    "days" -> {
                        require(reader.peek() == Token.BEGIN_ARRAY) { "Expected a days array." }
                        val daySet = linkedSetOf<ScheduleDay>()
                        reader.beginArray()
                        while (reader.hasNext()) {
                            require(reader.peek() == Token.STRING) { "Expected a weekday name." }
                            val d = ScheduleDay.of(reader.nextString())
                                ?: throw IllegalArgumentException("Unknown weekday name.")
                            require(daySet.add(d)) { "Duplicate weekday in schedule window." }
                        }
                        reader.endArray()
                        require(daySet.isNotEmpty()) { "Schedule days must not be empty." }
                        days = daySet
                    }
                    "from" -> {
                        require(reader.peek() == Token.STRING) { "Expected a HH:MM from time." }
                        fromMin = AppearanceSchedule.parseTime(reader.nextString())
                            ?: throw IllegalArgumentException("Invalid schedule from time.")
                    }
                    "to" -> {
                        require(reader.peek() == Token.STRING) { "Expected a HH:MM to time." }
                        toMin = AppearanceSchedule.parseTime(reader.nextString())
                            ?: throw IllegalArgumentException("Invalid schedule to time.")
                    }
                    "set" -> {
                        require(reader.peek() == Token.BEGIN_OBJECT) { "Expected a schedule set object." }
                        var wTheme: HomeTheme? = null
                        var wMode: HomeColorMode? = null
                        var wRest: ScreenRestPatch? = null
                        val setSeen = mutableSetOf<String>()
                        reader.beginObject()
                        while (reader.hasNext()) {
                            val sf = reader.nextName()
                            rejectCredentialKey(sf)
                            require(setSeen.add(sf)) { "Duplicate schedule set field: $sf." }
                            when (sf) {
                                "theme" -> {
                                    require(reader.peek() == Token.STRING) { "Expected a theme name." }
                                    wTheme = resolveTheme(reader.nextString())
                                }
                                "colorMode" -> {
                                    require(reader.peek() == Token.STRING) { "Expected a color mode name." }
                                    wMode = resolveColorMode(reader.nextString())
                                }
                                "screenRest" -> {
                                    val sr = readScreenRestPatch(reader)
                                    require(!sr.isEmpty) { "Schedule screenRest must not be empty." }
                                    wRest = sr
                                }
                                else -> throw IllegalArgumentException("Unexpected schedule set field: $sf.")
                            }
                        }
                        reader.endObject()
                        patch = SchedulePatch(theme = wTheme, colorMode = wMode, screenRest = wRest)
                        require(!patch.isEmpty) { "Schedule set must override at least one field." }
                    }
                    else -> throw IllegalArgumentException("Unexpected schedule field: $field.")
                }
            }
            reader.endObject()
            require(id != null && fromMin != null && toMin != null && patch != null) { "Incomplete schedule window." }
            require(fromMin != toMin) { "Schedule window start and end times cannot be identical." }
            windows += ScheduleWindow(id = id, days = days, fromMinutes = fromMin, toMinutes = toMin, set = patch)
        }
        reader.endArray()
        require(!AppearanceSchedule.hasOverlap(windows)) { "Schedule windows cannot overlap." }
        return windows
    }

    // The compatible stored reader shares value resolution after applying its own input rules.
    fun resolveTheme(value: String): HomeTheme =
        HomeTheme.entries.firstOrNull { it.value == value }
            ?: throw IllegalArgumentException("Unknown theme.")

    fun resolveColorMode(value: String): HomeColorMode =
        HomeColorMode.entries.firstOrNull { it.value == value }
            ?: throw IllegalArgumentException("Unknown color mode.")

    fun resolveLayout(value: String): HomeLayout =
        HomeLayout.entries.firstOrNull { it.value == value }
            ?: throw IllegalArgumentException("Unknown layout.")

    fun resolveRail(value: String): RailPosition =
        RailPosition.entries.firstOrNull { it.value == value }
            ?: throw IllegalArgumentException("Unknown rail position.")

    fun resolvePanelPlacement(value: String): PanelPlacement =
        PanelPlacement.entries.firstOrNull { it.value == value }
            ?: throw IllegalArgumentException("Unknown panel placement.")

    fun resolveFont(value: String): HomeFont =
        HomeFont.of(value) ?: throw IllegalArgumentException("Unknown font.")

    fun resolveRadius(value: String): TileCornerRadius =
        TileCornerRadius.of(value) ?: throw IllegalArgumentException("Unknown tile radius.")

    fun resolveShadow(value: String): TileShadow =
        TileShadow.of(value) ?: throw IllegalArgumentException("Unknown tile shadow.")
}
