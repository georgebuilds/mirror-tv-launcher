package com.georgebuilds.tvhome.pilot

import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies that Mirror's runtime parser ([LayoutProfile.read]) agrees 100% with the published
 * Draft 2020-12 JSON Schema (`docs/knowledge/schema/mirror-profile.v4.json`) across every
 * fixture in the shared `valid/` and `invalid/` corpus, and covers parser-only checks documented
 * in the schema's `$comment` notes.
 */
class SchemaCorpusParityTest {
    private val testAssets get() = InstrumentationRegistry.getInstrumentation().context.assets

    private fun listJsonFixtures(dir: String): List<String> =
        (testAssets.list(dir) ?: emptyArray())
            .filter { it.endsWith(".json") }
            .sorted()

    private fun readAssetBytes(path: String): ByteArray =
        testAssets.open(path).use { it.readBytes() }

    @Test fun publishedSchemaAssetDeclaresDraft202012AndCanonicalId() {
        val raw = readAssetBytes("mirror-profile.v4.json").toString(Charsets.UTF_8)
        val schema = JSONObject(raw)
        assertEquals("https://json-schema.org/draft/2020-12/schema", schema.getString("\$schema"))
        assertEquals(
            "https://georgebuilds.github.io/mirror-tv-launcher/schema/mirror-profile.v4.json",
            schema.getString("\$id"),
        )
        assertTrue(schema.optString("\$comment").isNotBlank())
    }

    @Test fun validSchemaCorpusFixturesAreAcceptedByLayoutProfileRead() {
        val validNames = listJsonFixtures("fixtures/valid")
        assertTrue("Expected valid schema fixtures in androidTest assets", validNames.isNotEmpty())

        val validPaths = validNames.map { "fixtures/valid/$it" } + "mirror-v3.json"
        for (path in validPaths) {
            val bytes = readAssetBytes(path)
            val imported = LayoutProfile.read(bytes.inputStream())
            val document = imported.toFleetDocument()
            val reencoded = LayoutProfile.encode(document)
            val reparsed = LayoutProfile.read(reencoded.inputStream()).toFleetDocument()
            assertEquals("Round-trip mismatch for $path", document, reparsed)
        }
    }

    @Test fun invalidSchemaCorpusFixturesAreRejectedByLayoutProfileRead() {
        val invalidNames = listJsonFixtures("fixtures/invalid")
        assertTrue("Expected invalid schema fixtures in androidTest assets", invalidNames.isNotEmpty())

        for (name in invalidNames) {
            val path = "fixtures/invalid/$name"
            val bytes = readAssetBytes(path)
            val error = runCatching { LayoutProfile.read(bytes.inputStream()) }.exceptionOrNull()
            assertNotNull("Expected LayoutProfile.read to reject $path", error)
            assertTrue(
                "Expected IllegalArgumentException for $path, got ${error!!::class.java.name}: ${error.message}",
                error is IllegalArgumentException,
            )
            if (name.startsWith("credential-")) {
                assertEquals(
                    "Expected credential guard message for $path",
                    "Credential fields are not allowed in profile files.",
                    error.message,
                )
            }
        }
    }

    @Test fun parserOnlyInvariantsDocumentedInSchemaCommentAreEnforced() {
        val oversized = ("""{"version":4,"order":[],"meta":{"name":"""" + "a".repeat(512 * 1024) + """"}}""")
            .toByteArray(Charsets.UTF_8)
        val sizeError = runCatching { LayoutProfile.read(oversized.inputStream()) }.exceptionOrNull()
        assertTrue(sizeError is IllegalArgumentException)
        assertEquals("File exceeds 512 KiB.", sizeError?.message)

        val parserOnlyRejects = listOf(
            // Duplicate JSON object key
            """{"version":4,"version":4,"order":[]}""",
            // Invalid JSON escape caught by checkStrings
            """{"version":4,"order":[],"meta":{"name":"bad\escape"}}""",
            // Fractional integer tokens rejected by strict token checks
            """{"version":4.0,"order":[]}""",
            """{"version":4,"order":[],"ambient":{"idleMinutes":5.0}}""",
            """{"version":4,"order":[],"panels":[{"id":"a","title":"A","template":"chips","source":"http://10.0.0.1/c","refreshSeconds":30.0}]}""",
            // Cross-list hidden/shown exact overlap and pkg: package conflict
            """{"version":4,"order":[],"hidden":["com.example.a/com.example.a.Main"],"shown":["com.example.a/com.example.a.Main"]}""",
            """{"version":4,"order":[],"hidden":["pkg:com.example.a"],"shown":["com.example.a/com.example.a.Main"]}""",
            """{"version":4,"order":[],"devices":[{"id":"office","match":{"tvName":"office"},"set":{"hidden":["pkg:com.example.a"],"shown":["com.example.a/com.example.a.Main"]}}]}""",
            // Duplicate overlay IDs across devices[]
            """{"version":4,"order":[],"devices":[{"id":"office","match":{"tvName":"office"},"set":{}},{"id":"office","match":{"deviceCodename":"example-board"},"set":{}}]}""",
            // Duplicate panel IDs across panels[]
            """{"version":4,"order":[],"panels":[{"id":"feed","title":"One","template":"agenda","source":"http://10.0.0.1/a","refreshSeconds":60},{"id":"feed","title":"Two","template":"chips","source":"http://10.0.0.2/b","refreshSeconds":60}]}""",
            // Dot-dot path segment in panel source
            """{"version":4,"order":[],"panels":[{"id":"feed","title":"One","template":"agenda","source":"http://10.0.0.1/a/../b","refreshSeconds":60}]}""",
        )

        for (json in parserOnlyRejects) {
            val result = runCatching { LayoutProfile.read(json.byteInputStream()) }
            assertFalse("Expected parser-only rejection for: $json", result.isSuccess)
        }
    }
}
