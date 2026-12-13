package com.georgebuilds.tvhome.pilot

import android.content.Context
import org.json.JSONArray

internal class LayoutStore(context: Context) {
    private val prefs = context.getSharedPreferences("layout", Context.MODE_PRIVATE)

    fun order(): List<String> {
        val ids = JSONArray(prefs.getString("order", "[]"))
        return List(ids.length()) { ids.getString(it) }
    }

    fun save(ids: List<String>) = prefs.edit().putString("order", JSONArray(ids).toString()).commit()
}
