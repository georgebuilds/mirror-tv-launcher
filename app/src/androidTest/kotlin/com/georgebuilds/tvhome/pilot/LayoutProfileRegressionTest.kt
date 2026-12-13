package com.georgebuilds.tvhome.pilot

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class LayoutProfileRegressionTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun malformedComponentDoesNotReachPreview() {
        for (id in listOf("com.example/3Player", "com.example/Activity\\u0001Name")) {
            val json = """{"version":1,"order":["$id"]}"""
            assertTrue(id, runCatching { LayoutProfile.read(json.byteInputStream()) }.isFailure)
        }
        val valid = "com.example/com.example.Player\$Entry"
        assertEquals(listOf(valid), LayoutProfile.read("""{"version":1,"order":["$valid"]}""".byteInputStream()))
    }

    @Test fun failedWritesPreserveInMemoryOrderAndUndo() {
        // Use a private scratch preferences file so the existing pilot layout is never modified.
        val name = "test-layout-" + UUID.randomUUID()
        val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val scoped = object : ContextWrapper(context) {
            override fun getSharedPreferences(key: String, mode: Int) = prefs
        }
        val store = LayoutStore(scoped)
        val a = Target("a/A", "A", Intent())
        val b = Target("b/B", "B", Intent())
        val catalog = listOf(a, b)
        val file = File(context.applicationInfo.dataDir, "shared_prefs/$name.xml")
        val backup = File(file.path + ".bak")
        try {
            assertTrue(store.save(listOf(a.key, b.key)))
            assertTrue(store.applyImport(listOf(b.key, a.key)))
            val expected = prefs.all.toMap()
            assertTrue(file.delete())
            // Force the platform writer to fail to create its file without filling the disk.
            for (path in listOf(file, backup)) {
                assertTrue(path.mkdir())
                File(path, "occupied").writeText("test")
            }
            val writes = listOf(
                { store.save(listOf(a.key, b.key)) },
                { store.applyImport(listOf(a.key, b.key)) },
                { store.undo() }
            )
            for (write in writes) {
                assertFalse(write())
                assertEquals(expected, prefs.all)
                assertEquals(listOf(b, a), store.sorted(catalog))
                assertTrue(store.canUndo())
            }
        } finally {
            file.deleteRecursively()
            backup.deleteRecursively()
            context.deleteSharedPreferences(name)
        }
    }
}
