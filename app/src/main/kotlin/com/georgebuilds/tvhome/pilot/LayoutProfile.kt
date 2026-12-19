package com.georgebuilds.tvhome.pilot

import android.util.JsonReader
import android.util.JsonToken
import com.georgebuilds.tvhome.core.AmbientConfig
import com.georgebuilds.tvhome.core.HomeAppearance
import com.georgebuilds.tvhome.core.HomeColorMode
import com.georgebuilds.tvhome.core.HomeLayout
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.HomeTheme
import com.georgebuilds.tvhome.core.HookPanel
import com.georgebuilds.tvhome.core.NewAppPosition
import com.georgebuilds.tvhome.core.NewAppVisibility
import com.georgebuilds.tvhome.core.NewAppsPolicy
import com.georgebuilds.tvhome.core.PanelPlacement
import com.georgebuilds.tvhome.core.ProfileImport
import com.georgebuilds.tvhome.core.ProfileLabels
import com.georgebuilds.tvhome.core.ProfileVersion
import com.georgebuilds.tvhome.core.RailPosition
import com.georgebuilds.tvhome.core.TargetId
import com.georgebuilds.tvhome.core.TargetResolver
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer

internal object LayoutProfile {
    private const val MAX_BYTES = 512 * 1024

    private data class ResolvedTheme(val theme: HomeTheme, val defaultMode: HomeColorMode)

    private fun resolveTheme(value: String): ResolvedTheme = when (value) {
        "spruce-night" -> ResolvedTheme(HomeTheme.GLADE, HomeColorMode.DARK)
        "warm-paper" -> ResolvedTheme(HomeTheme.HEARTH, HomeColorMode.LIGHT)
        else -> {
            val theme = HomeTheme.entries.firstOrNull { it.value == value }
                ?: throw IllegalArgumentException("Unknown theme.")
            ResolvedTheme(theme, HomeColorMode.DARK)
        }
    }

    private fun resolveColorMode(value: String): HomeColorMode =
        HomeColorMode.entries.firstOrNull { it.value == value }
            ?: throw IllegalArgumentException("Unknown color mode.")

    /**
     * The stored and exported form. It declares the lowest version that holds [profile], so a v3
     * profile writes exactly the v3 document it always has and v4 appears only with v4 features.
     */
    fun document(profile: HomeProfile): JSONObject = JSONObject()
        .put("version", ProfileVersion.lowest(profile))
        .put("order", JSONArray(profile.order))
        .put("hidden", JSONArray(profile.hidden.sorted()))
        .apply { if (profile.shown.isNotEmpty()) put("shown", JSONArray(profile.shown.sorted())) }
        .apply {
            if (profile.labels.isNotEmpty()) {
                val map = JSONObject()
                for ((key, value) in profile.labels.toSortedMap()) map.put(key, value)
                put("labels", map)
            }
        }
        .apply {
            if (!profile.newApps.isDefault) {
                put(
                    "newApps",
                    JSONObject()
                        .put("tv", profile.newApps.tv.value)
                        .put("standard", profile.newApps.standard.value)
                        .put("position", profile.newApps.position.value),
                )
            }
        }
        .put("theme", profile.appearance.theme.value)
        .put("colorMode", profile.appearance.colorMode.value)
        .put("layout", profile.appearance.layout.value)
        .put("railPosition", profile.appearance.railPosition.value)
        .apply { if (profile.appearance.panelPlacement != PanelPlacement.TOP) put("panelPlacement", profile.appearance.panelPlacement.value) }
        .put("panels", JSONArray(profile.panels.map(PanelJson::document)))
        .apply {
            if (!profile.ambient.isDefault) {
                put(
                    "ambient",
                    JSONObject()
                        .put("idleMinutes", profile.ambient.idleMinutes)
                        .put("showClock", profile.ambient.showClock)
                        .put("showPanels", profile.ambient.showPanels),
                )
            }
        }

    fun encode(profile: HomeProfile): ByteArray =
        (document(profile).toString(2) + "\n").toByteArray(Charsets.UTF_8)

    fun readStored(document: JSONObject): HomeProfile {
        val order = document.getJSONArray("order")
        val resolvedTheme = if (document.has("theme") && !document.isNull("theme")) {
            resolveTheme(document.getString("theme"))
        } else {
            ResolvedTheme(HomeTheme.LUMEN, HomeColorMode.DARK)
        }
        val colorMode = if (document.has("colorMode") && !document.isNull("colorMode")) {
            resolveColorMode(document.getString("colorMode"))
        } else {
            resolvedTheme.defaultMode
        }
        val ambient = document.optJSONObject("ambient")?.let { obj ->
            val minutes = obj.optInt("idleMinutes", 0).takeIf(AmbientConfig::isAllowedIdleMinutes) ?: 0
            AmbientConfig(
                idleMinutes = minutes,
                showClock = obj.optBoolean("showClock", true),
                showPanels = obj.optBoolean("showPanels", true),
            )
        } ?: AmbientConfig.DEFAULT
        val labels = linkedMapOf<String, String>()
        document.optJSONObject("labels")?.let { map ->
            val keys = map.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                labels[key] = map.getString(key)
            }
        }
        val newApps = document.optJSONObject("newApps")?.let { obj ->
            NewAppsPolicy(
                tv = NewAppVisibility.entries.firstOrNull { it.value == obj.optString("tv") } ?: NewAppVisibility.SHOW,
                standard = NewAppVisibility.entries.firstOrNull { it.value == obj.optString("standard") } ?: NewAppVisibility.HIDE,
                position = NewAppPosition.entries.firstOrNull { it.value == obj.optString("position") } ?: NewAppPosition.END,
            )
        } ?: NewAppsPolicy()
        return HomeProfile(
            List(order.length(), order::getString),
            HomeAppearance(
                theme = resolvedTheme.theme,
                colorMode = colorMode,
                layout = HomeLayout.entries.first { it.value == document.getString("layout") },
                railPosition = RailPosition.entries.first { it.value == document.optString("railPosition", "left") },
                panelPlacement = PanelPlacement.entries.first { it.value == document.optString("panelPlacement", "top") },
            ),
            document.optJSONArray("panels")?.let { JsonReader(it.toString().reader()).use(PanelJson::panels) }.orEmpty(),
            document.optJSONArray("hidden")?.let { arr -> List(arr.length(), arr::getString).toSet() }.orEmpty(),
            shown = document.optJSONArray("shown")?.let { arr -> List(arr.length(), arr::getString).toSet() }.orEmpty(),
            labels = labels.toMap(),
            ambient = ambient,
            newApps = newApps,
        )
    }

    // Android JsonReader accepts some invalid escapes even in strict mode.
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

    private fun readAmbient(reader: JsonReader): AmbientConfig {
        require(reader.peek() == JsonToken.BEGIN_OBJECT) { "Expected an ambient object." }
        var idleMinutes = 0
        var showClock = true
        var showPanels = true
        val seen = mutableSetOf<String>()
        reader.beginObject()
        while (reader.hasNext()) {
            val field = reader.nextName()
            require(seen.add(field)) { "Unknown or duplicate ambient field." }
            when (field) {
                "idleMinutes" -> {
                    require(reader.peek() == JsonToken.NUMBER) { "Unsupported ambient idleMinutes." }
                    idleMinutes = when (reader.nextString()) {
                        "0" -> 0
                        "5" -> 5
                        "10" -> 10
                        "15" -> 15
                        "30" -> 30
                        else -> throw IllegalArgumentException("Unsupported ambient idleMinutes.")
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
                else -> throw IllegalArgumentException("Unknown or duplicate ambient field.")
            }
        }
        reader.endObject()
        return AmbientConfig(idleMinutes = idleMinutes, showClock = showClock, showPanels = showPanels)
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
            require(seen.add(field)) { "Unknown or duplicate newApps field." }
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
                else -> throw IllegalArgumentException("Unknown or duplicate newApps field.")
            }
        }
        reader.endObject()
        return policy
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
        val ids = linkedSetOf<String>()
        val hiddenIds = linkedSetOf<String>()
        val shownIds = linkedSetOf<String>()
        val labels = linkedMapOf<String, String>()
        var version = 0
        var resolvedTheme: ResolvedTheme? = null
        var colorMode: HomeColorMode? = null
        var layout: HomeLayout? = null
        var rail = RailPosition.LEFT
        var placement = PanelPlacement.TOP
        var panels = emptyList<HookPanel>()
        var ambient = AmbientConfig.DEFAULT
        var newApps = NewAppsPolicy()
        val fields = mutableSetOf<String>()
        JsonReader(source.reader()).use { reader ->
            reader.beginObject()
            while (reader.hasNext()) {
                val field = reader.nextName()
                require(fields.add(field)) { "Duplicate profile field: $field." }
                when (field) {
                    "version" -> {
                        require(reader.peek() == JsonToken.NUMBER) { "Expected profile version 1, 2, 3 or 4." }
                        version = when (reader.nextString()) {
                            "1" -> 1
                            "2" -> 2
                            "3" -> 3
                            "4" -> 4
                            else -> throw IllegalArgumentException("Expected profile version 1, 2, 3 or 4.")
                        }
                    }
                    "order" -> {
                        reader.beginArray()
                        while (reader.hasNext()) {
                            require(reader.peek() == JsonToken.STRING) { "Expected a component ID." }
                            val id = reader.nextString()
                            require(TargetId.isValidV4(id) && ids.add(id)) { "Invalid or duplicate component ID." }
                        }
                        reader.endArray()
                    }
                    "hidden" -> {
                        reader.beginArray()
                        while (reader.hasNext()) {
                            require(reader.peek() == JsonToken.STRING) { "Expected a component ID." }
                            val id = reader.nextString()
                            require(TargetId.isValidV4(id) && hiddenIds.add(id)) { "Invalid or duplicate hidden component ID." }
                        }
                        reader.endArray()
                    }
                    "shown" -> {
                        reader.beginArray()
                        while (reader.hasNext()) {
                            require(reader.peek() == JsonToken.STRING) { "Expected a component ID." }
                            val id = reader.nextString()
                            require((TargetId.isComponent(id) || TargetId.isPackageTarget(id)) && shownIds.add(id)) {
                                "Invalid or duplicate shown component ID."
                            }
                        }
                        reader.endArray()
                    }
                    "labels" -> {
                        require(reader.peek() == JsonToken.BEGIN_OBJECT) { "Expected a custom labels object." }
                        reader.beginObject()
                        while (reader.hasNext()) {
                            val key = reader.nextName()
                            require(key !in labels) { "Duplicate custom label key." }
                            require(labels.size < ProfileLabels.MAX_ENTRIES) { "Use at most 256 custom labels." }
                            require(TargetId.isValidV4(key)) { "Invalid custom label target ID." }
                            require(reader.peek() == JsonToken.STRING) { "Expected a custom label string." }
                            val sanitized = ProfileLabels.sanitize(reader.nextString())
                                ?: throw IllegalArgumentException("Invalid custom label.")
                            labels[key] = sanitized
                        }
                        reader.endObject()
                    }
                    "railPosition" -> {
                        require(reader.peek() == JsonToken.STRING) { "Expected a rail position name." }
                        val value = reader.nextString()
                        rail = RailPosition.entries.firstOrNull { it.value == value }
                            ?: throw IllegalArgumentException("Unknown rail position.")
                    }
                    "panelPlacement" -> {
                        require(reader.peek() == JsonToken.STRING) { "Expected a panel placement name." }
                        val value = reader.nextString()
                        placement = PanelPlacement.entries.firstOrNull { it.value == value }
                            ?: throw IllegalArgumentException("Unknown panel placement.")
                    }
                    "panels" -> panels = PanelJson.panels(reader)
                    "ambient" -> ambient = readAmbient(reader)
                    "newApps" -> newApps = readNewApps(reader)
                    "theme" -> {
                        require(reader.peek() == JsonToken.STRING) { "Expected a theme name." }
                        resolvedTheme = resolveTheme(reader.nextString())
                    }
                    "colorMode" -> {
                        require(reader.peek() == JsonToken.STRING) { "Expected a color mode name." }
                        colorMode = resolveColorMode(reader.nextString())
                    }
                    "layout" -> {
                        require(reader.peek() == JsonToken.STRING) { "Expected a layout name." }
                        val value = reader.nextString()
                        layout = HomeLayout.entries.firstOrNull { it.value == value }
                            ?: throw IllegalArgumentException("Unknown layout.")
                    }
                    else -> throw IllegalArgumentException("Unexpected profile field.")
                }
            }
            reader.endObject()
            require(version != 0 && "order" in fields && reader.peek() == JsonToken.END_DOCUMENT) { "Incomplete profile." }
        }
        require(
            version >= 4 ||
                ("newApps" !in fields && (ids + hiddenIds + shownIds + labels.keys).none(TargetId::isPackageTarget)),
        ) { "Package targets and newApps require v4." }
        require(version >= 3 || fields.none { it == "hidden" || it == "railPosition" || it == "panels" || it == "panelPlacement" }) {
            "Hidden apps, panels, placement and rail position require v3."
        }
        require(version >= 3 || "shown" !in fields) { "Shown apps require v3." }
        require(version >= 3 || "ambient" !in fields) { "Ambient rest requires v3." }
        require(version >= 3 || ("labels" !in fields && ids.none(TargetId::isInputId))) {
            "TV inputs and custom labels require v3."
        }
        require(hiddenIds.none { it in shownIds }) { "A component ID cannot appear in both hidden and shown." }
        require(!TargetResolver.hasPackageConflict(hiddenIds, shownIds)) {
            "A package target and an app from the same package cannot be both hidden and shown."
        }
        require(version != 1 || (resolvedTheme == null && colorMode == null && layout == null)) { "Version 1 accepts app order only." }
        val effectiveTheme = resolvedTheme ?: ResolvedTheme(HomeTheme.LUMEN, HomeColorMode.DARK)
        val appearance = if (version == 1) null
            else HomeAppearance(
                theme = effectiveTheme.theme,
                colorMode = colorMode ?: effectiveTheme.defaultMode,
                layout = layout ?: HomeLayout.GRID,
                railPosition = rail,
                panelPlacement = placement,
            )
        return ProfileImport(
            order = ids.toList(),
            appearance = appearance,
            panels = panels,
            hidden = hiddenIds.toList(),
            shown = shownIds.toList(),
            labels = labels.toMap(),
            ambient = ambient,
            newApps = newApps,
        )
    }
}
