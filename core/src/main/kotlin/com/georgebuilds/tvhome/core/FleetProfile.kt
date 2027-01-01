package com.georgebuilds.tvhome.core

import java.net.URI
import java.util.Locale

data class ProfileMeta(
    val name: String? = null,
    val revision: String? = null,
    val source: String? = null,
) {
    val isEmpty: Boolean get() = name == null && revision == null && source == null
}

data class DeviceIdentity(
    val tvName: String?,
    val deviceCodename: String,
)

enum class MatchBasis(val label: String) {
    NAME("name"),
    CODENAME("codename"),
    NAME_AND_CODENAME("name and codename"),
}

data class DeviceMatch(
    val tvName: String? = null,
    val deviceCodename: String? = null,
) {
    init {
        require(tvName != null || deviceCodename != null) { "Device match requires tvName or deviceCodename." }
    }

    fun matches(identity: DeviceIdentity): Boolean =
        (tvName == null || identity.tvName == tvName) &&
            (deviceCodename == null || identity.deviceCodename == deviceCodename)
}

enum class ProfileKey {
    ORDER,
    SECTIONS,
    START_FOCUS,
    HEADER,
    HIDDEN,
    SHOWN,
    NEW_APPS,
    ITEMS,
    THEME,
    COLOR_MODE,
    LAYOUT,
    RAIL_POSITION,
    PANEL_PLACEMENT,
    FONT,
    TILE_RADIUS,
    TILE_SHADOW,
    TILE_LABELS,
    WALLPAPER,
    CARD_OPACITY,
    PANELS,
    SCREEN_REST,
    SCHEDULE,
}

data class ProfilePatch(
    val order: List<String>? = null,
    val sections: List<HomeSection>? = null,
    val startFocus: FieldPatch<String> = FieldPatch.Inherit,
    val header: HomeHeaderPatch? = null,
    val hidden: Set<String>? = null,
    val shown: Set<String>? = null,
    val newApps: NewAppsPolicy? = null,
    val items: Map<String, ItemPatch>? = null,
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
    val panels: List<HookPanel>? = null,
    val screenRest: ScreenRestPatch? = null,
    val schedule: List<ScheduleWindow>? = null,
) {
    init {
        require(cardOpacityPercent == null || cardOpacityPercent in 0..100) {
            "cardOpacityPercent must be between 0 and 100."
        }
        require(order == null || sections == null) {
            "Profile patch cannot set both order and sections."
        }
    }

    val keys: Set<ProfileKey>
        get() = buildSet {
            if (order != null) add(ProfileKey.ORDER)
            if (sections != null) add(ProfileKey.SECTIONS)
            if (startFocus !== FieldPatch.Inherit) add(ProfileKey.START_FOCUS)
            if (header != null && !header.isEmpty) add(ProfileKey.HEADER)
            if (hidden != null) add(ProfileKey.HIDDEN)
            if (shown != null) add(ProfileKey.SHOWN)
            if (newApps != null) add(ProfileKey.NEW_APPS)
            if (items != null) add(ProfileKey.ITEMS)
            if (theme != null) add(ProfileKey.THEME)
            if (colorMode != null) add(ProfileKey.COLOR_MODE)
            if (layout != null) add(ProfileKey.LAYOUT)
            if (railPosition != null) add(ProfileKey.RAIL_POSITION)
            if (panelPlacement != null) add(ProfileKey.PANEL_PLACEMENT)
            if (font != null) add(ProfileKey.FONT)
            if (tileRadius != null) add(ProfileKey.TILE_RADIUS)
            if (tileShadow != null) add(ProfileKey.TILE_SHADOW)
            if (tileLabels != null) add(ProfileKey.TILE_LABELS)
            if (wallpaper !== FieldPatch.Inherit) add(ProfileKey.WALLPAPER)
            if (cardOpacityPercent != null) add(ProfileKey.CARD_OPACITY)
            if (panels != null) add(ProfileKey.PANELS)
            if (screenRest != null && !screenRest.isEmpty) add(ProfileKey.SCREEN_REST)
            if (schedule != null) add(ProfileKey.SCHEDULE)
        }

    val isEmpty: Boolean get() = keys.isEmpty()

    val allTargetKeys: Set<String>
        get() = buildSet {
            order?.let(::addAll)
            sections?.forEach { addAll(it.items) }
            if (startFocus is FieldPatch.Set && TargetId.isValidTarget(startFocus.value)) {
                add(startFocus.value)
            }
            hidden?.let(::addAll)
            shown?.let(::addAll)
            items?.keys?.let(::addAll)
        }

    companion object {
        val EMPTY = ProfilePatch()
    }
}

data class DeviceOverlay(
    val id: String,
    val match: DeviceMatch,
    val set: ProfilePatch,
) {
    init {
        require(FleetProfile.isValidDeviceId(id)) { "Invalid device overlay ID." }
    }
}

data class FleetDocument(
    val schemaUrl: String? = null,
    val meta: ProfileMeta? = null,
    val base: HomeProfile = HomeProfile(),
    val devices: List<DeviceOverlay> = emptyList(),
) {
    init {
        require(devices.size <= FleetProfile.MAX_OVERLAYS) {
            "Use at most ${FleetProfile.MAX_OVERLAYS} device overlays."
        }
        require(devices.mapTo(hashSetOf()) { it.id }.size == devices.size) {
            "Duplicate device overlay ID."
        }
    }

    val hasFleetFields: Boolean
        get() = schemaUrl != null || (meta != null && !meta.isEmpty) || devices.isNotEmpty()
}

object FleetProfile {
    const val MAX_OVERLAYS = 8
    const val MAX_META_LENGTH = 64
    const val MAX_SCHEMA_URL_LENGTH = 256
    const val SAVED_UNSYNCED_LABEL = "Saved to: this TV only, as an unsynced change"

    private val DEVICE_ID_REGEX = Regex("[a-z][a-z0-9-]{0,31}")
    private val CREDENTIAL_KEYS = setOf(
        "token",
        "pat",
        "secret",
        "password",
        "apikey",
        "api_key",
        "authorization",
        "bearer",
    )

    fun isValidDeviceId(value: String): Boolean = DEVICE_ID_REGEX.matches(value)

    fun isValidDeviceCodename(value: String): Boolean =
        value.isNotBlank() &&
            value.length <= MAX_META_LENGTH &&
            value == value.trim() &&
            ProfileLabels.isPlainUnicode(value)

    fun isValidMetaText(value: String): Boolean =
        value.isNotBlank() &&
            value.length <= MAX_META_LENGTH &&
            ProfileLabels.isPlainUnicode(value)

    fun hasUrlUserInfo(value: String): Boolean {
        val schemeEnd = value.indexOf("://")
        if (schemeEnd < 0) return false
        val afterScheme = value.substring(schemeEnd + 3)
        var end = afterScheme.length
        for (i in afterScheme.indices) {
            val ch = afterScheme[i]
            if (ch == '/' || ch == '?' || ch == '#') {
                end = i
                break
            }
        }
        return '@' in afterScheme.substring(0, end)
    }

    fun isValidMetaSource(value: String): Boolean = isValidMetaText(value) && !hasUrlUserInfo(value)

    fun isValidSchemaUrl(value: String): Boolean {
        if (value.length > MAX_SCHEMA_URL_LENGTH || !value.startsWith("https://")) return false
        if (!ProfileLabels.isPlainUnicode(value) || value.any(Char::isWhitespace) || hasUrlUserInfo(value)) return false
        val uri = runCatching { URI(value) }.getOrNull() ?: return false
        return uri.host != null
    }

    fun isCredentialKey(key: String): Boolean = key.lowercase(Locale.ROOT) in CREDENTIAL_KEYS

    fun match(doc: FleetDocument, id: DeviceIdentity): DeviceOverlay? =
        doc.devices.firstOrNull { it.match.matches(id) }

    fun matchBasis(match: DeviceMatch): MatchBasis = when {
        match.tvName != null && match.deviceCodename != null -> MatchBasis.NAME_AND_CODENAME
        match.tvName != null -> MatchBasis.NAME
        else -> MatchBasis.CODENAME
    }

    fun resolve(doc: FleetDocument, id: DeviceIdentity): HomeProfile =
        match(doc, id)?.let { apply(doc.base, it.set) } ?: doc.base

    fun apply(profile: HomeProfile, patch: ProfilePatch): HomeProfile {
        val nextOrder: List<String>
        val nextSections: List<HomeSection>
        when {
            patch.sections != null -> {
                nextOrder = emptyList()
                nextSections = patch.sections
            }
            patch.order != null -> {
                nextOrder = patch.order
                nextSections = emptyList()
            }
            else -> {
                nextOrder = profile.order
                nextSections = profile.sections
            }
        }
        val nextStartFocus = when (patch.startFocus) {
            FieldPatch.Inherit -> profile.startFocus
            FieldPatch.Clear -> null
            is FieldPatch.Set -> patch.startFocus.value
        }
        val nextItems = if (patch.items == null) {
            profile.items
        } else {
            val merged = LinkedHashMap(profile.items)
            for ((key, itemPatch) in patch.items) {
                val resolved = itemPatch.applyTo(merged[key])
                if (resolved == null) merged.remove(key) else merged[key] = resolved
            }
            merged.toMap()
        }
        val nextTiles = TileAppearance(
            radius = patch.tileRadius ?: profile.appearance.tiles.radius,
            shadow = patch.tileShadow ?: profile.appearance.tiles.shadow,
            showLabels = patch.tileLabels ?: profile.appearance.tiles.showLabels,
        )
        return profile.copy(
            order = nextOrder,
            sections = nextSections,
            startFocus = nextStartFocus,
            header = patch.header?.applyTo(profile.header) ?: profile.header,
            appearance = HomeAppearance(
                theme = patch.theme ?: profile.appearance.theme,
                colorMode = patch.colorMode ?: profile.appearance.colorMode,
                layout = patch.layout ?: profile.appearance.layout,
                railPosition = patch.railPosition ?: profile.appearance.railPosition,
                panelPlacement = patch.panelPlacement ?: profile.appearance.panelPlacement,
                font = patch.font ?: profile.appearance.font,
                tiles = nextTiles,
                cardOpacityPercent = patch.cardOpacityPercent ?: profile.appearance.cardOpacityPercent,
                wallpaper = when (patch.wallpaper) {
                    FieldPatch.Inherit -> profile.appearance.wallpaper
                    FieldPatch.Clear -> null
                    is FieldPatch.Set -> patch.wallpaper.value
                },
            ),
            panels = patch.panels ?: profile.panels,
            hidden = patch.hidden ?: profile.hidden,
            shown = patch.shown ?: profile.shown,
            items = nextItems,
            screenRest = patch.screenRest?.applyTo(profile.screenRest) ?: profile.screenRest,
            schedule = patch.schedule ?: profile.schedule,
            newApps = patch.newApps ?: profile.newApps,
        )
    }

    fun merge(base: ProfilePatch, delta: ProfilePatch): ProfilePatch {
        val mergedOrder: List<String>?
        val mergedSections: List<HomeSection>?
        when {
            delta.sections != null -> {
                mergedOrder = null
                mergedSections = delta.sections
            }
            delta.order != null -> {
                mergedOrder = delta.order
                mergedSections = null
            }
            else -> {
                mergedOrder = base.order
                mergedSections = base.sections
            }
        }
        val mergedItems = when {
            base.items == null -> delta.items
            delta.items == null -> base.items
            else -> {
                val out = LinkedHashMap(base.items)
                for ((key, deltaItem) in delta.items) {
                    val prior = out[key]
                    out[key] = prior?.mergeWith(deltaItem) ?: deltaItem
                }
                out.toMap()
            }
        }
        val mergedHeader = when {
            base.header == null -> delta.header
            delta.header == null -> base.header
            else -> base.header.mergeWith(delta.header)
        }
        val mergedScreenRest = when {
            base.screenRest == null -> delta.screenRest
            delta.screenRest == null -> base.screenRest
            else -> base.screenRest.mergeWith(delta.screenRest)
        }
        return ProfilePatch(
            order = mergedOrder,
            sections = mergedSections,
            startFocus = if (delta.startFocus === FieldPatch.Inherit) base.startFocus else delta.startFocus,
            header = mergedHeader,
            hidden = delta.hidden ?: base.hidden,
            shown = delta.shown ?: base.shown,
            newApps = delta.newApps ?: base.newApps,
            items = mergedItems,
            theme = delta.theme ?: base.theme,
            colorMode = delta.colorMode ?: base.colorMode,
            layout = delta.layout ?: base.layout,
            railPosition = delta.railPosition ?: base.railPosition,
            panelPlacement = delta.panelPlacement ?: base.panelPlacement,
            font = delta.font ?: base.font,
            tileRadius = delta.tileRadius ?: base.tileRadius,
            tileShadow = delta.tileShadow ?: base.tileShadow,
            tileLabels = delta.tileLabels ?: base.tileLabels,
            wallpaper = if (delta.wallpaper === FieldPatch.Inherit) base.wallpaper else delta.wallpaper,
            cardOpacityPercent = delta.cardOpacityPercent ?: base.cardOpacityPercent,
            panels = delta.panels ?: base.panels,
            screenRest = mergedScreenRest,
            schedule = delta.schedule ?: base.schedule,
        )
    }

    /**
     * The smallest patch that turns [before] into [after], so that `apply(before, diff(before, after))`
     * equals [after]. The phone editor sends a whole resolved profile for this TV; diffing it against
     * the profile the TV shows turns it back into an edit of this TV that leaves fleet fields alone.
     */
    fun diff(before: HomeProfile, after: HomeProfile): ProfilePatch {
        val layoutChanged = before.order != after.order || before.sections != after.sections
        val itemKeys = LinkedHashSet(before.items.keys).apply { addAll(after.items.keys) }
        val items = buildMap {
            for (key in itemKeys) {
                val prior = before.items[key]
                val next = after.items[key]
                if (prior == next) continue
                put(
                    key,
                    ItemPatch(
                        label = diffField(prior?.label, next?.label),
                        thumbnail = diffField(prior?.thumbnail, next?.thumbnail),
                        showLabel = diffField(prior?.showLabel, next?.showLabel),
                    ),
                )
            }
        }
        val a = before.appearance
        val b = after.appearance
        val rest = ScreenRestPatch(
            idleMinutes = after.screenRest.idleMinutes.takeIf { it != before.screenRest.idleMinutes },
            showClock = after.screenRest.showClock.takeIf { it != before.screenRest.showClock },
            showPanels = after.screenRest.showPanels.takeIf { it != before.screenRest.showPanels },
        )
        return ProfilePatch(
            order = after.order.takeIf { layoutChanged && after.sections.isEmpty() },
            sections = after.sections.takeIf { layoutChanged && it.isNotEmpty() },
            startFocus = diffField(before.startFocus, after.startFocus),
            header = HomeHeaderPatch.diff(before.header, after.header),
            hidden = after.hidden.takeIf { it != before.hidden },
            shown = after.shown.takeIf { it != before.shown },
            newApps = after.newApps.takeIf { it != before.newApps },
            items = items.takeIf { it.isNotEmpty() },
            theme = b.theme.takeIf { it != a.theme },
            colorMode = b.colorMode.takeIf { it != a.colorMode },
            layout = b.layout.takeIf { it != a.layout },
            railPosition = b.railPosition.takeIf { it != a.railPosition },
            panelPlacement = b.panelPlacement.takeIf { it != a.panelPlacement },
            font = b.font.takeIf { it != a.font },
            tileRadius = b.tiles.radius.takeIf { it != a.tiles.radius },
            tileShadow = b.tiles.shadow.takeIf { it != a.tiles.shadow },
            tileLabels = b.tiles.showLabels.takeIf { it != a.tiles.showLabels },
            wallpaper = diffField(a.wallpaper, b.wallpaper),
            cardOpacityPercent = b.cardOpacityPercent.takeIf { it != a.cardOpacityPercent },
            panels = after.panels.takeIf { it != before.panels },
            screenRest = rest.takeUnless { it.isEmpty },
            schedule = after.schedule.takeIf { it != before.schedule },
        )
    }

    /**
     * The patch for a send from the phone editor. The editor sends this TV's whole effective order
     * back, so unless the phone actually moved something the stored order (often empty in a fleet
     * file) is kept; otherwise a colour change alone would pin `ORDER` as an override.
     */
    fun phoneEditPatch(
        current: HomeProfile,
        sent: HomeProfile,
        installedIds: List<String>,
        keys: ResolvedKeys = ResolvedKeys.NONE,
    ): ProfilePatch {
        val target = if (current.changesOrder(sent, installedIds, keys)) {
            sent
        } else {
            sent.copy(order = current.order, sections = current.sections)
        }
        return diff(current, target)
    }

    /**
     * Review header for a phone edit, which leaves the stored document as it is. While Profile Sync is
     * on the edit is kept on this TV as an unsynced change, so the save line says that instead of an overlay.
     */
    fun phoneEditReviewHeader(current: FleetDocument, identity: DeviceIdentity, syncActive: Boolean): List<String> {
        val header = reviewHeader(current, current, identity)
        if (!syncActive) return header
        return header.dropLast(if (header.isEmpty()) 0 else 1) + SAVED_UNSYNCED_LABEL
    }

    private fun <T> diffField(before: T?, after: T?): FieldPatch<T> = when {
        before == after -> FieldPatch.Inherit
        after == null -> FieldPatch.Clear
        else -> FieldPatch.Set(after)
    }

    /**
     * Folds [override] into [doc] for [id]: if an overlay matches, each edited key is written
     * into that overlay's `set` so other TVs in the fleet remain untouched; otherwise it writes
     * into `base`.
     */
    fun fold(doc: FleetDocument, id: DeviceIdentity, override: ProfilePatch): FleetDocument {
        if (override.isEmpty) return doc
        val matchedIndex = doc.devices.indexOfFirst { it.match.matches(id) }
        if (matchedIndex < 0) return doc.copy(base = apply(doc.base, override))
        val updatedDevices = doc.devices.toMutableList()
        val overlay = updatedDevices[matchedIndex]
        updatedDevices[matchedIndex] = overlay.copy(set = merge(overlay.set, override))
        return doc.copy(devices = updatedDevices.toList())
    }

    /** Drops override entries whose values already equal [remoteEffective] (per key and field for `items`). */
    fun prune(override: ProfilePatch, remoteEffective: HomeProfile): ProfilePatch {
        val remainingStartFocus = when (override.startFocus) {
            FieldPatch.Inherit -> FieldPatch.Inherit
            FieldPatch.Clear -> if (remoteEffective.startFocus == null) FieldPatch.Inherit else FieldPatch.Clear
            is FieldPatch.Set -> if (override.startFocus.value == remoteEffective.startFocus) {
                FieldPatch.Inherit
            } else {
                override.startFocus
            }
        }
        val remainingItems = override.items?.let { map ->
            buildMap {
                for ((key, itemPatch) in map) {
                    val pruned = itemPatch.pruneAgainst(remoteEffective.items[key])
                    if (pruned != null) put(key, pruned)
                }
            }.takeIf { it.isNotEmpty() }
        }
        return ProfilePatch(
            order = override.order?.takeIf { it != remoteEffective.order || remoteEffective.sections.isNotEmpty() },
            sections = override.sections?.takeIf { it != remoteEffective.sections },
            startFocus = remainingStartFocus,
            header = override.header?.pruneAgainst(remoteEffective.header),
            hidden = override.hidden?.takeIf { it != remoteEffective.hidden },
            shown = override.shown?.takeIf { it != remoteEffective.shown },
            newApps = override.newApps?.takeIf { it != remoteEffective.newApps },
            items = remainingItems,
            theme = override.theme?.takeIf { it != remoteEffective.appearance.theme },
            colorMode = override.colorMode?.takeIf { it != remoteEffective.appearance.colorMode },
            layout = override.layout?.takeIf { it != remoteEffective.appearance.layout },
            railPosition = override.railPosition?.takeIf { it != remoteEffective.appearance.railPosition },
            panelPlacement = override.panelPlacement?.takeIf { it != remoteEffective.appearance.panelPlacement },
            font = override.font?.takeIf { it != remoteEffective.appearance.font },
            tileRadius = override.tileRadius?.takeIf { it != remoteEffective.appearance.tiles.radius },
            tileShadow = override.tileShadow?.takeIf { it != remoteEffective.appearance.tiles.shadow },
            tileLabels = override.tileLabels?.takeIf { it != remoteEffective.appearance.tiles.showLabels },
            cardOpacityPercent = override.cardOpacityPercent?.takeIf { it != remoteEffective.appearance.cardOpacityPercent },
            wallpaper = when (val wallpaper = override.wallpaper) {
                FieldPatch.Inherit -> FieldPatch.Inherit
                FieldPatch.Clear -> if (remoteEffective.appearance.wallpaper == null) FieldPatch.Inherit else wallpaper
                is FieldPatch.Set -> if (wallpaper.value == remoteEffective.appearance.wallpaper) FieldPatch.Inherit else wallpaper
            },
            panels = override.panels?.takeIf { it != remoteEffective.panels },
            screenRest = override.screenRest?.pruneAgainst(remoteEffective.screenRest),
            schedule = override.schedule?.takeIf { it != remoteEffective.schedule },
        )
    }

    fun changedKeys(before: HomeProfile, after: HomeProfile): Set<ProfileKey> = buildSet {
        if (before.order != after.order) add(ProfileKey.ORDER)
        if (before.sections != after.sections) add(ProfileKey.SECTIONS)
        if (before.startFocus != after.startFocus) add(ProfileKey.START_FOCUS)
        if (before.header != after.header) add(ProfileKey.HEADER)
        if (before.hidden != after.hidden) add(ProfileKey.HIDDEN)
        if (before.shown != after.shown) add(ProfileKey.SHOWN)
        if (before.newApps != after.newApps) add(ProfileKey.NEW_APPS)
        if (before.items != after.items) add(ProfileKey.ITEMS)
        if (before.appearance.theme != after.appearance.theme) add(ProfileKey.THEME)
        if (before.appearance.colorMode != after.appearance.colorMode) add(ProfileKey.COLOR_MODE)
        if (before.appearance.layout != after.appearance.layout) add(ProfileKey.LAYOUT)
        if (before.appearance.railPosition != after.appearance.railPosition) add(ProfileKey.RAIL_POSITION)
        if (before.appearance.panelPlacement != after.appearance.panelPlacement) add(ProfileKey.PANEL_PLACEMENT)
        if (before.appearance.font != after.appearance.font) add(ProfileKey.FONT)
        if (before.appearance.tiles.radius != after.appearance.tiles.radius) add(ProfileKey.TILE_RADIUS)
        if (before.appearance.tiles.shadow != after.appearance.tiles.shadow) add(ProfileKey.TILE_SHADOW)
        if (before.appearance.tiles.showLabels != after.appearance.tiles.showLabels) add(ProfileKey.TILE_LABELS)
        if (before.appearance.wallpaper != after.appearance.wallpaper) add(ProfileKey.WALLPAPER)
        if (before.appearance.cardOpacityPercent != after.appearance.cardOpacityPercent) add(ProfileKey.CARD_OPACITY)
        if (before.panels != after.panels) add(ProfileKey.PANELS)
        if (before.screenRest != after.screenRest) add(ProfileKey.SCREEN_REST)
        if (before.schedule != after.schedule) add(ProfileKey.SCHEDULE)
    }

    /** Distinct `match.tvName` values from [docs] in first-seen order. */
    fun tvNameChoices(vararg docs: FleetDocument?): List<String> = buildList {
        val seen = hashSetOf<String>()
        for (doc in docs) {
            if (doc == null) continue
            for (overlay in doc.devices) {
                val tvName = overlay.match.tvName
                if (tvName != null && seen.add(tvName)) add(tvName)
            }
        }
    }

    /** Target description for couch edits under the active fleet document. */
    fun saveTargetLabel(doc: FleetDocument, identity: DeviceIdentity): String {
        val matched = match(doc, identity)
        return if (matched != null) "Saved to: ${matched.id} overlay" else "Saved to: profile"
    }

    /** Provenance header lines for diff-aware Preview when a fleet document is present. */
    fun reviewHeader(
        current: FleetDocument,
        proposed: FleetDocument,
        identity: DeviceIdentity,
    ): List<String> {
        if (!proposed.hasFleetFields) return emptyList()
        val lines = mutableListOf<String>()
        val name = proposed.meta?.name
        val beforeRev = current.meta?.revision
        val afterRev = proposed.meta?.revision
        val revPart = when {
            beforeRev != null && afterRev != null && beforeRev != afterRev -> "revision $beforeRev -> $afterRev"
            afterRev != null -> "revision $afterRev"
            beforeRev != null -> "revision $beforeRev -> none"
            else -> null
        }
        when {
            name != null && revPart != null -> lines += "Profile: $name, $revPart"
            name != null -> lines += "Profile: $name"
            revPart != null -> lines += "Profile: $revPart"
        }
        val matched = match(proposed, identity)
        if (proposed.devices.isNotEmpty()) {
            lines += if (matched != null) {
                "This TV: ${matched.id} (matched by ${matchBasis(matched.match).label})"
            } else {
                "This TV: base profile"
            }
            val others = proposed.devices.map { it.id }.filter { it != matched?.id }
            if (others.isNotEmpty()) {
                lines += "Other TVs in this file: ${others.joinToString(", ")}"
            }
        }
        lines += saveTargetLabel(proposed, identity)
        return lines
    }

    /** Compact status summary for the `THIS TV` section when a fleet document is active. */
    fun statusLine(doc: FleetDocument, identity: DeviceIdentity): String? {
        if (!doc.hasFleetFields) return null
        val parts = mutableListOf<String>()
        val name = doc.meta?.name
        val rev = doc.meta?.revision
        when {
            name != null && rev != null -> parts += "Profile: $name ($rev)"
            name != null -> parts += "Profile: $name"
            rev != null -> parts += "Revision: $rev"
        }
        val matched = match(doc, identity)
        if (doc.devices.isNotEmpty()) {
            parts += if (matched != null) {
                "This TV: ${matched.id} (matched by ${matchBasis(matched.match).label})"
            } else {
                "This TV: base profile"
            }
        }
        parts += saveTargetLabel(doc, identity)
        return parts.joinToString(" · ")
    }
}
