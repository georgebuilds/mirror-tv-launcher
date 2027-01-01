package com.georgebuilds.tvhome.core.profilesync

import com.georgebuilds.tvhome.core.DeviceIdentity
import com.georgebuilds.tvhome.core.FieldPatch
import com.georgebuilds.tvhome.core.FleetDocument
import com.georgebuilds.tvhome.core.FleetProfile
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.ItemConfig
import com.georgebuilds.tvhome.core.ItemPatch
import com.georgebuilds.tvhome.core.JsonText
import com.georgebuilds.tvhome.core.ProfileKey
import com.georgebuilds.tvhome.core.ProfilePatch
import com.georgebuilds.tvhome.core.ScheduleDay
import com.georgebuilds.tvhome.core.ThumbnailRules
import com.georgebuilds.tvhome.core.ThumbnailSpec

/** How Profile Sync applies non-conflicting remote changes. */
enum class ProfileSyncMode(val value: String) {
    AUTO("auto"),
    REVIEW("review"),
    ;

    companion object {
        fun of(value: String?): ProfileSyncMode? = entries.firstOrNull { it.value == value }
    }
}

/** Applied and dismissed fingerprints scoped to one remote source identity. */
data class SyncLedger(
    val appliedFingerprint: String? = null,
    val dismissedFingerprint: String? = null,
    val sourceIdentity: String? = null,
)

/** Active on-TV interactions that defer automatic reconciliation until they end. */
data class SyncHolds(
    val profileScreenResumed: Boolean = false,
    val previewOpen: Boolean = false,
    val phoneEditorListening: Boolean = false,
    val homeMoveActive: Boolean = false,
) {
    val any: Boolean
        get() = profileScreenResumed || previewOpen || phoneEditorListening || homeMoveActive
}

/** Why a fetched remote profile was staged for explicit on-TV review instead of auto-applying. */
enum class StageReason(val value: String) {
    FIRST_SYNC("first_sync"),
    CONFLICTING_OVERRIDES("conflicting_overrides"),
    REVIEW_MODE("review_mode"),
    EMPTY_HOME("empty_home"),
    PANEL_SOURCES_CHANGED("panel_sources_changed"),
    THUMBNAIL_SOURCES_CHANGED("thumbnail_sources_changed"),
    ;

    companion object {
        fun of(value: String?): StageReason? = entries.firstOrNull { it.value == value }
    }
}

/** Outcome of evaluating one validated remote profile against the TV's local state. */
sealed interface ReconcileDecision {
    data object Noop : ReconcileDecision
    data object Defer : ReconcileDecision
    data class AutoApply(val prunedOverride: ProfilePatch) : ReconcileDecision
    data class Stage(
        val reason: StageReason,
        val conflictingKeys: Set<ProfileKey>,
        val conflictingItemKeys: Set<String> = emptySet(),
    ) : ReconcileDecision
}

/** The three user actions offered when a staged remote update conflicts with local overrides. */
enum class ConflictChoice {
    USE_REPO_VERSION,
    KEEP_MY_CHANGES,
    NOT_NOW,
}

/** Pure state transition produced by a user's choice in staged Preview. */
sealed interface ConflictResolution {
    data class Apply(val nextOverride: ProfilePatch) : ConflictResolution
    data class Dismiss(val dismissedFingerprint: String) : ConflictResolution
}

/**
 * Pure device-local override layer reconciler for pull-based Profile Sync.
 *
 * Remote documents stay byte-aligned with Git while couch edits live in a per-TV override patch.
 * Non-conflicting pulls auto-apply and prune converged override entries; first sync, conflicts,
 * Always review mode, empty-Home guard, changed panel sources, and changed LAN thumbnail sources
 * stage for Preview.
 */
object ProfileSyncReconciler {
    fun decide(
        mode: ProfileSyncMode,
        ledger: SyncLedger,
        currentDoc: FleetDocument,
        currentOverride: ProfilePatch,
        remoteDoc: FleetDocument,
        remoteFingerprint: String,
        identity: DeviceIdentity,
        emptyHome: Boolean,
        panelSourcesChanged: Boolean,
        holds: SyncHolds,
        sourceIdentity: String? = ledger.sourceIdentity,
        thumbnailSourcesChanged: Boolean = false,
    ): ReconcileDecision {
        val sameSource = ledger.sourceIdentity == sourceIdentity
        val effectiveApplied = if (sameSource) ledger.appliedFingerprint else null
        val effectiveDismissed = if (sameSource) ledger.dismissedFingerprint else null

        if (remoteFingerprint == effectiveApplied) return ReconcileDecision.Noop
        if (remoteFingerprint == effectiveDismissed) return ReconcileDecision.Noop
        if (holds.any) return ReconcileDecision.Defer

        val currentResolved = FleetProfile.resolve(currentDoc, identity)
        val remoteResolved = FleetProfile.resolve(remoteDoc, identity)
        val remoteChanged = FleetProfile.changedKeys(currentResolved, remoteResolved)
        val prunedOverride = FleetProfile.prune(currentOverride, remoteResolved)
        val prunedKeys = prunedOverride.keys

        val conflictingItemKeys = if (ProfileKey.ITEMS in remoteChanged && prunedOverride.items != null) {
            prunedOverride.items.entries.filterTo(linkedSetOf()) { (itemKey, patch) ->
                itemConflicts(patch, currentResolved.items[itemKey], remoteResolved.items[itemKey])
            }.mapTo(linkedSetOf()) { it.key }
        } else {
            emptySet()
        }

        val conflicts = buildSet {
            for (key in remoteChanged) {
                if (key == ProfileKey.ITEMS) {
                    if (conflictingItemKeys.isNotEmpty()) add(ProfileKey.ITEMS)
                } else {
                    if (key in prunedKeys) add(key)
                    if (key == ProfileKey.ORDER && ProfileKey.SECTIONS in prunedKeys) {
                        add(ProfileKey.ORDER)
                        add(ProfileKey.SECTIONS)
                    } else if (key == ProfileKey.SECTIONS && ProfileKey.ORDER in prunedKeys) {
                        add(ProfileKey.SECTIONS)
                        add(ProfileKey.ORDER)
                    }
                }
            }
        }

        val stageReason = when {
            effectiveApplied == null -> StageReason.FIRST_SYNC
            conflicts.isNotEmpty() -> StageReason.CONFLICTING_OVERRIDES
            emptyHome -> StageReason.EMPTY_HOME
            panelSourcesChanged -> StageReason.PANEL_SOURCES_CHANGED
            thumbnailSourcesChanged -> StageReason.THUMBNAIL_SOURCES_CHANGED
            mode == ProfileSyncMode.REVIEW -> StageReason.REVIEW_MODE
            else -> null
        }

        return if (stageReason != null) {
            ReconcileDecision.Stage(stageReason, conflicts, conflictingItemKeys)
        } else {
            ReconcileDecision.AutoApply(prunedOverride)
        }
    }

    private fun itemConflicts(patch: ItemPatch, before: ItemConfig?, after: ItemConfig?): Boolean {
        if (patch.label !== FieldPatch.Inherit && before?.label != after?.label) return true
        if (patch.thumbnail !== FieldPatch.Inherit && before?.thumbnail != after?.thumbnail) return true
        if (patch.showLabel !== FieldPatch.Inherit && before?.showLabel != after?.showLabel) return true
        return false
    }

    /** Resolves one of the three Preview choices for a staged update. */
    fun resolveConflictChoice(
        choice: ConflictChoice,
        currentOverride: ProfilePatch,
        remoteDoc: FleetDocument,
        identity: DeviceIdentity,
        conflictingKeys: Set<ProfileKey>,
        conflictingItemKeys: Set<String> = emptySet(),
        remoteFingerprint: String,
    ): ConflictResolution {
        val remoteResolved = FleetProfile.resolve(remoteDoc, identity)
        return when (choice) {
            ConflictChoice.USE_REPO_VERSION -> {
                val dropped = dropKeys(currentOverride, conflictingKeys, conflictingItemKeys)
                ConflictResolution.Apply(FleetProfile.prune(dropped, remoteResolved))
            }
            ConflictChoice.KEEP_MY_CHANGES -> {
                ConflictResolution.Apply(FleetProfile.prune(currentOverride, remoteResolved))
            }
            ConflictChoice.NOT_NOW -> ConflictResolution.Dismiss(remoteFingerprint)
        }
    }

    /** Removes [keys] (and only [itemKeys] inside `items` when specified) from [override]. */
    fun dropKeys(
        override: ProfilePatch,
        keys: Set<ProfileKey>,
        itemKeys: Set<String> = emptySet(),
    ): ProfilePatch {
        val nextItems = when {
            ProfileKey.ITEMS !in keys -> override.items
            itemKeys.isEmpty() -> null
            else -> override.items?.filterKeys { it !in itemKeys }?.takeIf { it.isNotEmpty() }
        }
        return ProfilePatch(
            order = if (ProfileKey.ORDER in keys) null else override.order,
            sections = if (ProfileKey.SECTIONS in keys) null else override.sections,
            startFocus = if (ProfileKey.START_FOCUS in keys) FieldPatch.Inherit else override.startFocus,
            header = if (ProfileKey.HEADER in keys) null else override.header,
            hidden = if (ProfileKey.HIDDEN in keys) null else override.hidden,
            shown = if (ProfileKey.SHOWN in keys) null else override.shown,
            newApps = if (ProfileKey.NEW_APPS in keys) null else override.newApps,
            items = nextItems,
            theme = if (ProfileKey.THEME in keys) null else override.theme,
            colorMode = if (ProfileKey.COLOR_MODE in keys) null else override.colorMode,
            layout = if (ProfileKey.LAYOUT in keys) null else override.layout,
            railPosition = if (ProfileKey.RAIL_POSITION in keys) null else override.railPosition,
            panelPlacement = if (ProfileKey.PANEL_PLACEMENT in keys) null else override.panelPlacement,
            font = if (ProfileKey.FONT in keys) null else override.font,
            tileRadius = if (ProfileKey.TILE_RADIUS in keys) null else override.tileRadius,
            tileShadow = if (ProfileKey.TILE_SHADOW in keys) null else override.tileShadow,
            tileLabels = if (ProfileKey.TILE_LABELS in keys) null else override.tileLabels,
            wallpaper = if (ProfileKey.WALLPAPER in keys) FieldPatch.Inherit else override.wallpaper,
            cardOpacityPercent = if (ProfileKey.CARD_OPACITY in keys) null else override.cardOpacityPercent,
            panels = if (ProfileKey.PANELS in keys) null else override.panels,
            screenRest = if (ProfileKey.SCREEN_REST in keys) null else override.screenRest,
            schedule = if (ProfileKey.SCHEDULE in keys) null else override.schedule,
        )
    }

    /** True when [proposedEffective] adds a LAN panel or changes the `source` URL of an existing panel. */
    fun panelSourcesChanged(currentEffective: HomeProfile, proposedEffective: HomeProfile): Boolean {
        val currentById = currentEffective.panels.associate { it.id to it.source }
        return proposedEffective.panels.any { panel -> currentById[panel.id] != panel.source }
    }

    /**
     * True when [proposedEffective] adds or changes an external RFC 1918 LAN thumbnail URL.
     * Repo-relative assets stay scoped to the already-trusted SyncSource and do not re-stage.
     */
    fun thumbnailSourcesChanged(currentEffective: HomeProfile, proposedEffective: HomeProfile): Boolean {
        val currentLan = currentEffective.thumbnails.mapValues { (_, spec) ->
            spec.source.takeIf(ThumbnailRules::isLanThumbnailUrl)
        }
        return proposedEffective.thumbnails.any { (key, spec) ->
            ThumbnailRules.isLanThumbnailUrl(spec.source) && currentLan[key] != spec.source
        }
    }

    /**
     * Generates a ready-to-paste unified v1 JSON snippet for promoting [override] back into Git:
     * - When an overlay in [doc] matches [identity], emits that overlay object with its merged `set`.
     * - Otherwise emits a base patch JSON object containing only the overridden grouped domains.
     * Returns null when [override] is empty.
     */
    fun overlaySnippetJson(doc: FleetDocument, identity: DeviceIdentity, override: ProfilePatch): String? {
        if (override.isEmpty) return null
        val matched = FleetProfile.match(doc, identity)
        if (matched != null) {
            val matchMap = linkedMapOf<String, Any>()
            matched.match.tvName?.let { matchMap["tvName"] = it }
            matched.match.deviceCodename?.let { matchMap["deviceCodename"] = it }
            val mergedSet = FleetProfile.merge(matched.set, override)
            val overlayMap = linkedMapOf<String, Any>(
                "id" to matched.id,
                "match" to matchMap,
                "set" to patchMap(mergedSet),
            )
            return JsonText.encode(overlayMap)
        }
        return JsonText.encode(patchMap(override))
    }

    /** Human-readable TV label for a profile key. */
    fun keyLabel(key: ProfileKey): String = when (key) {
        ProfileKey.ORDER -> "Order"
        ProfileKey.SECTIONS -> "Sections"
        ProfileKey.START_FOCUS -> "Start focus"
        ProfileKey.HEADER -> "Header"
        ProfileKey.HIDDEN -> "Hidden apps"
        ProfileKey.SHOWN -> "Shown apps"
        ProfileKey.NEW_APPS -> "New apps"
        ProfileKey.ITEMS -> "Item details"
        ProfileKey.THEME -> "Theme"
        ProfileKey.COLOR_MODE -> "Mode"
        ProfileKey.LAYOUT -> "Layout"
        ProfileKey.RAIL_POSITION -> "Rail"
        ProfileKey.PANEL_PLACEMENT -> "Panel placement"
        ProfileKey.FONT -> "Font"
        ProfileKey.TILE_RADIUS -> "Tile corners"
        ProfileKey.TILE_SHADOW -> "Tile shadow"
        ProfileKey.TILE_LABELS -> "Tile labels"
        ProfileKey.WALLPAPER -> "Wallpaper"
        ProfileKey.CARD_OPACITY -> "Card opacity"
        ProfileKey.PANELS -> "Panels"
        ProfileKey.SCREEN_REST -> "Screen rest"
        ProfileKey.SCHEDULE -> "Schedule"
    }

    /** Deterministic comma-separated key summary in canonical [ProfileKey] order. */
    fun summarizeKeys(keys: Set<ProfileKey>): String =
        ProfileKey.entries.filter { it in keys }.joinToString(", ", transform = ::keyLabel)

    /** Provenance header lines for a staged Profile Sync update in Preview. */
    fun reviewHeader(
        providerLabel: String,
        fingerprint: String,
        currentDoc: FleetDocument,
        proposedDoc: FleetDocument,
        identity: DeviceIdentity,
    ): List<String> {
        val shortBlob = GitBlob.short(fingerprint)
        val lines = mutableListOf("Update from $providerLabel · blob $shortBlob")
        val beforeRev = currentDoc.meta?.revision
        val afterRev = proposedDoc.meta?.revision
        if (beforeRev != null && beforeRev == afterRev) {
            lines += "revision unchanged (file changed, blob $shortBlob)"
        }
        lines += FleetProfile.reviewHeader(currentDoc, proposedDoc, identity)
        return lines
    }

    private fun patchMap(patch: ProfilePatch): Map<String, Any?> = linkedMapOf<String, Any?>().apply {
        val homeMap = linkedMapOf<String, Any?>()
        patch.order?.let { homeMap["order"] = it }
        patch.sections?.let { sections ->
            homeMap["sections"] = sections.map { section ->
                linkedMapOf<String, Any>(
                    "id" to section.id,
                    "title" to section.title,
                ).apply {
                    section.showLabels?.let { put("showLabels", it) }
                    put("items", section.items)
                }
            }
        }
        when (val sf = patch.startFocus) {
            FieldPatch.Inherit -> Unit
            FieldPatch.Clear -> homeMap["startFocus"] = null
            is FieldPatch.Set -> homeMap["startFocus"] = sf.value
        }
        patch.header?.takeUnless { it.isEmpty }?.let { hdr ->
            val hdrMap = linkedMapOf<String, Any?>()
            when (val t = hdr.title) {
                FieldPatch.Inherit -> Unit
                FieldPatch.Clear -> hdrMap["title"] = null
                is FieldPatch.Set -> hdrMap["title"] = t.value
            }
            hdr.showTitle?.let { hdrMap["showTitle"] = it }
            when (val s = hdr.subtitle) {
                FieldPatch.Inherit -> Unit
                FieldPatch.Clear -> hdrMap["subtitle"] = null
                is FieldPatch.Set -> hdrMap["subtitle"] = s.value
            }
            hdr.showSubtitle?.let { hdrMap["showSubtitle"] = it }
            homeMap["header"] = hdrMap
        }
        patch.hidden?.let { homeMap["hidden"] = it.sorted() }
        patch.shown?.let { homeMap["shown"] = it.sorted() }
        patch.newApps?.let { policy ->
            homeMap["newApps"] = linkedMapOf(
                "tv" to policy.tv.value,
                "standard" to policy.standard.value,
                "position" to policy.position.value,
            )
        }
        if (homeMap.isNotEmpty()) put("home", homeMap)

        patch.items?.takeIf { it.isNotEmpty() }?.let { items ->
            val itemsMap = linkedMapOf<String, Any?>()
            for ((key, itemPatch) in items.toSortedMap()) {
                itemsMap[key] = itemPatchValue(itemPatch)
            }
            put("items", itemsMap)
        }

        val appearanceMap = linkedMapOf<String, Any?>()
        patch.theme?.let { appearanceMap["theme"] = it.value }
        patch.colorMode?.let { appearanceMap["colorMode"] = it.value }
        patch.layout?.let { appearanceMap["layout"] = it.value }
        patch.railPosition?.let { appearanceMap["railPosition"] = it.value }
        patch.panelPlacement?.let { appearanceMap["panelPlacement"] = it.value }
        patch.font?.let { appearanceMap["font"] = it.value }
        patch.cardOpacityPercent?.let { appearanceMap["cardOpacityPercent"] = it }
        when (val wallpaper = patch.wallpaper) {
            FieldPatch.Inherit -> Unit
            FieldPatch.Clear -> appearanceMap["wallpaper"] = null
            is FieldPatch.Set -> appearanceMap["wallpaper"] = wallpaper.value.toJson()
        }
        val tilesMap = linkedMapOf<String, Any>()
        patch.tileRadius?.let { tilesMap["radius"] = it.value }
        patch.tileShadow?.let { tilesMap["shadow"] = it.value }
        patch.tileLabels?.let { tilesMap["showLabels"] = it }
        if (tilesMap.isNotEmpty()) appearanceMap["tiles"] = tilesMap
        if (appearanceMap.isNotEmpty()) put("appearance", appearanceMap)

        patch.panels?.let { panels ->
            put(
                "panels",
                panels.map { panel ->
                    linkedMapOf(
                        "id" to panel.id,
                        "title" to panel.title,
                        "template" to panel.template.value,
                        "source" to panel.source,
                        "refreshSeconds" to panel.refreshSeconds,
                    )
                },
            )
        }

        patch.screenRest?.takeUnless { it.isEmpty }?.let { rest ->
            val restMap = linkedMapOf<String, Any>()
            rest.idleMinutes?.let { restMap["idleMinutes"] = it }
            rest.showClock?.let { restMap["showClock"] = it }
            rest.showPanels?.let { restMap["showPanels"] = it }
            put("screenRest", restMap)
        }

        patch.schedule?.let { windows ->
            put(
                "schedule",
                windows.map { window ->
                    linkedMapOf<String, Any>("id" to window.id).apply {
                        if (window.days != ScheduleDay.ALL) {
                            put("days", ScheduleDay.entries.filter { it in window.days }.map { it.value })
                        }
                        put("from", window.fromText)
                        put("to", window.toText)
                        val setMap = linkedMapOf<String, Any>()
                        window.set.theme?.let { setMap["theme"] = it.value }
                        window.set.colorMode?.let { setMap["colorMode"] = it.value }
                        window.set.screenRest?.takeUnless { it.isEmpty }?.let { sr ->
                            val srMap = linkedMapOf<String, Any>()
                            sr.idleMinutes?.let { srMap["idleMinutes"] = it }
                            sr.showClock?.let { srMap["showClock"] = it }
                            sr.showPanels?.let { srMap["showPanels"] = it }
                            setMap["screenRest"] = srMap
                        }
                        put("set", setMap)
                    }
                },
            )
        }
    }

    private fun itemPatchValue(itemPatch: ItemPatch): Any? {
        if (itemPatch.clearsAll) return null
        val out = linkedMapOf<String, Any?>()
        when (val label = itemPatch.label) {
            FieldPatch.Inherit -> Unit
            FieldPatch.Clear -> out["label"] = null
            is FieldPatch.Set -> out["label"] = label.value
        }
        when (val thumb = itemPatch.thumbnail) {
            FieldPatch.Inherit -> Unit
            FieldPatch.Clear -> out["thumbnail"] = null
            is FieldPatch.Set -> out["thumbnail"] = thumbnailValue(thumb.value)
        }
        when (val show = itemPatch.showLabel) {
            FieldPatch.Inherit -> Unit
            FieldPatch.Clear -> out["showLabel"] = null
            is FieldPatch.Set -> out["showLabel"] = show.value
        }
        return out
    }

    private fun thumbnailValue(spec: ThumbnailSpec): Any = if (spec.isShorthand) {
        spec.source
    } else {
        linkedMapOf<String, Any>(
            "source" to spec.source,
            "fit" to spec.fit.value,
        ).apply {
            spec.background?.let { put("background", it) }
        }
    }
}
