package com.georgebuilds.tvhome.core

import com.georgebuilds.tvhome.core.profilesync.ProfileSyncReconciler
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProfileComparisonTest {
    private val a = ProfileCatalogItem("com.alpha/com.alpha.Tv", "Watch", "Alpha", AppKind.LEANBACK)
    private val b = ProfileCatalogItem("com.beta/com.beta.Tv", "Watch", "Alpha", AppKind.LEANBACK)
    private val standard = ProfileCatalogItem("com.standard/com.standard.Main", "Standard", "Standard", AppKind.STANDARD)
    private val input = ProfileCatalogItem("input:hdmi/1", "HDMI 1", "HDMI 1", null)
    private val catalog = listOf(a, b, standard, input)
    private val entries = listOf(
        ResolvedCatalogEntry(a.key, AppKind.LEANBACK),
        ResolvedCatalogEntry(b.key, AppKind.LEANBACK),
        ResolvedCatalogEntry(standard.key, AppKind.STANDARD),
    )
    private val livingRoom = DeviceIdentity("living-room", "lushan")
    private val office = livingRoom.copy(tvName = "office")
    private val schedule = listOf(ScheduleWindow("night", fromMinutes = 1320, toMinutes = 360, set = SchedulePatch(theme = HomeTheme.FILAMENT)))

    private fun compare(
        before: HomeProfile,
        after: HomeProfile,
        installed: List<ProfileCatalogItem> = catalog,
        order: ProfileReviewOrder = ProfileReviewOrder.effective(after),
    ): ProfileComparison {
        fun visible(profile: HomeProfile, keys: ResolvedKeys): List<ProfileCatalogItem> {
            val ordered = profile.arrange(installed, ProfileCatalogItem::key, keys)
            return HomeSections.buildPages(
                profile,
                ordered.filter { profile.isVisible(it.key, it.isDefaultHidden(profile), keys) },
                ProfileCatalogItem::key,
                keys,
            ).visibleItems.map { it.copy(label = profile.displayLabel(it.key, it.defaultLabel, keys)) }
        }

        val currentKeys = TargetResolver.resolve(before.allKeys, entries)
        val proposedKeys = TargetResolver.resolve(after.allKeys, entries)
        return ProfileComparison(
            before, after, visible(before, currentKeys), visible(after, proposedKeys), installed, proposedKeys, order,
        )
    }

    @Test fun appearanceDiffComparesStoredDefaultsAndScheduleIndependently() {
        val base = HomeProfile()
        val scheduled = base.copy(schedule = schedule)
        val scheduleOnly = compare(base, scheduled)
        assertEquals(emptyList(), scheduleOnly.appearanceChanges)
        assertTrue(scheduleOnly.scheduleChanged)
        assertFalse(scheduleOnly.screenRestChanged)

        val appearance = HomeAppearance(
            HomeTheme.HEARTH, HomeColorMode.LIGHT, HomeLayout.LIST, RailPosition.RIGHT, PanelPlacement.RAIL,
            HomeFont.LITERATA, TileAppearance(TileCornerRadius.SOFT, TileShadow.SUBTLE, showLabels = false),
            wallpaper = HomeWallpaper("assets/wallpaper.webp"),
            cardOpacityPercent = 60,
        )
        val changed = scheduled.copy(
            appearance = appearance, startFocus = a.key, header = HomeHeader(title = "Home"),
            screenRest = AmbientConfig(idleMinutes = 15),
        )
        val reset = compare(changed, base)
        assertEquals(ProfileAppearanceField.entries, reset.appearanceChanges)
        assertTrue(reset.startFocusChanged)
        assertTrue(reset.headerChanged)
        assertTrue(reset.screenRestChanged)
        assertTrue(reset.scheduleChanged)

        val themeOnly = compare(base, base.copy(appearance = HomeAppearance(HomeTheme.HEARTH)))
        assertEquals(listOf(ProfileAppearanceField.THEME), themeOnly.appearanceChanges)
        assertFalse(themeOnly.scheduleChanged)
        assertFalse(themeOnly.headerChanged)
        assertFalse(themeOnly.startFocusChanged)
    }

    @Test fun panelAndSectionChangesKeepTheirExistingPrecedenceAndOrder() {
        val agenda = HookPanel("agenda", "Agenda", PanelTemplate.AGENDA, "http://192.168.1.20/agenda", 30)
        val status = HookPanel("status", "Status", PanelTemplate.CHIPS, "http://192.168.1.20/status", 60)
        val weather = status.copy(id = "weather", title = "Weather")
        val base = HomeProfile(order = listOf(a.key, b.key), panels = listOf(agenda, status))
        val moved = base.copy(panels = listOf(status, agenda), order = listOf(b.key, a.key))
        val orderOnly = compare(base, moved)
        assertTrue(orderOnly.panelOrderChanged)
        assertEquals(listOf(status, agenda), orderOnly.unchangedPanels)
        assertEquals(ProfileOrderChange.ORDER, orderOnly.orderChange)

        val editedStatus = status.copy(refreshSeconds = 120)
        val section = HomeSection("watch", "Watch", listOf(b.key, a.key))
        val edited = compare(base, moved.copy(panels = listOf(weather, editedStatus), order = emptyList(), sections = listOf(section)))
        assertEquals(listOf(weather to ProfilePanelChange.ADDED, editedStatus to ProfilePanelChange.UPDATED), edited.changedPanels)
        assertEquals(listOf(agenda), edited.removedPanels)
        assertFalse(edited.panelOrderChanged)
        assertFalse(edited.removesAllPanels)
        assertEquals(ProfileOrderChange.SECTIONS, edited.orderChange)

        val clear = compare(base.copy(order = emptyList(), sections = listOf(section)), HomeProfile())
        assertEquals(ProfileOrderChange.FLAT, clear.orderChange)
        assertTrue(clear.removesAllPanels)
        assertEquals(listOf(agenda, status), clear.removedPanels)
        assertNull(compare(base, base).orderChange)
    }

    @Test fun ranksAliasesLabelsAndUnavailableListsUseTheSameCatalogSnapshot() {
        val current = HomeProfile(order = listOf(a.key, b.key), hidden = setOf(a.key))
        val missing = (1..3).map { "pkg:com.missing$it" }
        val hidden = listOf("input:missing/2", "pkg:com.hidden")
        val shown = listOf("pkg:com.shown2", "pkg:com.shown1")
        val labelKey = "pkg:com.label"
        val proposed = HomeProfile(
            order = listOf("pkg:com.beta", "pkg:com.alpha", a.key) + missing,
            hidden = hidden.toSet(), shown = (shown + standard.key).toSet(),
            items = mapOf(
                a.key to ItemConfig(label = "Watch", showLabel = false),
                "pkg:com.beta" to ItemConfig(label = "Watch", thumbnail = ThumbnailSpec("assets/icon.webp")),
                labelKey to ItemConfig(label = "Missing"),
            ),
        )
        val order = ProfileReviewOrder.effective(proposed)
        val comparison = compare(current, proposed)
        assertEquals(mapOf("pkg:com.beta" to b.key), comparison.matchedPackages)
        assertEquals(listOf("pkg:com.alpha"), comparison.keys.shadowed)
        assertEquals(ProfileReviewName("Watch", duplicate = true), comparison.currentName("pkg:com.alpha"))
        assertEquals(ProfileReviewName("Alpha", duplicate = true), comparison.defaultName("pkg:com.beta"))
        assertEquals(ProfileReviewName("HDMI 1"), comparison.currentName(input.key))
        assertEquals(ProfileReviewName(labelKey), comparison.currentName(labelKey))
        assertEquals(ProfileReviewName(labelKey), comparison.defaultName(labelKey))

        val first = comparison.page(0)
        assertEquals(listOf(b.key, a.key, standard.key, input.key), first.positions.map { it.item.key })
        assertEquals(listOf(null, PreviousHomePosition.Hidden, PreviousHomePosition.StandardApp, PreviousHomePosition.Rank(2)), first.positions.map { it.previous })
        assertEquals(listOf("Watch", "Watch", "Standard", "HDMI 1"), first.positions.map { it.item.label })
        assertEquals(listOf(true, true, false, false), first.positions.map { it.duplicateLabel }, first.toString())
        assertEquals(2, comparison.pageCount)
        val second = comparison.page(1)
        assertEquals(missing, first.unavailableTargets + second.unavailableTargets)
        assertEquals(hidden, second.unavailableHidden)
        assertEquals(shown, second.unavailableShown)
        assertEquals(listOf(labelKey), second.unavailableLabels)
        assertEquals(missing.size + 5, comparison.unavailableCount)
        assertEquals(1, comparison.items.showLabelChanges)
        assertEquals("pkg:com.beta", comparison.items.thumbnailsAdded.single().key)

        assertTrue(comparison.matches(compare(current, proposed, installed = catalog.toList())))
        assertFalse(comparison.matches(compare(current, proposed, order = order.copy(targets = order.targets.reversed()))))
        assertFalse(comparison.matches(compare(current, proposed, order = order.copy(hidden = hidden.reversed()))))
        assertFalse(comparison.matches(compare(current, proposed, order = order.copy(shown = shown.reversed()))))
        assertFalse(comparison.matches(compare(current, proposed.copy(items = proposed.items - labelKey))))
        assertFalse(comparison.matches(compare(current, proposed, installed = listOf(a.copy(label = "New title"), b, standard, input))))
        assertFalse(comparison.matches(compare(current, proposed, installed = listOf(b, a, standard, input))))
        // The previous review identity ignored default labels, kind and artwork when the display was unchanged.
        val noApps = compare(HomeProfile(hidden = setOf(a.key)), HomeProfile(hidden = setOf(a.key)), installed = listOf(a))
        val differentDefault = compare(
            HomeProfile(hidden = setOf(a.key)), HomeProfile(hidden = setOf(a.key)),
            installed = listOf(a.copy(defaultLabel = "Different")),
        )
        assertTrue(noApps.matches(differentDefault))
    }

    @Test fun newlyVisiblePositionHasNoPreviousRankWhenNoVisibilityRuleApplies() {
        val profile = HomeProfile()
        val order = ProfileReviewOrder.effective(profile)
        val comparison = ProfileComparison(profile, profile, emptyList(), listOf(input), listOf(input), ResolvedKeys.NONE, order)
        val position = comparison.page(0).positions.single()
        assertEquals(1, position.rank)
        assertNull(position.previous)
        assertFalse(position.duplicateLabel)
    }

    @Test fun newAppPolicyCountsOnlyVisibilityChangedByPolicy() {
        val highlight = ProfileCatalogItem("com.explicit/com.explicit.Tv", "Explicit", "Explicit", AppKind.LEANBACK)
        val apps = catalog + highlight
        val base = HomeProfile(shown = setOf(highlight.key), hidden = setOf(b.key))
        val inverted = base.copy(newApps = NewAppsPolicy(tv = NewAppVisibility.HIDE, standard = NewAppVisibility.SHOW))
        val hide = compare(base, inverted, installed = apps)
        assertEquals(mapOf(AppKind.LEANBACK to -1, AppKind.STANDARD to 1), hide.newAppsHomeImpact)
        assertEquals(listOf(highlight.key, standard.key, input.key).toSet(), hide.page(0).positions.map { it.item.key }.toSet())
        val show = compare(inverted, base, installed = apps)
        assertEquals(mapOf(AppKind.LEANBACK to 1, AppKind.STANDARD to -1), show.newAppsHomeImpact)
        assertEquals(PreviousHomePosition.NewApp, show.page(0).positions.first().previous)

        val explicitlyHidden = compare(base, inverted.copy(hidden = setOf(a.key, b.key)), installed = apps)
        assertEquals(0, explicitlyHidden.newAppsHomeImpact[AppKind.LEANBACK])
        val explicitlyShown = compare(inverted, base.copy(shown = setOf(a.key, highlight.key)), installed = apps)
        assertEquals(0, explicitlyShown.newAppsHomeImpact[AppKind.LEANBACK])
        val stillHidden = compare(inverted, base.copy(hidden = setOf(a.key, b.key)), installed = apps)
        assertEquals(0, stillHidden.newAppsHomeImpact[AppKind.LEANBACK])
        val remainsShown = compare(base, inverted.copy(shown = setOf(a.key, highlight.key)), installed = apps)
        assertEquals(0, remainsShown.newAppsHomeImpact[AppKind.LEANBACK])
    }

    @Test fun localEditorDeltaFullFileAndFleetFileHaveDifferentProposalSemantics() {
        val current = HomeProfile(order = listOf("pkg:com.alpha"), schedule = schedule)
        val keys = TargetResolver.resolve(current.allKeys, entries)
        val installed = listOf(a.key, b.key)
        val plain = ProfileImport(order = listOf(a.key, b.key), appearance = HomeAppearance(HomeTheme.HEARTH))
        val edit = ProfileProposal.localImport(plain, true, current, office, installed, keys)
        assertEquals(current.order, edit.profile.order)
        assertEquals(ProfilePatch(theme = HomeTheme.HEARTH, schedule = emptyList()), edit.phonePatch)
        assertEquals(emptyList(), edit.profile.schedule)
        assertEquals(plain.order, edit.reviewOrder.targets)

        val file = ProfileProposal.localImport(plain, false, current, office, installed, keys)
        assertNull(file.phonePatch)
        assertEquals(plain.order, file.profile.order)
        assertEquals(plain.order, file.reviewOrder.targets)

        val section = HomeSection("office", "Office apps", listOf("pkg:com.missing", b.key))
        val fleet = plain.copy(devices = listOf(DeviceOverlay("office", DeviceMatch(tvName = "office"), ProfilePatch(sections = listOf(section)))))
        val fleetSend = ProfileProposal.localImport(fleet, true, current, office, installed, keys)
        assertNull(fleetSend.phonePatch)
        assertEquals(fleet.toFleetDocument(), fleetSend.document)
        assertEquals(section.items, fleetSend.reviewOrder.targets)
        val sectionFile = ProfileProposal.localImport(ProfileImport(sections = listOf(section)), false, current, office, installed, keys)
        assertEquals(section.items, sectionFile.reviewOrder.targets)
    }

    @Test fun fetchedProposalUsesRequestedIdentityAndCallerSelectedOverride() {
        val unresolved = "pkg:com.old"
        val doc = FleetDocument(
            base = HomeProfile(order = listOf(a.key), schedule = schedule),
            devices = listOf(DeviceOverlay(
                "office", DeviceMatch(tvName = "office"),
                ProfilePatch(order = listOf(unresolved, "pkg:com.alpha"), theme = HomeTheme.GLADE),
            )),
        )
        val installed = listOf(a.key, b.key)
        val local = ProfilePatch(theme = HomeTheme.HEARTH, colorMode = HomeColorMode.LIGHT)
        val next = ProfileImport(order = listOf("pkg:com.beta"), appearance = HomeAppearance(HomeTheme.FILAMENT, HomeColorMode.LIGHT))
        val test = ProfileProposal.remote(next, doc, office, local, installed, entries)
        assertEquals(listOf(unresolved, "pkg:com.beta", a.key), test.document.base.order)
        assertEquals(HomeTheme.HEARTH, test.profile.appearance.theme)
        assertEquals(next.appearance.colorMode, test.profile.appearance.colorMode)
        assertEquals(emptyList(), test.profile.schedule)
        assertEquals(test.profile.order, test.reviewOrder.targets)
        val comparison = compare(FleetProfile.apply(FleetProfile.resolve(doc, livingRoom), local), test.profile)
        assertEquals(listOf(unresolved), comparison.unavailable)

        val nonConflicting = ProfileSyncReconciler.dropKeys(local, setOf(ProfileKey.THEME))
        val staged = ProfileProposal.remote(next, doc, office, nonConflicting, installed, entries)
        assertEquals(test.document, staged.document)
        assertEquals(HomeTheme.FILAMENT, staged.profile.appearance.theme)
        assertEquals(HomeColorMode.LIGHT, staged.profile.appearance.colorMode)
        assertEquals(listOf("pkg:com.beta", a.key), ProfileProposal.remote(next, doc, livingRoom, local, installed, entries).profile.order)
    }
}
