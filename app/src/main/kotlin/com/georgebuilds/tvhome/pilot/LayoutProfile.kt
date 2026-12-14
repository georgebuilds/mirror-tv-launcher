package com.georgebuilds.tvhome.pilot

import com.georgebuilds.tvhome.core.HookPanel
import com.georgebuilds.tvhome.core.PanelPlacement
import com.georgebuilds.tvhome.core.RailPosition
import android.util.JsonReader
import android.util.JsonToken
import com.georgebuilds.tvhome.core.HomeAppearance
import com.georgebuilds.tvhome.core.HomeLayout
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.HomeTheme
import com.georgebuilds.tvhome.core.ProfileImport
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer

internal object LayoutProfile {
    private const val MAX_BYTES = 512 * 1024
    private fun isComponent(id: String): Boolean {
        val parts = id.split('/')
        return parts.size == 2 && parts.all { part ->
            part.split('.').all { segment ->
                segment.isNotEmpty() && Character.isJavaIdentifierStart(segment.codePointAt(0)) &&
                    segment.codePoints().allMatch { Character.isJavaIdentifierPart(it) && !Character.isIdentifierIgnorable(it) }
            }
        }
    }

    fun document(profile: HomeProfile): JSONObject = JSONObject()
        .put("version", 3)
        .put("order", JSONArray(profile.order))
        .put("theme", profile.appearance.theme.value)
        .put("layout", profile.appearance.layout.value)
        .put("railPosition", profile.appearance.railPosition.value)
        .apply { if (profile.appearance.panelPlacement != PanelPlacement.TOP) put("panelPlacement", profile.appearance.panelPlacement.value) }
        .put("panels", JSONArray(profile.panels.map(PanelJson::document)))

    fun encode(profile: HomeProfile): ByteArray =
        (document(profile).toString(2) + "\n").toByteArray(Charsets.UTF_8)

    fun readStored(document: JSONObject): HomeProfile {
        val order = document.getJSONArray("order")
        return HomeProfile(
            List(order.length(), order::getString),
            HomeAppearance(
                HomeTheme.entries.first { it.value == document.getString("theme") },
                HomeLayout.entries.first { it.value == document.getString("layout") },
                RailPosition.entries.first { it.value == document.optString("railPosition", "left") },
                PanelPlacement.entries.first { it.value == document.optString("panelPlacement", "top") },
            ),
            document.optJSONArray("panels")?.let { JsonReader(it.toString().reader()).use(PanelJson::panels) }.orEmpty(),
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
        var version = 0
        var theme: HomeTheme? = null
        var layout: HomeLayout? = null
        var rail = RailPosition.LEFT
        var placement = PanelPlacement.TOP
        var panels = emptyList<HookPanel>()
        val fields = mutableSetOf<String>()
        JsonReader(source.reader()).use { reader ->
            reader.beginObject()
            while (reader.hasNext()) {
                val field = reader.nextName()
                require(fields.add(field)) { "Duplicate profile field: $field." }
                when (field) {
                    "version" -> {
                        require(reader.peek() == JsonToken.NUMBER) { "Expected profile version 1, 2 or 3." }
                        version = when (reader.nextString()) {
                            "1" -> 1
                            "2" -> 2
                            "3" -> 3
                            else -> throw IllegalArgumentException("Expected profile version 1, 2 or 3.")
                        }
                    }
                    "order" -> {
                        reader.beginArray()
                        while (reader.hasNext()) {
                            require(reader.peek() == JsonToken.STRING) { "Expected a component ID." }
                            val id = reader.nextString()
                            require(isComponent(id) && ids.add(id)) { "Invalid or duplicate component ID." }
                        }
                        reader.endArray()
                    }
                    "railPosition" -> {
                        require(reader.peek() == JsonToken.STRING)
                        val value = reader.nextString()
                        rail = RailPosition.entries.first { it.value == value }
                    }
                    "panelPlacement" -> {
                        require(reader.peek() == JsonToken.STRING) { "Expected a panel placement name." }
                        val value = reader.nextString()
                        placement = PanelPlacement.entries.firstOrNull { it.value == value }
                            ?: throw IllegalArgumentException("Unknown panel placement.")
                    }
                    "panels" -> panels = PanelJson.panels(reader)
                    "theme" -> {
                        require(reader.peek() == JsonToken.STRING) { "Expected a theme name." }
                        val value = reader.nextString()
                        theme = HomeTheme.entries.firstOrNull { it.value == value }
                            ?: throw IllegalArgumentException("Unknown theme.")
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
        require(version == 3 || fields.none { it == "railPosition" || it == "panels" || it == "panelPlacement" }) { "Panels, placement and rail position require v3." }
        require(version != 1 || (theme == null && layout == null)) { "Version 1 accepts app order only." }
        val appearance = if (version == 1) null
            else HomeAppearance(theme ?: HomeTheme.SPRUCE_NIGHT, layout ?: HomeLayout.GRID, rail, placement)
        return ProfileImport(ids.toList(), appearance, panels)
    }
}
