package com.georgebuilds.tvhome.core

/** A remote selection can outlive a refresh of the installed applications. */
class FocusAnchor(val key: String?, val position: Int) {
    fun restore(keys: List<String>): Int? {
        if (keys.isEmpty()) return null
        val match = keys.indexOf(key)
        return if (match >= 0) match else position.coerceIn(keys.indices)
    }
}
