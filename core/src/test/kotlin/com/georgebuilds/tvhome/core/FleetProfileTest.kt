package com.georgebuilds.tvhome.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FleetProfileTest {
    private val appA = "example.tv/example.tv.First"
    private val appB = "example.tv/example.tv.Second"
    private val pkgNetflix = "pkg:com.netflix.ninja"
    private val hdmi1 = "input:com.oem/.Hdmi1/HW1"
    private val hdmi2 = "input:com.oem/.Hdmi2/HW2"
    private val panelA = HookPanel("agenda", "Agenda", PanelTemplate.AGENDA, "http://192.168.0.10/a", 60)
    private val panelB = HookPanel("chips", "Chips", PanelTemplate.CHIPS, "http://192.168.0.10/c", 120)
    private val watchSection = HomeSection("watch", "Watch", listOf(pkgNetflix, appA), showLabels = false)
    private val dayWindow = ScheduleWindow("day", ScheduleDay.ALL, 420, 1110, SchedulePatch(colorMode = HomeColorMode.LIGHT))
    private val thumbA = ThumbnailSpec("assets/a.webp")
    private val thumbB = ThumbnailSpec("assets/b.png", ThumbnailFit.CONTAIN, "#141414")

    @Test fun validationRulesCoverIdsCodenamesMetaSchemaAndCredentials() {
        for (valid in listOf("a", "office", "living-room-2", "a" + "b".repeat(31))) {
            assertTrue(FleetProfile.isValidDeviceId(valid), valid)
        }
        for (invalid in listOf("", "Office", "1tv", "-office", "office_tv", "a" + "b".repeat(32))) {
            assertFalse(FleetProfile.isValidDeviceId(invalid), invalid)
        }

        for (valid in listOf("lushan", "keoneae", "BRAVIA_ATV3", "emulator64_x86_64", "a".repeat(64))) {
            assertTrue(FleetProfile.isValidDeviceCodename(valid), valid)
        }
        for (invalid in listOf("", "   ", " lushan", "lushan ", "a".repeat(65), "bad\u0007name", "bad\u200Bname")) {
            assertFalse(FleetProfile.isValidDeviceCodename(invalid), invalid)
        }

        assertTrue(FleetProfile.isValidMetaText("fernandez-household"))
        assertTrue(FleetProfile.isValidMetaText("a".repeat(64)))
        assertFalse(FleetProfile.isValidMetaText(""))
        assertFalse(FleetProfile.isValidMetaText("   "))
        assertFalse(FleetProfile.isValidMetaText("a".repeat(65)))
        assertFalse(FleetProfile.isValidMetaText("bad\u0000text"))

        assertFalse(FleetProfile.hasUrlUserInfo("georgebuilds/home-config"))
        assertFalse(FleetProfile.hasUrlUserInfo("https://github.com/org/repo@main"))
        assertFalse(FleetProfile.hasUrlUserInfo("https://github.com/org/repo?ref=a@b"))
        assertFalse(FleetProfile.hasUrlUserInfo("https://github.com/org/repo#sec@1"))
        assertFalse(FleetProfile.hasUrlUserInfo("https://example.com"))
        assertTrue(FleetProfile.hasUrlUserInfo("https://user:pass@github.com/org/repo"))
        assertTrue(FleetProfile.hasUrlUserInfo("http://token@192.168.0.10/profile.json"))
        assertTrue(FleetProfile.hasUrlUserInfo("https://user@example.com?q=1"))
        assertTrue(FleetProfile.hasUrlUserInfo("https://user@example.com#frag"))

        assertTrue(FleetProfile.isValidMetaSource("georgebuilds/home-config"))
        assertTrue(FleetProfile.isValidMetaSource("https://github.com/georgebuilds/home-config"))
        assertFalse(FleetProfile.isValidMetaSource(""))
        assertFalse(FleetProfile.isValidMetaSource("https://user:pass@github.com/georgebuilds/home-config"))

        assertTrue(FleetProfile.isValidSchemaUrl("https://georgebuilds.github.io/mirror-tv-launcher/schema/mirror-profile.v1.json"))
        assertFalse(FleetProfile.isValidSchemaUrl("http://georgebuilds.github.io/schema.json"))
        assertFalse(FleetProfile.isValidSchemaUrl("https://example.com/" + "a".repeat(250)))
        assertFalse(FleetProfile.isValidSchemaUrl("https://example.com/\u0007bad"))
        assertFalse(FleetProfile.isValidSchemaUrl("https://example.com/has space.json"))
        assertFalse(FleetProfile.isValidSchemaUrl("https://user@example.com/schema.json"))
        assertFalse(FleetProfile.isValidSchemaUrl("https://example.com/[invalid]"))
        assertFalse(FleetProfile.isValidSchemaUrl("https:///no-host.json"))

        for (cred in listOf(
            "token", "Token", "TOKEN", "pat", "PAT", "secret", "Secret",
            "password", "PASSWORD", "apikey", "apiKey", "api_key", "API_KEY",
            "authorization", "Authorization", "bearer", "BEARER",
        )) {
            assertTrue(FleetProfile.isCredentialKey(cred), cred)
        }
        for (ok in listOf("theme", "meta", "devices", "source", "revision", "items", "tokens")) {
            assertFalse(FleetProfile.isCredentialKey(ok), ok)
        }
    }

    @Test fun constructorsEnforceInvariants() {
        assertTrue(ProfileMeta().isEmpty)
        assertFalse(ProfileMeta(name = "home").isEmpty)
        assertFalse(ProfileMeta(revision = "1").isEmpty)
        assertFalse(ProfileMeta(source = "git").isEmpty)

        assertFailsWith<IllegalArgumentException> { DeviceMatch() }
        assertFailsWith<IllegalArgumentException> {
            DeviceOverlay("Bad_Id", DeviceMatch(tvName = "office"), ProfilePatch.EMPTY)
        }
        assertFailsWith<IllegalArgumentException> {
            ProfilePatch(order = listOf(appA), sections = listOf(watchSection))
        }
        val duplicate = listOf(
            DeviceOverlay("office", DeviceMatch(tvName = "office"), ProfilePatch.EMPTY),
            DeviceOverlay("office", DeviceMatch(deviceCodename = "lushan"), ProfilePatch.EMPTY),
        )
        assertFailsWith<IllegalArgumentException> { FleetDocument(devices = duplicate) }

        val nine = (1..9).map { i ->
            DeviceOverlay("tv-$i", DeviceMatch(tvName = "tv-$i"), ProfilePatch.EMPTY)
        }
        assertFailsWith<IllegalArgumentException> { FleetDocument(devices = nine) }
        assertEquals(8, FleetDocument(devices = nine.take(8)).devices.size)
    }

    @Test fun overlayMatchingAndsFieldsAndFirstMatchWins() {
        val officeExact = DeviceOverlay(
            id = "office",
            match = DeviceMatch(tvName = "office", deviceCodename = "lushan"),
            set = ProfilePatch(theme = HomeTheme.HEARTH),
        )
        val officeNameOnly = DeviceOverlay(
            id = "office-fallback",
            match = DeviceMatch(tvName = "office"),
            set = ProfilePatch(theme = HomeTheme.GLADE),
        )
        val rcaCodename = DeviceOverlay(
            id = "jamie",
            match = DeviceMatch(deviceCodename = "keoneae"),
            set = ProfilePatch(theme = HomeTheme.FILAMENT),
        )
        val doc = FleetDocument(
            base = HomeProfile(appearance = HomeAppearance(HomeTheme.LUMEN)),
            devices = listOf(officeExact, officeNameOnly, rcaCodename),
        )

        val hisenseOffice = DeviceIdentity("office", "lushan")
        assertEquals(officeExact, FleetProfile.match(doc, hisenseOffice))
        assertEquals(MatchBasis.NAME_AND_CODENAME, FleetProfile.matchBasis(officeExact.match))
        assertEquals("name and codename", MatchBasis.NAME_AND_CODENAME.label)
        assertEquals(HomeTheme.HEARTH, FleetProfile.resolve(doc, hisenseOffice).appearance.theme)

        val otherOffice = DeviceIdentity("office", "sabrina")
        assertEquals(officeNameOnly, FleetProfile.match(doc, otherOffice))
        assertEquals(MatchBasis.NAME, FleetProfile.matchBasis(officeNameOnly.match))
        assertEquals("name", MatchBasis.NAME.label)
        assertEquals(HomeTheme.GLADE, FleetProfile.resolve(doc, otherOffice).appearance.theme)

        val rca = DeviceIdentity(null, "keoneae")
        assertEquals(rcaCodename, FleetProfile.match(doc, rca))
        assertEquals(MatchBasis.CODENAME, FleetProfile.matchBasis(rcaCodename.match))
        assertEquals("codename", MatchBasis.CODENAME.label)
        assertEquals(HomeTheme.FILAMENT, FleetProfile.resolve(doc, rca).appearance.theme)

        val unknown = DeviceIdentity("guest", "sabrina")
        assertNull(FleetProfile.match(doc, unknown))
        assertEquals(doc.base, FleetProfile.resolve(doc, unknown))
    }

    @Test fun applyHandlesAllGroupedDomainsItemsClearingAndMutualExclusion() {
        val base = HomeProfile(
            order = listOf(appA, appB),
            startFocus = appA,
            appearance = HomeAppearance(),
            panels = listOf(panelA),
            hidden = setOf(appB),
            shown = emptySet(),
            items = mapOf(
                hdmi1 to ItemConfig(label = "Console", thumbnail = thumbA, showLabel = true),
                hdmi2 to ItemConfig(label = "Switch"),
            ),
            screenRest = AmbientConfig(idleMinutes = 5, showClock = true, showPanels = true),
            newApps = NewAppsPolicy(),
        )

        assertTrue(ProfilePatch.EMPTY.isEmpty)
        assertEquals(emptySet(), ProfilePatch.EMPTY.keys)
        assertEquals(emptySet(), ProfilePatch.EMPTY.allTargetKeys)
        assertEquals(base, FleetProfile.apply(base, ProfilePatch.EMPTY))
        assertTrue(ProfilePatch(screenRest = ScreenRestPatch()).isEmpty)

        val sectionsPatch = ProfilePatch(
            sections = listOf(watchSection),
            startFocus = FieldPatch.Set("section:watch"),
            header = HomeHeaderPatch(title = FieldPatch.Set("Living Room")),
            hidden = setOf(appA),
            shown = setOf(appB),
            newApps = NewAppsPolicy(tv = NewAppVisibility.HIDE, standard = NewAppVisibility.SHOW, position = NewAppPosition.START),
            items = mapOf(
                hdmi1 to ItemPatch(label = FieldPatch.Set("PS5"), thumbnail = FieldPatch.Clear),
                hdmi2 to ItemPatch.CLEAR_ALL,
                appA to ItemPatch(label = FieldPatch.Set("Alpha"), thumbnail = FieldPatch.Set(thumbB), showLabel = FieldPatch.Set(false)),
            ),
            theme = HomeTheme.HEARTH,
            colorMode = HomeColorMode.LIGHT,
            layout = HomeLayout.LIST,
            railPosition = RailPosition.RIGHT,
            panelPlacement = PanelPlacement.RAIL,
            font = HomeFont.ATKINSON,
            tileRadius = TileCornerRadius.SOFT,
            tileShadow = TileShadow.MEDIUM,
            tileLabels = false,
            wallpaper = FieldPatch.Set(HomeWallpaper("assets/room.webp")),
            cardOpacityPercent = 60,
            panels = listOf(panelB),
            screenRest = ScreenRestPatch(idleMinutes = 15, showPanels = false),
            schedule = listOf(dayWindow),
        )
        assertFalse(sectionsPatch.isEmpty)
        assertEquals(ProfileKey.entries.toSet() - ProfileKey.ORDER, sectionsPatch.keys)
        assertEquals(setOf(pkgNetflix, appA, appB, hdmi1, hdmi2), sectionsPatch.allTargetKeys)
        assertEquals(setOf(appA, hdmi1), ProfilePatch(order = listOf(appA), startFocus = FieldPatch.Set(hdmi1)).allTargetKeys)

        val applied = FleetProfile.apply(base, sectionsPatch)
        assertEquals(emptyList(), applied.order)
        assertEquals(listOf(watchSection), applied.sections)
        assertEquals("section:watch", applied.startFocus)
        assertEquals(setOf(appA), applied.hidden)
        assertEquals(setOf(appB), applied.shown)
        assertEquals(
            mapOf(
                hdmi1 to ItemConfig(label = "PS5", thumbnail = null, showLabel = true),
                appA to ItemConfig(label = "Alpha", thumbnail = thumbB, showLabel = false),
            ),
            applied.items,
        )
        assertEquals(HomeTheme.HEARTH, applied.appearance.theme)
        assertEquals(HomeColorMode.LIGHT, applied.appearance.colorMode)
        assertEquals(HomeLayout.LIST, applied.appearance.layout)
        assertEquals(RailPosition.RIGHT, applied.appearance.railPosition)
        assertEquals(PanelPlacement.RAIL, applied.appearance.panelPlacement)
        assertEquals(HomeFont.ATKINSON, applied.appearance.font)
        assertEquals(TileAppearance(TileCornerRadius.SOFT, TileShadow.MEDIUM, false), applied.appearance.tiles)
        assertEquals(listOf(panelB), applied.panels)
        assertEquals(AmbientConfig(idleMinutes = 15, showClock = true, showPanels = false), applied.screenRest)
        assertEquals(listOf(dayWindow), applied.schedule)

        // Switching back from sections to flat order clears sections, and startFocus Clear clears startFocus.
        val flatAgain = FleetProfile.apply(applied, ProfilePatch(order = listOf(appB), startFocus = FieldPatch.Clear))
        assertEquals(listOf(appB), flatAgain.order)
        assertEquals(emptyList(), flatAgain.sections)
        assertNull(flatAgain.startFocus)
    }

    @Test fun diffRoundTripsEveryKeyAndIsEmptyForEqualProfiles() {
        val before = HomeProfile(
            order = listOf(appA, appB),
            startFocus = appA,
            header = HomeHeader(title = "Den"),
            panels = listOf(panelA),
            hidden = setOf(appB),
            items = mapOf(
                hdmi1 to ItemConfig(label = "Console", thumbnail = thumbA, showLabel = true),
                hdmi2 to ItemConfig(label = "Switch"),
                appB to ItemConfig(label = "Same"),
            ),
            screenRest = AmbientConfig(idleMinutes = 5),
        )
        assertTrue(FleetProfile.diff(before, before).isEmpty)

        val after = HomeProfile(
            sections = listOf(watchSection),
            header = HomeHeader(subtitle = "Evenings", showTitle = false),
            appearance = HomeAppearance(
                theme = HomeTheme.HEARTH,
                colorMode = HomeColorMode.LIGHT,
                layout = HomeLayout.LIST,
                railPosition = RailPosition.RIGHT,
                panelPlacement = PanelPlacement.RAIL,
                font = HomeFont.ATKINSON,
                tiles = TileAppearance(TileCornerRadius.SOFT, TileShadow.MEDIUM, false),
                wallpaper = HomeWallpaper("assets/room.webp"),
                cardOpacityPercent = 60,
            ),
            panels = listOf(panelB),
            shown = setOf(appA),
            items = mapOf(
                hdmi1 to ItemConfig(label = "PS5", showLabel = true),
                appA to ItemConfig(thumbnail = thumbB),
                appB to ItemConfig(label = "Same"),
            ),
            screenRest = AmbientConfig(idleMinutes = 15, showClock = false, showPanels = false),
            schedule = listOf(dayWindow),
            newApps = NewAppsPolicy(position = NewAppPosition.START),
        )
        val patch = FleetProfile.diff(before, after)
        assertEquals(ProfileKey.entries.toSet() - ProfileKey.ORDER, patch.keys)
        assertEquals(FieldPatch.Clear, patch.startFocus)
        assertEquals(setOf(hdmi1, hdmi2, appA), patch.items!!.keys)
        assertEquals(ItemPatch(label = FieldPatch.Set("PS5"), thumbnail = FieldPatch.Clear), patch.items!![hdmi1])
        assertEquals(ItemPatch(label = FieldPatch.Clear), patch.items!![hdmi2])
        assertEquals(after, FleetProfile.apply(before, patch))

        // Back to a flat order, including from sections to no order at all.
        val flat = after.copy(sections = emptyList(), order = listOf(appB), startFocus = hdmi1)
        val toFlat = FleetProfile.diff(after, flat)
        assertEquals(setOf(ProfileKey.ORDER, ProfileKey.START_FOCUS), toFlat.keys)
        assertEquals(flat, FleetProfile.apply(after, toFlat))
        val bare = after.copy(sections = emptyList())
        assertEquals(emptyList(), FleetProfile.diff(after, bare).order)
        assertEquals(bare, FleetProfile.apply(after, FleetProfile.diff(after, bare)))
        assertEquals(before, FleetProfile.apply(after, FleetProfile.diff(after, before)))
    }

    @Test fun anEditorShapedColourOnlySendDoesNotPinTheOrder() {
        val office = DeviceIdentity("office", "lushan")
        val doc = FleetDocument(
            meta = ProfileMeta(name = "household"),
            base = HomeProfile(),
            devices = listOf(DeviceOverlay("office", DeviceMatch(tvName = "office"), ProfilePatch(theme = HomeTheme.GLADE))),
        )
        val installed = listOf("pkg:com.example.a", "pkg:com.example.b", "pkg:com.example.c")
        val current = FleetProfile.resolve(doc, office)
        // The editor starts from the full effective order and sends all of it back.
        val editorOrder = current.effectiveOrder(installed)
        assertEquals(installed, editorOrder)
        val lightOnly = ProfileImport(order = editorOrder, appearance = current.appearance.copy(colorMode = HomeColorMode.LIGHT))
            .propose(current, installed)
        assertTrue(FleetProfile.diff(current, lightOnly).keys.contains(ProfileKey.ORDER))
        val patch = FleetProfile.phoneEditPatch(current, lightOnly, installed)
        assertEquals(setOf(ProfileKey.COLOR_MODE), patch.keys)
        // With Profile Sync on, the override holds only the colour, so later repo reorders still apply.
        assertEquals(setOf(ProfileKey.COLOR_MODE), FleetProfile.prune(FleetProfile.merge(ProfilePatch.EMPTY, patch), current).keys)
        assertEquals(emptyList(), FleetProfile.apply(current, patch).order)

        // A real move from the phone still sends the order.
        val moved = ProfileImport(order = editorOrder.reversed(), appearance = current.appearance).propose(current, installed)
        assertEquals(setOf(ProfileKey.ORDER), FleetProfile.phoneEditPatch(current, moved, installed).keys)
        assertEquals(editorOrder.reversed(), FleetProfile.apply(current, FleetProfile.phoneEditPatch(current, moved, installed)).order)
    }

    @Test fun aPhoneEditReviewHeaderSaysWhereTheEditIsStored() {
        val office = DeviceIdentity("office", "lushan")
        val doc = FleetDocument(
            meta = ProfileMeta(name = "household"),
            devices = listOf(DeviceOverlay("office", DeviceMatch(tvName = "office"), ProfilePatch(theme = HomeTheme.GLADE))),
        )
        val synced = FleetProfile.reviewHeader(doc, doc, office)
        assertEquals("Saved to: office overlay", synced.last())
        assertEquals(synced, FleetProfile.phoneEditReviewHeader(doc, office, syncActive = false))
        assertEquals(
            synced.dropLast(1) + FleetProfile.SAVED_UNSYNCED_LABEL,
            FleetProfile.phoneEditReviewHeader(doc, office, syncActive = true),
        )
        assertEquals(emptyList(), FleetProfile.phoneEditReviewHeader(FleetDocument(), office, syncActive = false))
        assertEquals(
            listOf(FleetProfile.SAVED_UNSYNCED_LABEL),
            FleetProfile.phoneEditReviewHeader(FleetDocument(), office, syncActive = true),
        )
    }

    @Test fun aDiffFromThePhoneKeepsFleetFieldsWhetherFoldedOrKeptAsAnOverride() {
        val office = DeviceIdentity("office", "lushan")
        val officeOverlay = DeviceOverlay("office", DeviceMatch(tvName = "office"), ProfilePatch(theme = HomeTheme.GLADE))
        val denOverlay = DeviceOverlay("den", DeviceMatch(tvName = "den"), ProfilePatch(layout = HomeLayout.LIST))
        val doc = FleetDocument(
            schemaUrl = "https://georgebuilds.github.io/mirror-tv-launcher/schema/mirror-profile.v4.json",
            meta = ProfileMeta(name = "household", revision = "2026-12-18.1"),
            base = HomeProfile(order = listOf(appA, appB)),
            devices = listOf(officeOverlay, denOverlay),
        )
        val shown = FleetProfile.resolve(doc, office)
        // What the phone editor sends back: this TV's resolved profile with one edit.
        val sent = shown.copy(order = listOf(appB, appA), items = mapOf(appA to ItemConfig(label = "Alpha")))
        val patch = FleetProfile.diff(shown, sent)
        assertEquals(setOf(ProfileKey.ORDER, ProfileKey.ITEMS), patch.keys)

        // Profile Sync off: the edit folds into this TV's overlay and nothing else changes.
        val folded = FleetProfile.fold(doc, office, patch)
        assertEquals(doc.schemaUrl, folded.schemaUrl)
        assertEquals(doc.meta, folded.meta)
        assertEquals(doc.base, folded.base)
        assertEquals(listOf("office", "den"), folded.devices.map { it.id })
        assertEquals(denOverlay, folded.devices[1])
        assertEquals(HomeTheme.GLADE, folded.devices[0].set.theme)
        assertEquals(sent, FleetProfile.resolve(folded, office))

        // Profile Sync on: the document stays the synced file and the edit becomes the override.
        val override = FleetProfile.prune(FleetProfile.merge(ProfilePatch(font = HomeFont.ATKINSON), patch), shown)
        assertEquals(setOf(ProfileKey.FONT, ProfileKey.ORDER, ProfileKey.ITEMS), override.keys)
        assertEquals(sent.copy(appearance = sent.appearance.copy(font = HomeFont.ATKINSON)), FleetProfile.apply(shown, override))
    }

    @Test fun mergeFoldPruneAndChangedKeysCoverAllKeys() {
        val base = HomeProfile(
            order = listOf(appA),
            startFocus = appA,
            appearance = HomeAppearance(),
            panels = listOf(panelA),
            hidden = setOf(appB),
            shown = emptySet(),
            items = mapOf(
                hdmi1 to ItemConfig(label = "Base1"),
                hdmi2 to ItemConfig(label = "Base2"),
            ),
            screenRest = AmbientConfig.DEFAULT,
            newApps = NewAppsPolicy(),
        )
        val officeOverlay = DeviceOverlay(
            id = "office",
            match = DeviceMatch(tvName = "office"),
            set = ProfilePatch(
                layout = HomeLayout.LIST,
                items = mapOf(hdmi1 to ItemPatch(label = FieldPatch.Set("Office1"))),
                screenRest = ScreenRestPatch(idleMinutes = 10),
            ),
        )
        val bedroomOverlay = DeviceOverlay(
            id = "bedroom",
            match = DeviceMatch(tvName = "bedroom"),
            set = ProfilePatch(theme = HomeTheme.GLADE),
        )
        val doc = FleetDocument(base = base, devices = listOf(officeOverlay, bedroomOverlay))
        val officeId = DeviceIdentity("office", "lushan")
        val bedroomId = DeviceIdentity("bedroom", "keoneae")
        val guestId = DeviceIdentity("guest", "sabrina")

        assertEquals(doc, FleetProfile.fold(doc, officeId, ProfilePatch.EMPTY))

        val override = ProfilePatch(
            sections = listOf(watchSection),
            startFocus = FieldPatch.Set("section:watch"),
            header = HomeHeaderPatch(title = FieldPatch.Set("Office TV"), showSubtitle = false),
            hidden = emptySet(),
            shown = setOf(appB),
            items = mapOf(
                hdmi1 to ItemPatch(thumbnail = FieldPatch.Set(thumbA)),
                hdmi2 to ItemPatch(label = FieldPatch.Set("Couch2")),
            ),
            theme = HomeTheme.HEARTH,
            colorMode = HomeColorMode.LIGHT,
            railPosition = RailPosition.RIGHT,
            panelPlacement = PanelPlacement.RAIL,
            font = HomeFont.INTER,
            tileRadius = TileCornerRadius.LARGE,
            tileShadow = TileShadow.DEEP,
            tileLabels = false,
            wallpaper = FieldPatch.Set(HomeWallpaper("assets/office.webp")),
            cardOpacityPercent = 60,
            panels = listOf(panelB),
            screenRest = ScreenRestPatch(showPanels = false),
            schedule = listOf(dayWindow),
            newApps = NewAppsPolicy(tv = NewAppVisibility.HIDE),
        )
        val foldedOffice = FleetProfile.fold(doc, officeId, override)
        assertEquals(base, foldedOffice.base)
        assertEquals(bedroomOverlay, foldedOffice.devices[1])
        assertEquals(FleetProfile.resolve(doc, bedroomId), FleetProfile.resolve(foldedOffice, bedroomId))
        assertEquals(
            FleetProfile.apply(FleetProfile.resolve(doc, officeId), override),
            FleetProfile.resolve(foldedOffice, officeId),
        )
        assertEquals(
            ItemPatch(label = FieldPatch.Set("Office1"), thumbnail = FieldPatch.Set(thumbA)),
            foldedOffice.devices[0].set.items?.get(hdmi1),
        )
        assertEquals(ScreenRestPatch(idleMinutes = 10, showPanels = false), foldedOffice.devices[0].set.screenRest)

        // Merge order vs sections mutual exclusion and null branches.
        val orderThenSections = FleetProfile.merge(ProfilePatch(order = listOf(appA)), ProfilePatch(sections = listOf(watchSection)))
        assertNull(orderThenSections.order)
        assertEquals(listOf(watchSection), orderThenSections.sections)
        val sectionsThenOrder = FleetProfile.merge(ProfilePatch(sections = listOf(watchSection)), ProfilePatch(order = listOf(appB)))
        assertEquals(listOf(appB), sectionsThenOrder.order)
        assertNull(sectionsThenOrder.sections)
        val mergedNulls = FleetProfile.merge(
            ProfilePatch(theme = HomeTheme.GLADE, items = mapOf(hdmi1 to ItemPatch(label = FieldPatch.Set("A")))),
            ProfilePatch(layout = HomeLayout.LIST),
        )
        assertEquals(mapOf(hdmi1 to ItemPatch(label = FieldPatch.Set("A"))), mergedNulls.items)
        val mergedNullBase = FleetProfile.merge(
            ProfilePatch(theme = HomeTheme.GLADE),
            ProfilePatch(items = mapOf(hdmi1 to ItemPatch(label = FieldPatch.Set("A"))), screenRest = ScreenRestPatch(idleMinutes = 5)),
        )
        assertEquals(ScreenRestPatch(idleMinutes = 5), mergedNullBase.screenRest)
        val mergedKeepBaseScreenRest = FleetProfile.merge(
            ProfilePatch(screenRest = ScreenRestPatch(idleMinutes = 5)),
            ProfilePatch(theme = HomeTheme.GLADE),
        )
        assertEquals(ScreenRestPatch(idleMinutes = 5), mergedKeepBaseScreenRest.screenRest)

        // Folding when no overlay matches updates base directly.
        val foldedGuest = FleetProfile.fold(doc, guestId, ProfilePatch(theme = HomeTheme.FILAMENT))
        assertEquals(HomeTheme.FILAMENT, foldedGuest.base.appearance.theme)

        // changedKeys reports every differing key and none when equal.
        assertEquals(emptySet(), FleetProfile.changedKeys(base, base))
        val effectiveOffice = FleetProfile.resolve(foldedOffice, officeId)
        assertEquals(ProfileKey.entries.toSet(), FleetProfile.changedKeys(base, effectiveOffice))

        // prune drops entries matching remoteEffective and keeps differing ones.
        val fullPatch = ProfilePatch(
            sections = effectiveOffice.sections,
            startFocus = FieldPatch.Set(effectiveOffice.startFocus!!),
            hidden = effectiveOffice.hidden,
            shown = effectiveOffice.shown,
            items = mapOf(
                hdmi1 to ItemPatch(label = FieldPatch.Set("Office1")),
                hdmi2 to ItemPatch(label = FieldPatch.Set("Different")),
            ),
            theme = effectiveOffice.appearance.theme,
            colorMode = effectiveOffice.appearance.colorMode,
            layout = effectiveOffice.appearance.layout,
            railPosition = effectiveOffice.appearance.railPosition,
            panelPlacement = effectiveOffice.appearance.panelPlacement,
            font = effectiveOffice.appearance.font,
            tileRadius = effectiveOffice.appearance.tiles.radius,
            tileShadow = effectiveOffice.appearance.tiles.shadow,
            tileLabels = effectiveOffice.appearance.tiles.showLabels,
            panels = effectiveOffice.panels,
            screenRest = ScreenRestPatch.fromConfig(effectiveOffice.screenRest),
            schedule = effectiveOffice.schedule,
            newApps = effectiveOffice.newApps,
        )
        assertEquals(
            ProfilePatch(items = mapOf(hdmi2 to ItemPatch(label = FieldPatch.Set("Different")))),
            FleetProfile.prune(fullPatch, effectiveOffice),
        )
        assertEquals(
            ProfilePatch.EMPTY,
            FleetProfile.prune(fullPatch.copy(items = mapOf(hdmi1 to ItemPatch(label = FieldPatch.Set("Office1")))), effectiveOffice),
        )
        assertEquals(ProfilePatch.EMPTY, FleetProfile.prune(ProfilePatch.EMPTY, effectiveOffice))
        assertEquals(
            fullPatch.copy(screenRest = ScreenRestPatch(idleMinutes = 10, showPanels = false)),
            FleetProfile.prune(fullPatch, base),
        )

        // Prune startFocus Clear and flat order vs sections.
        assertEquals(ProfilePatch.EMPTY, FleetProfile.prune(ProfilePatch(startFocus = FieldPatch.Clear), HomeProfile()))
        assertEquals(
            ProfilePatch(startFocus = FieldPatch.Clear),
            FleetProfile.prune(ProfilePatch(startFocus = FieldPatch.Clear), HomeProfile(startFocus = appA)),
        )
        assertEquals(ProfilePatch.EMPTY, FleetProfile.prune(ProfilePatch(order = listOf(appA)), HomeProfile(order = listOf(appA))))
        assertEquals(ProfilePatch(order = listOf(appB)), FleetProfile.prune(ProfilePatch(order = listOf(appB)), HomeProfile(order = listOf(appA))))
        assertEquals(
            ProfilePatch(order = emptyList()),
            FleetProfile.prune(ProfilePatch(order = emptyList()), HomeProfile(sections = listOf(watchSection))),
        )
        assertFalse(FleetDocument(meta = ProfileMeta()).hasFleetFields)
        assertTrue(FleetDocument(devices = listOf(officeOverlay)).hasFleetFields)
    }

    @Test fun profileImportProposeDocumentHandlesPlainAndFleetDocuments() {
        val plainImport = ProfileImport(order = listOf(appA), appearance = HomeAppearance(HomeTheme.HEARTH))
        assertFalse(plainImport.hasFleetFields)
        assertEquals(
            FleetDocument(base = plainImport.propose(HomeProfile(order = listOf(appB)), listOf(appA, appB))),
            plainImport.proposeDocument(HomeProfile(order = listOf(appB)), listOf(appA, appB)),
        )

        val emptyMetaImport = ProfileImport(order = listOf(appA), meta = ProfileMeta())
        assertFalse(emptyMetaImport.hasFleetFields)
        assertNull(emptyMetaImport.toFleetDocument().meta)

        val schemaOnlyImport = ProfileImport(
            order = listOf(appA),
            schemaUrl = "https://example.com/s.json",
        )
        assertTrue(schemaOnlyImport.hasFleetFields)
        assertEquals(listOf(appA), schemaOnlyImport.proposeDocument(HomeProfile(order = listOf(appB)), listOf(appA, appB)).base.order)

        val metaImport = ProfileImport(order = listOf(appA), meta = ProfileMeta(name = "home"))
        assertTrue(metaImport.hasFleetFields)
        assertEquals(ProfileMeta(name = "home"), metaImport.toFleetDocument().meta)

        val fleetImport = ProfileImport(
            order = listOf(appA),
            appearance = HomeAppearance(HomeTheme.GLADE),
            devices = listOf(DeviceOverlay("office", DeviceMatch(tvName = "office"), ProfilePatch(theme = HomeTheme.HEARTH))),
        )
        assertTrue(fleetImport.hasFleetFields)
        val proposedFleet = fleetImport.proposeDocument(HomeProfile(order = listOf(appB)), listOf(appA, appB))
        assertEquals(listOf(appA), proposedFleet.base.order)
        assertEquals(1, proposedFleet.devices.size)
    }

    @Test fun tvNameChoicesReviewHeaderAndStatusLineCoverAllFleetStates() {
        val office = DeviceOverlay("office", DeviceMatch(tvName = "office", deviceCodename = "lushan"), ProfilePatch(theme = HomeTheme.HEARTH))
        val jamie = DeviceOverlay("jamie", DeviceMatch(deviceCodename = "keoneae"), ProfilePatch(theme = HomeTheme.GLADE))
        val bedroom = DeviceOverlay("bedroom", DeviceMatch(tvName = "bedroom"), ProfilePatch(theme = HomeTheme.FILAMENT))
        val dupOffice = DeviceOverlay("office-alt", DeviceMatch(tvName = "office"), ProfilePatch(layout = HomeLayout.LIST))

        val doc1 = FleetDocument(
            meta = ProfileMeta(name = "fernandez-household", revision = "2026-12-19.1"),
            devices = listOf(office, jamie),
        )
        val doc2 = FleetDocument(
            meta = ProfileMeta(name = "fernandez-household", revision = "2026-12-19.2"),
            devices = listOf(dupOffice, bedroom),
        )
        assertEquals(listOf("office", "bedroom"), FleetProfile.tvNameChoices(null, doc1, doc2))

        val plainDoc = FleetDocument()
        val officeId = DeviceIdentity("office", "lushan")
        val unmatchedId = DeviceIdentity("guest", "sabrina")

        assertEquals(emptyList(), FleetProfile.reviewHeader(plainDoc, plainDoc, officeId))
        assertNull(FleetProfile.statusLine(plainDoc, officeId))

        assertEquals(
            listOf(
                "Profile: fernandez-household, revision 2026-12-19.1 -> 2026-12-19.2",
                "This TV: office (matched by name and codename)",
                "Other TVs in this file: jamie",
                "Saved to: office overlay",
            ),
            FleetProfile.reviewHeader(doc1, doc1.copy(meta = doc2.meta), officeId),
        )
        assertEquals(
            listOf(
                "Profile: fernandez-household, revision 2026-12-19.1",
                "This TV: base profile",
                "Other TVs in this file: office, jamie",
                "Saved to: profile",
            ),
            FleetProfile.reviewHeader(doc1, doc1, unmatchedId),
        )
        val singleOverlay = FleetDocument(meta = ProfileMeta(name = "solo"), devices = listOf(office))
        assertEquals(
            listOf("Profile: solo", "This TV: office (matched by name and codename)", "Saved to: office overlay"),
            FleetProfile.reviewHeader(plainDoc, singleOverlay, officeId),
        )
        val schemaOnly = FleetDocument(schemaUrl = "https://example.com/s.json")
        assertEquals(
            listOf("Profile: revision 2026-12-19.1 -> none", "Saved to: profile"),
            FleetProfile.reviewHeader(doc1, schemaOnly, officeId),
        )
        assertEquals(listOf("Saved to: profile"), FleetProfile.reviewHeader(plainDoc, schemaOnly, officeId))

        assertEquals(
            "Profile: fernandez-household (2026-12-19.1) · This TV: office (matched by name and codename) · Saved to: office overlay",
            FleetProfile.statusLine(doc1, officeId),
        )
        assertEquals(
            "Profile: fernandez-household (2026-12-19.1) · This TV: base profile · Saved to: profile",
            FleetProfile.statusLine(doc1, unmatchedId),
        )
        assertEquals(
            "Profile: solo · This TV: office (matched by name and codename) · Saved to: office overlay",
            FleetProfile.statusLine(singleOverlay, officeId),
        )
        assertEquals(
            "Revision: r1 · Saved to: profile",
            FleetProfile.statusLine(FleetDocument(meta = ProfileMeta(revision = "r1")), officeId),
        )
        assertEquals("Saved to: profile", FleetProfile.statusLine(schemaOnly, officeId))
    }
}
