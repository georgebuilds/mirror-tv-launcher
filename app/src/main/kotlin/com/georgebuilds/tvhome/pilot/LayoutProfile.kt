package com.georgebuilds.tvhome.pilot

import android.util.JsonReader
import android.util.JsonToken
import com.georgebuilds.tvhome.core.AmbientConfig
import com.georgebuilds.tvhome.core.DeviceMatch
import com.georgebuilds.tvhome.core.DeviceOverlay
import com.georgebuilds.tvhome.core.FleetDocument
import com.georgebuilds.tvhome.core.FleetProfile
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
import com.georgebuilds.tvhome.core.ProfileMeta
import com.georgebuilds.tvhome.core.ProfilePatch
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

    private fun rejectCredentialKey(field: String) {
        require(!FleetProfile.isCredentialKey(field)) {
            "Credential fields are not allowed in profile files."
        }
    }

    private fun newAppsJson(policy: NewAppsPolicy): JSONObject = JSONObject()
        .put("tv", policy.tv.value)
        .put("standard", policy.standard.value)
        .put("position", policy.position.value)

    private fun ambientJson(ambient: AmbientConfig): JSONObject = JSONObject()
        .put("idleMinutes", ambient.idleMinutes)
        .put("showClock", ambient.showClock)
        .put("showPanels", ambient.showPanels)

    private fun labelsJson(labels: Map<String, String>): JSONObject {
        val map = JSONObject()
        for ((key, value) in labels.toSortedMap()) map.put(key, value)
        return map
    }

    fun patchDocument(patch: ProfilePatch): JSONObject = JSONObject().apply {
        patch.order?.let { put("order", JSONArray(it)) }
        patch.hidden?.let { put("hidden", JSONArray(it.sorted())) }
        patch.shown?.let { put("shown", JSONArray(it.sorted())) }
        patch.labels?.let { put("labels", labelsJson(it)) }
        patch.newApps?.let { put("newApps", newAppsJson(it)) }
        patch.theme?.let { put("theme", it.value) }
        patch.colorMode?.let { put("colorMode", it.value) }
        patch.layout?.let { put("layout", it.value) }
        patch.railPosition?.let { put("railPosition", it.value) }
        patch.panelPlacement?.let { put("panelPlacement", it.value) }
        patch.panels?.let { put("panels", JSONArray(it.map(PanelJson::document))) }
        patch.ambient?.let { put("ambient", ambientJson(it)) }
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

    /**
     * The stored and exported form for a full [FleetDocument]. Declares the lowest version that
     * holds [doc], so plain v3 profiles write byte-identically as v3.
     */
    fun document(doc: FleetDocument): JSONObject {
        val profile = doc.base
        return JSONObject()
            .apply { doc.schemaUrl?.let { put("\$schema", it) } }
            .put("version", ProfileVersion.lowest(doc))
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
            .put("order", JSONArray(profile.order))
            .put("hidden", JSONArray(profile.hidden.sorted()))
            .apply { if (profile.shown.isNotEmpty()) put("shown", JSONArray(profile.shown.sorted())) }
            .apply { if (profile.labels.isNotEmpty()) put("labels", labelsJson(profile.labels)) }
            .apply { if (!profile.newApps.isDefault) put("newApps", newAppsJson(profile.newApps)) }
            .put("theme", profile.appearance.theme.value)
            .put("colorMode", profile.appearance.colorMode.value)
            .put("layout", profile.appearance.layout.value)
            .put("railPosition", profile.appearance.railPosition.value)
            .apply {
                if (profile.appearance.panelPlacement != PanelPlacement.TOP) {
                    put("panelPlacement", profile.appearance.panelPlacement.value)
                }
            }
            .put("panels", JSONArray(profile.panels.map(PanelJson::document)))
            .apply { if (!profile.ambient.isDefault) put("ambient", ambientJson(profile.ambient)) }
            .apply {
                if (doc.devices.isNotEmpty()) {
                    put("devices", JSONArray(doc.devices.map(::overlayDocument)))
                }
            }
    }

    /**
     * The stored and exported form for a plain [HomeProfile].
     */
    fun document(profile: HomeProfile): JSONObject = document(FleetDocument(base = profile))

    fun encode(doc: FleetDocument): ByteArray =
        (document(doc).toString(2) + "\n").toByteArray(Charsets.UTF_8)

    fun encode(profile: HomeProfile): ByteArray = encode(FleetDocument(base = profile))

    private fun readStoredAmbient(obj: JSONObject): AmbientConfig {
        val minutes = obj.optInt("idleMinutes", 0).takeIf(AmbientConfig::isAllowedIdleMinutes) ?: 0
        return AmbientConfig(
            idleMinutes = minutes,
            showClock = obj.optBoolean("showClock", true),
            showPanels = obj.optBoolean("showPanels", true),
        )
    }

    private fun readStoredNewApps(obj: JSONObject): NewAppsPolicy = NewAppsPolicy(
        tv = NewAppVisibility.entries.firstOrNull { it.value == obj.optString("tv") } ?: NewAppVisibility.SHOW,
        standard = NewAppVisibility.entries.firstOrNull { it.value == obj.optString("standard") } ?: NewAppVisibility.HIDE,
        position = NewAppPosition.entries.firstOrNull { it.value == obj.optString("position") } ?: NewAppPosition.END,
    )

    private fun readStoredLabels(map: JSONObject): Map<String, String> {
        val labels = linkedMapOf<String, String>()
        val keys = map.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            labels[key] = map.getString(key)
        }
        return labels.toMap()
    }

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
        val ambient = document.optJSONObject("ambient")?.let(::readStoredAmbient) ?: AmbientConfig.DEFAULT
        val labels = document.optJSONObject("labels")?.let(::readStoredLabels).orEmpty()
        val newApps = document.optJSONObject("newApps")?.let(::readStoredNewApps) ?: NewAppsPolicy()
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
            labels = labels,
            ambient = ambient,
            newApps = newApps,
        )
    }

    fun readStoredPatch(obj: JSONObject): ProfilePatch {
        val order = if (obj.has("order") && !obj.isNull("order")) {
            val arr = obj.getJSONArray("order")
            List(arr.length(), arr::getString)
        } else {
            null
        }
        val hidden = if (obj.has("hidden") && !obj.isNull("hidden")) {
            val arr = obj.getJSONArray("hidden")
            List(arr.length(), arr::getString).toSet()
        } else {
            null
        }
        val shown = if (obj.has("shown") && !obj.isNull("shown")) {
            val arr = obj.getJSONArray("shown")
            List(arr.length(), arr::getString).toSet()
        } else {
            null
        }
        val labels = if (obj.has("labels") && !obj.isNull("labels")) {
            readStoredLabels(obj.getJSONObject("labels"))
        } else {
            null
        }
        val theme = if (obj.has("theme") && !obj.isNull("theme")) {
            resolveTheme(obj.getString("theme")).theme
        } else {
            null
        }
        val colorMode = if (obj.has("colorMode") && !obj.isNull("colorMode")) {
            resolveColorMode(obj.getString("colorMode"))
        } else {
            null
        }
        val layout = if (obj.has("layout") && !obj.isNull("layout")) {
            HomeLayout.entries.first { it.value == obj.getString("layout") }
        } else {
            null
        }
        val railPosition = if (obj.has("railPosition") && !obj.isNull("railPosition")) {
            RailPosition.entries.first { it.value == obj.getString("railPosition") }
        } else {
            null
        }
        val panelPlacement = if (obj.has("panelPlacement") && !obj.isNull("panelPlacement")) {
            PanelPlacement.entries.first { it.value == obj.getString("panelPlacement") }
        } else {
            null
        }
        val panels = if (obj.has("panels") && !obj.isNull("panels")) {
            JsonReader(obj.getJSONArray("panels").toString().reader()).use(PanelJson::panels)
        } else {
            null
        }
        val ambient = if (obj.has("ambient") && !obj.isNull("ambient")) {
            readStoredAmbient(obj.getJSONObject("ambient"))
        } else {
            null
        }
        val newApps = if (obj.has("newApps") && !obj.isNull("newApps")) {
            readStoredNewApps(obj.getJSONObject("newApps"))
        } else {
            null
        }
        return ProfilePatch(
            order = order,
            hidden = hidden,
            shown = shown,
            labels = labels,
            theme = theme,
            colorMode = colorMode,
            layout = layout,
            railPosition = railPosition,
            panelPlacement = panelPlacement,
            panels = panels,
            ambient = ambient,
            newApps = newApps,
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

    private fun readOrderList(reader: JsonReader): LinkedHashSet<String> {
        val ids = linkedSetOf<String>()
        reader.beginArray()
        while (reader.hasNext()) {
            require(reader.peek() == JsonToken.STRING) { "Expected a component ID." }
            val id = reader.nextString()
            require(TargetId.isValidV4(id) && ids.add(id)) { "Invalid or duplicate component ID." }
        }
        reader.endArray()
        return ids
    }

    private fun readHiddenList(reader: JsonReader): LinkedHashSet<String> {
        val hiddenIds = linkedSetOf<String>()
        reader.beginArray()
        while (reader.hasNext()) {
            require(reader.peek() == JsonToken.STRING) { "Expected a component ID." }
            val id = reader.nextString()
            require(TargetId.isValidV4(id) && hiddenIds.add(id)) { "Invalid or duplicate hidden component ID." }
        }
        reader.endArray()
        return hiddenIds
    }

    private fun readShownList(reader: JsonReader): LinkedHashSet<String> {
        val shownIds = linkedSetOf<String>()
        reader.beginArray()
        while (reader.hasNext()) {
            require(reader.peek() == JsonToken.STRING) { "Expected a component ID." }
            val id = reader.nextString()
            require((TargetId.isComponent(id) || TargetId.isPackageTarget(id)) && shownIds.add(id)) {
                "Invalid or duplicate shown component ID."
            }
        }
        reader.endArray()
        return shownIds
    }

    private fun readLabelsMap(reader: JsonReader): LinkedHashMap<String, String> {
        val labels = linkedMapOf<String, String>()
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
        return labels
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
            rejectCredentialKey(field)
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
            rejectCredentialKey(field)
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
            require(seen.add(field)) { "Unknown or duplicate meta field." }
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
                else -> throw IllegalArgumentException("Unknown or duplicate meta field.")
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
            require(seen.add(field)) { "Unknown or duplicate device match field." }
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
                else -> throw IllegalArgumentException("Unknown or duplicate device match field.")
            }
        }
        reader.endObject()
        return DeviceMatch(tvName = tvName, deviceCodename = deviceCodename)
    }

    private fun readProfilePatch(reader: JsonReader): ProfilePatch {
        require(reader.peek() == JsonToken.BEGIN_OBJECT) { "Expected a device set object." }
        var order: List<String>? = null
        var hidden: Set<String>? = null
        var shown: Set<String>? = null
        var labels: Map<String, String>? = null
        var theme: HomeTheme? = null
        var colorMode: HomeColorMode? = null
        var layout: HomeLayout? = null
        var railPosition: RailPosition? = null
        var panelPlacement: PanelPlacement? = null
        var panels: List<HookPanel>? = null
        var ambient: AmbientConfig? = null
        var newApps: NewAppsPolicy? = null
        val seen = mutableSetOf<String>()
        reader.beginObject()
        while (reader.hasNext()) {
            val field = reader.nextName()
            rejectCredentialKey(field)
            require(seen.add(field)) { "Duplicate device set field: $field." }
            when (field) {
                "order" -> order = readOrderList(reader).toList()
                "hidden" -> hidden = readHiddenList(reader)
                "shown" -> shown = readShownList(reader)
                "labels" -> labels = readLabelsMap(reader).toMap()
                "theme" -> {
                    require(reader.peek() == JsonToken.STRING) { "Expected a theme name." }
                    val value = reader.nextString()
                    theme = HomeTheme.entries.firstOrNull { it.value == value }
                        ?: throw IllegalArgumentException("Unknown theme.")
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
                "railPosition" -> {
                    require(reader.peek() == JsonToken.STRING) { "Expected a rail position name." }
                    val value = reader.nextString()
                    railPosition = RailPosition.entries.firstOrNull { it.value == value }
                        ?: throw IllegalArgumentException("Unknown rail position.")
                }
                "panelPlacement" -> {
                    require(reader.peek() == JsonToken.STRING) { "Expected a panel placement name." }
                    val value = reader.nextString()
                    panelPlacement = PanelPlacement.entries.firstOrNull { it.value == value }
                        ?: throw IllegalArgumentException("Unknown panel placement.")
                }
                "panels" -> panels = PanelJson.panels(reader)
                "ambient" -> ambient = readAmbient(reader)
                "newApps" -> newApps = readNewApps(reader)
                else -> throw IllegalArgumentException("Unexpected device set field.")
            }
        }
        reader.endObject()
        if (hidden != null && shown != null) {
            require(hidden.none { it in shown }) { "A component ID cannot appear in both hidden and shown." }
            require(!TargetResolver.hasPackageConflict(hidden, shown)) {
                "A package target and an app from the same package cannot be both hidden and shown."
            }
        }
        return ProfilePatch(
            order = order,
            hidden = hidden,
            shown = shown,
            labels = labels,
            theme = theme,
            colorMode = colorMode,
            layout = layout,
            railPosition = railPosition,
            panelPlacement = panelPlacement,
            panels = panels,
            ambient = ambient,
            newApps = newApps,
        )
    }

    private fun readDevices(reader: JsonReader): List<DeviceOverlay> {
        require(reader.peek() == JsonToken.BEGIN_ARRAY) { "Expected a devices array." }
        val overlays = mutableListOf<DeviceOverlay>()
        val seenIds = mutableSetOf<String>()
        reader.beginArray()
        while (reader.hasNext()) {
            require(overlays.size < FleetProfile.MAX_OVERLAYS) { "Use at most 8 device overlays." }
            require(reader.peek() == JsonToken.BEGIN_OBJECT) { "Expected a device overlay object." }
            var id: String? = null
            var match: DeviceMatch? = null
            var set: ProfilePatch? = null
            val seen = mutableSetOf<String>()
            reader.beginObject()
            while (reader.hasNext()) {
                val field = reader.nextName()
                rejectCredentialKey(field)
                require(seen.add(field)) { "Unknown or duplicate device overlay field." }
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
                    else -> throw IllegalArgumentException("Unknown or duplicate device overlay field.")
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
        var ids = linkedSetOf<String>()
        var hiddenIds = linkedSetOf<String>()
        var shownIds = linkedSetOf<String>()
        var labels = linkedMapOf<String, String>()
        var version = 0
        var resolvedTheme: ResolvedTheme? = null
        var colorMode: HomeColorMode? = null
        var layout: HomeLayout? = null
        var rail = RailPosition.LEFT
        var placement = PanelPlacement.TOP
        var panels = emptyList<HookPanel>()
        var ambient = AmbientConfig.DEFAULT
        var newApps = NewAppsPolicy()
        var schemaUrl: String? = null
        var meta: ProfileMeta? = null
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
                    "meta" -> meta = readMeta(reader)
                    "devices" -> devices = readDevices(reader)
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
                    "order" -> ids = readOrderList(reader)
                    "hidden" -> hiddenIds = readHiddenList(reader)
                    "shown" -> shownIds = readShownList(reader)
                    "labels" -> labels = readLabelsMap(reader)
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
        require(version >= 4 || ("\$schema" !in fields && "meta" !in fields && "devices" !in fields)) {
            "Schema, meta and device overlays require v4."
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
            schemaUrl = schemaUrl,
            meta = meta?.takeUnless { it.isEmpty },
            devices = devices,
        )
    }
}
