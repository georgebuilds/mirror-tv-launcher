package com.georgebuilds.tvhome.pilot

import android.os.Build
import android.util.MalformedJsonException
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies that Mirror's runtime parser ([LayoutProfile.read]) agrees 100% with the published
 * Draft 2020-12 JSON Schema (`docs/knowledge/schema/mirror-profile.v1.json`) across every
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

    @Test fun lexicalDiagnosticsRemainCompatibleWithTheAndroidReader() {
        val boolean = """{"version":1,"screenRest":{"showClock":falſe}}"""
        val failure = runCatching { LayoutProfile.read(boolean.byteInputStream()) }.exceptionOrNull()
        assertTrue(failure is MalformedJsonException)
        assertEquals("Use JsonReader.setLenient(true) to accept malformed JSON at line 1 column 45", failure?.message)

        val slash = runCatching { LayoutProfile.read("""{"version":/""".byteInputStream()) }.exceptionOrNull()
        when (Build.VERSION.SDK_INT) {
            26 -> {
                assertTrue(slash is ArrayIndexOutOfBoundsException)
                assertEquals("length=512; index=-1", slash?.message)
            }
            36 -> {
                assertTrue(slash is ArrayIndexOutOfBoundsException)
                assertEquals("length=1024; index=-1", slash?.message)
            }
            else -> {
                assertTrue(slash is MalformedJsonException)
                assertEquals("Unexpected slash at end of input at line 1 column 13", slash?.message)
            }
        }
    }

    @Test fun publishedSchemaAssetDeclaresDraft202012AndCanonicalId() {
        val raw = readAssetBytes("mirror-profile.v1.json").toString(Charsets.UTF_8)
        val schema = JSONObject(raw)
        assertEquals("https://json-schema.org/draft/2020-12/schema", schema.getString("\$schema"))
        assertEquals(
            "https://georgebuilds.github.io/mirror-tv-launcher/schema/mirror-profile.v1.json",
            schema.getString("\$id"),
        )
        assertTrue(schema.optString("\$comment").isNotBlank())
    }

    @Test fun validSchemaCorpusFixturesAreAcceptedByLayoutProfileRead() {
        val validNames = listJsonFixtures("fixtures/valid")
        assertTrue("Expected valid schema fixtures in androidTest assets", validNames.isNotEmpty())

        for (name in validNames) {
            val path = "fixtures/valid/$name"
            val bytes = readAssetBytes(path)
            val imported = LayoutProfile.read(bytes.inputStream())
            val document = imported.toFleetDocument()
            val reencoded = LayoutProfile.encode(document)
            assertEquals(
                "Platform JSON formatting differs for $path",
                LayoutProfile.document(document).toString(2) + "\n",
                reencoded.decodeToString(),
            )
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
        val oversized = ("""{"version":1,"meta":{"name":"""" + "a".repeat(512 * 1024) + """"}}""")
            .toByteArray(Charsets.UTF_8)
        val sizeError = runCatching { LayoutProfile.read(oversized.inputStream()) }.exceptionOrNull()
        assertTrue(sizeError is IllegalArgumentException)
        assertEquals("File exceeds 512 KiB.", sizeError?.message)

        val sixtyFiveThumbs = (1..65).joinToString(",") {
            """"pkg:com.example.a$it":{"thumbnail":"assets/a$it.webp"}"""
        }

        val parserOnlyRejects = listOf(
            // Duplicate JSON object key
            """{"version":1,"version":1}""",
            // Invalid JSON escape caught by checkStrings
            """{"version":1,"meta":{"name":"bad\escape"}}""",
            // Fractional integer tokens rejected by strict token checks
            """{"version":1.0}""",
            """{"version":1,"screenRest":{"idleMinutes":5.0}}""",
            """{"version":1,"panels":[{"id":"a","title":"A","template":"chips","source":"http://10.0.0.1/c","refreshSeconds":30.0}]}""",
            // Cross-list hidden/shown exact overlap and pkg: package conflict
            """{"version":1,"home":{"hidden":["com.example.a/com.example.a.Main"],"shown":["com.example.a/com.example.a.Main"]}}""",
            """{"version":1,"home":{"hidden":["pkg:com.example.a"],"shown":["com.example.a/com.example.a.Main"]}}""",
            """{"version":1,"devices":[{"id":"office","match":{"tvName":"office"},"set":{"home":{"hidden":["pkg:com.example.a"],"shown":["com.example.a/com.example.a.Main"]}}}]}""",
            // Duplicate overlay IDs across devices[]
            """{"version":1,"devices":[{"id":"office","match":{"tvName":"office"},"set":{}},{"id":"office","match":{"deviceCodename":"example-board"},"set":{}}]}""",
            // Duplicate panel IDs across panels[]
            """{"version":1,"panels":[{"id":"feed","title":"One","template":"agenda","source":"http://10.0.0.1/a","refreshSeconds":60},{"id":"feed","title":"Two","template":"chips","source":"http://10.0.0.2/b","refreshSeconds":60}]}""",
            // Dot-dot path segment in panel source
            """{"version":1,"panels":[{"id":"feed","title":"One","template":"agenda","source":"http://10.0.0.1/a/../b","refreshSeconds":60}]}""",
            // Overlapping schedule windows and identical from/to
            """{"version":1,"schedule":[{"id":"a","from":"08:00","to":"12:00","set":{"colorMode":"light"}},{"id":"b","from":"11:00","to":"15:00","set":{"colorMode":"dark"}}]}""",
            """{"version":1,"schedule":[{"id":"same","from":"08:00","to":"08:00","set":{"colorMode":"light"}}]}""",
            // startFocus targeting nonexistent section
            """{"version":1,"home":{"startFocus":"section:missing"}}""",
            // More than 64 custom thumbnails
            """{"version":1,"items":{$sixtyFiveThumbs}}""",
        )

        for (json in parserOnlyRejects) {
            val result = runCatching { LayoutProfile.read(json.byteInputStream()) }
            assertFalse("Expected parser-only rejection for: $json", result.isSuccess)
        }
    }
}
