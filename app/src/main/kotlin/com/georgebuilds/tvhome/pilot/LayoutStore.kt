package com.georgebuilds.tvhome.pilot

import android.content.Context
import org.json.JSONArray

internal class LayoutStore(context: Context) {
    private companion object {
        // All screens share this preference file, including catalog reads on background threads.
        val lock = Any()
    }

    private val prefs = context.getSharedPreferences("layout", Context.MODE_PRIVATE)
    private fun stored() = prefs.getString("order", "[]") ?: "[]"
    private fun order(): List<String> {
        val ids = JSONArray(stored())
        return List(ids.length()) { ids.getString(it) }
    }

    fun sorted(catalog: List<Target>): List<Target> {
        val rank = synchronized(lock) { order() }.withIndex().associate { it.value to it.index }
        return catalog.sortedBy { rank[it.key] ?: Int.MAX_VALUE }
    }

    // Keep the positions of temporarily unavailable components when writing the visible order.
    private fun encoded(ids: List<String>): String {
        val visible = ids.toHashSet()
        val replacements = ids.iterator()
        val result = order().map { if (it in visible) replacements.next() else it } + replacements.asSequence().toList()
        return JSONArray(result).toString()
    }

    private fun write(order: String, undo: String?): Boolean {
        val previousOrder = prefs.getString("order", null)
        val previousUndo = prefs.getString("undo", null)
        if (prefs.edit().putString("order", order).putString("undo", undo).commit()) return true
        // commit() updates process memory even when the disk write fails.
        prefs.edit().putString("order", previousOrder).putString("undo", previousUndo).commit()
        return false
    }

    fun save(ids: List<String>) = synchronized(lock) { write(encoded(ids), null) }

    fun applyImport(ids: List<String>) = synchronized(lock) { write(encoded(ids), stored()) }

    fun canUndo() = synchronized(lock) { prefs.contains("undo") }

    fun undo(): Boolean = synchronized(lock) {
        val previous = prefs.getString("undo", null) ?: return@synchronized false
        write(previous, null)
    }
}
