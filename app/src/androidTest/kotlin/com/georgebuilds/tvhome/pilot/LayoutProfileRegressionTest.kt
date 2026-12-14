package com.georgebuilds.tvhome.pilot

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.georgebuilds.tvhome.core.HomeAppearance
import com.georgebuilds.tvhome.core.HomeLayout
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.HomeTheme
import com.georgebuilds.tvhome.core.PanelPlacement
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class LayoutProfileRegressionTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val a = "example.tv/example.tv.First"
    private val b = "example.tv/example.tv.Second"
    private val daylight = HomeAppearance(HomeTheme.WARM_PAPER, HomeLayout.LIST)

    @Test fun cacheAgeUsesReceiptTimeAndRejectsClockRollback() {
        val now = 2 * HomePanels.MAX_AGE_MS
        assertTrue(HomePanels.usable(now, now))
        assertTrue(HomePanels.usable(now - HomePanels.MAX_AGE_MS + 1, now))
        assertFalse(HomePanels.usable(now - HomePanels.MAX_AGE_MS, now))
        assertFalse(HomePanels.usable(now + 1, now))
    }

    @Test fun restrictsLanAuthorityAndPanelPayloads() {
        for (url in listOf("http://10.0.2.2/a", "https://172.31.255.1:8443/a/b", "http://192.168.2.1/")) {
            assertEquals(url, PanelJson.source(url))
        }
        for (authority in listOf("8.8.8.8", "127.0.0.1", "169.254.1.1", "172.32.1.1",
            "10.0.0.01", "server.local", "user@10.0.2.2", "[::1]", "10.0.2.2:65536")) {
            assertTrue(runCatching { PanelJson.source("http://$authority/test") }.isFailure)
        }
        for (path in listOf("/?secret=hidden", "/#token", "/../admin", "/%2f")) {
            assertTrue(runCatching { PanelJson.source("http://10.0.2.2$path") }.isFailure)
        }
        val template = com.georgebuilds.tvhome.core.PanelTemplate.CHIPS
        val chip = """{"label":"Sample","value":"Ready"}"""
        for (items in listOf("[$chip,$chip,$chip,$chip]",
            """[{"label":"a","value":"b","tone":"remote"}]""",
            """[{"label":"a","value":"b","headers":{}}]""",
            """[{"label":"a","label":"b","value":"c"}]""",
            """[{"label":"a","value":"bad\u0001"}]""")) {
            assertTrue(runCatching { PanelJson.feed(template, """{"items":$items}""".toByteArray()) }.isFailure)
        }
    }

    @Test fun cacheIsScopedToCommittedRevisionEvenAfterUndo() = withStore { store, _, _ ->
        val doc = """{"version":3,"railPosition":"right","order":[],"panels":[{"id":"demo","title":"Demo","template":"chips","source":"http://10.0.2.2/chips","refreshSeconds":30}]}"""
        val active = LayoutProfile.read(doc.byteInputStream()).propose(HomeProfile(), emptyList())
        assertEquals(LayoutStore.Result.SAVED, store.apply(HomeProfile(), active))
        val first = store.panelScope()
        val feed = LayoutStore.CachedFeed(123, """{"items":[]}""")
        store.cache(first, "demo", feed)
        assertEquals(feed, store.cached(first, "demo"))
        val changed = active.copy(order = listOf(a))
        assertEquals(LayoutStore.Result.SAVED, store.apply(active, changed))
        assertNull(store.cached(store.panelScope(), "demo"))
        assertTrue(store.undo())
        store.cache(first, "demo", feed)
        assertNull(store.cached(store.panelScope(), "demo"))
        val legacy = LayoutProfile.read("""{"version":1,"order":[]}""".byteInputStream()).propose(active, emptyList())
        assertEquals(HomeProfile(), legacy)
    }

    @Test fun placementDefaultsAndOptInSurviveStorageAndExport() {
        val top = """{"version":3,"order":[],"theme":"spruce-night","layout":"grid"}"""
        val rail = HomeProfile(appearance = HomeAppearance(panelPlacement = PanelPlacement.RAIL))
        assertEquals(PanelPlacement.TOP, LayoutProfile.readStored(JSONObject(top)).appearance.panelPlacement)
        for (version in 1..3) {
            val imported = LayoutProfile.read("""{"order":[],"version":$version}""".byteInputStream())
            assertEquals(PanelPlacement.TOP, imported.propose(rail, emptyList()).appearance.panelPlacement)
        }
        val explicit = LayoutProfile.read("""{"order":[],"panelPlacement":"top","version":3}""".byteInputStream())
        assertEquals(PanelPlacement.TOP, explicit.appearance?.panelPlacement)
        assertEquals(rail, LayoutProfile.readStored(LayoutProfile.document(rail)))
        val exported = LayoutProfile.read(LayoutProfile.encode(rail).inputStream())
        assertEquals(rail, exported.propose(HomeProfile(), emptyList()))
    }

    @Test fun malformedProfileDoesNotReachPreview() {
        val malformed = listOf(
            """{"version":1,"order":[],"panelPlacement":"rail"}""",
            """{"version":2,"order":[],"panelPlacement":"rail"}""",
            """{"version":3,"order":[],"panelPlacement":"side"}""",
            """{"version":3,"order":[],"panelPlacement":null}""",
            """{"version":3,"order":[],"panelPlacement":"rail","panelPlacement":"top"}""",
            """{"version":1,"order":["com.example/3Player"]}""",
            """{"version":1,"order":["com.example/Activity\u0001Name"]}""",
            """{"version":4,"order":[]}""",
            """{"version":2,"order":[],"theme":"unexpected"}""",
            """{"version":2,"order":[],"theme":"warm-paper","theme":"spruce-night"}""",
            """{"version":2,"order":["$a","$a"]}""",
            """{"version":2,"order":[],"layout":false}""",
            """{"version":1,"order":[],"layout":"list"}""",
        )
        malformed.forEach { json -> assertTrue(json, runCatching { LayoutProfile.read(json.byteInputStream()) }.isFailure) }
        val valid = "com.example/com.example.Écran\$Entry"
        val v1 = LayoutProfile.read("""{"version":1,"order":["$valid"]}""".byteInputStream())
        assertEquals(listOf(valid), v1.order)
        assertNull(v1.appearance)
        val v2 = HomeProfile(listOf(a, b), daylight)
        val decoded = LayoutProfile.read(LayoutProfile.encode(v2).inputStream())
        assertEquals(v2, HomeProfile(decoded.order, checkNotNull(decoded.appearance)))
    }

    private fun withStore(test: (LayoutStore, android.content.SharedPreferences, File) -> Unit) {
        val name = "test-layout-" + UUID.randomUUID()
        val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val scoped = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getSharedPreferences(key: String, mode: Int) = prefs
        }
        val file = File(context.applicationInfo.dataDir, "shared_prefs/$name.xml")
        try {
            test(LayoutStore(scoped), prefs, file)
        } finally {
            file.deleteRecursively()
            File(file.path + ".bak").deleteRecursively()
            context.deleteSharedPreferences(name)
        }
    }

    @Test fun legacyStateAndUndoMigrateAndNoOpKeepsUndo() = withStore { store, prefs, _ ->
        assertTrue(prefs.edit().putString("order", """["$a","$b"]""").putString("undo", """["$b","$a"]""").commit())
        val previous = HomeProfile(listOf(a, b))
        assertEquals(previous, store.active())
        assertTrue(store.canUndo())
        assertEquals(LayoutStore.Result.SAVED, store.apply(previous, previous))
        assertTrue(store.canUndo())
        assertTrue(store.undo())
        assertEquals(HomeProfile(listOf(b, a)), store.active())
        assertFalse(store.canUndo())
    }

    @Test fun failedWritesPreserveTheFullProfileAndUndo() = withStore { store, prefs, file ->
        val original = HomeProfile(listOf(a, b))
        val applied = HomeProfile(listOf(b, a), daylight)
        assertEquals(LayoutStore.Result.SAVED, store.saveOrder(HomeProfile(), original.order))
        assertEquals(LayoutStore.Result.SAVED, store.apply(original, applied))
        assertEquals(LayoutStore.Result.CHANGED, store.apply(original, HomeProfile()))
        val expected = prefs.all.toMap()
        assertTrue(file.delete())
        for (path in listOf(file, File(file.path + ".bak"))) {
            assertTrue(path.mkdir())
            File(path, "occupied").writeText("test")
        }
        val writes = listOf(
            { store.saveOrder(applied, original.order) == LayoutStore.Result.SAVED },
            { store.apply(applied, original) == LayoutStore.Result.SAVED },
            { store.undo() },
        )
        for (write in writes) {
            assertFalse(write())
            assertEquals(expected, prefs.all)
            assertEquals(applied, store.active())
            assertTrue(store.canUndo())
        }
    }
}
