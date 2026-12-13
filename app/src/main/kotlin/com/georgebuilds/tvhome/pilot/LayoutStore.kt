package com.georgebuilds.tvhome.pilot

import android.content.Context
import android.os.Looper
import com.georgebuilds.tvhome.core.HomeProfile
import org.json.JSONArray
import org.json.JSONObject

internal class LayoutStore(context: Context) {
    private val prefs by lazy { context.applicationContext.getSharedPreferences("layout", Context.MODE_PRIVATE) }
    private data class Snapshot(val active: HomeProfile, val undo: HomeProfile?)
    enum class Result { SAVED, CHANGED, FAILED }

    private companion object {
        const val PROFILE = "profiles_v2"
        val lock = Any()
    }

    private fun <T> transaction(block: () -> T): T {
        check(Looper.myLooper() != Looper.getMainLooper()) { "Read and write profiles on a background thread." }
        return synchronized(lock, block)
    }

    private fun legacyOrder(key: String): List<String> {
        val array = JSONArray(prefs.getString(key, "[]"))
        return List(array.length(), array::getString)
    }

    private fun read(): Snapshot {
        val raw = prefs.getString(PROFILE, null)
        if (raw == null) return Snapshot(
            HomeProfile(legacyOrder("order")),
            if (prefs.contains("undo")) HomeProfile(legacyOrder("undo")) else null,
        )
        val document = JSONObject(raw)
        return Snapshot(
            LayoutProfile.readStored(document.getJSONObject("active")),
            document.optJSONObject("undo")?.let(LayoutProfile::readStored),
        )
    }

    private fun write(next: Snapshot): Boolean {
        val old = prefs.getString(PROFILE, null)
        val document = JSONObject().put("active", LayoutProfile.document(next.active))
        next.undo?.let { document.put("undo", LayoutProfile.document(it)) }
        if (runCatching { prefs.edit().putString(PROFILE, document.toString()).commit() }.getOrDefault(false)) {
            return true
        }
        // SharedPreferences changes the process copy even if the disk write fails.
        runCatching { prefs.edit().putString(PROFILE, old).commit() }
        return false
    }

    fun active(): HomeProfile = transaction { read().active }
    fun canUndo(): Boolean = transaction { read().undo != null }

    fun apply(expected: HomeProfile, proposed: HomeProfile): Result = transaction {
        val current = read()
        when {
            expected != current.active -> Result.CHANGED
            proposed == current.active -> Result.SAVED
            write(Snapshot(proposed, current.active)) -> Result.SAVED
            else -> Result.FAILED
        }
    }

    fun saveOrder(expected: HomeProfile, order: List<String>): Result = transaction {
        val current = read()
        when {
            expected != current.active -> Result.CHANGED
            order == current.active.order -> Result.SAVED
            write(Snapshot(current.active.copy(order = order), null)) -> Result.SAVED
            else -> Result.FAILED
        }
    }

    fun undo(): Boolean = transaction {
        val previous = read().undo
        previous != null && write(Snapshot(previous, null))
    }
}
