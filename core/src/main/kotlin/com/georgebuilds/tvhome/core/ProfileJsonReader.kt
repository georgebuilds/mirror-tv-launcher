package com.georgebuilds.tvhome.core

import com.georgebuilds.tvhome.core.ProfileAppearanceJson.ParsedAppearance
import com.georgebuilds.tvhome.core.ProfileHomeJson.ParsedHome
import com.georgebuilds.tvhome.core.ProfileJsonInput.Field
import com.georgebuilds.tvhome.core.ProfileJsonInput.Tokens
import java.io.Closeable
import java.io.InputStream
import java.io.Reader

/** Decodes a complete strict v1 profile. */
object ProfileJsonReader {
    fun read(stream: InputStream): ProfileImport = read(stream, ::StrictProfileJsonTokens)

    /** Validate raw input before opening the cursor, then close the cursor after decoding. The caller owns [stream]. */
    internal fun <Cursor> read(stream: InputStream, openTokens: (Reader) -> Cursor): ProfileImport
        where Cursor : Tokens, Cursor : Closeable =
        openTokens(ProfileJsonInput.readSource(stream).reader()).use { read(it) }

    fun read(reader: Tokens): ProfileImport {
        var parsedHome: ParsedHome? = null
        var itemPatches = linkedMapOf<String, ItemPatch>()
        var parsedApp: ParsedAppearance? = null
        var panels = emptyList<HookPanel>()
        var screenRestPatch: ScreenRestPatch? = null
        var schedule = emptyList<ScheduleWindow>()
        var devices = emptyList<DeviceOverlay>()

        val envelope = ProfileJsonInput.readEnvelope(reader) { field ->
            when (field) {
                Field.HOME -> parsedHome = ProfileHomeJson.readHome(reader, allowNull = false)
                Field.ITEMS -> itemPatches = ProfileHomeJson.readItemsPatchMap(reader, allowNull = false)
                Field.APPEARANCE -> parsedApp = ProfileAppearanceJson.readAppearance(reader)
                Field.PANELS -> panels = ProfilePanelJson.readPanels(reader)
                Field.SCREEN_REST -> screenRestPatch = ProfileJsonInput.readScreenRestPatch(reader)
                Field.SCHEDULE -> schedule = ProfileAppearanceJson.readSchedule(reader)
                Field.DEVICES -> devices = ProfileDeviceJson.readDevices(reader)
            }
        }

        // The strict base item reader requires at least one non-null customization.
        val items = itemPatches.mapValues { (_, patch) -> patch.applyTo(null)!! }

        val appearance = HomeAppearance(
            cardOpacityPercent = parsedApp?.cardOpacityPercent ?: HomeAppearance.DEFAULT_CARD_OPACITY_PERCENT,
            wallpaper = (parsedApp?.wallpaper as? FieldPatch.Set)?.value,
            theme = parsedApp?.theme ?: HomeTheme.LUMEN,
            colorMode = parsedApp?.colorMode ?: HomeColorMode.DARK,
            layout = parsedApp?.layout ?: HomeLayout.GRID,
            railPosition = parsedApp?.railPosition ?: RailPosition.LEFT,
            panelPlacement = parsedApp?.panelPlacement ?: PanelPlacement.TOP,
            font = parsedApp?.font ?: HomeFont.THEME_DEFAULT,
            tiles = TileAppearance(
                radius = parsedApp?.tileRadius ?: TileCornerRadius.THEME_DEFAULT,
                shadow = parsedApp?.tileShadow ?: TileShadow.THEME_DEFAULT,
                showLabels = parsedApp?.tileLabels ?: true,
            ),
        )
        val screenRest = screenRestPatch?.applyTo(AmbientConfig.DEFAULT) ?: AmbientConfig.DEFAULT
        val header = parsedHome?.header?.applyTo(HomeHeader.DEFAULT) ?: HomeHeader.DEFAULT
        val startFocus = (parsedHome?.startFocus as? FieldPatch.Set)?.value

        val imported = ProfileImport(
            order = parsedHome?.order.orEmpty(),
            sections = parsedHome?.sections.orEmpty(),
            startFocus = startFocus,
            header = header,
            appearance = appearance,
            panels = panels,
            hidden = parsedHome?.hidden?.toList().orEmpty(),
            shown = parsedHome?.shown?.toList().orEmpty(),
            items = items,
            screenRest = screenRest,
            schedule = schedule,
            newApps = parsedHome?.newApps ?: NewAppsPolicy(),
            schemaUrl = envelope.schemaUrl,
            meta = envelope.meta?.takeUnless { it.isEmpty },
            devices = devices,
        )

        // Validate every overlay resolves cleanly (section startFocus, hidden/shown, thumbnail count <= 64).
        val baseProfile = imported.toFleetDocument().base
        for (overlay in devices) {
            val resolved = FleetProfile.apply(baseProfile, overlay.set)
            require(resolved.hidden.none { it in resolved.shown }) {
                "Device overlay ${overlay.id} puts a target in both hidden and shown."
            }
            require(!TargetResolver.hasPackageConflict(resolved.hidden, resolved.shown)) {
                "Device overlay ${overlay.id} has a package conflict between hidden and shown."
            }
            if (resolved.startFocus != null) {
                require(HomeSections.isValidStartFocus(resolved.startFocus, resolved.sections)) {
                    "Device overlay ${overlay.id} startFocus references an unknown section."
                }
            }
            require(resolved.thumbnails.size <= ThumbnailRules.MAX_THUMBNAILS) {
                "Device overlay ${overlay.id} exceeds ${ThumbnailRules.MAX_THUMBNAILS} custom thumbnails."
            }
        }
        return imported
    }
}
