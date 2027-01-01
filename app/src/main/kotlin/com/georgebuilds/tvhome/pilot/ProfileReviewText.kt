package com.georgebuilds.tvhome.pilot

import com.georgebuilds.tvhome.core.AppKind
import com.georgebuilds.tvhome.core.HomeEmptyState
import com.georgebuilds.tvhome.core.HookPanel
import com.georgebuilds.tvhome.core.PreviousHomePosition
import com.georgebuilds.tvhome.core.ProfileAppearanceField
import com.georgebuilds.tvhome.core.ProfileComparison
import com.georgebuilds.tvhome.core.ProfileOrderChange
import com.georgebuilds.tvhome.core.ProfilePanelChange
import com.georgebuilds.tvhome.core.ProfileReviewName
import com.georgebuilds.tvhome.core.TargetId

/** The layout review text shown on the TV and in the phone's Profile Sync test result. */
internal class ProfileReviewText(private val comparison: ProfileComparison) {
    private val current get() = comparison.current
    private val proposed get() = comparison.proposed
    private val hiddenDiff get() = comparison.hidden
    private val shownDiff get() = comparison.shown
    private val labelsDiff get() = comparison.labels

    private fun displayName(key: String): String = formatName(key, comparison.currentName(key))

    private fun defaultDisplayName(key: String): String = formatName(key, comparison.defaultName(key))

    private fun formatName(key: String, name: ProfileReviewName): String =
        if (name.duplicate) "${name.label} ($key)" else name.label

    private fun formatAppList(ids: List<String>): String =
        ids.map(::displayName).sorted().joinToString(", ")

    private fun panelHeader(panel: HookPanel, status: String? = null): String = buildString {
        append("• ${panel.title} · ${panel.template.value} · GET every ${panel.refreshSeconds}s")
        if (status != null) append(" ($status)")
    }

    private data class DiffComputation(
        val changes: List<String>,
        val unchanged: List<String>,
    )

    private fun computeDiff(): DiffComputation {
        val changes = mutableListOf<String>()
        val unchanged = mutableListOf<String>()

        fun diffField(field: ProfileAppearanceField, name: String, oldLabel: String, newLabel: String) {
            if (field in comparison.appearanceChanges) changes += "• $name: $oldLabel -> $newLabel"
            else unchanged += "$name ($newLabel)"
        }

        diffField(ProfileAppearanceField.THEME, "Theme", current.appearance.theme.label, proposed.appearance.theme.label)
        diffField(ProfileAppearanceField.MODE, "Mode", current.appearance.colorMode.label, proposed.appearance.colorMode.label)
        diffField(ProfileAppearanceField.LAYOUT, "Layout", current.appearance.layout.label, proposed.appearance.layout.label)
        diffField(ProfileAppearanceField.RAIL, "Rail", current.appearance.railPosition.label, proposed.appearance.railPosition.label)
        diffField(ProfileAppearanceField.PANELS, "Panels", current.appearance.panelPlacement.label, proposed.appearance.panelPlacement.label)
        diffField(ProfileAppearanceField.FONT, "Font", current.appearance.font.label, proposed.appearance.font.label)
        diffField(ProfileAppearanceField.TILE_CORNERS, "Tile corners", current.appearance.tiles.radius.label, proposed.appearance.tiles.radius.label)
        diffField(ProfileAppearanceField.TILE_SHADOW, "Tile shadow", current.appearance.tiles.shadow.label, proposed.appearance.tiles.shadow.label)
        diffField(
            ProfileAppearanceField.TILE_LABELS,
            "Tile labels",
            if (current.appearance.tiles.showLabels) "Show" else "Hide",
            if (proposed.appearance.tiles.showLabels) "Show" else "Hide",
        )
        diffField(
            ProfileAppearanceField.CARD_OPACITY, "Card opacity",
            "${current.appearance.cardOpacityPercent}%", "${proposed.appearance.cardOpacityPercent}%",
        )
        if (ProfileAppearanceField.WALLPAPER in comparison.appearanceChanges) {
            val wallpaper = proposed.appearance.wallpaper
            changes += if (wallpaper == null) "• Restore theme background" else
                "• Wallpaper: ${wallpaper.source} (${wallpaper.dimPercent}% dimming)"
        }

        for ((panel, change) in comparison.changedPanels) {
            val status = when (change) {
                ProfilePanelChange.ADDED -> "added"
                ProfilePanelChange.UPDATED -> "updated"
            }
            changes += "${panelHeader(panel, status)}\n  ${panel.source}"
        }
        if (comparison.removesAllPanels) changes += "• Remove LAN panels"
        for (panel in comparison.removedPanels) changes += "${panelHeader(panel, "removed")}\n  ${panel.source}"
        if (comparison.panelOrderChanged) changes += "• LAN panel order updated"

        when (comparison.orderChange) {
            ProfileOrderChange.SECTIONS ->
                changes += "• Sections updated (${proposed.sections.size}: ${proposed.sections.joinToString(", ") { it.title }})"
            ProfileOrderChange.FLAT -> changes += "• Switched from sections to flat app order"
            ProfileOrderChange.ORDER -> changes += "• App order updated"
            null -> unchanged += "App order"
        }
        if (comparison.startFocusChanged) {
            changes += "• Start focus: ${current.startFocus ?: "Default"} -> ${proposed.startFocus ?: "Default"}"
        }
        if (comparison.headerChanged) changes += "• Home header updated"

        if (hiddenDiff.changed) {
            changes += buildString {
                append("• Hidden apps: ${current.hidden.size} -> ${proposed.hidden.size}")
                if (hiddenDiff.newlyHiddenInstalled.isNotEmpty()) {
                    append("\n  Hide on Home: ${formatAppList(hiddenDiff.newlyHiddenInstalled)}")
                }
                val (hiddenUnavailableInputs, hiddenUnavailableApps) =
                    hiddenDiff.newlyHiddenUnavailable.partition(TargetId::isInputId)
                if (hiddenUnavailableApps.isNotEmpty()) {
                    append("\n  Hide (not installed): ${hiddenUnavailableApps.joinToString(", ")}")
                }
                if (hiddenUnavailableInputs.isNotEmpty()) {
                    append("\n  Hide (unavailable input): ${hiddenUnavailableInputs.joinToString(", ")}")
                }
                if (hiddenDiff.newlyShownInstalled.isNotEmpty()) {
                    append("\n  Show on Home: ${formatAppList(hiddenDiff.newlyShownInstalled)}")
                }
                val (shownUnavailableInputs, shownUnavailableApps) =
                    hiddenDiff.newlyShownUnavailable.partition(TargetId::isInputId)
                if (shownUnavailableApps.isNotEmpty()) {
                    append("\n  Stop hiding (not installed): ${shownUnavailableApps.joinToString(", ")}")
                }
                if (shownUnavailableInputs.isNotEmpty()) {
                    append("\n  Stop hiding (unavailable input): ${shownUnavailableInputs.joinToString(", ")}")
                }
            }
        } else {
            val hiddenLabel = if (proposed.hidden.isEmpty()) "None" else proposed.hidden.size.toString()
            unchanged += "Hidden apps ($hiddenLabel)"
        }

        if (shownDiff.changed) {
            changes += buildString {
                append("• Shown apps: ${current.shown.size} -> ${proposed.shown.size}")
                if (shownDiff.newlyShownInstalled.isNotEmpty()) {
                    append("\n  Show on Home: ${formatAppList(shownDiff.newlyShownInstalled)}")
                }
                if (shownDiff.newlyShownUnavailable.isNotEmpty()) {
                    append("\n  Show (not installed): ${shownDiff.newlyShownUnavailable.joinToString(", ")}")
                }
                if (shownDiff.newlyHiddenInstalled.isNotEmpty()) {
                    append("\n  Hide on Home: ${formatAppList(shownDiff.newlyHiddenInstalled)}")
                }
                if (shownDiff.newlyHiddenUnavailable.isNotEmpty()) {
                    append("\n  Stop showing (not installed): ${shownDiff.newlyHiddenUnavailable.joinToString(", ")}")
                }
            }
        } else if (proposed.shown.isNotEmpty()) {
            unchanged += "Shown apps (${proposed.shown.size})"
        }

        if (labelsDiff.changed) {
            changes += buildString {
                append("• Custom labels: ${current.labels.size} -> ${proposed.labels.size}")
                for (change in labelsDiff.added) {
                    if (change.available) {
                        append("\n  Set label: ${defaultDisplayName(change.key)} -> ${change.after}")
                    } else {
                        append("\n  Set label (unavailable): ${change.key} -> ${change.after}")
                    }
                }
                for (change in labelsDiff.updated) {
                    if (change.available) {
                        append("\n  Rename: ${defaultDisplayName(change.key)}: ${change.before} -> ${change.after}")
                    } else {
                        append("\n  Rename (unavailable): ${change.key}: ${change.before} -> ${change.after}")
                    }
                }
                for (change in labelsDiff.removed) {
                    if (change.available) {
                        append("\n  Reset label: ${change.before} -> ${defaultDisplayName(change.key)}")
                    } else {
                        append("\n  Remove label (unavailable): ${change.key} (${change.before})")
                    }
                }
            }
        } else if (proposed.labels.isNotEmpty()) {
            unchanged += "Custom labels (${proposed.labels.size})"
        }

        val itemsDiff = comparison.items
        val thumbChanges = itemsDiff.thumbnailsAdded + itemsDiff.thumbnailsUpdated + itemsDiff.thumbnailsRemoved
        if (thumbChanges.isNotEmpty()) {
            changes += buildString {
                append("• Custom thumbnails: ${current.thumbnails.size} -> ${proposed.thumbnails.size}")
                for (change in thumbChanges) {
                    val who = if (change.available) displayName(change.key) else "${change.key} (unavailable)"
                    when {
                        change.before == null -> append("\n  Add thumbnail: $who (${change.after?.source})")
                        change.after == null -> append("\n  Remove thumbnail: $who")
                        else -> append("\n  Update thumbnail: $who (${change.after?.source})")
                    }
                }
            }
        } else if (proposed.thumbnails.isNotEmpty()) {
            unchanged += "Custom thumbnails (${proposed.thumbnails.size})"
        }
        if (itemsDiff.showLabelChanges > 0) {
            changes += "• Per-app label overrides updated (${itemsDiff.showLabelChanges})"
        }

        if (comparison.screenRestChanged) {
            changes += "• Screen rest: ${current.screenRest.summaryLabel} -> ${proposed.screenRest.summaryLabel}"
        } else {
            unchanged += "Screen rest (${proposed.screenRest.summaryLabel})"
        }
        if (comparison.scheduleChanged) {
            changes += if (proposed.schedule.isNotEmpty()) {
                "• Schedule: ${current.schedule.size} -> ${proposed.schedule.size} windows"
            } else {
                "• Schedule cleared"
            }
        } else if (proposed.schedule.isNotEmpty()) {
            unchanged += "Schedule (${proposed.schedule.size} windows)"
        }

        if (current.newApps != proposed.newApps) {
            val parts = mutableListOf<String>()
            comparison.newAppsHomeImpact[AppKind.LEANBACK]?.let { impact ->
                parts += "${current.newApps.tv.value} -> ${proposed.newApps.tv.value} (TV apps)${formatImpact(impact)}"
            }
            comparison.newAppsHomeImpact[AppKind.STANDARD]?.let { impact ->
                parts += "${current.newApps.standard.value} -> ${proposed.newApps.standard.value} (standard apps)${formatImpact(impact)}"
            }
            if (current.newApps.position != proposed.newApps.position) {
                parts += "position ${current.newApps.position.value} -> ${proposed.newApps.position.value}"
            }
            changes += "• New apps: ${parts.joinToString("; ")}"
        } else if (!proposed.newApps.isDefault) {
            unchanged += "New apps (${proposed.newApps.summaryLabel})"
        }
        return DiffComputation(changes, unchanged)
    }

    private fun formatImpact(impact: Int): String = when {
        impact < 0 -> ", removes ${-impact} from Home"
        impact > 0 -> ", adds $impact to Home"
        else -> ""
    }

    fun changeLines(): List<String> = computeDiff().changes.map { it.removePrefix("• ") }

    fun description(
        page: Int,
        fleetHeader: List<String> = emptyList(),
        unchangedSummary: String = "This file matches the current TV layout.",
    ): String = buildString {
        val (changes, unchanged) = computeDiff()
        val unchangedPanels = comparison.unchangedPanels

        if (fleetHeader.isNotEmpty()) {
            fleetHeader.forEach(::appendLine)
            appendLine()
        }

        if (changes.isEmpty()) {
            appendLine(unchangedSummary)
        } else {
            appendLine("Changes from current TV layout:")
            changes.forEach(::appendLine)
            if (unchanged.isNotEmpty()) {
                appendLine()
                appendLine("Unchanged: ${unchanged.joinToString(", ")}")
            }
        }

        if (unchangedPanels.isNotEmpty()) {
            appendLine()
            appendLine("Unchanged LAN panels:")
            for (panel in unchangedPanels) {
                appendLine(panelHeader(panel))
                appendLine("  ${panel.source}")
            }
        }

        val keys = comparison.keys
        val resolvedPackages = comparison.matchedPackages
        if (resolvedPackages.isNotEmpty() || keys.shadowed.isNotEmpty()) {
            appendLine()
            if (resolvedPackages.isNotEmpty()) {
                val noun = if (resolvedPackages.size == 1) "app" else "apps"
                appendLine("Matched by package: ${resolvedPackages.size} $noun")
                for ((pkgKey, component) in resolvedPackages) {
                    appendLine("  $pkgKey -> $component")
                }
            }
            if (keys.shadowed.isNotEmpty()) {
                appendLine("Shadowed by exact key:")
                for (pkgKey in keys.shadowed) {
                    appendLine("  $pkgKey -> ${keys.keyToComponent[pkgKey]} (exact key takes precedence)")
                }
            }
        }

        appendLine()
        when (comparison.emptyState) {
            HomeEmptyState.NO_APPS_INSTALLED -> appendLine("No TV apps installed.")
            HomeEmptyState.ALL_APPS_HIDDEN -> appendLine(
                "All ${comparison.installedCount} installed apps will be hidden from Home. They remain available in All apps.",
            )
            HomeEmptyState.NONE -> Unit
        }
        val reviewPage = comparison.page(page)
        if (reviewPage.positions.isNotEmpty()) appendLine("Proposed order")
        for ((app, rank, duplicateLabel, previous) in reviewPage.positions) {
            append("$rank. ${app.label}")
            if (app.label != app.defaultLabel) append(" · ${app.defaultLabel}")
            if (duplicateLabel) append(" (${app.key})")
            when (previous) {
                PreviousHomePosition.Hidden -> append("  (was hidden)")
                PreviousHomePosition.StandardApp -> append("  (standard app)")
                PreviousHomePosition.NewApp -> append("  (new app)")
                is PreviousHomePosition.Rank -> append("  (was ${previous.number})")
                null -> Unit
            }
            appendLine()
        }

        fun appendUnavailable(header: String, entries: List<String>) {
            if (entries.isNotEmpty()) {
                appendLine(header)
                entries.forEach(::appendLine)
            }
        }
        appendUnavailable("Unavailable:", reviewPage.unavailableTargets)
        appendUnavailable("Unavailable hidden:", reviewPage.unavailableHidden)
        appendUnavailable("Unavailable shown:", reviewPage.unavailableShown)
        appendUnavailable("Unavailable labels:", reviewPage.unavailableLabels.map { "$it -> ${proposed.labels[it]}" })
    }.trimEnd()
}
