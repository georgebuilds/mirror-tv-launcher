package com.georgebuilds.tvhome.pilot

import com.georgebuilds.tvhome.core.FleetProfile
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
            if (file.name == "v1-max-overlays.json") {
                assertEquals(FleetProfile.MAX_OVERLAYS, doc.devices.size)
            }
        }
    }

    @Test fun nineOverlayInvalidFixtureIsRejectedByStoredDocumentReader() {
        val nineFile = File(File(fixturesRoot(), "invalid"), "devices-nine-overlays.json")
        assertTrue("Expected ${nineFile.path} to exist", nineFile.isFile)
        val raw = JSONObject(nineFile.readText(Charsets.UTF_8))
        val err = runCatching { LayoutProfile.readStoredDocument(raw) }.exceptionOrNull()
        assertTrue("Expected 9-overlay fixture to fail FleetDocument validation", err is IllegalArgumentException)
    }
}
