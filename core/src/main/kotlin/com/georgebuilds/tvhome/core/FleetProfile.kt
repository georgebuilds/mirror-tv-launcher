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
    HIDDEN,
    SHOWN,
    LABELS,
    THEME,
    COLOR_MODE,
    LAYOUT,
    RAIL_POSITION,
    PANEL_PLACEMENT,
    PANELS,
    AMBIENT,
    NEW_APPS,
}

data class ProfilePatch(
    val order: List<String>? = null,
    val hidden: Set<String>? = null,
    val shown: Set<String>? = null,
    val labels: Map<String, String>? = null,
    val theme: HomeTheme? = null,
    val colorMode: HomeColorMode? = null,
    val layout: HomeLayout? = null,
    val railPosition: RailPosition? = null,
    val panelPlacement: PanelPlacement? = null,
    val panels: List<HookPanel>? = null,
    val ambient: AmbientConfig? = null,
    val newApps: NewAppsPolicy? = null,
) {
    val keys: Set<ProfileKey>
        get() = buildSet {
            if (order != null) add(ProfileKey.ORDER)
            if (hidden != null) add(ProfileKey.HIDDEN)
            if (shown != null) add(ProfileKey.SHOWN)
            if (labels != null) add(ProfileKey.LABELS)
            if (theme != null) add(ProfileKey.THEME)
            if (colorMode != null) add(ProfileKey.COLOR_MODE)
            if (layout != null) add(ProfileKey.LAYOUT)
            if (railPosition != null) add(ProfileKey.RAIL_POSITION)
            if (panelPlacement != null) add(ProfileKey.PANEL_PLACEMENT)
            if (panels != null) add(ProfileKey.PANELS)
            if (ambient != null) add(ProfileKey.AMBIENT)
            if (newApps != null) add(ProfileKey.NEW_APPS)
        }

    val isEmpty: Boolean get() = keys.isEmpty()

    val allTargetKeys: Set<String>
        get() = buildSet {
            order?.let(::addAll)
            hidden?.let(::addAll)
            shown?.let(::addAll)
            labels?.keys?.let(::addAll)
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

    fun apply(profile: HomeProfile, patch: ProfilePatch): HomeProfile = profile.copy(
        order = patch.order ?: profile.order,
        appearance = HomeAppearance(
            theme = patch.theme ?: profile.appearance.theme,
            colorMode = patch.colorMode ?: profile.appearance.colorMode,
            layout = patch.layout ?: profile.appearance.layout,
            railPosition = patch.railPosition ?: profile.appearance.railPosition,
            panelPlacement = patch.panelPlacement ?: profile.appearance.panelPlacement,
        ),
        panels = patch.panels ?: profile.panels,
        hidden = patch.hidden ?: profile.hidden,
        shown = patch.shown ?: profile.shown,
        labels = if (patch.labels != null) profile.labels + patch.labels else profile.labels,
        ambient = patch.ambient ?: profile.ambient,
        newApps = patch.newApps ?: profile.newApps,
    )

    fun merge(base: ProfilePatch, delta: ProfilePatch): ProfilePatch = ProfilePatch(
        order = delta.order ?: base.order,
        hidden = delta.hidden ?: base.hidden,
        shown = delta.shown ?: base.shown,
        labels = when {
            base.labels == null -> delta.labels
            delta.labels == null -> base.labels
            else -> base.labels + delta.labels
        },
        theme = delta.theme ?: base.theme,
        colorMode = delta.colorMode ?: base.colorMode,
        layout = delta.layout ?: base.layout,
        railPosition = delta.railPosition ?: base.railPosition,
        panelPlacement = delta.panelPlacement ?: base.panelPlacement,
        panels = delta.panels ?: base.panels,
        ambient = delta.ambient ?: base.ambient,
        newApps = delta.newApps ?: base.newApps,
    )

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

    /** Drops override entries whose values already equal [remoteEffective] (per key for `labels`). */
    fun prune(override: ProfilePatch, remoteEffective: HomeProfile): ProfilePatch {
        val remainingLabels = override.labels
            ?.filter { (key, value) -> remoteEffective.labels[key] != value }
            ?.takeIf { it.isNotEmpty() }
        return ProfilePatch(
            order = override.order?.takeIf { it != remoteEffective.order },
            hidden = override.hidden?.takeIf { it != remoteEffective.hidden },
            shown = override.shown?.takeIf { it != remoteEffective.shown },
            labels = remainingLabels,
            theme = override.theme?.takeIf { it != remoteEffective.appearance.theme },
            colorMode = override.colorMode?.takeIf { it != remoteEffective.appearance.colorMode },
            layout = override.layout?.takeIf { it != remoteEffective.appearance.layout },
            railPosition = override.railPosition?.takeIf { it != remoteEffective.appearance.railPosition },
            panelPlacement = override.panelPlacement?.takeIf { it != remoteEffective.appearance.panelPlacement },
            panels = override.panels?.takeIf { it != remoteEffective.panels },
            ambient = override.ambient?.takeIf { it != remoteEffective.ambient },
            newApps = override.newApps?.takeIf { it != remoteEffective.newApps },
        )
    }

    fun changedKeys(before: HomeProfile, after: HomeProfile): Set<ProfileKey> = buildSet {
        if (before.order != after.order) add(ProfileKey.ORDER)
        if (before.hidden != after.hidden) add(ProfileKey.HIDDEN)
        if (before.shown != after.shown) add(ProfileKey.SHOWN)
        if (before.labels != after.labels) add(ProfileKey.LABELS)
        if (before.appearance.theme != after.appearance.theme) add(ProfileKey.THEME)
        if (before.appearance.colorMode != after.appearance.colorMode) add(ProfileKey.COLOR_MODE)
        if (before.appearance.layout != after.appearance.layout) add(ProfileKey.LAYOUT)
        if (before.appearance.railPosition != after.appearance.railPosition) add(ProfileKey.RAIL_POSITION)
        if (before.appearance.panelPlacement != after.appearance.panelPlacement) add(ProfileKey.PANEL_PLACEMENT)
        if (before.panels != after.panels) add(ProfileKey.PANELS)
        if (before.ambient != after.ambient) add(ProfileKey.AMBIENT)
        if (before.newApps != after.newApps) add(ProfileKey.NEW_APPS)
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
