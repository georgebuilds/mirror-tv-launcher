package com.georgebuilds.tvhome.pilot

import android.content.Context
import android.os.Looper
import com.georgebuilds.tvhome.core.AmbientConfig
import com.georgebuilds.tvhome.core.DeviceIdentity
import com.georgebuilds.tvhome.core.FleetDocument
import com.georgebuilds.tvhome.core.FleetProfile
import com.georgebuilds.tvhome.core.HomeAppearance
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.ProfilePatch
import com.georgebuilds.tvhome.core.ProfileVersion
import org.json.JSONArray
import org.json.JSONObject

internal class LayoutStore(
    context: Context,
    private val identityPrefs: DeviceIdentityPrefs = DeviceIdentityPrefs(context),
) {
    private val prefs by lazy { context.applicationContext.getSharedPreferences("layout", Context.MODE_PRIVATE) }

    data class StoredSlot(
        val document: FleetDocument,
        val override: ProfilePatch = ProfilePatch.EMPTY,
    ) {
        fun effective(identity: DeviceIdentity): HomeProfile =
            FleetProfile.apply(FleetProfile.resolve(document, identity), override)
    }

    data class UndoEntry(
        val slot: StoredSlot,
        val restoreTvName: Boolean = false,
        val previousTvName: String? = null,
    ) {
        fun effective(identity: DeviceIdentity): HomeProfile {
            val targetId = if (restoreTvName) identity.copy(tvName = previousTvName) else identity
            return slot.effective(targetId)
        }
    }

    private data class Snapshot(val active: StoredSlot, val undo: UndoEntry?)

    data class State(
        val active: HomeProfile,
        val undo: HomeProfile?,
        val activeSlot: StoredSlot = StoredSlot(FleetDocument(base = active)),
        val undoEntry: UndoEntry? = undo?.let { UndoEntry(StoredSlot(FleetDocument(base = it))) },
        val identity: DeviceIdentity = DeviceIdentity(null, ""),
    )

    enum class Result { SAVED, CHANGED, FAILED }

    private companion object {
        const val PROFILE_V2 = "profiles_v2"
        const val PROFILE_V3 = "profiles_v3"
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

    private fun slotJson(slot: StoredSlot): JSONObject = JSONObject()
        .put("document", LayoutProfile.document(slot.document))
        .put("override", LayoutProfile.patchDocument(slot.override))

    private fun readSlot(obj: JSONObject): StoredSlot = StoredSlot(
        document = LayoutProfile.readStoredDocument(obj.getJSONObject("document")),
        override = obj.optJSONObject("override")?.let(LayoutProfile::readStoredPatch) ?: ProfilePatch.EMPTY,
    )

    private fun undoJson(undo: UndoEntry): JSONObject = slotJson(undo.slot).apply {
        if (undo.restoreTvName) {
            put("restoreTvName", true)
            undo.previousTvName?.let { put("tvName", it) }
        }
    }

    private fun readUndo(obj: JSONObject): UndoEntry {
        val restoreTvName = obj.optBoolean("restoreTvName", false)
        val previousTvName = if (restoreTvName && obj.has("tvName") && !obj.isNull("tvName")) {
            obj.getString("tvName").takeIf(FleetProfile::isValidDeviceId)
        } else {
            null
        }
        return UndoEntry(
            slot = readSlot(obj),
            restoreTvName = restoreTvName,
            previousTvName = previousTvName,
        )
    }

    private fun read(): Snapshot {
        val rawV3 = prefs.getString(PROFILE_V3, null)
        if (rawV3 != null) {
            val doc = JSONObject(rawV3)
            return Snapshot(
                active = readSlot(doc.getJSONObject("active")),
                undo = doc.optJSONObject("undo")?.let(::readUndo),
            )
        }
        val rawV2 = prefs.getString(PROFILE_V2, null)
        if (rawV2 != null) {
            val doc = JSONObject(rawV2)
            val migrated = Snapshot(
                active = StoredSlot(FleetDocument(base = LayoutProfile.readStored(doc.getJSONObject("active")))),
                undo = doc.optJSONObject("undo")?.let {
                    UndoEntry(StoredSlot(FleetDocument(base = LayoutProfile.readStored(it))))
                },
            )
            // One-way migration from profiles_v2 when profiles_v3 is absent.
            val payload = JSONObject().put("active", slotJson(migrated.active))
            migrated.undo?.let { payload.put("undo", undoJson(it)) }
            runCatching { prefs.edit().putString(PROFILE_V3, payload.toString()).commit() }
            return migrated
        }
        return Snapshot(
            active = StoredSlot(FleetDocument(base = HomeProfile(legacyOrder("order")))),
            undo = if (prefs.contains("undo")) {
                UndoEntry(StoredSlot(FleetDocument(base = HomeProfile(legacyOrder("undo")))))
            } else {
                null
            },
        )
    }

    data class PanelScope(
        val profile: HomeProfile,
        val revision: String,
        val documentVersion: Int = ProfileVersion.V3,
    )
    data class CachedFeed(val saved: Long, val json: String)

    fun panelScope(): PanelScope = transaction {
        val identity = identityPrefs.identity()
        val slot = read().active
        PanelScope(
            profile = slot.effective(identity),
            revision = prefs.getString("revision", "").orEmpty(),
            documentVersion = ProfileVersion.lowest(slot.document),
        )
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

    private fun write(next: Snapshot, identity: DeviceIdentity): Boolean {
        val old = prefs.all.filterKeys {
            it == PROFILE_V3 || it == PROFILE_V2 || it == "revision" || it.startsWith("panel/")
        }
        val v3Doc = JSONObject().put("active", slotJson(next.active))
        next.undo?.let { v3Doc.put("undo", undoJson(it)) }
        // Keep mirroring the resolved effective profile to profiles_v2 during Beta for safe rollback.
        val v2Doc = JSONObject().put("active", LayoutProfile.document(next.active.effective(identity)))
        next.undo?.let { v2Doc.put("undo", LayoutProfile.document(it.effective(identity))) }
        val editor = prefs.edit()
            .putString(PROFILE_V3, v3Doc.toString())
            .putString(PROFILE_V2, v2Doc.toString())
            .putString("revision", java.util.UUID.randomUUID().toString())
        old.keys.filter { it.startsWith("panel/") }.forEach(editor::remove)
        if (runCatching { editor.commit() }.getOrDefault(false)) {
            return true
        }
        // SharedPreferences changes the process copy even if the disk write fails.
        runCatching {
            val rollback = prefs.edit().remove(PROFILE_V3).remove(PROFILE_V2).remove("revision")
            old.forEach { (key, value) -> rollback.putString(key, value as String) }
            rollback.commit()
        }
        return false
    }

    private fun foldEdit(current: StoredSlot, identity: DeviceIdentity, patch: ProfilePatch): StoredSlot {
        val combined = FleetProfile.merge(current.override, patch)
        val folded = FleetProfile.fold(current.document, identity, combined)
        return StoredSlot(folded, ProfilePatch.EMPTY)
    }

    private fun resolveUndoEntry(
        current: Snapshot,
        currentEffective: HomeProfile,
        identity: DeviceIdentity,
        undoTarget: HomeProfile?,
    ): UndoEntry? = when {
        undoTarget == null -> null
        undoTarget == currentEffective -> UndoEntry(current.active)
        current.undo != null && undoTarget == current.undo.effective(identity) -> current.undo
        else -> UndoEntry(StoredSlot(FleetDocument(base = undoTarget)))
    }

    fun state(): State = transaction {
        val current = read()
        val identity = identityPrefs.identity()
        State(
            active = current.active.effective(identity),
            undo = current.undo?.effective(identity),
            activeSlot = current.active,
            undoEntry = current.undo,
            identity = identity,
        )
    }

    fun active(): HomeProfile = transaction { read().active.effective(identityPrefs.identity()) }

    fun activeDocument(): FleetDocument = transaction {
        val current = read()
        val identity = identityPrefs.identity()
        FleetProfile.fold(current.active.document, identity, current.active.override)
    }

    fun undoSnapshot(): HomeProfile? = transaction { read().undo?.effective(identityPrefs.identity()) }
    fun canUndo(): Boolean = transaction { read().undo != null }

    fun apply(expected: HomeProfile, proposed: HomeProfile): Result =
        applyDocument(expected, FleetDocument(base = proposed))

    fun applyDocument(
        expected: HomeProfile,
        proposed: FleetDocument,
        override: ProfilePatch = ProfilePatch.EMPTY,
    ): Result = transaction {
        val current = read()
        val identity = identityPrefs.identity()
        val currentEffective = current.active.effective(identity)
        val nextSlot = StoredSlot(proposed, override)
        when {
            expected != currentEffective -> Result.CHANGED
            nextSlot == current.active -> Result.SAVED
            write(Snapshot(nextSlot, UndoEntry(current.active)), identity) -> Result.SAVED
            else -> Result.FAILED
        }
    }

    fun applyTvName(
        expected: HomeProfile,
        expectedTvName: String?,
        newTvName: String?,
    ): Result = transaction {
        require(newTvName == null || FleetProfile.isValidDeviceId(newTvName)) { "Invalid device tvName." }
        val current = read()
        val identity = identityPrefs.identity()
        val currentEffective = current.active.effective(identity)
        if (expected != currentEffective || expectedTvName != identity.tvName) {
            return@transaction Result.CHANGED
        }
        if (newTvName == expectedTvName) {
            return@transaction Result.SAVED
        }
        if (!identityPrefs.setTvName(newTvName)) {
            return@transaction Result.FAILED
        }
        val nextIdentity = identity.copy(tvName = newTvName)
        val nextSnapshot = Snapshot(
            active = current.active,
            undo = UndoEntry(
                slot = current.active,
                restoreTvName = true,
                previousTvName = expectedTvName,
            ),
        )
        if (write(nextSnapshot, nextIdentity)) {
            Result.SAVED
        } else {
            identityPrefs.setTvName(expectedTvName)
            Result.FAILED
        }
    }

    fun saveSlot(
        expected: HomeProfile,
        nextSlot: StoredSlot,
        nextUndo: UndoEntry?,
    ): Result = transaction {
        val current = read()
        val identity = identityPrefs.identity()
        val currentEffective = current.active.effective(identity)
        when {
            expected != currentEffective -> Result.CHANGED
            nextSlot == current.active && nextUndo == current.undo -> Result.SAVED
            write(Snapshot(nextSlot, nextUndo), identity) -> Result.SAVED
            else -> Result.FAILED
        }
    }

    fun saveOrder(expected: HomeProfile, order: List<String>): Result = transaction {
        val current = read()
        val identity = identityPrefs.identity()
        val currentEffective = current.active.effective(identity)
        when {
            expected != currentEffective -> Result.CHANGED
            order == currentEffective.order -> Result.SAVED
            else -> {
                val nextSlot = foldEdit(current.active, identity, ProfilePatch(order = order))
                if (write(Snapshot(nextSlot, null), identity)) Result.SAVED else Result.FAILED
            }
        }
    }

    fun saveAppearance(
        expected: HomeProfile,
        appearance: HomeAppearance,
        undoTarget: HomeProfile?,
    ): Result = transaction {
        val current = read()
        val identity = identityPrefs.identity()
        val currentEffective = current.active.effective(identity)
        if (expected != currentEffective) return@transaction Result.CHANGED
        val resolvedUndo = resolveUndoEntry(current, currentEffective, identity, undoTarget)
        saveAppearanceLocked(current, currentEffective, identity, appearance, resolvedUndo)
    }

    fun saveAppearanceWithUndo(
        expected: HomeProfile,
        appearance: HomeAppearance,
        undoEntry: UndoEntry?,
    ): Result = transaction {
        val current = read()
        val identity = identityPrefs.identity()
        val currentEffective = current.active.effective(identity)
        if (expected != currentEffective) return@transaction Result.CHANGED
        saveAppearanceLocked(current, currentEffective, identity, appearance, undoEntry)
    }

    private fun saveAppearanceLocked(
        current: Snapshot,
        currentEffective: HomeProfile,
        identity: DeviceIdentity,
        appearance: HomeAppearance,
        undoEntry: UndoEntry?,
    ): Result {
        val patch = ProfilePatch(
            theme = appearance.theme.takeIf { it != currentEffective.appearance.theme },
            colorMode = appearance.colorMode.takeIf { it != currentEffective.appearance.colorMode },
            layout = appearance.layout.takeIf { it != currentEffective.appearance.layout },
            railPosition = appearance.railPosition.takeIf { it != currentEffective.appearance.railPosition },
            panelPlacement = appearance.panelPlacement.takeIf { it != currentEffective.appearance.panelPlacement },
        )
        val nextSlot = if (patch.isEmpty) current.active else foldEdit(current.active, identity, patch)
        return when {
            nextSlot == current.active && undoEntry == current.undo -> Result.SAVED
            write(Snapshot(nextSlot, undoEntry), identity) -> Result.SAVED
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
        val identity = identityPrefs.identity()
        val currentEffective = current.active.effective(identity)
        if (expected != currentEffective) return@transaction Result.CHANGED
        val resolvedUndo = resolveUndoEntry(current, currentEffective, identity, undoTarget)
        saveVisibilityLocked(current, currentEffective, identity, hidden, shown, resolvedUndo)
    }

    fun saveVisibilityWithUndo(
        expected: HomeProfile,
        hidden: Set<String>,
        shown: Set<String>,
        undoEntry: UndoEntry?,
    ): Result = transaction {
        val current = read()
        val identity = identityPrefs.identity()
        val currentEffective = current.active.effective(identity)
        if (expected != currentEffective) return@transaction Result.CHANGED
        saveVisibilityLocked(current, currentEffective, identity, hidden, shown, undoEntry)
    }

    private fun saveVisibilityLocked(
        current: Snapshot,
        currentEffective: HomeProfile,
        identity: DeviceIdentity,
        hidden: Set<String>,
        shown: Set<String>,
        undoEntry: UndoEntry?,
    ): Result {
        val patch = ProfilePatch(
            hidden = hidden.takeIf { it != currentEffective.hidden },
            shown = shown.takeIf { it != currentEffective.shown },
        )
        val nextSlot = if (patch.isEmpty) current.active else foldEdit(current.active, identity, patch)
        return when {
            nextSlot == current.active && undoEntry == current.undo -> Result.SAVED
            write(Snapshot(nextSlot, undoEntry), identity) -> Result.SAVED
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
        val identity = identityPrefs.identity()
        val currentEffective = current.active.effective(identity)
        if (expected != currentEffective) return@transaction Result.CHANGED
        val resolvedUndo = resolveUndoEntry(current, currentEffective, identity, undoTarget)
        saveAmbientLocked(current, currentEffective, identity, ambient, resolvedUndo)
    }

    fun saveAmbientWithUndo(
        expected: HomeProfile,
        ambient: AmbientConfig,
        undoEntry: UndoEntry?,
    ): Result = transaction {
        val current = read()
        val identity = identityPrefs.identity()
        val currentEffective = current.active.effective(identity)
        if (expected != currentEffective) return@transaction Result.CHANGED
        saveAmbientLocked(current, currentEffective, identity, ambient, undoEntry)
    }

    private fun saveAmbientLocked(
        current: Snapshot,
        currentEffective: HomeProfile,
        identity: DeviceIdentity,
        ambient: AmbientConfig,
        undoEntry: UndoEntry?,
    ): Result {
        val nextSlot = if (ambient == currentEffective.ambient) {
            current.active
        } else {
            foldEdit(current.active, identity, ProfilePatch(ambient = ambient))
        }
        return when {
            nextSlot == current.active && undoEntry == current.undo -> Result.SAVED
            write(Snapshot(nextSlot, undoEntry), identity) -> Result.SAVED
            else -> Result.FAILED
        }
    }

    fun undo(): Boolean = transaction {
        val previous = read().undo ?: return@transaction false
        val currentIdentity = identityPrefs.identity()
        if (!previous.restoreTvName) {
            return@transaction write(Snapshot(previous.slot, null), currentIdentity)
        }
        val oldTvName = currentIdentity.tvName
        if (!identityPrefs.setTvName(previous.previousTvName)) {
            return@transaction false
        }
        val nextIdentity = currentIdentity.copy(tvName = previous.previousTvName)
        if (write(Snapshot(previous.slot, null), nextIdentity)) {
            true
        } else {
            identityPrefs.setTvName(oldTvName)
            false
        }
    }
}
