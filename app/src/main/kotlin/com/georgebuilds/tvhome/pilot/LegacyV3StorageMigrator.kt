package com.georgebuilds.tvhome.pilot

import com.georgebuilds.tvhome.core.AmbientConfig
import com.georgebuilds.tvhome.core.CANONICAL_PROFILE_VERSION
import com.georgebuilds.tvhome.core.FleetProfile
import com.georgebuilds.tvhome.core.HomeColorMode
import com.georgebuilds.tvhome.core.HomeFont
import com.georgebuilds.tvhome.core.HomeLayout
import com.georgebuilds.tvhome.core.HomeTheme
import com.georgebuilds.tvhome.core.NewAppPosition
import com.georgebuilds.tvhome.core.NewAppVisibility
import com.georgebuilds.tvhome.core.PanelPlacement
import com.georgebuilds.tvhome.core.ProfileLabels
import com.georgebuilds.tvhome.core.RailPosition
import com.georgebuilds.tvhome.core.TileCornerRadius
import com.georgebuilds.tvhome.core.TileShadow
import org.json.JSONArray
import org.json.JSONObject

/**
 * One-shot upgrade migrator converting pre-launch `profiles_v3` / `profiles_v2` SharedPreferences
 * payloads into the canonical unified v1 `profiles_v4` format.
 *
 * Preserves local `order`, `hidden`, `shown`, `labels` (-> `items`), `newApps`, `appearance`
 * (including legacy `spruce-night` -> `glade`/`dark` and `warm-paper` -> `hearth`/`light`),
 * `panels`, `ambient` (-> `screenRest`), `meta`, and `devices[]` overlays while sanitizing
 * malformed or unsupported legacy fields safely.
 */
internal object LegacyV3StorageMigrator {
    private const val LEGACY_SCHEMA_SUFFIX = "/mirror-profile.v4.json"
    private const val V1_SCHEMA_SUFFIX = "/mirror-profile.v1.json"

    private val VALID_THEMES = HomeTheme.entries.mapTo(hashSetOf()) { it.value }
    private val VALID_COLOR_MODES = HomeColorMode.entries.mapTo(hashSetOf()) { it.value }
    private val VALID_LAYOUTS = HomeLayout.entries.mapTo(hashSetOf()) { it.value }
    private val VALID_RAILS = RailPosition.entries.mapTo(hashSetOf()) { it.value }
    private val VALID_PANEL_PLACEMENTS = PanelPlacement.entries.mapTo(hashSetOf()) { it.value }
    private val VALID_NEW_APP_VIS = NewAppVisibility.entries.mapTo(hashSetOf()) { it.value }
    private val VALID_NEW_APP_POS = NewAppPosition.entries.mapTo(hashSetOf()) { it.value }

    fun migrateV3Root(rawV3Json: String): JSONObject {
        val src = JSONObject(rawV3Json)
        val activeObj = src.optJSONObject("active") ?: throw IllegalArgumentException("Missing active slot.")
        val out = JSONObject()
        out.put("active", migrateSlot(activeObj))
        src.optJSONObject("undo")?.let { undoObj ->
            val migratedUndo = runCatching {
                migrateSlot(undoObj).apply {
                    if (undoObj.optBoolean("restoreTvName", false)) {
                        put("restoreTvName", true)
                        optStringOrNull(undoObj, "tvName")?.takeIf(FleetProfile::isValidDeviceId)?.let {
                            put("tvName", it)
                        }
                    }
                }
            }.getOrNull()
            if (migratedUndo != null) {
                out.put("undo", migratedUndo)
            }
        }
        return out
    }

    fun migrateV2Root(rawV2Json: String): JSONObject {
        val src = JSONObject(rawV2Json)
        val activeObj = src.optJSONObject("active") ?: throw IllegalArgumentException("Missing active profile.")
        val out = JSONObject()
        out.put(
            "active",
            JSONObject()
                .put("document", migrateFlatDocument(activeObj))
                .put("override", JSONObject()),
        )
        src.optJSONObject("undo")?.let { undoObj ->
            val migratedUndo = runCatching {
                JSONObject()
                    .put("document", migrateFlatDocument(undoObj))
                    .put("override", JSONObject())
            }.getOrNull()
            if (migratedUndo != null) {
                out.put("undo", migratedUndo)
            }
        }
        return out
    }

    private fun migrateSlot(slot: JSONObject): JSONObject {
        val docObj = slot.optJSONObject("document") ?: throw IllegalArgumentException("Missing slot document.")
        val doc = migrateFlatDocument(docObj)
        val override = runCatching { slot.optJSONObject("override")?.let(::migrateFlatPatch) }.getOrNull() ?: JSONObject()
        return JSONObject()
            .put("document", doc)
            .put("override", override)
    }

    internal fun migrateFlatDocument(src: JSONObject): JSONObject {
        val out = JSONObject()
        optStringOrNull(src, "\$schema")?.let { rawSchema ->
            val nextSchema = if (rawSchema.endsWith(LEGACY_SCHEMA_SUFFIX)) {
                rawSchema.removeSuffix(LEGACY_SCHEMA_SUFFIX) + V1_SCHEMA_SUFFIX
            } else {
                rawSchema
            }
            if (FleetProfile.isValidSchemaUrl(nextSchema)) {
                out.put("\$schema", nextSchema)
            }
        }
        out.put("version", CANONICAL_PROFILE_VERSION)
        src.optJSONObject("meta")?.let(::sanitizeMeta)?.takeIf { it.length() > 0 }?.let { out.put("meta", it) }

        val homeObj = JSONObject()
        copyNonEmptyStringArray(src, "order", homeObj, "order")
        copyNonEmptyStringArray(src, "hidden", homeObj, "hidden")
        copyNonEmptyStringArray(src, "shown", homeObj, "shown")
        src.optJSONObject("newApps")?.let(::sanitizeNewApps)?.takeIf { it.length() > 0 }?.let { homeObj.put("newApps", it) }
        if (homeObj.length() > 0) out.put("home", homeObj)

        src.optJSONObject("labels")?.let { labels ->
            val itemsObj = migrateLabelsToItems(labels)
            if (itemsObj.length() > 0) out.put("items", itemsObj)
        }

        val appObj = migrateAppearance(src, fillDefaults = true)
        out.put("appearance", appObj)

        sanitizePanels(src.optJSONArray("panels"))?.takeIf { it.length() > 0 }?.let { out.put("panels", it) }
        src.optJSONObject("ambient")?.let { sanitizeScreenRest(it, fillDefaults = true) }?.takeIf { it.length() > 0 }?.let {
            out.put("screenRest", it)
        }

        src.optJSONArray("devices")?.let { devicesArr ->
            val migratedDevices = JSONArray()
            val seenIds = hashSetOf<String>()
            for (i in 0 until devicesArr.length()) {
                if (migratedDevices.length() >= FleetProfile.MAX_OVERLAYS) break
                val overlay = devicesArr.optJSONObject(i) ?: continue
                val migratedOverlay = runCatching {
                    val id = optStringOrNull(overlay, "id")?.takeIf(FleetProfile::isValidDeviceId) ?: return@runCatching null
                    if (!seenIds.add(id)) return@runCatching null
                    val rawMatch = overlay.optJSONObject("match") ?: return@runCatching null
                    val matchObj = JSONObject()
                    optStringOrNull(rawMatch, "tvName")?.takeIf(FleetProfile::isValidDeviceId)?.let { matchObj.put("tvName", it) }
                    optStringOrNull(rawMatch, "deviceCodename")?.takeIf(FleetProfile::isValidDeviceCodename)?.let {
                        matchObj.put("deviceCodename", it)
                    }
                    if (matchObj.length() == 0) return@runCatching null
                    val rawSet = overlay.optJSONObject("set") ?: JSONObject()
                    JSONObject()
                        .put("id", id)
                        .put("match", matchObj)
                        .put("set", migrateFlatPatch(rawSet))
                }.getOrNull()
                if (migratedOverlay != null) {
                    migratedDevices.put(migratedOverlay)
                }
            }
            if (migratedDevices.length() > 0) out.put("devices", migratedDevices)
        }
        return out
    }

    internal fun migrateFlatPatch(src: JSONObject): JSONObject {
        val out = JSONObject()

        val homeObj = JSONObject()
        copyStringArrayIfPresent(src, "order", homeObj, "order")
        copyStringArrayIfPresent(src, "hidden", homeObj, "hidden")
        copyStringArrayIfPresent(src, "shown", homeObj, "shown")
        src.optJSONObject("newApps")?.let(::sanitizeNewApps)?.takeIf { it.length() > 0 }?.let { homeObj.put("newApps", it) }
        if (homeObj.length() > 0) out.put("home", homeObj)

        src.optJSONObject("labels")?.let { labels ->
            val itemsObj = migrateLabelsToItems(labels)
            if (itemsObj.length() > 0) out.put("items", itemsObj)
        }

        val appObj = migrateAppearance(src, fillDefaults = false)
        if (appObj.length() > 0) out.put("appearance", appObj)

        if (src.has("panels") && !src.isNull("panels")) {
            sanitizePanels(src.optJSONArray("panels"))?.let { out.put("panels", it) }
        }
        src.optJSONObject("ambient")?.let { sanitizeScreenRest(it, fillDefaults = false) }?.takeIf { it.length() > 0 }?.let {
            out.put("screenRest", it)
        }
        return out
    }

    private fun migrateLabelsToItems(labels: JSONObject): JSONObject {
        val items = JSONObject()
        val keys = labels.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = optStringOrNull(labels, key) ?: continue
            if (value.isNotEmpty() && ProfileLabels.isPlainUnicode(value)) {
                items.put(key, JSONObject().put("label", value))
            }
        }
        return items
    }

    private fun migrateAppearance(src: JSONObject, fillDefaults: Boolean): JSONObject {
        val app = JSONObject()
        var theme: String? = null
        var impliedMode: String? = null
        val rawTheme = optStringOrNull(src, "theme")
        if (rawTheme != null) {
            when (rawTheme) {
                "spruce-night" -> {
                    theme = "glade"
                    impliedMode = "dark"
                }
                "warm-paper" -> {
                    theme = "hearth"
                    impliedMode = "light"
                }
                in VALID_THEMES -> theme = rawTheme
                else -> theme = if (fillDefaults) "lumen" else null
            }
        } else if (fillDefaults) {
            theme = "lumen"
        }

        val explicitMode = optStringOrNull(src, "colorMode")?.takeIf { it in VALID_COLOR_MODES }
        val mode = explicitMode ?: impliedMode ?: if (fillDefaults) "dark" else null

        theme?.let { app.put("theme", it) }
        mode?.let { app.put("colorMode", it) }

        val rawLayout = optStringOrNull(src, "layout")?.takeIf { it in VALID_LAYOUTS }
        if (rawLayout != null) {
            app.put("layout", rawLayout)
        } else if (fillDefaults) {
            app.put("layout", "grid")
        }

        val rawRail = optStringOrNull(src, "railPosition")?.takeIf { it in VALID_RAILS }
        if (rawRail != null) {
            app.put("railPosition", rawRail)
        } else if (fillDefaults) {
            app.put("railPosition", "left")
        }

        val rawPlacement = optStringOrNull(src, "panelPlacement")?.takeIf { it in VALID_PANEL_PLACEMENTS }
        if (rawPlacement != null && (!fillDefaults || rawPlacement != "top")) {
            app.put("panelPlacement", rawPlacement)
        }
        // Older snapshots may omit styles. Keep any materialized choices without filling omissions.
        optStringOrNull(src, "font")?.let(HomeFont::of)?.let { app.put("font", it.value) }
        src.optJSONObject("tiles")?.let { oldTiles ->
            val tiles = JSONObject()
            optStringOrNull(oldTiles, "radius")?.let(TileCornerRadius::of)?.let { tiles.put("radius", it.value) }
            optStringOrNull(oldTiles, "shadow")?.let(TileShadow::of)?.let { tiles.put("shadow", it.value) }
            (oldTiles.opt("showLabels") as? Boolean)?.let { tiles.put("showLabels", it) }
            if (tiles.length() > 0) app.put("tiles", tiles)
        }
        return app
    }

    private fun sanitizeMeta(meta: JSONObject): JSONObject = JSONObject().apply {
        optStringOrNull(meta, "name")?.takeIf(FleetProfile::isValidMetaText)?.let { put("name", it) }
        optStringOrNull(meta, "revision")?.takeIf(FleetProfile::isValidMetaText)?.let { put("revision", it) }
        optStringOrNull(meta, "source")?.takeIf(FleetProfile::isValidMetaSource)?.let { put("source", it) }
    }

    private fun sanitizeNewApps(obj: JSONObject): JSONObject = JSONObject().apply {
        optStringOrNull(obj, "tv")?.takeIf { it in VALID_NEW_APP_VIS }?.let { put("tv", it) }
        optStringOrNull(obj, "standard")?.takeIf { it in VALID_NEW_APP_VIS }?.let { put("standard", it) }
        optStringOrNull(obj, "position")?.takeIf { it in VALID_NEW_APP_POS }?.let { put("position", it) }
    }

    private fun sanitizeScreenRest(obj: JSONObject, fillDefaults: Boolean): JSONObject = JSONObject().apply {
        if (obj.has("idleMinutes") && !obj.isNull("idleMinutes")) {
            val raw = obj.opt("idleMinutes")
            val minutes = (raw as? Number)?.toInt()?.takeIf(AmbientConfig::isAllowedIdleMinutes)
            if (minutes != null) {
                put("idleMinutes", minutes)
            } else if (fillDefaults) {
                put("idleMinutes", 0)
            }
        }
        if (obj.has("showClock") && !obj.isNull("showClock")) {
            (obj.opt("showClock") as? Boolean)?.let { put("showClock", it) }
        }
        if (obj.has("showPanels") && !obj.isNull("showPanels")) {
            (obj.opt("showPanels") as? Boolean)?.let { put("showPanels", it) }
        }
    }

    private fun sanitizePanels(arr: JSONArray?): JSONArray? {
        if (arr == null) return null
        val valid = runCatching { PanelJson.readStoredPanels(arr) }.getOrNull() ?: return null
        return JSONArray(valid.map(PanelJson::document))
    }

    private fun optStringOrNull(obj: JSONObject, key: String): String? {
        if (!obj.has(key) || obj.isNull(key)) return null
        return obj.opt(key) as? String
    }

    private fun copyNonEmptyStringArray(src: JSONObject, srcKey: String, dst: JSONObject, dstKey: String) {
        val arr = src.optJSONArray(srcKey) ?: return
        val filtered = JSONArray()
        for (i in 0 until arr.length()) {
            val item = arr.opt(i) as? String ?: continue
            filtered.put(item)
        }
        if (filtered.length() > 0) dst.put(dstKey, filtered)
    }

    private fun copyStringArrayIfPresent(src: JSONObject, srcKey: String, dst: JSONObject, dstKey: String) {
        val arr = src.optJSONArray(srcKey) ?: return
        val filtered = JSONArray()
        for (i in 0 until arr.length()) {
            val item = arr.opt(i) as? String ?: continue
            filtered.put(item)
        }
        dst.put(dstKey, filtered)
    }
}
