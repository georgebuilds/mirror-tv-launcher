package com.georgebuilds.tvhome.pilot

import com.georgebuilds.tvhome.core.FleetProfile
import com.georgebuilds.tvhome.core.ScheduleDay
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SchemaCorpusStoredRoundTripTest {
    private fun fixturesRoot(): File {
        val fromAppModule = File("../docs/knowledge/schema/fixtures")
        if (fromAppModule.isDirectory) return fromAppModule
        val fromRepoRoot = File("docs/knowledge/schema/fixtures")
        if (fromRepoRoot.isDirectory) return fromRepoRoot
        error("Could not locate docs/knowledge/schema/fixtures from ${File(".").absolutePath}")
    }

    @Test fun allValidSchemaFixturesRoundTripThroughStoredDocumentAndMaxOverlaysIsEight() {
        val validDir = File(fixturesRoot(), "valid")
        val files = validDir.listFiles { file -> file.isFile && file.name.endsWith(".json") }
            ?.sortedBy { it.name }
            .orEmpty()
        assertTrue("Expected valid fixtures in $validDir", files.size >= 6)

        for (file in files) {
            val raw = JSONObject(file.readText(Charsets.UTF_8))
            val doc = LayoutProfile.readStoredDocument(raw)
            val reencoded = LayoutProfile.document(doc)
            val reparsed = LayoutProfile.readStoredDocument(reencoded)
            assertEquals("Round-trip mismatch for ${file.name}", doc, reparsed)
            val exportObject = JSONObject(LayoutProfile.encode(doc).decodeToString())
            assertEquals("Export round-trip mismatch for ${file.name}", doc, LayoutProfile.readStoredDocument(exportObject))
            if (file.name == "v1-max-overlays.json") {
                assertEquals(FleetProfile.MAX_OVERLAYS, doc.devices.size)
            }
        }
    }

    @Test fun compatibleStoredDocumentAndOverrideSurviveCanonicalWriting() {
        val stored = JSONObject(
            """
                {
                  "appearance": {"theme": "", "tiles": {"radius": ""}},
                  "items": {"pkg:com.test": {"thumbnail": {"source": "assets/test.webp", "fit": "old-fit"}}},
                  "schedule": [{"id": "night", "days": [], "from": "22:00", "to": "07:00", "set": {"theme": "hearth"}}]
                }
            """.trimIndent(),
        )
        val override = JSONObject(
            """
                {
                  "home": {"order": [], "startFocus": null, "header": {"title": null, "showSubtitle": false}},
                  "items": {"pkg:com.test": null},
                  "appearance": {"font": null, "tiles": {"radius": null, "shadow": null}},
                  "schedule": []
                }
            """.trimIndent(),
        )
        val document = LayoutProfile.readStoredDocument(stored)
        val patch = LayoutProfile.readStoredPatch(override)
        val rewritten = LayoutProfile.document(document)
        assertEquals(1, rewritten.getInt("version"))
        assertEquals("lumen", rewritten.getJSONObject("appearance").getString("theme"))
        assertEquals("assets/test.webp", rewritten.getJSONObject("items").getJSONObject("pkg:com.test").get("thumbnail"))
        assertEquals(ScheduleDay.ALL, document.base.schedule.single().days)
        assertEquals(document, LayoutProfile.readStoredDocument(JSONObject(rewritten.toString())))

        val rewrittenPatch = LayoutProfile.patchDocument(patch)
        assertTrue(rewrittenPatch.getJSONObject("home").has("startFocus"))
        assertTrue(rewrittenPatch.getJSONObject("appearance").has("font"))
        assertTrue(rewrittenPatch.getJSONObject("items").has("pkg:com.test"))
        assertEquals(patch, LayoutProfile.readStoredPatch(JSONObject(rewrittenPatch.toString())))
    }

    @Test fun nineOverlayInvalidFixtureIsRejectedByStoredDocumentReader() {
        val nineFile = File(File(fixturesRoot(), "invalid"), "devices-nine-overlays.json")
        assertTrue("Expected ${nineFile.path} to exist", nineFile.isFile)
        val raw = JSONObject(nineFile.readText(Charsets.UTF_8))
        val err = runCatching { LayoutProfile.readStoredDocument(raw) }.exceptionOrNull()
        assertTrue("Expected 9-overlay fixture to fail FleetDocument validation", err is IllegalArgumentException)
    }
}
