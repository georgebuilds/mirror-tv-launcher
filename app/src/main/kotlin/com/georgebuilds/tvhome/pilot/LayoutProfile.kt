package com.georgebuilds.tvhome.pilot

import android.util.JsonReader
import android.util.JsonToken
import com.georgebuilds.tvhome.core.AmbientConfig
import com.georgebuilds.tvhome.core.AppearanceSchedule
import com.georgebuilds.tvhome.core.CANONICAL_PROFILE_VERSION
import com.georgebuilds.tvhome.core.DeviceMatch
import com.georgebuilds.tvhome.core.DeviceOverlay
import com.georgebuilds.tvhome.core.FieldPatch
import com.georgebuilds.tvhome.core.FleetDocument
import com.georgebuilds.tvhome.core.FleetProfile
import com.georgebuilds.tvhome.core.HomeAppearance
import com.georgebuilds.tvhome.core.HomeColorMode
import com.georgebuilds.tvhome.core.HomeFont
import com.georgebuilds.tvhome.core.HomeHeader
import com.georgebuilds.tvhome.core.HomeHeaderPatch
import com.georgebuilds.tvhome.core.HomeLayout
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.HomeSection
import com.georgebuilds.tvhome.core.HomeSections
import com.georgebuilds.tvhome.core.HomeTheme
import com.georgebuilds.tvhome.core.HookPanel
import com.georgebuilds.tvhome.core.ItemConfig
import com.georgebuilds.tvhome.core.ItemPatch
import com.georgebuilds.tvhome.core.NewAppPosition
import com.georgebuilds.tvhome.core.NewAppVisibility
import com.georgebuilds.tvhome.core.NewAppsPolicy
import com.georgebuilds.tvhome.core.PanelPlacement
import com.georgebuilds.tvhome.core.ProfileImport
import com.georgebuilds.tvhome.core.ProfileLabels
import com.georgebuilds.tvhome.core.ProfileMeta
import com.georgebuilds.tvhome.core.ProfilePatch
import com.georgebuilds.tvhome.core.RailPosition
import com.georgebuilds.tvhome.core.ScheduleDay
import com.georgebuilds.tvhome.core.SchedulePatch
import com.georgebuilds.tvhome.core.ScheduleWindow
import com.georgebuilds.tvhome.core.ScreenRestPatch
import com.georgebuilds.tvhome.core.TargetId
import com.georgebuilds.tvhome.core.TargetResolver
import com.georgebuilds.tvhome.core.ThumbnailFit
import com.georgebuilds.tvhome.core.ThumbnailRules
import com.georgebuilds.tvhome.core.ThumbnailSpec
import com.georgebuilds.tvhome.core.TileAppearance
import com.georgebuilds.tvhome.core.TileCornerRadius
import com.georgebuilds.tvhome.core.TileShadow
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer

internal object LayoutProfile {
    private const val MAX_BYTES = 512 * 1024

    private fun rejectCredentialKey(field: String) {
        require(!FleetProfile.isCredentialKey(field)) {
            "Credential fields are not allowed in profile files."
        }
    }

    private fun resolveTheme(value: String): HomeTheme =
        HomeTheme.entries.firstOrNull { it.value == value }
            ?: throw IllegalArgumentException("Unknown theme.")

    private fun resolveColorMode(value: String): HomeColorMode =
        HomeColorMode.entries.firstOrNull { it.value == value }
            ?: throw IllegalArgumentException("Unknown color mode.")

    private fun resolveLayout(value: String): HomeLayout =
        HomeLayout.entries.firstOrNull { it.value == value }
            ?: throw IllegalArgumentException("Unknown layout.")

    private fun resolveRail(value: String): RailPosition =
        RailPosition.entries.firstOrNull { it.value == value }
            ?: throw IllegalArgumentException("Unknown rail position.")

    private fun resolvePanelPlacement(value: String): PanelPlacement =
        PanelPlacement.entries.firstOrNull { it.value == value }
            ?: throw IllegalArgumentException("Unknown panel placement.")

    private fun resolveFont(value: String): HomeFont =
        HomeFont.of(value) ?: throw IllegalArgumentException("Unknown font.")

    private fun resolveRadius(value: String): TileCornerRadius =
        TileCornerRadius.of(value) ?: throw IllegalArgumentException("Unknown tile radius.")

    private fun resolveShadow(value: String): TileShadow =
        TileShadow.of(value) ?: throw IllegalArgumentException("Unknown tile shadow.")

    // ---- Serialization (canonical unified v1) ----

    private fun newAppsJson(policy: NewAppsPolicy): JSONObject = JSONObject()
        .put("tv", policy.tv.value)
        .put("standard", policy.standard.value)
        .put("position", policy.position.value)

    private fun screenRestJson(rest: AmbientConfig): JSONObject = JSONObject()
        .put("idleMinutes", rest.idleMinutes)
        .put("showClock", rest.showClock)
        .put("showPanels", rest.showPanels)

    private fun screenRestPatchJson(patch: ScreenRestPatch): JSONObject = JSONObject().apply {
        patch.idleMinutes?.let { put("idleMinutes", it) }
        patch.showClock?.let { put("showClock", it) }
        patch.showPanels?.let { put("showPanels", it) }
    }

    private fun headerJson(header: HomeHeader): JSONObject = JSONObject().apply {
        header.title?.let { put("title", it) }
        if (!header.showTitle) put("showTitle", false)
        header.subtitle?.let { put("subtitle", it) }
        if (!header.showSubtitle) put("showSubtitle", false)
    }

    private fun headerPatchJson(patch: HomeHeaderPatch): JSONObject = JSONObject().apply {
        when (val t = patch.title) {
            FieldPatch.Inherit -> Unit
            FieldPatch.Clear -> put("title", JSONObject.NULL)
            is FieldPatch.Set -> put("title", t.value)
        }
        patch.showTitle?.let { put("showTitle", it) }
        when (val s = patch.subtitle) {
            FieldPatch.Inherit -> Unit
            FieldPatch.Clear -> put("subtitle", JSONObject.NULL)
            is FieldPatch.Set -> put("subtitle", s.value)
        }
        patch.showSubtitle?.let { put("showSubtitle", it) }
    }

    private fun sectionJson(section: HomeSection): JSONObject = JSONObject()
        .put("id", section.id)
        .put("title", section.title)
        .apply { section.showLabels?.let { put("showLabels", it) } }
        .put("items", JSONArray(section.items))

    private fun thumbnailJsonValue(spec: ThumbnailSpec): Any = if (spec.isShorthand) {
        spec.source
    } else {
        JSONObject()
            .put("source", spec.source)
            .put("fit", spec.fit.value)
            .apply { spec.background?.let { put("background", it) } }
    }

    private fun itemConfigJson(cfg: ItemConfig): JSONObject = JSONObject().apply {
        cfg.label?.let { put("label", it) }
        cfg.thumbnail?.let { put("thumbnail", thumbnailJsonValue(it)) }
        cfg.showLabel?.let { put("showLabel", it) }
    }

    private fun itemsJson(items: Map<String, ItemConfig>): JSONObject {
        val map = JSONObject()
        for ((key, value) in items.toSortedMap()) {
            if (!value.isEmpty) map.put(key, itemConfigJson(value))
        }
        return map
    }

    private fun itemPatchJsonValue(patch: ItemPatch): Any {
        if (patch.clearsAll) return JSONObject.NULL
        return JSONObject().apply {
            when (val l = patch.label) {
                FieldPatch.Inherit -> Unit
                FieldPatch.Clear -> put("label", JSONObject.NULL)
                is FieldPatch.Set -> put("label", l.value)
            }
            when (val t = patch.thumbnail) {
                FieldPatch.Inherit -> Unit
                FieldPatch.Clear -> put("thumbnail", JSONObject.NULL)
                is FieldPatch.Set -> put("thumbnail", thumbnailJsonValue(t.value))
            }
            when (val s = patch.showLabel) {
                FieldPatch.Inherit -> Unit
                FieldPatch.Clear -> put("showLabel", JSONObject.NULL)
                is FieldPatch.Set -> put("showLabel", s.value)
            }
        }
    }

    private fun scheduleJson(windows: List<ScheduleWindow>): JSONArray = JSONArray().apply {
        for (window in windows) {
            put(
                JSONObject().apply {
                    put("id", window.id)
                    if (window.days != ScheduleDay.ALL) {
                        put("days", JSONArray(ScheduleDay.entries.filter { it in window.days }.map { it.value }))
                    }
                    put("from", window.fromText)
                    put("to", window.toText)
                    val setObj = JSONObject().apply {
                        window.set.theme?.let { put("theme", it.value) }
                        window.set.colorMode?.let { put("colorMode", it.value) }
                        window.set.screenRest?.takeUnless { it.isEmpty }?.let { put("screenRest", screenRestPatchJson(it)) }
                    }
                    put("set", setObj)
                },
            )
        }
    }

    fun patchDocument(patch: ProfilePatch): JSONObject = JSONObject().apply {
        val homeObj = JSONObject().apply {
            patch.order?.let { put("order", JSONArray(it)) }
            patch.sections?.let { put("sections", JSONArray(it.map(::sectionJson))) }
            when (val sf = patch.startFocus) {
                FieldPatch.Inherit -> Unit
                FieldPatch.Clear -> put("startFocus", JSONObject.NULL)
                is FieldPatch.Set -> put("startFocus", sf.value)
            }
            patch.header?.takeUnless { it.isEmpty }?.let { put("header", headerPatchJson(it)) }
            patch.hidden?.let { put("hidden", JSONArray(it.sorted())) }
            patch.shown?.let { put("shown", JSONArray(it.sorted())) }
            patch.newApps?.let { put("newApps", newAppsJson(it)) }
        }
        if (homeObj.length() > 0) put("home", homeObj)

        patch.items?.takeIf { it.isNotEmpty() }?.let { items ->
            val itemsObj = JSONObject()
            for ((key, value) in items.toSortedMap()) {
                itemsObj.put(key, itemPatchJsonValue(value))
            }
            put("items", itemsObj)
        }

        val appObj = JSONObject().apply {
            patch.theme?.let { put("theme", it.value) }
            patch.colorMode?.let { put("colorMode", it.value) }
            patch.layout?.let { put("layout", it.value) }
            patch.railPosition?.let { put("railPosition", it.value) }
            patch.panelPlacement?.let { put("panelPlacement", it.value) }
            patch.font?.let { put("font", if (it == HomeFont.THEME_DEFAULT) JSONObject.NULL else it.value) }
            val tilesObj = JSONObject().apply {
                patch.tileRadius?.let { put("radius", if (it == TileCornerRadius.THEME_DEFAULT) JSONObject.NULL else it.value) }
                patch.tileShadow?.let { put("shadow", if (it == TileShadow.THEME_DEFAULT) JSONObject.NULL else it.value) }
                patch.tileLabels?.let { put("showLabels", it) }
            }
            if (tilesObj.length() > 0) put("tiles", tilesObj)
        }
        if (appObj.length() > 0) put("appearance", appObj)

        patch.panels?.let { put("panels", JSONArray(it.map(PanelJson::document))) }
        patch.screenRest?.takeUnless { it.isEmpty }?.let { put("screenRest", screenRestPatchJson(it)) }
        patch.schedule?.let { put("schedule", scheduleJson(it)) }
    }

    private fun overlayDocument(overlay: DeviceOverlay): JSONObject {
        val matchObj = JSONObject().apply {
            overlay.match.tvName?.let { put("tvName", it) }
            overlay.match.deviceCodename?.let { put("deviceCodename", it) }
        }
        return JSONObject()
            .put("id", overlay.id)
            .put("match", matchObj)
            .put("set", patchDocument(overlay.set))
    }

    fun document(doc: FleetDocument): JSONObject {
        val profile = doc.base
        val homeObj = JSONObject().apply {
            if (profile.sections.isNotEmpty()) {
                put("sections", JSONArray(profile.sections.map(::sectionJson)))
            } else if (profile.order.isNotEmpty()) {
                put("order", JSONArray(profile.order))
            }
            profile.startFocus?.let { put("startFocus", it) }
            if (!profile.header.isDefault) put("header", headerJson(profile.header))
            if (profile.hidden.isNotEmpty()) put("hidden", JSONArray(profile.hidden.sorted()))
            if (profile.shown.isNotEmpty()) put("shown", JSONArray(profile.shown.sorted()))
            if (!profile.newApps.isDefault) put("newApps", newAppsJson(profile.newApps))
        }
        val appearanceObj = JSONObject()
            .put("theme", profile.appearance.theme.value)
            .put("colorMode", profile.appearance.colorMode.value)
            .put("layout", profile.appearance.layout.value)
            .put("railPosition", profile.appearance.railPosition.value)
            .apply {
                if (profile.appearance.panelPlacement != PanelPlacement.TOP) {
                    put("panelPlacement", profile.appearance.panelPlacement.value)
                }
                if (profile.appearance.font != HomeFont.THEME_DEFAULT) {
                    put("font", profile.appearance.font.value)
                }
                if (!profile.appearance.tiles.isDefault) {
                    val tilesObj = JSONObject().apply {
                        if (profile.appearance.tiles.radius != TileCornerRadius.THEME_DEFAULT) {
                            put("radius", profile.appearance.tiles.radius.value)
                        }
                        if (profile.appearance.tiles.shadow != TileShadow.THEME_DEFAULT) {
                            put("shadow", profile.appearance.tiles.shadow.value)
                        }
                        if (!profile.appearance.tiles.showLabels) {
                            put("showLabels", false)
                        }
                    }
                    if (tilesObj.length() > 0) put("tiles", tilesObj)
                }
            }

        return JSONObject()
            .apply { doc.schemaUrl?.let { put("\$schema", it) } }
            .put("version", CANONICAL_PROFILE_VERSION)
            .apply {
                val meta = doc.meta
                if (meta != null && !meta.isEmpty) {
                    val metaObj = JSONObject().apply {
                        meta.name?.let { put("name", it) }
                        meta.revision?.let { put("revision", it) }
                        meta.source?.let { put("source", it) }
                    }
                    put("meta", metaObj)
                }
            }
            .apply { if (homeObj.length() > 0) put("home", homeObj) }
            .apply {
                val itemsObj = itemsJson(profile.items)
                if (itemsObj.length() > 0) put("items", itemsObj)
            }
            .put("appearance", appearanceObj)
            .apply { if (profile.panels.isNotEmpty()) put("panels", JSONArray(profile.panels.map(PanelJson::document))) }
            .apply { if (!profile.screenRest.isDefault) put("screenRest", screenRestJson(profile.screenRest)) }
            .apply { if (profile.schedule.isNotEmpty()) put("schedule", scheduleJson(profile.schedule)) }
            .apply { if (doc.devices.isNotEmpty()) put("devices", JSONArray(doc.devices.map(::overlayDocument))) }
    }

    fun document(profile: HomeProfile): JSONObject = document(FleetDocument(base = profile))

    fun encode(doc: FleetDocument): ByteArray =
        (document(doc).toString(2) + "\n").toByteArray(Charsets.UTF_8)

    fun encode(profile: HomeProfile): ByteArray = encode(FleetDocument(base = profile))

    // ---- Internal Storage Deserialization (profiles_v4) ----

    private fun readStoredScreenRest(obj: JSONObject): AmbientConfig {
        val minutes = obj.optInt("idleMinutes", 0).takeIf(AmbientConfig::isAllowedIdleMinutes) ?: 0
        return AmbientConfig(
            idleMinutes = minutes,
            showClock = obj.optBoolean("showClock", true),
            showPanels = obj.optBoolean("showPanels", true),
        )
    }

    private fun readStoredScreenRestPatch(obj: JSONObject): ScreenRestPatch = ScreenRestPatch(
        idleMinutes = if (obj.has("idleMinutes") && !obj.isNull("idleMinutes")) {
            obj.optInt("idleMinutes", 0).takeIf(AmbientConfig::isAllowedIdleMinutes)
        } else {
            null
        },
        showClock = if (obj.has("showClock") && !obj.isNull("showClock")) obj.getBoolean("showClock") else null,
        showPanels = if (obj.has("showPanels") && !obj.isNull("showPanels")) obj.getBoolean("showPanels") else null,
    )

    private fun readStoredHeader(obj: JSONObject): HomeHeader = HomeHeader(
        title = if (obj.has("title") && !obj.isNull("title")) obj.getString("title") else null,
        showTitle = obj.optBoolean("showTitle", true),
        subtitle = if (obj.has("subtitle") && !obj.isNull("subtitle")) obj.getString("subtitle") else null,
        showSubtitle = obj.optBoolean("showSubtitle", true),
    )

    private fun readStoredHeaderPatch(obj: JSONObject): HomeHeaderPatch = HomeHeaderPatch(
        title = when {
            !obj.has("title") -> FieldPatch.Inherit
            obj.isNull("title") -> FieldPatch.Clear
            else -> FieldPatch.Set(obj.getString("title"))
        },
        showTitle = if (obj.has("showTitle") && !obj.isNull("showTitle")) obj.getBoolean("showTitle") else null,
        subtitle = when {
            !obj.has("subtitle") -> FieldPatch.Inherit
            obj.isNull("subtitle") -> FieldPatch.Clear
            else -> FieldPatch.Set(obj.getString("subtitle"))
        },
        showSubtitle = if (obj.has("showSubtitle") && !obj.isNull("showSubtitle")) obj.getBoolean("showSubtitle") else null,
    )

    private fun readStoredNewApps(obj: JSONObject): NewAppsPolicy = NewAppsPolicy(
        tv = NewAppVisibility.entries.firstOrNull { it.value == obj.optString("tv") } ?: NewAppVisibility.SHOW,
        standard = NewAppVisibility.entries.firstOrNull { it.value == obj.optString("standard") } ?: NewAppVisibility.HIDE,
        position = NewAppPosition.entries.firstOrNull { it.value == obj.optString("position") } ?: NewAppPosition.END,
    )

    private fun readStoredSections(arr: JSONArray): List<HomeSection> = List(arr.length()) { index ->
        val obj = arr.getJSONObject(index)
        val itemsArr = obj.optJSONArray("items")
        val items = if (itemsArr != null) List(itemsArr.length(), itemsArr::getString) else emptyList()
        HomeSection(
            id = obj.getString("id"),
            title = obj.getString("title"),
            showLabels = if (obj.has("showLabels") && !obj.isNull("showLabels")) obj.getBoolean("showLabels") else null,
            items = items,
        )
    }

    private fun readStoredThumbnail(raw: Any): ThumbnailSpec? = when (raw) {
        is String -> ThumbnailSpec(source = raw)
        is JSONObject -> ThumbnailSpec(
            source = raw.getString("source"),
            fit = ThumbnailFit.of(raw.optString("fit", "cover")) ?: ThumbnailFit.COVER,
            background = if (raw.has("background") && !raw.isNull("background")) raw.getString("background") else null,
        )
        else -> null
    }

    private fun readStoredItems(obj: JSONObject): Map<String, ItemConfig> {
        val out = linkedMapOf<String, ItemConfig>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val entry = obj.optJSONObject(key) ?: continue
            val cfg = ItemConfig(
                label = if (entry.has("label") && !entry.isNull("label")) entry.getString("label") else null,
                thumbnail = if (entry.has("thumbnail") && !entry.isNull("thumbnail")) {
                    readStoredThumbnail(entry.get("thumbnail"))
                } else {
                    null
                },
                showLabel = if (entry.has("showLabel") && !entry.isNull("showLabel")) entry.getBoolean("showLabel") else null,
            )
            if (!cfg.isEmpty) out[key] = cfg
        }
        return out.toMap()
    }

    private fun readStoredItemPatches(obj: JSONObject): Map<String, ItemPatch> {
        val out = linkedMapOf<String, ItemPatch>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (obj.isNull(key)) {
                out[key] = ItemPatch.CLEAR_ALL
                continue
            }
            val entry = obj.optJSONObject(key) ?: continue
            out[key] = ItemPatch(
                label = when {
                    !entry.has("label") -> FieldPatch.Inherit
                    entry.isNull("label") -> FieldPatch.Clear
                    else -> FieldPatch.Set(entry.getString("label"))
                },
                thumbnail = when {
                    !entry.has("thumbnail") -> FieldPatch.Inherit
                    entry.isNull("thumbnail") -> FieldPatch.Clear
                    else -> readStoredThumbnail(entry.get("thumbnail"))?.let { FieldPatch.Set(it) } ?: FieldPatch.Inherit
                },
                showLabel = when {
                    !entry.has("showLabel") -> FieldPatch.Inherit
                    entry.isNull("showLabel") -> FieldPatch.Clear
                    else -> FieldPatch.Set(entry.getBoolean("showLabel"))
                },
            )
        }
        return out.toMap()
    }

    private fun readStoredSchedule(arr: JSONArray): List<ScheduleWindow> = List(arr.length()) { index ->
        val obj = arr.getJSONObject(index)
        val daysArr = obj.optJSONArray("days")
        val days = if (daysArr == null || daysArr.length() == 0) {
            ScheduleDay.ALL
        } else {
            List(daysArr.length()) { i -> ScheduleDay.of(daysArr.getString(i))!! }.toSet()
        }
        val setObj = obj.getJSONObject("set")
        ScheduleWindow(
            id = obj.getString("id"),
            days = days,
            fromMinutes = AppearanceSchedule.parseTime(obj.getString("from"))!!,
            toMinutes = AppearanceSchedule.parseTime(obj.getString("to"))!!,
            set = SchedulePatch(
                theme = if (setObj.has("theme") && !setObj.isNull("theme")) resolveTheme(setObj.getString("theme")) else null,
                colorMode = if (setObj.has("colorMode") && !setObj.isNull("colorMode")) {
                    resolveColorMode(setObj.getString("colorMode"))
                } else {
                    null
                },
                screenRest = setObj.optJSONObject("screenRest")?.let(::readStoredScreenRestPatch),
            ),
        )
    }

    fun readStored(document: JSONObject): HomeProfile {
        val homeObj = document.optJSONObject("home")
        val sections = homeObj?.optJSONArray("sections")?.let(::readStoredSections).orEmpty()
        val order = if (sections.isEmpty()) {
            homeObj?.optJSONArray("order")?.let { arr -> List(arr.length(), arr::getString) }.orEmpty()
        } else {
            emptyList()
        }
        val startFocus = if (homeObj != null && homeObj.has("startFocus") && !homeObj.isNull("startFocus")) {
            homeObj.getString("startFocus")
        } else {
            null
        }
        val header = homeObj?.optJSONObject("header")?.let(::readStoredHeader) ?: HomeHeader.DEFAULT
        val hidden = homeObj?.optJSONArray("hidden")?.let { arr -> List(arr.length(), arr::getString).toSet() }.orEmpty()
        val shown = homeObj?.optJSONArray("shown")?.let { arr -> List(arr.length(), arr::getString).toSet() }.orEmpty()
        val newApps = homeObj?.optJSONObject("newApps")?.let(::readStoredNewApps) ?: NewAppsPolicy()

        val items = document.optJSONObject("items")?.let(::readStoredItems).orEmpty()
        val appObj = document.optJSONObject("appearance")
        val tilesObj = appObj?.optJSONObject("tiles")
        val appearance = HomeAppearance(
            theme = appObj?.optString("theme", "lumen")?.let { resolveTheme(it.ifEmpty { "lumen" }) } ?: HomeTheme.LUMEN,
            colorMode = appObj?.optString("colorMode", "dark")?.let { resolveColorMode(it.ifEmpty { "dark" }) } ?: HomeColorMode.DARK,
            layout = appObj?.optString("layout", "grid")?.let { resolveLayout(it.ifEmpty { "grid" }) } ?: HomeLayout.GRID,
            railPosition = appObj?.optString("railPosition", "left")?.let { resolveRail(it.ifEmpty { "left" }) } ?: RailPosition.LEFT,
            panelPlacement = appObj?.optString("panelPlacement", "top")?.let { resolvePanelPlacement(it.ifEmpty { "top" }) }
                ?: PanelPlacement.TOP,
            font = appObj?.optString("font", "")?.takeIf(String::isNotEmpty)?.let(::resolveFont)
                    ?: HomeFont.THEME_DEFAULT,
            tiles = TileAppearance(
                radius = tilesObj?.optString("radius", "")?.takeIf(String::isNotEmpty)?.let(::resolveRadius)
                    ?: TileCornerRadius.THEME_DEFAULT,
                shadow = tilesObj?.optString("shadow", "")?.takeIf(String::isNotEmpty)?.let(::resolveShadow)
                    ?: TileShadow.THEME_DEFAULT,
                showLabels = tilesObj?.optBoolean("showLabels", true) ?: true,
            ),
        )
        val panels = document.optJSONArray("panels")?.let(PanelJson::readStoredPanels).orEmpty()
        val screenRest = document.optJSONObject("screenRest")?.let(::readStoredScreenRest) ?: AmbientConfig.DEFAULT
        val schedule = document.optJSONArray("schedule")?.let(::readStoredSchedule).orEmpty()
        return HomeProfile(
            order = order,
            sections = sections,
            startFocus = startFocus,
            header = header,
            appearance = appearance,
            panels = panels,
            hidden = hidden,
            shown = shown,
            items = items,
            screenRest = screenRest,
            schedule = schedule,
            newApps = newApps,
        )
    }

    fun readStoredPatch(obj: JSONObject): ProfilePatch {
        val homeObj = obj.optJSONObject("home")
        val sections = homeObj?.optJSONArray("sections")?.let(::readStoredSections)
        val order = if (sections == null && homeObj != null && homeObj.has("order") && !homeObj.isNull("order")) {
            val arr = homeObj.getJSONArray("order")
            List(arr.length(), arr::getString)
        } else {
            null
        }
        val startFocus = when {
            homeObj == null || !homeObj.has("startFocus") -> FieldPatch.Inherit
            homeObj.isNull("startFocus") -> FieldPatch.Clear
            else -> FieldPatch.Set(homeObj.getString("startFocus"))
        }
        val header = homeObj?.optJSONObject("header")?.let(::readStoredHeaderPatch)?.takeUnless { it.isEmpty }
        val hidden = if (homeObj != null && homeObj.has("hidden") && !homeObj.isNull("hidden")) {
            val arr = homeObj.getJSONArray("hidden")
            List(arr.length(), arr::getString).toSet()
        } else {
            null
        }
        val shown = if (homeObj != null && homeObj.has("shown") && !homeObj.isNull("shown")) {
            val arr = homeObj.getJSONArray("shown")
            List(arr.length(), arr::getString).toSet()
        } else {
            null
        }
        val newApps = homeObj?.optJSONObject("newApps")?.let(::readStoredNewApps)
        val items = obj.optJSONObject("items")?.let(::readStoredItemPatches)?.takeIf { it.isNotEmpty() }

        val appObj = obj.optJSONObject("appearance")
        val tilesObj = appObj?.optJSONObject("tiles")
        val panels = obj.optJSONArray("panels")?.let(PanelJson::readStoredPanels)
        val screenRest = obj.optJSONObject("screenRest")?.let(::readStoredScreenRestPatch)?.takeUnless { it.isEmpty }
        val schedule = obj.optJSONArray("schedule")?.let(::readStoredSchedule)

        return ProfilePatch(
            order = order,
            sections = sections,
            startFocus = startFocus,
            header = header,
            hidden = hidden,
            shown = shown,
            newApps = newApps,
            items = items,
            theme = if (appObj != null && appObj.has("theme") && !appObj.isNull("theme")) resolveTheme(appObj.getString("theme")) else null,
            colorMode = if (appObj != null && appObj.has("colorMode") && !appObj.isNull("colorMode")) {
                resolveColorMode(appObj.getString("colorMode"))
            } else {
                null
            },
            layout = if (appObj != null && appObj.has("layout") && !appObj.isNull("layout")) {
                resolveLayout(appObj.getString("layout"))
            } else {
                null
            },
            railPosition = if (appObj != null && appObj.has("railPosition") && !appObj.isNull("railPosition")) {
                resolveRail(appObj.getString("railPosition"))
            } else {
                null
            },
            panelPlacement = if (appObj != null && appObj.has("panelPlacement") && !appObj.isNull("panelPlacement")) {
                resolvePanelPlacement(appObj.getString("panelPlacement"))
            } else {
                null
            },
            font = storedStyle(appObj, "font", HomeFont.THEME_DEFAULT, ::resolveFont),
            tileRadius = storedStyle(tilesObj, "radius", TileCornerRadius.THEME_DEFAULT, ::resolveRadius),
            tileShadow = storedStyle(tilesObj, "shadow", TileShadow.THEME_DEFAULT, ::resolveShadow),
            tileLabels = if (tilesObj != null && tilesObj.has("showLabels") && !tilesObj.isNull("showLabels")) {
                tilesObj.getBoolean("showLabels")
            } else {
                null
            },
            panels = panels,
            screenRest = screenRest,
            schedule = schedule,
        )
    }

    fun readStoredDocument(document: JSONObject): FleetDocument {
        val schemaUrl = if (document.has("\$schema") && !document.isNull("\$schema")) {
            document.getString("\$schema")
        } else {
            null
        }
        val meta = document.optJSONObject("meta")?.let { obj ->
            ProfileMeta(
                name = if (obj.has("name") && !obj.isNull("name")) obj.getString("name") else null,
                revision = if (obj.has("revision") && !obj.isNull("revision")) obj.getString("revision") else null,
                source = if (obj.has("source") && !obj.isNull("source")) obj.getString("source") else null,
            ).takeUnless { it.isEmpty }
        }
        val devices = document.optJSONArray("devices")?.let { arr ->
            List(arr.length()) { index ->
                val obj = arr.getJSONObject(index)
                val matchObj = obj.getJSONObject("match")
                val match = DeviceMatch(
                    tvName = if (matchObj.has("tvName") && !matchObj.isNull("tvName")) matchObj.getString("tvName") else null,
                    deviceCodename = if (matchObj.has("deviceCodename") && !matchObj.isNull("deviceCodename")) {
                        matchObj.getString("deviceCodename")
                    } else {
                        null
                    },
                )
                DeviceOverlay(
                    id = obj.getString("id"),
                    match = match,
                    set = readStoredPatch(obj.getJSONObject("set")),
                )
            }
        }.orEmpty()
        return FleetDocument(
            schemaUrl = schemaUrl,
            meta = meta,
            base = readStored(document),
            devices = devices,
        )
    }

    // ---- Strict External Input Validation (JsonReader) ----

    internal fun checkStrings(source: String) {
        var quoted = false
        var i = 0
        while (i < source.length) {
            val ch = source[i++]
            if (ch == '"') quoted = !quoted
            else if (quoted && ch == '\\') {
                require(i < source.length) { "Incomplete JSON escape." }
                val escape = source[i++]
                if (escape == 'u') {
                    require(i + 4 <= source.length && source.substring(i, i + 4).all { it in "0123456789abcdefABCDEF" }) {
                        "Invalid Unicode escape."
                    }
                    i += 4
                } else require(escape in "\"\\/bfnrt") { "Invalid JSON escape." }
            } else if (quoted) require(ch >= ' ') { "Unexpected control character." }
        }
    }

    private fun readTargetList(reader: JsonReader, allowInput: Boolean, label: String): LinkedHashSet<String> {
        require(reader.peek() == JsonToken.BEGIN_ARRAY) { "Expected a $label array." }
        val ids = linkedSetOf<String>()
        reader.beginArray()
        while (reader.hasNext()) {
            require(reader.peek() == JsonToken.STRING) { "Expected a target ID in $label." }
            val id = reader.nextString()
            val valid = if (allowInput) TargetId.isValidTarget(id) else (TargetId.isComponent(id) || TargetId.isPackageTarget(id))
            require(valid && ids.add(id)) { "Invalid or duplicate target ID in $label." }
        }
        reader.endArray()
        return ids
    }

    private fun readSections(reader: JsonReader): List<HomeSection> {
        require(reader.peek() == JsonToken.BEGIN_ARRAY) { "Expected a sections array." }
        val sections = mutableListOf<HomeSection>()
        val seenIds = mutableSetOf<String>()
        val seenItems = mutableSetOf<String>()
        reader.beginArray()
        while (reader.hasNext()) {
            require(sections.size < HomeSections.MAX_SECTIONS) { "Use at most ${HomeSections.MAX_SECTIONS} sections." }
            require(reader.peek() == JsonToken.BEGIN_OBJECT) { "Expected a section object." }
            var id: String? = null
            var title: String? = null
            var showLabels: Boolean? = null
            var items: List<String>? = null
            val seenFields = mutableSetOf<String>()
            reader.beginObject()
            while (reader.hasNext()) {
                val field = reader.nextName()
                rejectCredentialKey(field)
                require(seenFields.add(field)) { "Duplicate section field: $field." }
                when (field) {
                    "id" -> {
                        require(reader.peek() == JsonToken.STRING) { "Expected a section ID." }
                        val value = reader.nextString()
                        require(HomeSections.isValidSectionId(value) && seenIds.add(value)) {
                            "Invalid or duplicate section ID."
                        }
                        id = value
                    }
                    "title" -> {
                        require(reader.peek() == JsonToken.STRING) { "Expected a section title." }
                        title = HomeSections.sanitizeTitle(reader.nextString())
                            ?: throw IllegalArgumentException("Invalid section title.")
                    }
                    "showLabels" -> {
                        require(reader.peek() == JsonToken.BOOLEAN) { "Expected boolean for section showLabels." }
                        showLabels = reader.nextBoolean()
                    }
                    "items" -> {
                        val list = readTargetList(reader, allowInput = true, label = "section items")
                        for (item in list) {
                            require(seenItems.add(item)) { "Duplicate target across sections." }
                        }
                        items = list.toList()
                    }
                    else -> throw IllegalArgumentException("Unexpected section field: $field.")
                }
            }
            reader.endObject()
            require(id != null && title != null && items != null) { "Incomplete section." }
            sections += HomeSection(id = id, title = title, showLabels = showLabels, items = items)
        }
        reader.endArray()
        require(sections.isNotEmpty()) { "Sections array must not be empty." }
        return sections
    }

    private fun readHeader(reader: JsonReader, allowNull: Boolean): HomeHeaderPatch {
        require(reader.peek() == JsonToken.BEGIN_OBJECT) { "Expected a header object." }
        var title: FieldPatch<String> = FieldPatch.Inherit
        var showTitle: Boolean? = null
        var subtitle: FieldPatch<String> = FieldPatch.Inherit
        var showSubtitle: Boolean? = null
        val seen = mutableSetOf<String>()
        reader.beginObject()
        while (reader.hasNext()) {
            val field = reader.nextName()
            rejectCredentialKey(field)
            require(seen.add(field)) { "Duplicate header field: $field." }
            when (field) {
                "title" -> {
                    if (reader.peek() == JsonToken.NULL) {
                        require(allowNull) { "Header title cannot be null in base profile." }
                        reader.nextNull()
                        title = FieldPatch.Clear
                    } else {
                        require(reader.peek() == JsonToken.STRING) { "Expected a header title string." }
                        val sanitized = HomeHeader.sanitizeTitle(reader.nextString())
                            ?: throw IllegalArgumentException("Invalid header title.")
                        title = FieldPatch.Set(sanitized)
                    }
                }
                "showTitle" -> {
                    require(reader.peek() == JsonToken.BOOLEAN) { "Expected boolean for showTitle." }
                    showTitle = reader.nextBoolean()
                }
                "subtitle" -> {
                    if (reader.peek() == JsonToken.NULL) {
                        require(allowNull) { "Header subtitle cannot be null in base profile." }
                        reader.nextNull()
                        subtitle = FieldPatch.Clear
                    } else {
                        require(reader.peek() == JsonToken.STRING) { "Expected a header subtitle string." }
                        val sanitized = HomeHeader.sanitizeSubtitle(reader.nextString())
                            ?: throw IllegalArgumentException("Invalid header subtitle.")
                        subtitle = FieldPatch.Set(sanitized)
                    }
                }
                "showSubtitle" -> {
                    require(reader.peek() == JsonToken.BOOLEAN) { "Expected boolean for showSubtitle." }
                    showSubtitle = reader.nextBoolean()
                }
                else -> throw IllegalArgumentException("Unexpected header field: $field.")
            }
        }
        reader.endObject()
        return HomeHeaderPatch(title = title, showTitle = showTitle, subtitle = subtitle, showSubtitle = showSubtitle)
    }

    private fun readVisibility(reader: JsonReader): NewAppVisibility {
        require(reader.peek() == JsonToken.STRING) { "Expected show or hide in newApps." }
        val value = reader.nextString()
        return NewAppVisibility.entries.firstOrNull { it.value == value }
            ?: throw IllegalArgumentException("Expected show or hide in newApps.")
    }

    private fun readNewApps(reader: JsonReader): NewAppsPolicy {
        require(reader.peek() == JsonToken.BEGIN_OBJECT) { "Expected a newApps object." }
        var policy = NewAppsPolicy()
        val seen = mutableSetOf<String>()
        reader.beginObject()
        while (reader.hasNext()) {
            val field = reader.nextName()
            rejectCredentialKey(field)
            require(seen.add(field)) { "Duplicate newApps field: $field." }
            policy = when (field) {
                "tv" -> policy.copy(tv = readVisibility(reader))
                "standard" -> policy.copy(standard = readVisibility(reader))
                "position" -> {
                    require(reader.peek() == JsonToken.STRING) { "Expected end or start in newApps position." }
                    val value = reader.nextString()
                    policy.copy(
                        position = NewAppPosition.entries.firstOrNull { it.value == value }
                            ?: throw IllegalArgumentException("Expected end or start in newApps position."),
                    )
                }
                else -> throw IllegalArgumentException("Unexpected newApps field: $field.")
            }
        }
        reader.endObject()
        return policy
    }

    private data class ParsedHome(
        val order: List<String>? = null,
        val sections: List<HomeSection>? = null,
        val startFocus: FieldPatch<String> = FieldPatch.Inherit,
        val header: HomeHeaderPatch? = null,
        val hidden: Set<String>? = null,
        val shown: Set<String>? = null,
        val newApps: NewAppsPolicy? = null,
    )

    private fun readHome(reader: JsonReader, allowNull: Boolean): ParsedHome {
        require(reader.peek() == JsonToken.BEGIN_OBJECT) { "Expected a home object." }
        var order: List<String>? = null
        var sections: List<HomeSection>? = null
        var startFocus: FieldPatch<String> = FieldPatch.Inherit
        var header: HomeHeaderPatch? = null
        var hidden: Set<String>? = null
        var shown: Set<String>? = null
        var newApps: NewAppsPolicy? = null
        val seen = mutableSetOf<String>()
        reader.beginObject()
        while (reader.hasNext()) {
            val field = reader.nextName()
            rejectCredentialKey(field)
            require(seen.add(field)) { "Duplicate home field: $field." }
            when (field) {
                "order" -> order = readTargetList(reader, allowInput = true, label = "order").toList()
                "sections" -> sections = readSections(reader)
                "startFocus" -> {
                    if (reader.peek() == JsonToken.NULL) {
                        require(allowNull) { "startFocus cannot be null in base profile." }
                        reader.nextNull()
                        startFocus = FieldPatch.Clear
                    } else {
                        require(reader.peek() == JsonToken.STRING) { "Expected a startFocus string." }
                        val value = reader.nextString()
                        val validSyntax = TargetId.isValidTarget(value) || TargetId.isSectionRef(value)
                        require(validSyntax) { "Invalid startFocus target." }
                        startFocus = FieldPatch.Set(value)
                    }
                }
                "header" -> header = readHeader(reader, allowNull)
                "hidden" -> hidden = readTargetList(reader, allowInput = true, label = "hidden")
                "shown" -> shown = readTargetList(reader, allowInput = false, label = "shown")
                "newApps" -> newApps = readNewApps(reader)
                else -> throw IllegalArgumentException("Unexpected home field: $field.")
            }
        }
        reader.endObject()
        require(order == null || sections == null) { "home cannot combine order and sections." }
        if (!allowNull && startFocus is FieldPatch.Set) {
            require(HomeSections.isValidStartFocus(startFocus.value, sections.orEmpty())) {
                "startFocus references a section that does not exist."
            }
        }
        if (hidden != null && shown != null) {
            require(hidden.none { it in shown }) { "A component ID cannot appear in both hidden and shown." }
            require(!TargetResolver.hasPackageConflict(hidden, shown)) {
                "A package target and an app from the same package cannot be both hidden and shown."
            }
        }
        return ParsedHome(
            order = order,
            sections = sections,
            startFocus = startFocus,
            header = header,
            hidden = hidden,
            shown = shown,
            newApps = newApps,
        )
    }

    private fun readThumbnailSpec(reader: JsonReader): ThumbnailSpec {
        if (reader.peek() == JsonToken.STRING) {
            val source = reader.nextString()
            require(ThumbnailRules.parseSource(source) != null) { "Invalid thumbnail source." }
            return ThumbnailSpec(source = source)
        }
        require(reader.peek() == JsonToken.BEGIN_OBJECT) { "Expected a thumbnail string or object." }
        var source: String? = null
        var fit = ThumbnailFit.COVER
        var background: String? = null
        val seen = mutableSetOf<String>()
        reader.beginObject()
        while (reader.hasNext()) {
            val field = reader.nextName()
            rejectCredentialKey(field)
            require(seen.add(field)) { "Duplicate thumbnail field: $field." }
            when (field) {
                "source" -> {
                    require(reader.peek() == JsonToken.STRING) { "Expected a thumbnail source string." }
                    val raw = reader.nextString()
                    require(ThumbnailRules.parseSource(raw) != null) { "Invalid thumbnail source." }
                    source = raw
                }
                "fit" -> {
                    require(reader.peek() == JsonToken.STRING) { "Expected cover or contain for thumbnail fit." }
                    fit = ThumbnailFit.of(reader.nextString())
                        ?: throw IllegalArgumentException("Expected cover or contain for thumbnail fit.")
                }
                "background" -> {
                    require(reader.peek() == JsonToken.STRING) { "Expected a #RRGGBB thumbnail background." }
                    val hex = reader.nextString()
                    require(ThumbnailRules.isValidBackground(hex)) { "Invalid thumbnail background color." }
                    background = hex
                }
                else -> throw IllegalArgumentException("Unexpected thumbnail field: $field.")
            }
        }
        reader.endObject()
        require(source != null) { "Thumbnail object requires source." }
        return ThumbnailSpec(source = source, fit = fit, background = background)
    }

    private fun readItemsPatchMap(reader: JsonReader, allowNull: Boolean): LinkedHashMap<String, ItemPatch> {
        require(reader.peek() == JsonToken.BEGIN_OBJECT) { "Expected an items object." }
        val items = linkedMapOf<String, ItemPatch>()
        var thumbCount = 0
        reader.beginObject()
        while (reader.hasNext()) {
            val key = reader.nextName()
            require(key !in items) { "Duplicate items key." }
            require(items.size < ProfileLabels.MAX_ENTRIES) { "Use at most ${ProfileLabels.MAX_ENTRIES} custom items." }
            require(TargetId.isValidTarget(key)) { "Invalid items target ID." }
            if (reader.peek() == JsonToken.NULL) {
                require(allowNull) { "Item entry cannot be null in base profile." }
                reader.nextNull()
                items[key] = ItemPatch.CLEAR_ALL
                continue
            }
            require(reader.peek() == JsonToken.BEGIN_OBJECT) { "Expected an item customization object." }
            var label: FieldPatch<String> = FieldPatch.Inherit
            var thumbnail: FieldPatch<ThumbnailSpec> = FieldPatch.Inherit
            var showLabel: FieldPatch<Boolean> = FieldPatch.Inherit
            val seenFields = mutableSetOf<String>()
            reader.beginObject()
            while (reader.hasNext()) {
                val field = reader.nextName()
                rejectCredentialKey(field)
                require(seenFields.add(field)) { "Duplicate item field: $field." }
                when (field) {
                    "label" -> {
                        if (reader.peek() == JsonToken.NULL) {
                            require(allowNull) { "Item label cannot be null in base profile." }
                            reader.nextNull()
                            label = FieldPatch.Clear
                        } else {
                            require(reader.peek() == JsonToken.STRING) { "Expected a custom label string." }
                            val sanitized = ProfileLabels.sanitize(reader.nextString())
                                ?: throw IllegalArgumentException("Invalid custom label.")
                            label = FieldPatch.Set(sanitized)
                        }
                    }
                    "thumbnail" -> {
                        if (reader.peek() == JsonToken.NULL) {
                            require(allowNull) { "Item thumbnail cannot be null in base profile." }
                            reader.nextNull()
                            thumbnail = FieldPatch.Clear
                        } else {
                            val spec = readThumbnailSpec(reader)
                            thumbCount++
                            require(thumbCount <= ThumbnailRules.MAX_THUMBNAILS) {
                                "Use at most ${ThumbnailRules.MAX_THUMBNAILS} custom thumbnails."
                            }
                            thumbnail = FieldPatch.Set(spec)
                        }
                    }
                    "showLabel" -> {
                        if (reader.peek() == JsonToken.NULL) {
                            require(allowNull) { "Item showLabel cannot be null in base profile." }
                            reader.nextNull()
                            showLabel = FieldPatch.Clear
                        } else {
                            require(reader.peek() == JsonToken.BOOLEAN) { "Expected boolean for showLabel." }
                            showLabel = FieldPatch.Set(reader.nextBoolean())
                        }
                    }
                    else -> throw IllegalArgumentException("Unexpected item field: $field.")
                }
            }
            reader.endObject()
            require(seenFields.isNotEmpty()) { "Item customization object must not be empty." }
            items[key] = ItemPatch(label = label, thumbnail = thumbnail, showLabel = showLabel)
        }
        reader.endObject()
        return items
    }

    private data class ParsedAppearance(
        val theme: HomeTheme? = null,
        val colorMode: HomeColorMode? = null,
        val layout: HomeLayout? = null,
        val railPosition: RailPosition? = null,
        val panelPlacement: PanelPlacement? = null,
        val font: HomeFont? = null,
        val tileRadius: TileCornerRadius? = null,
        val tileShadow: TileShadow? = null,
        val tileLabels: Boolean? = null,
    )

    private fun <T> readStyle(reader: JsonReader, allowReset: Boolean, reset: T, parse: (String) -> T): T {
        if (allowReset && reader.peek() == JsonToken.NULL) {
            reader.nextNull()
            return reset
        }
        require(reader.peek() == JsonToken.STRING) { "Expected a style name." }
        return parse(reader.nextString())
    }

    private fun <T> storedStyle(obj: JSONObject?, key: String, reset: T, parse: (String) -> T): T? =
        when {
            obj == null || !obj.has(key) -> null
            obj.isNull(key) -> reset
            else -> parse(obj.getString(key))
        }

    private fun readAppearance(reader: JsonReader, allowReset: Boolean = false): ParsedAppearance {
        require(reader.peek() == JsonToken.BEGIN_OBJECT) { "Expected an appearance object." }
        var theme: HomeTheme? = null
        var colorMode: HomeColorMode? = null
        var layout: HomeLayout? = null
        var rail: RailPosition? = null
        var placement: PanelPlacement? = null
        var font: HomeFont? = null
        var tileRadius: TileCornerRadius? = null
        var tileShadow: TileShadow? = null
        var tileLabels: Boolean? = null
        val seen = mutableSetOf<String>()
        reader.beginObject()
        while (reader.hasNext()) {
            val field = reader.nextName()
            rejectCredentialKey(field)
            require(seen.add(field)) { "Duplicate appearance field: $field." }
            when (field) {
                "theme" -> {
                    require(reader.peek() == JsonToken.STRING) { "Expected a theme name." }
                    theme = resolveTheme(reader.nextString())
                }
                "colorMode" -> {
                    require(reader.peek() == JsonToken.STRING) { "Expected a color mode name." }
                    colorMode = resolveColorMode(reader.nextString())
                }
                "layout" -> {
                    require(reader.peek() == JsonToken.STRING) { "Expected a layout name." }
                    layout = resolveLayout(reader.nextString())
                }
                "railPosition" -> {
                    require(reader.peek() == JsonToken.STRING) { "Expected a rail position name." }
                    rail = resolveRail(reader.nextString())
                }
                "panelPlacement" -> {
                    require(reader.peek() == JsonToken.STRING) { "Expected a panel placement name." }
                    placement = resolvePanelPlacement(reader.nextString())
                }
                "font" -> {
                    font = readStyle(reader, allowReset, HomeFont.THEME_DEFAULT, ::resolveFont)
                }
                "tiles" -> {
                    require(reader.peek() == JsonToken.BEGIN_OBJECT) { "Expected a tiles object." }
                    val tileSeen = mutableSetOf<String>()
                    reader.beginObject()
                    while (reader.hasNext()) {
                        val tf = reader.nextName()
                        rejectCredentialKey(tf)
                        require(tileSeen.add(tf)) { "Duplicate tiles field: $tf." }
                        when (tf) {
                            "radius" -> {
                                tileRadius = readStyle(reader, allowReset, TileCornerRadius.THEME_DEFAULT, ::resolveRadius)
                            }
                            "shadow" -> {
                                tileShadow = readStyle(reader, allowReset, TileShadow.THEME_DEFAULT, ::resolveShadow)
                            }
                            "showLabels" -> {
                                require(reader.peek() == JsonToken.BOOLEAN) { "Expected boolean for tiles.showLabels." }
                                tileLabels = reader.nextBoolean()
                            }
                            else -> throw IllegalArgumentException("Unexpected tiles field: $tf.")
                        }
                    }
                    reader.endObject()
                }
                else -> throw IllegalArgumentException("Unexpected appearance field: $field.")
            }
        }
        reader.endObject()
        return ParsedAppearance(
            theme = theme,
            colorMode = colorMode,
            layout = layout,
            railPosition = rail,
            panelPlacement = placement,
            font = font,
            tileRadius = tileRadius,
            tileShadow = tileShadow,
            tileLabels = tileLabels,
        )
    }

    private fun readScreenRestPatch(reader: JsonReader): ScreenRestPatch {
        require(reader.peek() == JsonToken.BEGIN_OBJECT) { "Expected a screenRest object." }
        var idleMinutes: Int? = null
        var showClock: Boolean? = null
        var showPanels: Boolean? = null
        val seen = mutableSetOf<String>()
        reader.beginObject()
        while (reader.hasNext()) {
            val field = reader.nextName()
            rejectCredentialKey(field)
            require(seen.add(field)) { "Duplicate screenRest field: $field." }
            when (field) {
                "idleMinutes" -> {
                    require(reader.peek() == JsonToken.NUMBER) { "Unsupported screenRest idleMinutes." }
                    idleMinutes = when (reader.nextString()) {
                        "0" -> 0
                        "5" -> 5
                        "10" -> 10
                        "15" -> 15
                        "30" -> 30
                        else -> throw IllegalArgumentException("Unsupported screenRest idleMinutes.")
                    }
                }
                "showClock" -> {
                    require(reader.peek() == JsonToken.BOOLEAN) { "Expected boolean for showClock." }
                    showClock = reader.nextBoolean()
                }
                "showPanels" -> {
                    require(reader.peek() == JsonToken.BOOLEAN) { "Expected boolean for showPanels." }
                    showPanels = reader.nextBoolean()
                }
                else -> throw IllegalArgumentException("Unexpected screenRest field: $field.")
            }
        }
        reader.endObject()
        return ScreenRestPatch(idleMinutes = idleMinutes, showClock = showClock, showPanels = showPanels)
    }

    private fun readSchedule(reader: JsonReader): List<ScheduleWindow> {
        require(reader.peek() == JsonToken.BEGIN_ARRAY) { "Expected a schedule array." }
        val windows = mutableListOf<ScheduleWindow>()
        val seenIds = mutableSetOf<String>()
        reader.beginArray()
        while (reader.hasNext()) {
            require(windows.size < AppearanceSchedule.MAX_WINDOWS) {
                "Use at most ${AppearanceSchedule.MAX_WINDOWS} schedule windows."
            }
            require(reader.peek() == JsonToken.BEGIN_OBJECT) { "Expected a schedule window object." }
            var id: String? = null
            var days: Set<ScheduleDay> = ScheduleDay.ALL
            var fromMin: Int? = null
            var toMin: Int? = null
            var patch: SchedulePatch? = null
            val seen = mutableSetOf<String>()
            reader.beginObject()
            while (reader.hasNext()) {
                val field = reader.nextName()
                rejectCredentialKey(field)
                require(seen.add(field)) { "Duplicate schedule field: $field." }
                when (field) {
                    "id" -> {
                        require(reader.peek() == JsonToken.STRING) { "Expected a schedule window ID." }
                        val value = reader.nextString()
                        require(HomeSections.isValidSectionId(value) && seenIds.add(value)) {
                            "Invalid or duplicate schedule window ID."
                        }
                        id = value
                    }
                    "days" -> {
                        require(reader.peek() == JsonToken.BEGIN_ARRAY) { "Expected a days array." }
                        val daySet = linkedSetOf<ScheduleDay>()
                        reader.beginArray()
                        while (reader.hasNext()) {
                            require(reader.peek() == JsonToken.STRING) { "Expected a weekday name." }
                            val d = ScheduleDay.of(reader.nextString())
                                ?: throw IllegalArgumentException("Unknown weekday name.")
                            require(daySet.add(d)) { "Duplicate weekday in schedule window." }
                        }
                        reader.endArray()
                        require(daySet.isNotEmpty()) { "Schedule days must not be empty." }
                        days = daySet
                    }
                    "from" -> {
                        require(reader.peek() == JsonToken.STRING) { "Expected a HH:MM from time." }
                        fromMin = AppearanceSchedule.parseTime(reader.nextString())
                            ?: throw IllegalArgumentException("Invalid schedule from time.")
                    }
                    "to" -> {
                        require(reader.peek() == JsonToken.STRING) { "Expected a HH:MM to time." }
                        toMin = AppearanceSchedule.parseTime(reader.nextString())
                            ?: throw IllegalArgumentException("Invalid schedule to time.")
                    }
                    "set" -> {
                        require(reader.peek() == JsonToken.BEGIN_OBJECT) { "Expected a schedule set object." }
                        var wTheme: HomeTheme? = null
                        var wMode: HomeColorMode? = null
                        var wRest: ScreenRestPatch? = null
                        val setSeen = mutableSetOf<String>()
                        reader.beginObject()
                        while (reader.hasNext()) {
                            val sf = reader.nextName()
                            rejectCredentialKey(sf)
                            require(setSeen.add(sf)) { "Duplicate schedule set field: $sf." }
                            when (sf) {
                                "theme" -> {
                                    require(reader.peek() == JsonToken.STRING) { "Expected a theme name." }
                                    wTheme = resolveTheme(reader.nextString())
                                }
                                "colorMode" -> {
                                    require(reader.peek() == JsonToken.STRING) { "Expected a color mode name." }
                                    wMode = resolveColorMode(reader.nextString())
                                }
                                "screenRest" -> {
                                    val sr = readScreenRestPatch(reader)
                                    require(!sr.isEmpty) { "Schedule screenRest must not be empty." }
                                    wRest = sr
                                }
                                else -> throw IllegalArgumentException("Unexpected schedule set field: $sf.")
                            }
                        }
                        reader.endObject()
                        patch = SchedulePatch(theme = wTheme, colorMode = wMode, screenRest = wRest)
                        require(!patch.isEmpty) { "Schedule set must override at least one field." }
                    }
                    else -> throw IllegalArgumentException("Unexpected schedule field: $field.")
                }
            }
            reader.endObject()
            require(id != null && fromMin != null && toMin != null && patch != null) { "Incomplete schedule window." }
            require(fromMin != toMin) { "Schedule window start and end times cannot be identical." }
            windows += ScheduleWindow(id = id, days = days, fromMinutes = fromMin, toMinutes = toMin, set = patch)
        }
        reader.endArray()
        require(!AppearanceSchedule.hasOverlap(windows)) { "Schedule windows cannot overlap." }
        return windows
    }

    private fun readMeta(reader: JsonReader): ProfileMeta {
        require(reader.peek() == JsonToken.BEGIN_OBJECT) { "Expected a meta object." }
        var name: String? = null
        var revision: String? = null
        var source: String? = null
        val seen = mutableSetOf<String>()
        reader.beginObject()
        while (reader.hasNext()) {
            val field = reader.nextName()
            rejectCredentialKey(field)
            require(seen.add(field)) { "Duplicate meta field: $field." }
            when (field) {
                "name" -> {
                    require(reader.peek() == JsonToken.STRING) { "Expected a meta name string." }
                    val value = reader.nextString()
                    require(FleetProfile.isValidMetaText(value)) { "Invalid meta name." }
                    name = value
                }
                "revision" -> {
                    require(reader.peek() == JsonToken.STRING) { "Expected a meta revision string." }
                    val value = reader.nextString()
                    require(FleetProfile.isValidMetaText(value)) { "Invalid meta revision." }
                    revision = value
                }
                "source" -> {
                    require(reader.peek() == JsonToken.STRING) { "Expected a meta source string." }
                    val value = reader.nextString()
                    require(FleetProfile.isValidMetaSource(value)) { "Invalid meta source." }
                    source = value
                }
                else -> throw IllegalArgumentException("Unexpected meta field: $field.")
            }
        }
        reader.endObject()
        return ProfileMeta(name = name, revision = revision, source = source)
    }

    private fun readDeviceMatch(reader: JsonReader): DeviceMatch {
        require(reader.peek() == JsonToken.BEGIN_OBJECT) { "Expected a device match object." }
        var tvName: String? = null
        var deviceCodename: String? = null
        val seen = mutableSetOf<String>()
        reader.beginObject()
        while (reader.hasNext()) {
            val field = reader.nextName()
            rejectCredentialKey(field)
            require(seen.add(field)) { "Duplicate device match field: $field." }
            when (field) {
                "tvName" -> {
                    require(reader.peek() == JsonToken.STRING) { "Expected a device tvName string." }
                    val value = reader.nextString()
                    require(FleetProfile.isValidDeviceId(value)) { "Invalid device tvName." }
                    tvName = value
                }
                "deviceCodename" -> {
                    require(reader.peek() == JsonToken.STRING) { "Expected a device codename string." }
                    val value = reader.nextString()
                    require(FleetProfile.isValidDeviceCodename(value)) { "Invalid device codename." }
                    deviceCodename = value
                }
                else -> throw IllegalArgumentException("Unexpected device match field: $field.")
            }
        }
        reader.endObject()
        return DeviceMatch(tvName = tvName, deviceCodename = deviceCodename)
    }

    private fun readProfilePatch(reader: JsonReader): ProfilePatch {
        require(reader.peek() == JsonToken.BEGIN_OBJECT) { "Expected a device set object." }
        var parsedHome: ParsedHome? = null
        var items: Map<String, ItemPatch>? = null
        var parsedApp: ParsedAppearance? = null
        var panels: List<HookPanel>? = null
        var screenRest: ScreenRestPatch? = null
        var schedule: List<ScheduleWindow>? = null
        val seen = mutableSetOf<String>()
        reader.beginObject()
        while (reader.hasNext()) {
            val field = reader.nextName()
            rejectCredentialKey(field)
            require(seen.add(field)) { "Duplicate device set field: $field." }
            when (field) {
                "home" -> parsedHome = readHome(reader, allowNull = true)
                "items" -> items = readItemsPatchMap(reader, allowNull = true).toMap()
                "appearance" -> parsedApp = readAppearance(reader, allowReset = true)
                "panels" -> panels = PanelJson.panels(reader)
                "screenRest" -> screenRest = readScreenRestPatch(reader)
                "schedule" -> schedule = readSchedule(reader)
                else -> throw IllegalArgumentException("Unexpected device set field: $field.")
            }
        }
        reader.endObject()
        return ProfilePatch(
            order = parsedHome?.order,
            sections = parsedHome?.sections,
            startFocus = parsedHome?.startFocus ?: FieldPatch.Inherit,
            header = parsedHome?.header?.takeUnless { it.isEmpty },
            hidden = parsedHome?.hidden,
            shown = parsedHome?.shown,
            newApps = parsedHome?.newApps,
            items = items,
            theme = parsedApp?.theme,
            colorMode = parsedApp?.colorMode,
            layout = parsedApp?.layout,
            railPosition = parsedApp?.railPosition,
            panelPlacement = parsedApp?.panelPlacement,
            font = parsedApp?.font,
            tileRadius = parsedApp?.tileRadius,
            tileShadow = parsedApp?.tileShadow,
            tileLabels = parsedApp?.tileLabels,
            panels = panels,
            screenRest = screenRest?.takeUnless { it.isEmpty },
            schedule = schedule,
        )
    }

    private fun readDevices(reader: JsonReader): List<DeviceOverlay> {
        require(reader.peek() == JsonToken.BEGIN_ARRAY) { "Expected a devices array." }
        val overlays = mutableListOf<DeviceOverlay>()
        val seenIds = mutableSetOf<String>()
        reader.beginArray()
        while (reader.hasNext()) {
            require(overlays.size < FleetProfile.MAX_OVERLAYS) { "Use at most ${FleetProfile.MAX_OVERLAYS} device overlays." }
            require(reader.peek() == JsonToken.BEGIN_OBJECT) { "Expected a device overlay object." }
            var id: String? = null
            var match: DeviceMatch? = null
            var set: ProfilePatch? = null
            val seen = mutableSetOf<String>()
            reader.beginObject()
            while (reader.hasNext()) {
                val field = reader.nextName()
                rejectCredentialKey(field)
                require(seen.add(field)) { "Duplicate device overlay field: $field." }
                when (field) {
                    "id" -> {
                        require(reader.peek() == JsonToken.STRING) { "Expected a device overlay ID." }
                        val value = reader.nextString()
                        require(FleetProfile.isValidDeviceId(value) && seenIds.add(value)) {
                            "Invalid or duplicate device overlay ID."
                        }
                        id = value
                    }
                    "match" -> match = readDeviceMatch(reader)
                    "set" -> set = readProfilePatch(reader)
                    else -> throw IllegalArgumentException("Unexpected device overlay field: $field.")
                }
            }
            reader.endObject()
            require(id != null && match != null && set != null) { "Incomplete device overlay." }
            overlays += DeviceOverlay(id = id, match = match, set = set)
        }
        reader.endArray()
        return overlays
    }

    fun read(stream: InputStream): ProfileImport {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            require(bytes.size() + count <= MAX_BYTES) { "File exceeds 512 KiB." }
            bytes.write(buffer, 0, count)
        }
        val source = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
        checkStrings(source)

        var version = 0
        var schemaUrl: String? = null
        var meta: ProfileMeta? = null
        var parsedHome: ParsedHome? = null
        var itemPatches = linkedMapOf<String, ItemPatch>()
        var parsedApp: ParsedAppearance? = null
        var panels = emptyList<HookPanel>()
        var screenRestPatch: ScreenRestPatch? = null
        var schedule = emptyList<ScheduleWindow>()
        var devices = emptyList<DeviceOverlay>()
        val fields = mutableSetOf<String>()

        JsonReader(source.reader()).use { reader ->
            reader.beginObject()
            while (reader.hasNext()) {
                val field = reader.nextName()
                rejectCredentialKey(field)
                require(fields.add(field)) { "Duplicate profile field: $field." }
                when (field) {
                    "\$schema" -> {
                        require(reader.peek() == JsonToken.STRING) { "Expected a schema URL string." }
                        val value = reader.nextString()
                        require(FleetProfile.isValidSchemaUrl(value)) { "Invalid schema URL." }
                        schemaUrl = value
                    }
                    "version" -> {
                        require(reader.peek() == JsonToken.NUMBER) { "Expected profile version 1." }
                        require(reader.nextString() == "1") { "Expected profile version 1." }
                        version = CANONICAL_PROFILE_VERSION
                    }
                    "meta" -> meta = readMeta(reader)
                    "home" -> parsedHome = readHome(reader, allowNull = false)
                    "items" -> itemPatches = readItemsPatchMap(reader, allowNull = false)
                    "appearance" -> parsedApp = readAppearance(reader)
                    "panels" -> panels = PanelJson.panels(reader)
                    "screenRest" -> screenRestPatch = readScreenRestPatch(reader)
                    "schedule" -> schedule = readSchedule(reader)
                    "devices" -> devices = readDevices(reader)
                    else -> throw IllegalArgumentException("Unexpected profile field: $field.")
                }
            }
            reader.endObject()
            require(version == CANONICAL_PROFILE_VERSION && reader.peek() == JsonToken.END_DOCUMENT) {
                "Incomplete profile."
            }
        }

        val items = linkedMapOf<String, ItemConfig>()
        for ((key, patch) in itemPatches) {
            val resolved = patch.applyTo(null)
            if (resolved != null) items[key] = resolved
        }

        val appearance = HomeAppearance(
            theme = parsedApp?.theme ?: HomeTheme.LUMEN,
            colorMode = parsedApp?.colorMode ?: HomeColorMode.DARK,
            layout = parsedApp?.layout ?: HomeLayout.GRID,
            railPosition = parsedApp?.railPosition ?: RailPosition.LEFT,
            panelPlacement = parsedApp?.panelPlacement ?: PanelPlacement.TOP,
            font = parsedApp?.font ?: HomeFont.THEME_DEFAULT,
            tiles = TileAppearance(
                radius = parsedApp?.tileRadius ?: TileCornerRadius.THEME_DEFAULT,
                shadow = parsedApp?.tileShadow ?: TileShadow.THEME_DEFAULT,
                showLabels = parsedApp?.tileLabels ?: true,
            ),
        )
        val screenRest = screenRestPatch?.applyTo(AmbientConfig.DEFAULT) ?: AmbientConfig.DEFAULT
        val header = parsedHome?.header?.applyTo(HomeHeader.DEFAULT) ?: HomeHeader.DEFAULT
        val startFocus = (parsedHome?.startFocus as? FieldPatch.Set)?.value

        val imported = ProfileImport(
            order = parsedHome?.order.orEmpty(),
            sections = parsedHome?.sections.orEmpty(),
            startFocus = startFocus,
            header = header,
            appearance = appearance,
            panels = panels,
            hidden = parsedHome?.hidden?.toList().orEmpty(),
            shown = parsedHome?.shown?.toList().orEmpty(),
            items = items.toMap(),
            screenRest = screenRest,
            schedule = schedule,
            newApps = parsedHome?.newApps ?: NewAppsPolicy(),
            schemaUrl = schemaUrl,
            meta = meta?.takeUnless { it.isEmpty },
            devices = devices,
        )

        // Validate every overlay resolves cleanly (section startFocus, hidden/shown, thumbnail count <= 64).
        val baseProfile = imported.toFleetDocument().base
        for (overlay in devices) {
            val resolved = FleetProfile.apply(baseProfile, overlay.set)
            require(resolved.hidden.none { it in resolved.shown }) {
                "Device overlay ${overlay.id} puts a target in both hidden and shown."
            }
            require(!TargetResolver.hasPackageConflict(resolved.hidden, resolved.shown)) {
                "Device overlay ${overlay.id} has a package conflict between hidden and shown."
            }
            if (resolved.startFocus != null) {
                require(HomeSections.isValidStartFocus(resolved.startFocus!!, resolved.sections)) {
                    "Device overlay ${overlay.id} startFocus references an unknown section."
                }
            }
            require(resolved.thumbnails.size <= ThumbnailRules.MAX_THUMBNAILS) {
                "Device overlay ${overlay.id} exceeds ${ThumbnailRules.MAX_THUMBNAILS} custom thumbnails."
            }
        }
        return imported
    }
}
