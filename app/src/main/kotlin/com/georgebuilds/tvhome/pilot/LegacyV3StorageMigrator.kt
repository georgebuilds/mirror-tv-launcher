package com.georgebuilds.tvhome.pilot

import com.georgebuilds.tvhome.core.CANONICAL_PROFILE_VERSION
import org.json.JSONArray
import org.json.JSONObject

/**
 * One-shot upgrade migrator converting pre-launch `profiles_v3` / `profiles_v2` SharedPreferences
 * payloads into the canonical unified v1 `profiles_v4` format.
 *
 * Preserves local `order`, `hidden`, `shown`, `labels` (-> `items`), `newApps`, `appearance`
 * (including legacy `spruce-night` -> `glade`/`dark` and `warm-paper` -> `hearth`/`light`),
 * `panels`, `ambient` (-> `screenRest`), `meta`, and `devices[]` overlays.
 */
internal object LegacyV3StorageMigrator {
    private const val LEGACY_SCHEMA_SUFFIX = "/mirror-profile.v4.json"
    private const val V1_SCHEMA_SUFFIX = "/mirror-profile.v1.json"

    fun migrateV3Root(rawV3Json: String): JSONObject {
        val src = JSONObject(rawV3Json)
        val out = JSONObject()
        out.put("active", migrateSlot(src.getJSONObject("active")))
        src.optJSONObject("undo")?.let { undoObj ->
            val migratedUndo = migrateSlot(undoObj)
            if (undoObj.optBoolean("restoreTvName", false)) {
                migratedUndo.put("restoreTvName", true)
                if (undoObj.has("tvName") && !undoObj.isNull("tvName")) {
                    migratedUndo.put("tvName", undoObj.getString("tvName"))
                }
            }
            out.put("undo", migratedUndo)
        }
        return out
    }

    fun migrateV2Root(rawV2Json: String): JSONObject {
        val src = JSONObject(rawV2Json)
        val out = JSONObject()
        out.put(
            "active",
            JSONObject()
                .put("document", migrateFlatDocument(src.getJSONObject("active")))
                .put("override", JSONObject()),
        )
        src.optJSONObject("undo")?.let { undoObj ->
            out.put(
                "undo",
                JSONObject()
                    .put("document", migrateFlatDocument(undoObj))
                    .put("override", JSONObject()),
            )
        }
        return out
    }

    private fun migrateSlot(slot: JSONObject): JSONObject {
        val doc = migrateFlatDocument(slot.getJSONObject("document"))
        val override = slot.optJSONObject("override")?.let(::migrateFlatPatch) ?: JSONObject()
        return JSONObject()
            .put("document", doc)
            .put("override", override)
    }

    internal fun migrateFlatDocument(src: JSONObject): JSONObject {
        val out = JSONObject()
        if (src.has("\$schema") && !src.isNull("\$schema")) {
            val rawSchema = src.getString("\$schema")
            val nextSchema = if (rawSchema.endsWith(LEGACY_SCHEMA_SUFFIX)) {
                rawSchema.removeSuffix(LEGACY_SCHEMA_SUFFIX) + V1_SCHEMA_SUFFIX
            } else {
                rawSchema
            }
            out.put("\$schema", nextSchema)
        }
        out.put("version", CANONICAL_PROFILE_VERSION)
        src.optJSONObject("meta")?.let { out.put("meta", JSONObject(it.toString())) }

        val homeObj = JSONObject()
        copyNonEmptyArray(src, "order", homeObj, "order")
        copyNonEmptyArray(src, "hidden", homeObj, "hidden")
        copyNonEmptyArray(src, "shown", homeObj, "shown")
        src.optJSONObject("newApps")?.let { homeObj.put("newApps", JSONObject(it.toString())) }
        if (homeObj.length() > 0) out.put("home", homeObj)

        src.optJSONObject("labels")?.let { labels ->
            val itemsObj = migrateLabelsToItems(labels)
            if (itemsObj.length() > 0) out.put("items", itemsObj)
        }

        val appObj = migrateAppearance(src, fillDefaults = true)
        out.put("appearance", appObj)

        copyNonEmptyArray(src, "panels", out, "panels")
        src.optJSONObject("ambient")?.let { out.put("screenRest", JSONObject(it.toString())) }

        src.optJSONArray("devices")?.let { devicesArr ->
            if (devicesArr.length() > 0) {
                val migratedDevices = JSONArray()
                for (i in 0 until devicesArr.length()) {
                    val overlay = devicesArr.getJSONObject(i)
                    val migratedOverlay = JSONObject()
                        .put("id", overlay.getString("id"))
                        .put("match", JSONObject(overlay.getJSONObject("match").toString()))
                        .put("set", migrateFlatPatch(overlay.getJSONObject("set")))
                    migratedDevices.put(migratedOverlay)
                }
                out.put("devices", migratedDevices)
            }
        }
        return out
    }

    internal fun migrateFlatPatch(src: JSONObject): JSONObject {
        val out = JSONObject()

        val homeObj = JSONObject()
        if (src.has("order") && !src.isNull("order")) homeObj.put("order", JSONArray(src.getJSONArray("order").toString()))
        if (src.has("hidden") && !src.isNull("hidden")) homeObj.put("hidden", JSONArray(src.getJSONArray("hidden").toString()))
        if (src.has("shown") && !src.isNull("shown")) homeObj.put("shown", JSONArray(src.getJSONArray("shown").toString()))
        src.optJSONObject("newApps")?.let { homeObj.put("newApps", JSONObject(it.toString())) }
        if (homeObj.length() > 0) out.put("home", homeObj)

        src.optJSONObject("labels")?.let { labels ->
            val itemsObj = migrateLabelsToItems(labels)
            if (itemsObj.length() > 0) out.put("items", itemsObj)
        }

        val appObj = migrateAppearance(src, fillDefaults = false)
        if (appObj.length() > 0) out.put("appearance", appObj)

        if (src.has("panels") && !src.isNull("panels")) out.put("panels", JSONArray(src.getJSONArray("panels").toString()))
        src.optJSONObject("ambient")?.let { out.put("screenRest", JSONObject(it.toString())) }
        return out
    }

    private fun migrateLabelsToItems(labels: JSONObject): JSONObject {
        val items = JSONObject()
        val keys = labels.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (!labels.isNull(key)) {
                items.put(key, JSONObject().put("label", labels.getString(key)))
            }
        }
        return items
    }

    private fun migrateAppearance(src: JSONObject, fillDefaults: Boolean): JSONObject {
        val app = JSONObject()
        var theme: String? = null
        var impliedMode: String? = null
        if (src.has("theme") && !src.isNull("theme")) {
            when (val rawTheme = src.getString("theme")) {
                "spruce-night" -> {
                    theme = "glade"
                    impliedMode = "dark"
                }
                "warm-paper" -> {
                    theme = "hearth"
                    impliedMode = "light"
                }
                "lumen", "hearth", "glade", "filament" -> theme = rawTheme
                else -> theme = if (fillDefaults) "lumen" else null
            }
        } else if (fillDefaults) {
            theme = "lumen"
        }
        val explicitMode = if (src.has("colorMode") && !src.isNull("colorMode")) src.getString("colorMode") else null
        val mode = explicitMode ?: impliedMode ?: if (fillDefaults) "dark" else null

        theme?.let { app.put("theme", it) }
        mode?.let { app.put("colorMode", it) }
        if (src.has("layout") && !src.isNull("layout")) {
            app.put("layout", src.getString("layout"))
        } else if (fillDefaults) {
            app.put("layout", "grid")
        }
        if (src.has("railPosition") && !src.isNull("railPosition")) {
            app.put("railPosition", src.getString("railPosition"))
        } else if (fillDefaults) {
            app.put("railPosition", "left")
        }
        if (src.has("panelPlacement") && !src.isNull("panelPlacement")) {
            val placement = src.getString("panelPlacement")
            if (!fillDefaults || placement != "top") {
                app.put("panelPlacement", placement)
            }
        }
        return app
    }

    private fun copyNonEmptyArray(src: JSONObject, srcKey: String, dst: JSONObject, dstKey: String) {
        val arr = src.optJSONArray(srcKey) ?: return
        if (arr.length() > 0) dst.put(dstKey, JSONArray(arr.toString()))
    }
}
