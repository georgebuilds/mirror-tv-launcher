package com.georgebuilds.tvhome.pilot

import com.georgebuilds.tvhome.core.AmbientConfig
import com.georgebuilds.tvhome.core.HomeColorMode
import com.georgebuilds.tvhome.core.HomeLayout
import com.georgebuilds.tvhome.core.HomeTheme
import com.georgebuilds.tvhome.core.ItemConfig
import com.georgebuilds.tvhome.core.PanelPlacement
import com.georgebuilds.tvhome.core.RailPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
}
