package com.georgebuilds.tvhome.pilot

import android.util.JsonReader
import android.util.JsonToken
import com.georgebuilds.tvhome.core.AmbientConfig
import com.georgebuilds.tvhome.core.AppearanceSchedule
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
import com.georgebuilds.tvhome.core.LayoutProfileJson
import com.georgebuilds.tvhome.core.NewAppPosition
import com.georgebuilds.tvhome.core.NewAppVisibility
import com.georgebuilds.tvhome.core.NewAppsPolicy
import com.georgebuilds.tvhome.core.PanelPlacement
import com.georgebuilds.tvhome.core.ProfileAppearanceJson
import com.georgebuilds.tvhome.core.ProfileAppearanceJson.ParsedAppearance
import com.georgebuilds.tvhome.core.ProfileAppearanceJson.resolveColorMode
import com.georgebuilds.tvhome.core.ProfileAppearanceJson.resolveFont
import com.georgebuilds.tvhome.core.ProfileAppearanceJson.resolveLayout
import com.georgebuilds.tvhome.core.ProfileAppearanceJson.resolvePanelPlacement
import com.georgebuilds.tvhome.core.ProfileAppearanceJson.resolveRadius
import com.georgebuilds.tvhome.core.ProfileAppearanceJson.resolveRail
import com.georgebuilds.tvhome.core.ProfileAppearanceJson.resolveShadow
import com.georgebuilds.tvhome.core.ProfileAppearanceJson.resolveTheme
import com.georgebuilds.tvhome.core.ProfileHomeJson
import com.georgebuilds.tvhome.core.ProfileHomeJson.ParsedHome
import com.georgebuilds.tvhome.core.ProfileImport
import com.georgebuilds.tvhome.core.ProfileJsonInput
import com.georgebuilds.tvhome.core.ProfileJsonInput.Field
import com.georgebuilds.tvhome.core.ProfileJsonInput.rejectCredentialKey
import com.georgebuilds.tvhome.core.ProfileMeta
import com.georgebuilds.tvhome.core.ProfilePatch
import com.georgebuilds.tvhome.core.RailPosition
import com.georgebuilds.tvhome.core.ScheduleDay
import com.georgebuilds.tvhome.core.SchedulePatch
import com.georgebuilds.tvhome.core.ScheduleWindow
import com.georgebuilds.tvhome.core.ScreenRestPatch
import com.georgebuilds.tvhome.core.TargetResolver
import com.georgebuilds.tvhome.core.ThumbnailFit
import com.georgebuilds.tvhome.core.ThumbnailRules
import com.georgebuilds.tvhome.core.ThumbnailSpec
import com.georgebuilds.tvhome.core.TileAppearance
import com.georgebuilds.tvhome.core.TileCornerRadius
import com.georgebuilds.tvhome.core.TileShadow
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream

internal object LayoutProfile {
    // The slot envelope uses platform JSON objects. Map entries retain explicit reset nulls.
    private fun Map<*, *>.toJsonObject(): JSONObject = JSONObject().also { obj ->
        for ((key, value) in this) obj.put(key as String, jsonValue(value))
    }

    private fun jsonValue(value: Any?): Any = when (value) {
        null -> JSONObject.NULL
        is Map<*, *> -> value.toJsonObject()
        is List<*> -> JSONArray().also { arr -> value.forEach { arr.put(jsonValue(it)) } }
        else -> value
    }

    fun patchDocument(patch: ProfilePatch): JSONObject = LayoutProfileJson.patchDocument(patch).toJsonObject()

    fun document(doc: FleetDocument): JSONObject = LayoutProfileJson.document(doc).toJsonObject()

    fun document(profile: HomeProfile): JSONObject = document(FleetDocument(base = profile))

    fun encode(doc: FleetDocument): ByteArray = LayoutProfileJson.encode(doc)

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

    private fun readHome(reader: JsonReader, allowNull: Boolean): ParsedHome =
        ProfileHomeJson.readHome(AndroidProfileJsonTokens(reader), allowNull)

    private fun readItemsPatchMap(reader: JsonReader, allowNull: Boolean): LinkedHashMap<String, ItemPatch> =
        ProfileHomeJson.readItemsPatchMap(AndroidProfileJsonTokens(reader), allowNull)

    private fun <T> storedStyle(obj: JSONObject?, key: String, reset: T, parse: (String) -> T): T? =
        when {
            obj == null || !obj.has(key) -> null
            obj.isNull(key) -> reset
            else -> parse(obj.getString(key))
        }

    private fun readAppearance(reader: JsonReader, allowReset: Boolean = false): ParsedAppearance =
        ProfileAppearanceJson.readAppearance(AndroidProfileJsonTokens(reader), allowReset)

    private fun readScreenRestPatch(reader: JsonReader): ScreenRestPatch =
        ProfileJsonInput.readScreenRestPatch(AndroidProfileJsonTokens(reader))

    private fun readSchedule(reader: JsonReader): List<ScheduleWindow> =
        ProfileAppearanceJson.readSchedule(AndroidProfileJsonTokens(reader))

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
        val source = ProfileJsonInput.readSource(stream)
        var parsedHome: ParsedHome? = null
        var itemPatches = linkedMapOf<String, ItemPatch>()
        var parsedApp: ParsedAppearance? = null
        var panels = emptyList<HookPanel>()
        var screenRestPatch: ScreenRestPatch? = null
        var schedule = emptyList<ScheduleWindow>()
        var devices = emptyList<DeviceOverlay>()

        val envelope = JsonReader(source.reader()).use { reader ->
            ProfileJsonInput.readEnvelope(AndroidProfileJsonTokens(reader)) { field ->
                when (field) {
                    Field.HOME -> parsedHome = readHome(reader, allowNull = false)
                    Field.ITEMS -> itemPatches = readItemsPatchMap(reader, allowNull = false)
                    Field.APPEARANCE -> parsedApp = readAppearance(reader)
                    Field.PANELS -> panels = PanelJson.panels(reader)
                    Field.SCREEN_REST -> screenRestPatch = readScreenRestPatch(reader)
                    Field.SCHEDULE -> schedule = readSchedule(reader)
                    Field.DEVICES -> devices = readDevices(reader)
                }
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
            schemaUrl = envelope.schemaUrl,
            meta = envelope.meta?.takeUnless { it.isEmpty },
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
