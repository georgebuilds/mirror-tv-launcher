package com.georgebuilds.tvhome.pilot

import android.content.Context
import android.os.Looper
import com.georgebuilds.tvhome.core.AmbientConfig
import com.georgebuilds.tvhome.core.HomeAppearance
import com.georgebuilds.tvhome.core.HomeProfile
import org.json.JSONArray
import org.json.JSONObject

internal class LayoutStore(context: Context) {
    private val prefs by lazy { context.applicationContext.getSharedPreferences("layout", Context.MODE_PRIVATE) }
    private data class Snapshot(val active: HomeProfile, val undo: HomeProfile?)
    data class State(val active: HomeProfile, val undo: HomeProfile?)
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

    data class PanelScope(val profile: HomeProfile, val revision: String)
    data class CachedFeed(val saved: Long, val json: String)

    fun panelScope(): PanelScope = transaction {
        PanelScope(read().active, prefs.getString("revision", "").orEmpty())
    }

    fun cached(scope: PanelScope, id: String): CachedFeed? = transaction {
        if (scope.revision != prefs.getString("revision", null)) return@transaction null
        prefs.getString("panel/$id", null)?.let {
            val doc = JSONObject(it)
            CachedFeed(doc.getLong("saved"), doc.getString("json"))
        }
    }

    fun cache(scope: PanelScope, id: String, feed: CachedFeed) = transaction {
        if (scope.revision == prefs.getString("revision", null)) {
            val doc = JSONObject().put("saved", feed.saved).put("json", feed.json)
            prefs.edit().putString("panel/$id", doc.toString()).apply()
        }
    }

    private fun write(next: Snapshot): Boolean {
        val old = prefs.all.filterKeys { it == PROFILE || it == "revision" || it.startsWith("panel/") }
        val document = JSONObject().put("active", LayoutProfile.document(next.active))
        next.undo?.let { document.put("undo", LayoutProfile.document(it)) }
        val editor = prefs.edit().putString(PROFILE, document.toString())
            .putString("revision", java.util.UUID.randomUUID().toString())
        old.keys.filter { it.startsWith("panel/") }.forEach(editor::remove)
        if (runCatching { editor.commit() }.getOrDefault(false)) {
            return true
        }
        // SharedPreferences changes the process copy even if the disk write fails.
        runCatching {
            val rollback = prefs.edit().remove(PROFILE).remove("revision")
            old.forEach { (key, value) -> rollback.putString(key, value as String) }
            rollback.commit()
        }
        return false
    }

    fun state(): State = transaction {
        val current = read()
        State(current.active, current.undo)
    }

    fun active(): HomeProfile = transaction { read().active }
    fun undoSnapshot(): HomeProfile? = transaction { read().undo }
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

    fun saveAppearance(
        expected: HomeProfile,
        appearance: HomeAppearance,
        undoTarget: HomeProfile?,
    ): Result = transaction {
        val current = read()
        val next = current.active.copy(appearance = appearance)
        when {
            expected != current.active -> Result.CHANGED
            next == current.active && undoTarget == current.undo -> Result.SAVED
            write(Snapshot(next, undoTarget)) -> Result.SAVED
            else -> Result.FAILED
        }
    }

    fun saveVisibility(
        expected: HomeProfile,
        hidden: Set<String>,
        shown: Set<String>,
        undoTarget: HomeProfile?,
    ): Result = transaction {
        val current = read()
        val next = current.active.copy(hidden = hidden, shown = shown)
        when {
            expected != current.active -> Result.CHANGED
            next == current.active && undoTarget == current.undo -> Result.SAVED
            write(Snapshot(next, undoTarget)) -> Result.SAVED
            else -> Result.FAILED
        }
    }

    fun saveHidden(
        expected: HomeProfile,
        hidden: Set<String>,
        undoTarget: HomeProfile?,
    ): Result = saveVisibility(expected, hidden, expected.shown, undoTarget)

    fun saveAmbient(
        expected: HomeProfile,
        ambient: AmbientConfig,
        undoTarget: HomeProfile?,
    ): Result = transaction {
        val current = read()
        val next = current.active.copy(ambient = ambient)
        when {
            expected != current.active -> Result.CHANGED
            next == current.active && undoTarget == current.undo -> Result.SAVED
            write(Snapshot(next, undoTarget)) -> Result.SAVED
            else -> Result.FAILED
        }
    }

    fun undo(): Boolean = transaction {
        val previous = read().undo
        previous != null && write(Snapshot(previous, null))
    }
}
