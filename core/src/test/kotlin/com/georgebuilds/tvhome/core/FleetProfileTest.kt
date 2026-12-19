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

    @Test fun validationRulesCoverIdsCodenamesMetaSchemaAndCredentials() {
        // Device IDs follow panel ID regex.
        for (valid in listOf("a", "office", "living-room-2", "a" + "b".repeat(31))) {
            assertTrue(FleetProfile.isValidDeviceId(valid), valid)
        }
        for (invalid in listOf("", "Office", "1tv", "-office", "office_tv", "a" + "b".repeat(32))) {
            assertFalse(FleetProfile.isValidDeviceId(invalid), invalid)
        }

        // Device codenames allow mixed case, digits, underscores, dots, hyphens, up to 64 chars.
        for (valid in listOf("lushan", "keoneae", "BRAVIA_ATV3", "emulator64_x86_64", "a".repeat(64))) {
            assertTrue(FleetProfile.isValidDeviceCodename(valid), valid)
        }
        for (invalid in listOf("", "   ", " lushan", "lushan ", "a".repeat(65), "bad\u0007name", "bad\u200Bname")) {
            assertFalse(FleetProfile.isValidDeviceCodename(invalid), invalid)
        }

        // Meta text & source rules.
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

        // Schema URLs require https://, <= 256 chars, plain unicode, no whitespace, no userinfo, valid host.
        assertTrue(FleetProfile.isValidSchemaUrl("https://georgebuilds.github.io/mirror-tv-launcher/schema/mirror-profile.v4.json"))
        assertFalse(FleetProfile.isValidSchemaUrl("http://georgebuilds.github.io/schema.json"))
        assertFalse(FleetProfile.isValidSchemaUrl("https://example.com/" + "a".repeat(250)))
        assertFalse(FleetProfile.isValidSchemaUrl("https://example.com/\u0007bad"))
        assertFalse(FleetProfile.isValidSchemaUrl("https://example.com/has space.json"))
        assertFalse(FleetProfile.isValidSchemaUrl("https://user@example.com/schema.json"))
        assertFalse(FleetProfile.isValidSchemaUrl("https://example.com/[invalid]"))
        assertFalse(FleetProfile.isValidSchemaUrl("https:///no-host.json"))

        // Credential keys rejected case-insensitively.
        for (cred in listOf(
            "token", "Token", "TOKEN", "pat", "PAT", "secret", "Secret",
            "password", "PASSWORD", "apikey", "apiKey", "api_key", "API_KEY",
            "authorization", "Authorization", "bearer", "BEARER",
        )) {
            assertTrue(FleetProfile.isCredentialKey(cred), cred)
        }
        for (ok in listOf("theme", "meta", "devices", "source", "revision", "labels", "tokens")) {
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
        val duplicate = listOf(
            DeviceOverlay("office", DeviceMatch(tvName = "office"), ProfilePatch.EMPTY),
            DeviceOverlay("office", DeviceMatch(deviceCodename = "lushan"), ProfilePatch.EMPTY),
        )
        assertFailsWith<IllegalArgumentException> { FleetDocument(devices = duplicate) }

        val nine = (1..9).map { i ->
            DeviceOverlay("tv-$i", DeviceMatch(tvName = "tv-$i"), ProfilePatch.EMPTY)
        }
        assertFailsWith<IllegalArgumentException> { FleetDocument(devices = nine) }

        val eight = nine.take(8)
        assertEquals(8, FleetDocument(devices = eight).devices.size)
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

        // Same tvName but different codename skips ANDed first overlay, matches second.
        val otherOffice = DeviceIdentity("office", "sabrina")
        assertEquals(officeNameOnly, FleetProfile.match(doc, otherOffice))
        assertEquals(MatchBasis.NAME, FleetProfile.matchBasis(officeNameOnly.match))
        assertEquals("name", MatchBasis.NAME.label)
        assertEquals(HomeTheme.GLADE, FleetProfile.resolve(doc, otherOffice).appearance.theme)

        // Unset tvName matches codename-only overlay.
        val rca = DeviceIdentity(null, "keoneae")
        assertEquals(rcaCodename, FleetProfile.match(doc, rca))
        assertEquals(MatchBasis.CODENAME, FleetProfile.matchBasis(rcaCodename.match))
        assertEquals("codename", MatchBasis.CODENAME.label)
        assertEquals(HomeTheme.FILAMENT, FleetProfile.resolve(doc, rca).appearance.theme)

        // Wrong tvName and wrong codename falls back to base.
        val unknown = DeviceIdentity("guest", "sabrina")
        assertNull(FleetProfile.match(doc, unknown))
        assertEquals(doc.base, FleetProfile.resolve(doc, unknown))
    }

    @Test fun applyReplacesWholesaleExceptLabelsMergeByKey() {
        val base = HomeProfile(
            order = listOf(appA, appB),
            appearance = HomeAppearance(
                theme = HomeTheme.LUMEN,
                colorMode = HomeColorMode.DARK,
                layout = HomeLayout.GRID,
                railPosition = RailPosition.LEFT,
                panelPlacement = PanelPlacement.TOP,
            ),
            panels = listOf(panelA),
            hidden = setOf(appB),
            shown = emptySet(),
            labels = mapOf(hdmi1 to "Console", hdmi2 to "Switch"),
            ambient = AmbientConfig(idleMinutes = 5),
            newApps = NewAppsPolicy(),
        )

        assertTrue(ProfilePatch.EMPTY.isEmpty)
        assertEquals(emptySet(), ProfilePatch.EMPTY.keys)
        assertEquals(emptySet(), ProfilePatch.EMPTY.allTargetKeys)
        assertEquals(base, FleetProfile.apply(base, ProfilePatch.EMPTY))

        val fullPatch = ProfilePatch(
            order = listOf(pkgNetflix, appA),
            hidden = setOf(appA),
            shown = setOf(appB),
            labels = mapOf(hdmi1 to "PS5", appA to "Alpha"),
            theme = HomeTheme.HEARTH,
            colorMode = HomeColorMode.LIGHT,
            layout = HomeLayout.LIST,
            railPosition = RailPosition.RIGHT,
            panelPlacement = PanelPlacement.RAIL,
            panels = listOf(panelB),
            ambient = AmbientConfig(idleMinutes = 15, showClock = true, showPanels = false),
            newApps = NewAppsPolicy(tv = NewAppVisibility.HIDE, standard = NewAppVisibility.SHOW, position = NewAppPosition.START),
        )
        assertFalse(fullPatch.isEmpty)
        assertEquals(ProfileKey.entries.toSet(), fullPatch.keys)
        assertEquals(setOf(pkgNetflix, appA, appB, hdmi1), fullPatch.allTargetKeys)

        val applied = FleetProfile.apply(base, fullPatch)
        assertEquals(listOf(pkgNetflix, appA), applied.order)
        assertEquals(setOf(appA), applied.hidden)
        assertEquals(setOf(appB), applied.shown)
        // Labels merged by key: hdmi1 replaced, hdmi2 preserved from base, appA added.
        assertEquals(mapOf(hdmi1 to "PS5", hdmi2 to "Switch", appA to "Alpha"), applied.labels)
        assertEquals(HomeTheme.HEARTH, applied.appearance.theme)
        assertEquals(HomeColorMode.LIGHT, applied.appearance.colorMode)
        assertEquals(HomeLayout.LIST, applied.appearance.layout)
        assertEquals(RailPosition.RIGHT, applied.appearance.railPosition)
        assertEquals(PanelPlacement.RAIL, applied.appearance.panelPlacement)
        assertEquals(listOf(panelB), applied.panels)
        assertEquals(AmbientConfig(idleMinutes = 15, showClock = true, showPanels = false), applied.ambient)
        assertEquals(NewAppsPolicy(NewAppVisibility.HIDE, NewAppVisibility.SHOW, NewAppPosition.START), applied.newApps)
    }

    @Test fun mergeFoldPruneAndChangedKeysCoverAllTwelveKeys() {
        val base = HomeProfile(
            order = listOf(appA),
            appearance = HomeAppearance(HomeTheme.LUMEN, HomeColorMode.DARK, HomeLayout.GRID, RailPosition.LEFT, PanelPlacement.TOP),
            panels = listOf(panelA),
            hidden = setOf(appB),
            shown = emptySet(),
            labels = mapOf(hdmi1 to "Base1", hdmi2 to "Base2"),
            ambient = AmbientConfig.DEFAULT,
            newApps = NewAppsPolicy(),
        )
        val officeOverlay = DeviceOverlay(
            id = "office",
            match = DeviceMatch(tvName = "office"),
            set = ProfilePatch(
                layout = HomeLayout.LIST,
                labels = mapOf(hdmi1 to "Office1"),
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

        // Empty override is a no-op.
        assertEquals(doc, FleetProfile.fold(doc, officeId, ProfilePatch.EMPTY))

        // Folding into a matched overlay creates missing keys in that overlay's set and merges labels,
        // without mutating base or other overlays.
        val override = ProfilePatch(
            order = listOf(appB, appA),
            hidden = emptySet(),
            shown = setOf(appB),
            labels = mapOf(hdmi2 to "Couch2"),
            theme = HomeTheme.HEARTH,
            colorMode = HomeColorMode.LIGHT,
            railPosition = RailPosition.RIGHT,
            panelPlacement = PanelPlacement.RAIL,
            panels = listOf(panelB),
            ambient = AmbientConfig(idleMinutes = 10),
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
            mapOf(hdmi1 to "Office1", hdmi2 to "Couch2"),
            foldedOffice.devices[0].set.labels,
        )

        // Folding with null base labels and non-null delta labels, and vice versa.
        val mergedNullBase = FleetProfile.merge(ProfilePatch(theme = HomeTheme.GLADE), ProfilePatch(labels = mapOf(hdmi1 to "A")))
        assertEquals(mapOf(hdmi1 to "A"), mergedNullBase.labels)
        assertEquals(HomeTheme.GLADE, mergedNullBase.theme)
        val mergedNullDelta = FleetProfile.merge(ProfilePatch(labels = mapOf(hdmi1 to "A")), ProfilePatch(layout = HomeLayout.LIST))
        assertEquals(mapOf(hdmi1 to "A"), mergedNullDelta.labels)
        assertEquals(HomeLayout.LIST, mergedNullDelta.layout)
        val mergedOverrideAll = FleetProfile.merge(
            ProfilePatch(
                order = listOf(appA),
                hidden = setOf(appA),
                shown = setOf(appB),
                labels = mapOf(hdmi1 to "Old"),
                theme = HomeTheme.LUMEN,
                colorMode = HomeColorMode.DARK,
                layout = HomeLayout.GRID,
                railPosition = RailPosition.LEFT,
                panelPlacement = PanelPlacement.TOP,
                panels = listOf(panelA),
                ambient = AmbientConfig.DEFAULT,
                newApps = NewAppsPolicy(),
            ),
            override.copy(layout = HomeLayout.LIST),
        )
        assertEquals(HomeLayout.LIST, mergedOverrideAll.layout)
        assertEquals(mapOf(hdmi1 to "Old", hdmi2 to "Couch2"), mergedOverrideAll.labels)

        // Folding when no overlay matches updates base directly.
        val foldedGuest = FleetProfile.fold(doc, guestId, ProfilePatch(theme = HomeTheme.FILAMENT))
        assertEquals(HomeTheme.FILAMENT, foldedGuest.base.appearance.theme)
        assertEquals(doc.devices, foldedGuest.devices)

        // changedKeys reports every differing key and none when equal.
        assertEquals(emptySet(), FleetProfile.changedKeys(base, base))
        val effectiveOffice = FleetProfile.resolve(foldedOffice, officeId)
        assertEquals(ProfileKey.entries.toSet(), FleetProfile.changedKeys(base, effectiveOffice))

        // prune drops entries matching remoteEffective (per-key for labels) and keeps differing ones.
        val fullPatch = ProfilePatch(
            order = effectiveOffice.order,
            hidden = effectiveOffice.hidden,
            shown = effectiveOffice.shown,
            labels = mapOf(hdmi1 to "Office1", hdmi2 to "Different"),
            theme = effectiveOffice.appearance.theme,
            colorMode = effectiveOffice.appearance.colorMode,
            layout = effectiveOffice.appearance.layout,
            railPosition = effectiveOffice.appearance.railPosition,
            panelPlacement = effectiveOffice.appearance.panelPlacement,
            panels = effectiveOffice.panels,
            ambient = effectiveOffice.ambient,
            newApps = effectiveOffice.newApps,
        )
        val prunedPartial = FleetProfile.prune(fullPatch, effectiveOffice)
        assertEquals(ProfilePatch(labels = mapOf(hdmi2 to "Different")), prunedPartial)
        assertEquals(ProfilePatch.EMPTY, FleetProfile.prune(fullPatch.copy(labels = mapOf(hdmi1 to "Office1")), effectiveOffice))
        assertEquals(ProfilePatch.EMPTY, FleetProfile.prune(ProfilePatch.EMPTY, effectiveOffice))
        // Keep every non-matching field in prune.
        assertEquals(fullPatch, FleetProfile.prune(fullPatch, base))
    }

    @Test fun lowestVersionAndProfileImportPreserveV3RoundTripAndDetectV4() {
        val v3Base = HomeProfile(order = listOf(appA, hdmi1))
        assertEquals(3, ProfileVersion.lowest(FleetDocument(base = v3Base)))
        assertEquals(3, ProfileVersion.lowest(FleetDocument(meta = ProfileMeta(), base = v3Base)))
        assertEquals(4, ProfileVersion.lowest(FleetDocument(schemaUrl = "https://example.com/s.json", base = v3Base)))
        assertEquals(4, ProfileVersion.lowest(FleetDocument(meta = ProfileMeta(name = "home"), base = v3Base)))
        assertEquals(
            4,
            ProfileVersion.lowest(
                FleetDocument(
                    base = v3Base,
                    devices = listOf(DeviceOverlay("office", DeviceMatch(tvName = "office"), ProfilePatch.EMPTY)),
                ),
            ),
        )
        assertEquals(4, ProfileVersion.lowest(FleetDocument(base = HomeProfile(order = listOf(pkgNetflix)))))
        assertEquals(4, ProfileVersion.lowest(FleetDocument(base = HomeProfile(newApps = NewAppsPolicy(tv = NewAppVisibility.HIDE)))))

        // ProfileImport.proposeDocument keeps plain v1-v3 mergeOrder behavior and keeps fleet docs lossless.
        val plainImport = ProfileImport(order = listOf(appA), appearance = HomeAppearance(HomeTheme.HEARTH))
        assertFalse(plainImport.hasFleetFields)
        assertEquals(
            FleetDocument(base = plainImport.propose(HomeProfile(order = listOf(appB)), listOf(appA, appB))),
            plainImport.proposeDocument(HomeProfile(order = listOf(appB)), listOf(appA, appB)),
        )

        val v1Import = ProfileImport(order = listOf(appA), appearance = null)
        assertEquals(HomeAppearance(), v1Import.toFleetDocument().base.appearance)

        val emptyMetaImport = ProfileImport(order = listOf(appA), appearance = HomeAppearance(), meta = ProfileMeta())
        assertFalse(emptyMetaImport.hasFleetFields)
        assertNull(emptyMetaImport.toFleetDocument().meta)

        val schemaOnlyImport = ProfileImport(
            order = listOf(appA),
            appearance = HomeAppearance(),
            schemaUrl = "https://example.com/s.json",
        )
        assertTrue(schemaOnlyImport.hasFleetFields)
        assertEquals(listOf(appA), schemaOnlyImport.proposeDocument(HomeProfile(order = listOf(appB)), listOf(appA, appB)).base.order)

        val metaImport = ProfileImport(
            order = listOf(appA),
            appearance = HomeAppearance(),
            meta = ProfileMeta(name = "home"),
        )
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
            meta = ProfileMeta(name = "fernandez-household", revision = "2026-12-18.1"),
            devices = listOf(office, jamie),
        )
        val doc2 = FleetDocument(
            meta = ProfileMeta(name = "fernandez-household", revision = "2026-12-18.2"),
            devices = listOf(dupOffice, bedroom),
        )
        assertEquals(listOf("office", "bedroom"), FleetProfile.tvNameChoices(null, doc1, doc2))

        val plainDoc = FleetDocument()
        val officeId = DeviceIdentity("office", "lushan")
        val unmatchedId = DeviceIdentity("guest", "sabrina")

        // Plain non-fleet document produces empty review header and null status line.
        assertEquals(emptyList(), FleetProfile.reviewHeader(plainDoc, plainDoc, officeId))
        assertNull(FleetProfile.statusLine(plainDoc, officeId))

        // Full fleet update: name + rev before -> after + matched + other TVs + saved to overlay.
        assertEquals(
            listOf(
                "Profile: fernandez-household, revision 2026-12-18.1 -> 2026-12-18.2",
                "This TV: office (matched by name and codename)",
                "Other TVs in this file: jamie",
                "Saved to: office overlay",
            ),
            FleetProfile.reviewHeader(doc1, doc1.copy(meta = doc2.meta), officeId),
        )

        // Same revision, unmatched TV, all overlays listed as others, saved to profile.
        assertEquals(
            listOf(
                "Profile: fernandez-household, revision 2026-12-18.1",
                "This TV: base profile",
                "Other TVs in this file: office, jamie",
                "Saved to: profile",
            ),
            FleetProfile.reviewHeader(doc1, doc1, unmatchedId),
        )

        // Name only (no revisions), single matched overlay (no other TVs).
        val singleOverlay = FleetDocument(
            meta = ProfileMeta(name = "solo"),
            devices = listOf(office),
        )
        assertEquals(
            listOf(
                "Profile: solo",
                "This TV: office (matched by name and codename)",
                "Saved to: office overlay",
            ),
            FleetProfile.reviewHeader(plainDoc, singleOverlay, officeId),
        )

        // Revision dropped (beforeRev != null, afterRev == null) with no name.
        val schemaOnly = FleetDocument(schemaUrl = "https://example.com/s.json")
        assertEquals(
            listOf("Profile: revision 2026-12-18.1 -> none", "Saved to: profile"),
            FleetProfile.reviewHeader(doc1, schemaOnly, officeId),
        )

        // No name, no revisions, schema only.
        assertEquals(
            listOf("Saved to: profile"),
            FleetProfile.reviewHeader(plainDoc, schemaOnly, officeId),
        )

        // Status lines across meta combinations and matched/unmatched devices.
        assertEquals(
            "Profile: fernandez-household (2026-12-18.1) · This TV: office (matched by name and codename) · Saved to: office overlay",
            FleetProfile.statusLine(doc1, officeId),
        )
        assertEquals(
            "Profile: fernandez-household (2026-12-18.1) · This TV: base profile · Saved to: profile",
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
        assertEquals(
            "Saved to: profile",
            FleetProfile.statusLine(schemaOnly, officeId),
        )
    }
}
