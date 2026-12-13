package com.georgebuilds.tvhome.pilot

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.georgebuilds.tvhome.core.HomeAppearance
import com.georgebuilds.tvhome.core.HomeLayout
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.HomeTheme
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

    @Test fun malformedProfileDoesNotReachPreview() {
        val malformed = listOf(
            """{"version":1,"order":["com.example/3Player"]}""",
            """{"version":1,"order":["com.example/Activity\u0001Name"]}""",
            """{"version":3,"order":[]}""",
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
