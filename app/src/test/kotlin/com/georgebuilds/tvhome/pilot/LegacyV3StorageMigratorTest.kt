package com.georgebuilds.tvhome.pilot

import com.georgebuilds.tvhome.core.AmbientConfig
import com.georgebuilds.tvhome.core.HomeColorMode
import com.georgebuilds.tvhome.core.HomeLayout
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.HomeTheme
import com.georgebuilds.tvhome.core.ItemConfig
import com.georgebuilds.tvhome.core.PanelPlacement
import com.georgebuilds.tvhome.core.RailPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LegacyV3StorageMigratorTest {
    @Test fun migratesV3DocumentOverrideUndoLegacyThemesAndSchemaUrl() {
        val rawV3 = """
            {
              "active": {
                "document": {
                  "${"$"}schema": "https://georgebuilds.github.io/mirror-tv-launcher/schema/mirror-profile.v4.json",
                  "version": 4,
                  "meta": { "name": "household", "revision": "2026-12-18.1" },
                  "order": ["pkg:org.jellyfin.androidtv", "input:hdmi/1"],
                  "hidden": ["pkg:com.bloat.app"],
                  "shown": ["pkg:com.browser.app"],
                  "labels": { "input:hdmi/1": "Console" },
                  "newApps": { "tv": "hide", "standard": "hide", "position": "start" },
                  "theme": "warm-paper",
                  "layout": "list",
                  "railPosition": "right",
                  "panelPlacement": "rail",
                  "panels": [],
                  "ambient": { "idleMinutes": 10, "showClock": true, "showPanels": false },
                  "devices": [
                    {
                      "id": "office",
                      "match": { "tvName": "office" },
                      "set": {
                        "theme": "spruce-night",
                        "labels": { "input:hdmi/1": "Work PC" },
                        "ambient": { "idleMinutes": 5, "showClock": true, "showPanels": true }
                      }
                    }
                  ]
                },
                "override": {
                  "theme": "filament",
                  "labels": { "pkg:org.jellyfin.androidtv": "Media" }
                }
              },
              "undo": {
                "document": {
                  "version": 3,
                  "order": ["pkg:org.jellyfin.androidtv"],
                  "hidden": [],
                  "theme": "lumen",
                  "colorMode": "dark",
                  "layout": "grid",
                  "railPosition": "left",
                  "panels": []
                },
                "override": {},
                "restoreTvName": true,
                "tvName": "office"
              }
            }
        """.trimIndent()

        val migrated = LegacyV3StorageMigrator.migrateV3Root(rawV3)
        val activeSlot = migrated.getJSONObject("active")
        val docObj = activeSlot.getJSONObject("document")
        assertEquals(1, docObj.getInt("version"))
        assertEquals(
            "https://georgebuilds.github.io/mirror-tv-launcher/schema/mirror-profile.v1.json",
            docObj.getString("\$schema"),
        )
        assertFalse(docObj.has("ambient"))
        assertFalse(docObj.has("labels"))
        assertFalse(docObj.has("order"))

        // Round-trip through unified v1 storage readers to verify exact structural fidelity.
        val fleetDoc = LayoutProfile.readStoredDocument(docObj)
        assertEquals("household", fleetDoc.meta?.name)
        assertEquals(listOf("pkg:org.jellyfin.androidtv", "input:hdmi/1"), fleetDoc.base.order)
        assertEquals(setOf("pkg:com.bloat.app"), fleetDoc.base.hidden)
        assertEquals(setOf("pkg:com.browser.app"), fleetDoc.base.shown)
        assertEquals(mapOf("input:hdmi/1" to ItemConfig(label = "Console")), fleetDoc.base.items)
        // warm-paper maps to hearth + light when colorMode was omitted.
        assertEquals(HomeTheme.HEARTH, fleetDoc.base.appearance.theme)
        assertEquals(HomeColorMode.LIGHT, fleetDoc.base.appearance.colorMode)
        assertEquals(HomeLayout.LIST, fleetDoc.base.appearance.layout)
        assertEquals(RailPosition.RIGHT, fleetDoc.base.appearance.railPosition)
        assertEquals(PanelPlacement.RAIL, fleetDoc.base.appearance.panelPlacement)
        assertEquals(AmbientConfig(idleMinutes = 10, showClock = true, showPanels = false), fleetDoc.base.screenRest)
        assertEquals(1, fleetDoc.devices.size)
        val officeSet = fleetDoc.devices[0].set
        // spruce-night maps to glade + dark.
        assertEquals(HomeTheme.GLADE, officeSet.theme)
        assertEquals(HomeColorMode.DARK, officeSet.colorMode)
        assertEquals("Work PC", (officeSet.items?.get("input:hdmi/1")?.label as? com.georgebuilds.tvhome.core.FieldPatch.Set)?.value)
        assertEquals(5, officeSet.screenRest?.idleMinutes)

        val overridePatch = LayoutProfile.readStoredPatch(activeSlot.getJSONObject("override"))
        assertEquals(HomeTheme.FILAMENT, overridePatch.theme)
        assertEquals(
            "Media",
            (overridePatch.items?.get("pkg:org.jellyfin.androidtv")?.label as? com.georgebuilds.tvhome.core.FieldPatch.Set)?.value,
        )

        val undoObj = migrated.getJSONObject("undo")
        assertTrue(undoObj.getBoolean("restoreTvName"))
        assertEquals("office", undoObj.getString("tvName"))
        val undoDoc = LayoutProfile.readStoredDocument(undoObj.getJSONObject("document"))
        assertEquals(listOf("pkg:org.jellyfin.androidtv"), undoDoc.base.order)
    }

    @Test fun migratesV2RootIntoV4SlotStructure() {
        val rawV2 = """
            {
              "active": {
                "version": 3,
                "order": ["com.a/com.a.Main"],
                "hidden": ["com.b/com.b.Main"],
                "theme": "spruce-night",
                "layout": "grid",
                "railPosition": "left",
                "panels": []
              },
              "undo": {
                "version": 3,
                "order": [],
                "hidden": [],
                "theme": "lumen",
                "colorMode": "dark",
                "layout": "grid",
                "railPosition": "left",
                "panels": []
              }
            }
        """.trimIndent()

        val migrated = LegacyV3StorageMigrator.migrateV2Root(rawV2)
        val activeDoc = LayoutProfile.readStoredDocument(migrated.getJSONObject("active").getJSONObject("document"))
        assertEquals(HomeTheme.GLADE, activeDoc.base.appearance.theme)
        assertEquals(HomeColorMode.DARK, activeDoc.base.appearance.colorMode)
        assertEquals(listOf("com.a/com.a.Main"), activeDoc.base.order)
        assertNotNull(migrated.optJSONObject("undo"))
    }

    @Test fun sanitizesInvalidLegacyEnumsAndRecoversActiveWhenUndoIsCorrupt() {
        val rawV3 = """
            {
              "active": {
                "document": {
                  "version": 4,
                  "order": ["pkg:com.a", 123],
                  "theme": "bogus-theme",
                  "colorMode": "neon",
                  "layout": "carousel",
                  "railPosition": "bottom",
                  "panelPlacement": "floating",
                  "ambient": { "idleMinutes": 999, "showClock": "bad" }
                },
                "override": {
                  "theme": "bogus",
                  "colorMode": "invalid",
                  "layout": "invalid",
                  "railPosition": "invalid",
                  "panelPlacement": "invalid"
                }
              },
              "undo": {
                "document": "not-an-object"
              }
            }
        """.trimIndent()

        val store = linkedMapOf(
            LayoutStore.PROFILE_V3 to rawV3,
            LayoutStore.PROFILE_V2 to """{"active":{"order":["pkg:com.old"]}}""",
        )
        val snapshot = LayoutStore.readOrMigrate(
            readKey = store::get,
            commitV4 = { payload ->
                store[LayoutStore.PROFILE_V4] = payload
                true
            },
            removeLegacyKeys = {
                store.remove(LayoutStore.PROFILE_V3)
                store.remove(LayoutStore.PROFILE_V2)
                true
            },
        )
        assertEquals(listOf("pkg:com.a"), snapshot.active.document.base.order)
        assertEquals(HomeTheme.LUMEN, snapshot.active.document.base.appearance.theme)
        assertEquals(HomeColorMode.DARK, snapshot.active.document.base.appearance.colorMode)
        assertEquals(HomeLayout.GRID, snapshot.active.document.base.appearance.layout)
        assertEquals(RailPosition.LEFT, snapshot.active.document.base.appearance.railPosition)
        assertEquals(PanelPlacement.TOP, snapshot.active.document.base.appearance.panelPlacement)
        assertTrue(snapshot.active.override.isEmpty)
        assertNull(snapshot.undo)
        assertNotNull(store[LayoutStore.PROFILE_V4])
        assertFalse(LayoutStore.PROFILE_V3 in store)
        assertFalse(LayoutStore.PROFILE_V2 in store)
    }

    @Test fun handlesMalformedAndMissingLegacyPayloadsAndPreservesLegacyIfV4CommitFails() {
        // Malformed JSON and missing active fields fall back cleanly to default HomeProfile().
        for (corrupt in listOf("{not json", "[]", "{}", """{"active":{}}""", """{"active":{"document":"bad"}}""")) {
            val store = linkedMapOf(LayoutStore.PROFILE_V3 to corrupt)
            val snapshot = LayoutStore.readOrMigrate(
                readKey = store::get,
                commitV4 = { false },
                removeLegacyKeys = { false },
            )
            assertEquals(HomeProfile(), snapshot.active.document.base)
            assertNull(snapshot.undo)
        }

        // Corrupt v3 falls through to valid v2; if v4 commit fails, legacy keys are NOT removed.
        val store = linkedMapOf(
            LayoutStore.PROFILE_V3 to "{corrupt",
            LayoutStore.PROFILE_V2 to """{"active":{"order":["pkg:com.v2"],"theme":"hearth"}}""",
        )
        var removedCalled = false
        val snapshot = LayoutStore.readOrMigrate(
            readKey = store::get,
            commitV4 = { false },
            removeLegacyKeys = {
                removedCalled = true
                store.remove(LayoutStore.PROFILE_V3)
                store.remove(LayoutStore.PROFILE_V2)
                true
            },
        )
        assertEquals(listOf("pkg:com.v2"), snapshot.active.document.base.order)
        assertEquals(HomeTheme.HEARTH, snapshot.active.document.base.appearance.theme)
        assertFalse(removedCalled)
        assertTrue(LayoutStore.PROFILE_V3 in store)
        assertTrue(LayoutStore.PROFILE_V2 in store)
    }
}
