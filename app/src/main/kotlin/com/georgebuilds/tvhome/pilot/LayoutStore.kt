package com.georgebuilds.tvhome.pilot

import android.content.Context
import org.json.JSONArray

internal class LayoutStore(context: Context) {
    private val prefs = context.getSharedPreferences("layout", Context.MODE_PRIVATE)
    private fun stored() = prefs.getString("order", "[]") ?: "[]"
    private fun order(): List<String> {
        val ids = JSONArray(stored())
        return List(ids.length()) { ids.getString(it) }
    }

    fun sorted(catalog: List<Target>): List<Target> {
        val rank = order().withIndex().associate { it.value to it.index }
        return catalog.sortedBy { rank[it.key] ?: Int.MAX_VALUE }
    }

    // Keep the positions of temporarily unavailable components when writing the visible order.
    private fun encoded(ids: List<String>): String {
        val visible = ids.toHashSet()
        val replacements = ids.iterator()
        val result = order().map { if (it in visible) replacements.next() else it } + replacements.asSequence().toList()
        return JSONArray(result).toString()
    }

    fun save(ids: List<String>) = prefs.edit().putString("order", encoded(ids)).remove("undo").commit()

    fun applyImport(ids: List<String>) =
        prefs.edit().putString("undo", stored()).putString("order", encoded(ids)).commit()

    fun canUndo() = prefs.contains("undo")

    fun undo(): Boolean {
        val previous = prefs.getString("undo", null) ?: return false
        return prefs.edit().putString("order", previous).remove("undo").commit()
    }
}
