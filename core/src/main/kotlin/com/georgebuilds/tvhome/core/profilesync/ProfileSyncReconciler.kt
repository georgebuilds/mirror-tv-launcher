package com.georgebuilds.tvhome.core.profilesync

import com.georgebuilds.tvhome.core.DeviceIdentity
import com.georgebuilds.tvhome.core.FleetDocument
import com.georgebuilds.tvhome.core.FleetProfile
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.JsonText
import com.georgebuilds.tvhome.core.ProfileKey
import com.georgebuilds.tvhome.core.ProfilePatch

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
        val conflictingLabelKeys: Set<String> = emptySet(),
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
 * Always review mode, empty-Home guard, and changed panel sources stage for Preview.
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

        val conflictingLabelKeys = if (ProfileKey.LABELS in remoteChanged && prunedOverride.labels != null) {
            prunedOverride.labels.keys.filterTo(linkedSetOf()) { labelKey ->
                currentResolved.labels[labelKey] != remoteResolved.labels[labelKey]
            }
        } else {
            emptySet()
        }

        val conflicts = buildSet {
            for (key in remoteChanged) {
                if (key == ProfileKey.LABELS) {
                    if (conflictingLabelKeys.isNotEmpty()) add(ProfileKey.LABELS)
                } else if (key in prunedKeys) {
                    add(key)
                }
            }
        }

        val stageReason = when {
            effectiveApplied == null -> StageReason.FIRST_SYNC
            conflicts.isNotEmpty() -> StageReason.CONFLICTING_OVERRIDES
            emptyHome -> StageReason.EMPTY_HOME
            panelSourcesChanged -> StageReason.PANEL_SOURCES_CHANGED
            mode == ProfileSyncMode.REVIEW -> StageReason.REVIEW_MODE
            else -> null
        }

        return if (stageReason != null) {
            ReconcileDecision.Stage(stageReason, conflicts, conflictingLabelKeys)
        } else {
            ReconcileDecision.AutoApply(prunedOverride)
        }
    }

    /** Resolves one of the three Preview choices for a staged update. */
    fun resolveConflictChoice(
        choice: ConflictChoice,
        currentOverride: ProfilePatch,
        remoteDoc: FleetDocument,
        identity: DeviceIdentity,
        conflictingKeys: Set<ProfileKey>,
        conflictingLabelKeys: Set<String> = emptySet(),
        remoteFingerprint: String,
    ): ConflictResolution {
        val remoteResolved = FleetProfile.resolve(remoteDoc, identity)
        return when (choice) {
            ConflictChoice.USE_REPO_VERSION -> {
                val dropped = dropKeys(currentOverride, conflictingKeys, conflictingLabelKeys)
                ConflictResolution.Apply(FleetProfile.prune(dropped, remoteResolved))
            }
            ConflictChoice.KEEP_MY_CHANGES -> {
                ConflictResolution.Apply(FleetProfile.prune(currentOverride, remoteResolved))
            }
            ConflictChoice.NOT_NOW -> ConflictResolution.Dismiss(remoteFingerprint)
        }
    }

    /** Removes [keys] (and only [labelKeys] inside `labels` when specified) from [override]. */
    fun dropKeys(
        override: ProfilePatch,
        keys: Set<ProfileKey>,
        labelKeys: Set<String> = emptySet(),
    ): ProfilePatch {
        val nextLabels = when {
            ProfileKey.LABELS !in keys -> override.labels
            labelKeys.isEmpty() -> null
            else -> override.labels?.filterKeys { it !in labelKeys }?.takeIf { it.isNotEmpty() }
        }
        return ProfilePatch(
            order = if (ProfileKey.ORDER in keys) null else override.order,
            hidden = if (ProfileKey.HIDDEN in keys) null else override.hidden,
            shown = if (ProfileKey.SHOWN in keys) null else override.shown,
            labels = nextLabels,
            theme = if (ProfileKey.THEME in keys) null else override.theme,
            colorMode = if (ProfileKey.COLOR_MODE in keys) null else override.colorMode,
            layout = if (ProfileKey.LAYOUT in keys) null else override.layout,
            railPosition = if (ProfileKey.RAIL_POSITION in keys) null else override.railPosition,
            panelPlacement = if (ProfileKey.PANEL_PLACEMENT in keys) null else override.panelPlacement,
            panels = if (ProfileKey.PANELS in keys) null else override.panels,
            ambient = if (ProfileKey.AMBIENT in keys) null else override.ambient,
            newApps = if (ProfileKey.NEW_APPS in keys) null else override.newApps,
        )
    }

    /** True when [proposedEffective] adds a LAN panel or changes the `source` URL of an existing panel. */
    fun panelSourcesChanged(currentEffective: HomeProfile, proposedEffective: HomeProfile): Boolean {
        val currentById = currentEffective.panels.associate { it.id to it.source }
        return proposedEffective.panels.any { panel -> currentById[panel.id] != panel.source }
    }

    /**
     * Generates a ready-to-paste JSON snippet for promoting [override] back into Git:
     * - When an overlay in [doc] matches [identity], emits that overlay object with its merged `set`.
     * - Otherwise emits a base patch JSON object containing only the overridden keys.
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
        ProfileKey.HIDDEN -> "Hidden apps"
        ProfileKey.SHOWN -> "Shown apps"
        ProfileKey.LABELS -> "Labels"
        ProfileKey.THEME -> "Theme"
        ProfileKey.COLOR_MODE -> "Mode"
        ProfileKey.LAYOUT -> "Layout"
        ProfileKey.RAIL_POSITION -> "Rail"
        ProfileKey.PANEL_PLACEMENT -> "Panel placement"
        ProfileKey.PANELS -> "Panels"
        ProfileKey.AMBIENT -> "Screen rest"
        ProfileKey.NEW_APPS -> "New apps"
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

    private fun patchMap(patch: ProfilePatch): Map<String, Any> = linkedMapOf<String, Any>().apply {
        patch.order?.let { put("order", it) }
        patch.hidden?.let { put("hidden", it.sorted()) }
        patch.shown?.let { put("shown", it.sorted()) }
        patch.labels?.let { put("labels", it.toSortedMap()) }
        patch.newApps?.let { policy ->
            put(
                "newApps",
                linkedMapOf(
                    "tv" to policy.tv.value,
                    "standard" to policy.standard.value,
                    "position" to policy.position.value,
                ),
            )
        }
        patch.theme?.let { put("theme", it.value) }
        patch.colorMode?.let { put("colorMode", it.value) }
        patch.layout?.let { put("layout", it.value) }
        patch.railPosition?.let { put("railPosition", it.value) }
        patch.panelPlacement?.let { put("panelPlacement", it.value) }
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
        patch.ambient?.let { ambient ->
            put(
                "ambient",
                linkedMapOf(
                    "idleMinutes" to ambient.idleMinutes,
                    "showClock" to ambient.showClock,
                    "showPanels" to ambient.showPanels,
                ),
            )
        }
    }
}
