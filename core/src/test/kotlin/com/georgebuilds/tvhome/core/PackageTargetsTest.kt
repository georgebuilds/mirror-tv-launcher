package com.georgebuilds.tvhome.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PackageTargetsTest {
    private val netflix = "com.netflix.ninja/com.netflix.ninja.MainActivity"
    private val netflixAlt = "com.netflix.ninja/com.netflix.ninja.Alt"
    private val netflixLauncher = "com.netflix.ninja/com.netflix.ninja.Launcher"
    private val files = "com.files/com.files.Files"
    private val filesOther = "com.files/com.files.Other"
    private val tube = "com.tube/com.tube.Tube"
    private val hdmi = "input:com.oem/.Hdmi1/HW5"

    private val catalog = listOf(
        ResolvedCatalogEntry(netflixLauncher, AppKind.STANDARD),
        ResolvedCatalogEntry(netflixAlt, AppKind.LEANBACK),
        ResolvedCatalogEntry(netflix, AppKind.LEANBACK),
        ResolvedCatalogEntry(filesOther, AppKind.STANDARD),
        ResolvedCatalogEntry(files, AppKind.STANDARD),
        ResolvedCatalogEntry(tube, AppKind.LEANBACK),
    )

    @Test fun packageTargetsUseThePackageHalfOfTheComponentRules() {
        val valid = listOf("pkg:com.netflix.ninja", "pkg:a", "pkg:com.example.Écran\$x", "pkg:" + "a".repeat(251))
        for (id in valid) {
            assertTrue(TargetId.isPackageTarget(id), id)
            assertTrue(TargetId.isValidTarget(id), id)
        }
        val invalid = listOf(
            "pkg:", "pkg:" + "a".repeat(252), "pkg:com..x", "pkg:.com", "pkg:com.", "pkg:1com",
            "pkg:com/x", "pkg:com x", "pkg:com\u200Bx", "package:com.x", "com.x", "PKG:com.x",
        )
        for (id in invalid) {
            assertFalse(TargetId.isPackageTarget(id), id)
        }
        assertFalse(TargetId.isValidTarget("pkg:com/x"))
        assertTrue(TargetId.isValidTarget(netflix))
        assertTrue(TargetId.isValidTarget(hdmi))
        assertEquals("pkg:com.x", TargetId.packageKey("com.x"))
        assertEquals("com.netflix.ninja", TargetId.packageOf("pkg:com.netflix.ninja"))
        assertEquals("com.netflix.ninja", TargetId.packageOf(netflix))
        assertNull(TargetId.packageOf(hdmi))
        assertNull(TargetId.packageOf("pkg:"))
    }

    @Test fun resolverPrefersLeanbackThenSortsByComponentAndLetsExactKeysWin() {
        val keys = TargetResolver.resolve(
            listOf("pkg:com.netflix.ninja", "pkg:com.files", "pkg:com.tube", tube, "pkg:gone.app", hdmi, tube),
            catalog,
        )
        assertEquals(
            mapOf("com.netflix.ninja" to netflixAlt, "com.files" to files, "com.tube" to tube),
            keys.packageHome,
        )
        assertEquals(
            mapOf(
                tube to tube,
                hdmi to hdmi,
                "pkg:com.netflix.ninja" to netflixAlt,
                "pkg:com.files" to files,
                "pkg:com.tube" to tube,
            ),
            keys.keyToComponent,
        )
        assertEquals(listOf("pkg:com.tube"), keys.shadowed)
        assertEquals(
            mapOf(tube to tube, hdmi to hdmi, netflixAlt to "pkg:com.netflix.ninja", files to "pkg:com.files"),
            keys.componentToKey,
        )
        assertEquals(
            keys,
            TargetResolver.resolve(
                listOf("pkg:com.netflix.ninja", "pkg:com.files", "pkg:com.tube", tube, "pkg:gone.app", hdmi),
                catalog.reversed(),
            ),
        )
        assertEquals(keys.packageHome, TargetResolver.resolve(emptyList(), catalog.reversed()).packageHome)

        assertEquals(netflixAlt, keys.canonical("pkg:com.netflix.ninja"))
        assertEquals("pkg:gone.app", keys.canonical("pkg:gone.app"))
        assertEquals(netflix, keys.canonical(netflix))
        assertEquals("pkg:com.netflix.ninja", keys.packageKeyFor(netflixAlt))
        assertNull(keys.packageKeyFor(netflix))
        assertNull(keys.packageKeyFor(hdmi))
        assertNull(keys.packageKeyFor("gone.app/gone.app.Main"))
        assertEquals(setOf(netflixAlt, "pkg:com.netflix.ninja"), keys.aliases(netflixAlt))
        assertEquals(setOf(netflix), keys.aliases(netflix))
        assertTrue(keys.matches(setOf("pkg:com.netflix.ninja"), netflixAlt))
        assertTrue(keys.matches(setOf(netflixAlt), netflixAlt))
        assertFalse(keys.matches(setOf("pkg:com.netflix.ninja"), netflix))
        assertFalse(keys.matches(setOf("pkg:com.tube"), netflixAlt))
        assertFalse(keys.matches(emptySet(), hdmi))

        assertNull(ResolvedKeys.NONE.packageKeyFor(netflixAlt))
        assertEquals("pkg:com.netflix.ninja", ResolvedKeys.NONE.canonical("pkg:com.netflix.ninja"))
        assertFalse(ResolvedKeys.NONE.matches(setOf("pkg:com.netflix.ninja"), netflixAlt))
    }

    @Test fun preferredKeyKeepsTheExistingStyleAndDefaultsNewEntriesToPackageTarget() {
        val keys = TargetResolver.resolve(listOf("pkg:com.files", tube), catalog)
        assertEquals("pkg:com.files", TargetResolver.preferredKey(files, keys))
        assertEquals(tube, TargetResolver.preferredKey(tube, keys))
        assertEquals("pkg:com.netflix.ninja", TargetResolver.preferredKey(netflixAlt, keys))
        assertEquals(netflix, TargetResolver.preferredKey(netflix, keys))
        assertEquals(hdmi, TargetResolver.preferredKey(hdmi, keys))
    }

    @Test fun packageConflictsAcrossHiddenAndShownAreDetected() {
        assertFalse(TargetResolver.hasPackageConflict(emptyList(), emptyList()))
        assertFalse(TargetResolver.hasPackageConflict(listOf(files), listOf(filesOther)))
        assertFalse(TargetResolver.hasPackageConflict(listOf("pkg:com.files", hdmi), listOf(tube, hdmi)))
        assertTrue(TargetResolver.hasPackageConflict(listOf("pkg:com.files"), listOf(filesOther)))
        assertTrue(TargetResolver.hasPackageConflict(listOf(files), listOf("pkg:com.files")))
        assertTrue(TargetResolver.hasPackageConflict(listOf("pkg:com.files"), listOf("pkg:com.files")))
    }

    @Test fun newAppsPolicyTruthTableDrivesDefaultHidden() {
        for (tv in NewAppVisibility.entries) {
            for (standard in NewAppVisibility.entries) {
                for (position in NewAppPosition.entries) {
                    val policy = NewAppsPolicy(tv, standard, position)
                    val profile = HomeProfile(newApps = policy)
                    assertEquals(tv == NewAppVisibility.HIDE, profile.defaultHidden(AppKind.LEANBACK))
                    assertEquals(standard == NewAppVisibility.HIDE, profile.defaultHidden(AppKind.STANDARD))
                    val isDefault = tv == NewAppVisibility.SHOW && standard == NewAppVisibility.HIDE && position == NewAppPosition.END
                    assertEquals(isDefault, policy.isDefault)
                }
            }
        }
        assertEquals(listOf("show", "hide"), NewAppVisibility.entries.map { it.value })
        assertEquals(listOf("end", "start"), NewAppPosition.entries.map { it.value })
        assertEquals(
            "TV hide, standard show, start",
            NewAppsPolicy(NewAppVisibility.HIDE, NewAppVisibility.SHOW, NewAppPosition.START).summaryLabel,
        )
    }

    @Test fun allKeysCollectsOrderSectionsStartFocusHiddenShownAndItems() {
        val sec = HomeSection("watch", "Watch", listOf("pkg:com.tube"))
        assertEquals(
            setOf(netflix, tube, files, hdmi),
            HomeProfile(
                order = listOf(netflix, tube),
                hidden = setOf(tube),
                shown = setOf(files),
                items = mapOf(hdmi to ItemConfig(label = "Game")),
            ).allKeys,
        )
        assertEquals(
            setOf("pkg:com.tube", hdmi),
            HomeProfile(
                sections = listOf(sec),
                startFocus = hdmi,
            ).allKeys,
        )
        assertEquals(
            setOf("pkg:com.tube"),
            HomeProfile(
                sections = listOf(sec),
                startFocus = "section:watch",
            ).allKeys,
        )
        assertEquals(
            setOf(netflix, tube, files, hdmi),
            ProfileImport(
                order = listOf(netflix, tube),
                hidden = listOf(tube),
                shown = listOf(files),
                items = mapOf(hdmi to ItemConfig(label = "Game")),
            ).allKeys,
        )
        assertEquals(
            setOf("pkg:com.tube", hdmi),
            ProfileImport(sections = listOf(sec), startFocus = hdmi).allKeys,
        )
        assertEquals(
            setOf("pkg:com.tube"),
            ProfileImport(sections = listOf(sec), startFocus = "section:watch").allKeys,
        )
        assertEquals(1, CANONICAL_PROFILE_VERSION)
    }

    @Test fun visibilityHonorsPackageTargetsAndTheTvAllowlist() {
        val keys = TargetResolver.resolve(emptyList(), catalog)
        val hiddenByPackage = HomeProfile(hidden = setOf("pkg:com.tube"))
        assertFalse(hiddenByPackage.isVisible(tube, defaultHidden = false, keys = keys))
        assertTrue(hiddenByPackage.isVisible(tube, defaultHidden = false))

        val allowlist = HomeProfile(
            shown = setOf("pkg:com.netflix.ninja", tube),
            newApps = NewAppsPolicy(tv = NewAppVisibility.HIDE),
        )
        val ids = listOf(netflix, netflixAlt, tube, files, hdmi)
        val defaultHiddenIds = setOf(netflix, netflixAlt, tube, files)
        assertEquals(listOf(netflixAlt, tube, hdmi), allowlist.visibleIds(ids, defaultHiddenIds, keys))
        assertEquals(listOf(tube, hdmi), allowlist.visibleIds(ids, defaultHiddenIds))
        assertEquals(ids, HomeProfile().visibleIds(ids))
    }

    @Test fun toggleVisibilityDropsPackageAliasesAndPreservesKeyStyle() {
        val keys = TargetResolver.resolve(emptyList(), catalog)
        val hiddenByPackage = HomeProfile(hidden = setOf("pkg:com.tube", files))
        val shownAgain = hiddenByPackage.toggleVisibility(tube, defaultHidden = false, keys = keys)
        assertEquals(setOf(files), shownAgain.hidden)
        assertEquals(emptySet(), shownAgain.shown)
        assertEquals(setOf(files, "pkg:com.tube"), shownAgain.toggleVisibility(tube, defaultHidden = false, keys = keys).hidden)

        val shownByPackage = HomeProfile(shown = setOf("pkg:com.files"))
        val hiddenAgain = shownByPackage.toggleVisibility(files, defaultHidden = true, keys = keys)
        assertEquals(emptySet(), hiddenAgain.shown)
        assertEquals(emptySet(), hiddenAgain.hidden)
        assertEquals(setOf("pkg:com.files"), hiddenAgain.toggleVisibility(files, defaultHidden = true, keys = keys).shown)

        val exactOnly = HomeProfile(hidden = setOf(tube))
        assertEquals(HomeProfile(), exactOnly.toggleVisibility(tube, defaultHidden = false))
        assertEquals(HomeProfile(shown = setOf(files)), exactOnly.toggleVisibility(files, defaultHidden = true).copy(hidden = emptySet()))

        val existingStyles = TargetResolver.resolve(listOf("pkg:com.tube", files), catalog)
        val profile = HomeProfile(order = listOf("pkg:com.tube", files), newApps = NewAppsPolicy(tv = NewAppVisibility.HIDE))
        assertEquals(setOf("pkg:com.tube"), profile.toggleVisibility(tube, defaultHidden = true, keys = existingStyles).shown)
        assertEquals(setOf(files), profile.toggleVisibility(files, defaultHidden = true, keys = existingStyles).shown)
        assertEquals(setOf("pkg:com.netflix.ninja"), profile.toggleVisibility(netflixAlt, defaultHidden = true, keys = existingStyles).shown)
        assertEquals(setOf(netflix), profile.toggleVisibility(netflix, defaultHidden = true, keys = existingStyles).shown)
    }

    @Test fun policyHiddenCheckIdentifiesItemsHiddenSolelyByNewAppsPolicy() {
        val keys = TargetResolver.resolve(listOf("pkg:com.tube", "pkg:com.files"), catalog)
        val profile = HomeProfile(
            hidden = setOf("pkg:com.tube"),
            shown = setOf("pkg:com.files"),
            newApps = NewAppsPolicy(tv = NewAppVisibility.HIDE),
        )
        assertFalse(profile.isHiddenByNewAppsPolicy(netflixAlt, defaultHidden = false, keys = keys))
        assertFalse(profile.isHiddenByNewAppsPolicy(tube, defaultHidden = true, keys = keys))
        assertFalse(profile.isHiddenByNewAppsPolicy(files, defaultHidden = true, keys = keys))
        assertTrue(profile.isHiddenByNewAppsPolicy(netflixAlt, defaultHidden = true, keys = keys))
        assertTrue(HomeProfile().isHiddenByNewAppsPolicy(files, defaultHidden = true))
    }

    @Test fun reorderVisiblePreservesKeyStylesHiddenSlotsAndDropsShadowedDuplicates() {
        val keys = TargetResolver.resolve(listOf("pkg:com.tube", files, "pkg:com.files", "gone/G"), catalog)
        val profile = HomeProfile(order = listOf("gone/G", "pkg:com.tube", "pkg:com.files", files, hdmi))
        assertEquals(
            listOf("gone/G", files, "pkg:com.tube", hdmi, "pkg:com.netflix.ninja"),
            profile.reorderVisible(listOf(files, tube, netflixAlt), keys),
        )
        assertEquals(
            listOf(files, tube),
            HomeProfile(order = listOf(tube, files)).reorderVisible(listOf(files, tube)),
        )
    }

    @Test fun effectiveItemMergesExactAndPackageFieldsIndependently() {
        val keys = TargetResolver.resolve(emptyList(), catalog)
        val thumbPkg = ThumbnailSpec("assets/files.webp")
        val thumbExact = ThumbnailSpec("assets/files-custom.png", ThumbnailFit.CONTAIN, "#141414")
        val profile = HomeProfile(
            appearance = HomeAppearance(tiles = TileAppearance(showLabels = true)),
            items = mapOf(
                "pkg:com.tube" to ItemConfig(label = "Tube", thumbnail = thumbPkg, showLabel = false),
                "pkg:com.files" to ItemConfig(label = "Files", thumbnail = thumbPkg, showLabel = false),
                files to ItemConfig(label = "My files"),
                netflixAlt to ItemConfig(thumbnail = thumbExact, showLabel = true),
            ),
        )
        assertEquals("Tube", profile.displayLabel(tube, "Default", keys))
        assertEquals("My files", profile.displayLabel(files, "Default", keys))
        assertEquals(thumbPkg, profile.effectiveThumbnail(files, keys))
        assertEquals(false, profile.effectiveShowLabel(files, sectionShowLabels = true, keys = keys))
        assertEquals(thumbExact, profile.effectiveThumbnail(netflixAlt, keys))
        assertEquals(true, profile.effectiveShowLabel(netflixAlt, sectionShowLabels = false, keys = keys))
        assertEquals(false, profile.effectiveShowLabel(netflix, sectionShowLabels = false, keys = keys))
        assertEquals(true, profile.effectiveShowLabel(netflix, sectionShowLabels = null, keys = keys))
        assertEquals(ItemConfig(label = "My files"), profile.effectiveItem(files))
        assertEquals(thumbExact, profile.effectiveThumbnail(netflixAlt))
        assertEquals(true, profile.effectiveShowLabel(netflixAlt))
        assertEquals("Default", profile.displayLabel(tube, "Default"))
        assertEquals("Default", profile.displayLabel(netflix, "Default", keys))
        assertEquals(mapOf("pkg:com.tube" to "Tube", "pkg:com.files" to "Files", files to "My files"), profile.labels)
        assertEquals(
            mapOf("pkg:com.tube" to thumbPkg, "pkg:com.files" to thumbPkg, netflixAlt to thumbExact),
            profile.thumbnails,
        )
    }

    @Test fun effectiveOrderAndArrangeInsertUnnamedItemsAtTheEndOrStart() {
        val keys = TargetResolver.resolve(emptyList(), catalog)
        val installed = listOf(files, tube, netflixAlt, hdmi)
        val end = HomeProfile(order = listOf("pkg:com.tube", "gone/G", files))
        val start = end.copy(newApps = NewAppsPolicy(position = NewAppPosition.START))
        assertEquals(listOf("pkg:com.tube", "gone/G", files, netflixAlt, hdmi), end.effectiveOrder(installed, keys))
        assertEquals(listOf(netflixAlt, hdmi, "pkg:com.tube", "gone/G", files), start.effectiveOrder(installed, keys))
        assertEquals(listOf("pkg:com.tube", "gone/G", files, tube, netflixAlt, hdmi), end.effectiveOrder(installed))

        assertEquals(listOf(tube, files, netflixAlt, hdmi), end.arrange(installed, { it }, keys))
        assertEquals(listOf(netflixAlt, hdmi, tube, files), start.arrange(installed, { it }, keys))
        assertEquals(listOf(files, tube, netflixAlt, hdmi), end.arrange(installed, { it }))

        val both = HomeProfile(order = listOf("pkg:com.tube", files, tube))
        assertEquals(mapOf(files to 1, tube to 2), both.orderRanks(keys))
        assertEquals(mapOf(tube to 2, files to 1, "pkg:com.tube" to 0), both.orderRanks())
    }

    @Test fun switchingBetweenAComponentAndItsPackageTargetIsNotAnOrderChange() {
        val keys = TargetResolver.resolve(emptyList(), catalog)
        val installed = listOf(tube, files)
        val current = HomeProfile(order = listOf(tube, files))
        assertFalse(current.changesOrder(HomeProfile(order = listOf("pkg:com.tube", "pkg:com.files")), installed, keys))
        assertTrue(current.changesOrder(HomeProfile(order = listOf("pkg:com.tube", "pkg:com.files")), installed))
        assertTrue(current.changesOrder(HomeProfile(order = listOf("pkg:com.files", "pkg:com.tube")), installed, keys))
        val partial = HomeProfile(order = listOf("pkg:com.tube"))
        assertFalse(partial.changesOrder(HomeProfile(order = listOf(tube, files)), installed, keys))
    }

    @Test fun mergeOrderTreatsAPackageTargetAndItsComponentAsOneItem() {
        val keys = TargetResolver.resolve(emptyList(), catalog)
        val installed = listOf(tube, files, netflixAlt)
        val active = HomeProfile(order = listOf("gone/G", "pkg:com.tube", tube, files))
        val moved = ProfileImport(order = listOf(files, tube, netflixAlt)).mergeOrder(active, installed, keys)
        assertEquals(listOf("gone/G", files, tube, netflixAlt), moved)

        val file = ProfileImport(order = listOf("pkg:com.tube"))
        assertEquals(listOf("pkg:com.tube", files, netflixAlt), file.mergeOrder(HomeProfile(), installed, keys))
        val startFile = file.copy(newApps = NewAppsPolicy(position = NewAppPosition.START))
        assertEquals(listOf(files, netflixAlt, "pkg:com.tube"), startFile.mergeOrder(HomeProfile(), installed, keys))
        val unresolved = ProfileImport(order = listOf("pkg:gone.app", files))
        assertEquals(listOf("pkg:gone.app", files, tube, netflixAlt), unresolved.mergeOrder(HomeProfile(), installed, keys))
    }

    @Test fun proposeCarriesFilePolicyAndSections() {
        val policy = NewAppsPolicy(tv = NewAppVisibility.HIDE, standard = NewAppVisibility.SHOW, position = NewAppPosition.START)
        val active = HomeProfile(newApps = policy)
        assertEquals(policy, ProfileImport(newApps = policy).propose(HomeProfile(), emptyList()).newApps)
        assertEquals(NewAppsPolicy(), ProfileImport().propose(active, emptyList()).newApps)
        val sec = listOf(HomeSection("watch", "Watch", listOf("pkg:com.tube")))
        val withSections = ProfileImport(sections = sec, startFocus = "section:watch").propose(HomeProfile(order = listOf(tube)), listOf(tube))
        assertEquals(emptyList(), withSections.order)
        assertEquals(sec, withSections.sections)
        assertEquals("section:watch", withSections.startFocus)
    }

    @Test fun diffsCompareResolvedComponentsAndShowProfileKeys() {
        val keys = TargetResolver.resolve(emptyList(), catalog)
        val installed = setOf(tube, files, netflixAlt)

        val restyled = HiddenAppsDiff.compute(setOf(tube), setOf("pkg:com.tube"), installed, keys = keys)
        assertFalse(restyled.changed)
        assertEquals(emptyList(), restyled.newlyHiddenInstalled + restyled.newlyShownInstalled + restyled.unavailableHidden)
        val noCatalog = HiddenAppsDiff.compute(setOf(tube), setOf("pkg:com.tube"), installed)
        assertTrue(noCatalog.changed)
        assertEquals(listOf("pkg:com.tube"), noCatalog.newlyHiddenUnavailable)
        assertEquals(listOf(tube), noCatalog.newlyShownInstalled)

        val hide = HiddenAppsDiff.compute(emptySet(), setOf("pkg:com.files", "pkg:gone.app"), installed, keys = keys)
        assertTrue(hide.changed)
        assertEquals(listOf("pkg:com.files"), hide.newlyHiddenInstalled)
        assertEquals(listOf("pkg:gone.app"), hide.newlyHiddenUnavailable)
        assertEquals(listOf("pkg:gone.app"), hide.unavailableHidden)

        val stopShowing = ShownAppsDiff.compute(setOf("pkg:com.files", "pkg:gone.app"), setOf(files), installed, keys = keys)
        assertTrue(stopShowing.changed)
        assertEquals(emptyList(), stopShowing.newlyShownInstalled)
        assertEquals(emptyList(), stopShowing.newlyHiddenInstalled)
        assertEquals(listOf("pkg:gone.app"), stopShowing.newlyHiddenUnavailable)
        assertEquals(emptyList(), stopShowing.unavailableShown)
        val show = ShownAppsDiff.compute(emptySet(), setOf("pkg:com.netflix.ninja"), installed, keys = keys)
        assertEquals(listOf("pkg:com.netflix.ninja"), show.newlyShownInstalled)
        assertEquals(emptyList(), show.newlyShownUnavailable)
    }

    @Test fun labelsDiffComparesPerComponentAndLetsExactLabelsWin() {
        val keys = TargetResolver.resolve(emptyList(), catalog)
        val available = setOf(tube, files)
        val moved = LabelsDiff.compute(mapOf(tube to "Tube"), mapOf("pkg:com.tube" to "Tube"), available, keys)
        assertFalse(moved.changed)
        assertEquals(emptyList(), moved.added + moved.updated + moved.removed)
        assertEquals(emptyList(), moved.unavailableLabels)

        val renamed = LabelsDiff.compute(
            mapOf(tube to "Tube", "pkg:gone.app" to "Gone"),
            mapOf("pkg:com.tube" to "Videos", "pkg:com.files" to "Files", files to "My files"),
            available,
            keys,
        )
        assertTrue(renamed.changed)
        assertEquals(listOf(LabelChange(files, null, "My files", true)), renamed.added)
        assertEquals(listOf(LabelChange("pkg:com.tube", "Tube", "Videos", true)), renamed.updated)
        assertEquals(listOf(LabelChange("pkg:gone.app", "Gone", null, false)), renamed.removed)
        assertEquals(emptyList(), renamed.unavailableLabels)

        val noCatalog = LabelsDiff.compute(mapOf(tube to "Tube"), mapOf("pkg:com.tube" to "Tube"), available)
        assertTrue(noCatalog.changed)
        assertEquals(listOf("pkg:com.tube"), noCatalog.unavailableLabels)
    }
}
