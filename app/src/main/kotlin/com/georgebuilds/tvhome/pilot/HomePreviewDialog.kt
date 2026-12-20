package com.georgebuilds.tvhome.pilot

import android.app.Dialog
import android.content.Context
import android.view.KeyEvent
import com.georgebuilds.tvhome.core.AppearanceSchedule
import com.georgebuilds.tvhome.core.HomeNavigation
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.HomeSections
import com.georgebuilds.tvhome.core.ResolvedKeys
import java.time.ZonedDateTime

/** Renders a proposed layout in a read-only Home surface. */
internal fun createHomePreviewDialog(
    context: Context,
    proposed: HomeProfile,
    visibleTargets: List<Target>,
    installed: List<Target>,
    keys: ResolvedKeys,
    syncSourceIdentity: String?,
): Dialog {
    val dialog = Dialog(context, android.R.style.Theme_Material_NoActionBar)
    val home = HomeView(context)
    val appearance = AppearanceSchedule.evaluate(proposed, ZonedDateTime.now()).appearance(proposed.appearance)
    val pageLayout = HomeSections.buildPages(proposed, visibleTargets, Target::key, keys)
    val orderedAfter = pageLayout.visibleItems
    val nav = HomeNavigation(pageLayout.pages, appearance.layout, appearance.railPosition)
    val installedCount = installed.size
    val hiddenInstalledCount = installed.count {
        !proposed.isDefaultHidden(it) &&
            !proposed.isVisible(it.key, defaultHidden = false, keys = keys)
    }
    val thumbCache = ThumbnailCache.get(context)
    var lastApp = 0
    var page = 0
    fun show(index: Int) {
        if (index >= 0) page = HomeSections.pageIndexOf(pageLayout.pages, index)
        val currentPage = pageLayout.pages.getOrNull(page)
        val pageApps = if (currentPage != null) {
            orderedAfter.subList(currentPage.startIndex, currentPage.endIndexExclusive.coerceAtMost(orderedAfter.size))
        } else {
            emptyList()
        }
        val sectionShowLabels = currentPage?.sectionShowLabels
        home.show(
            apps = orderedAfter,
            appearance = appearance,
            page = page,
            selected = index,
            isMoving = false,
            message = "Preview only. Press Back to return to review.",
            preview = true,
            panels = proposed.panels,
            installedCount = installedCount,
            hiddenInstalledCount = hiddenInstalledCount,
            header = proposed.header,
            isTransientMessage = true,
            pageTitle = currentPage?.headerText,
            pageApps = pageApps,
            pageStartIndex = currentPage?.startIndex ?: 0,
            totalPagesOverride = pageLayout.pages.size.coerceAtLeast(1),
            showLabelFor = { target -> proposed.effectiveShowLabel(target.key, sectionShowLabels, keys) },
            thumbnailFor = { target -> proposed.effectiveThumbnail(target.key, keys) },
            thumbnailCache = thumbCache,
            syncSourceIdentity = syncSourceIdentity,
        )
    }
    val initialFocus = when {
        orderedAfter.isNotEmpty() -> HomeSections.resolveStartFocus(
            proposed.startFocus,
            orderedAfter.map { it.key },
            pageLayout.pages,
            keys,
        ) ?: 0
        installedCount > 0 -> HomeNavigation.ALL_APPS
        else -> HomeNavigation.SETTINGS
    }
    show(initialFocus)
    dialog.setContentView(home)
    dialog.setOnKeyListener { _, key, event ->
        val direction = homeDpadDirection(key)
        if (direction == null) false
        else {
            if (event.action == KeyEvent.ACTION_DOWN) {
                val to = nav.step(home.focusedIndex, lastApp, direction)
                if (to >= 0) lastApp = to
                if (to >= 0 && HomeSections.pageIndexOf(pageLayout.pages, to) != page) show(to)
                else home.select(to)
            }
            true
        }
    }
    return dialog
}
