package com.georgebuilds.tvhome.pilot

import android.util.JsonReader
import android.util.JsonToken
import com.georgebuilds.tvhome.core.HookPanel
import com.georgebuilds.tvhome.core.PanelTemplate
import org.json.JSONObject
import java.net.URI
import java.nio.ByteBuffer

internal sealed interface PanelItem {
    data class Agenda(val time: String, val title: String, val status: String) : PanelItem
    data class Chip(val label: String, val value: String, val tone: String?) : PanelItem
}

internal object PanelJson {
    const val MAX_BYTES = 16 * 1024
    private val idPattern = Regex("[a-z][a-z0-9-]{0,31}")
    private val pathPattern = Regex("(/[a-zA-Z0-9._~-]+)*/?")

    fun document(panel: HookPanel) = JSONObject()
        .put("id", panel.id).put("title", panel.title).put("template", panel.template.value)
        .put("source", panel.source).put("refreshSeconds", panel.refreshSeconds)

    // A numeric canonical host never needs DNS. Restrict the URL grammar before handing it to HTTP.
    fun source(value: String): String {
        require(value.length <= 180)
        val uri = URI(value)
        val host = requireNotNull(uri.host)
        val octets = host.split('.').map {
            val n = it.toIntOrNull()
            require(n != null && n in 0..255 && n.toString() == it)
            n
        }
        require(octets.size == 4 && (octets[0] == 10 || octets.take(2) == listOf(192, 168) ||
            (octets[0] == 172 && octets[1] in 16..31))) { "Use a private IPv4 address." }
        require(uri.scheme in setOf("http", "https") && (uri.port == -1 || uri.port in 1..65535))
        val authority = if (uri.port == -1) host else "$host:${uri.port}"
        require(uri.rawAuthority == authority && uri.rawQuery == null && uri.rawFragment == null &&
            uri.rawPath.matches(pathPattern) && uri.rawPath.split('/').none { it == "." || it == ".." }) {
            "Use a plain LAN endpoint without credentials, query or fragment."
        }
        return value
    }

    private fun fields(reader: JsonReader, names: Set<String>, numeric: String? = null): Map<String, String> {
        val result = mutableMapOf<String, String>()
        reader.beginObject()
        while (reader.hasNext()) {
            val name = reader.nextName()
            require(name in names && name !in result) { "Unknown or duplicate panel field." }
            require(reader.peek() == if (name == numeric) JsonToken.NUMBER else JsonToken.STRING)
            result[name] = reader.nextString()
        }
        reader.endObject()
        return result
    }

    private fun Map<String, String>.plain(name: String, max: Int): String = getValue(name).also {
        require(it.isNotBlank() && it.length <= max && it.codePoints().noneMatch { point ->
            Character.isISOControl(point) || Character.getType(point) in setOf(
                Character.FORMAT.toInt(), Character.SURROGATE.toInt(),
                Character.LINE_SEPARATOR.toInt(), Character.PARAGRAPH_SEPARATOR.toInt())
        }) { "Invalid panel text." }
    }

    fun panels(reader: JsonReader): List<HookPanel> {
        val panels = mutableListOf<HookPanel>()
        reader.beginArray()
        while (reader.hasNext()) {
            require(panels.size < 2) { "Use at most two panels." }
            val obj = fields(reader, setOf("id", "title", "template", "source", "refreshSeconds"), "refreshSeconds")
            val id = obj.getValue("id")
            require(id.matches(idPattern) && panels.none { it.id == id })
            val interval = obj.getValue("refreshSeconds").toInt()
            require(interval in 30..900)
            val title = obj.plain("title", 32)
            val template = PanelTemplate.entries.firstOrNull { it.value == obj["template"] }
                ?: throw IllegalArgumentException("Unknown panel template.")
            panels += HookPanel(id, title, template, source(obj.getValue("source")), interval)
        }
        reader.endArray()
        return panels
    }

    fun feed(template: PanelTemplate, bytes: ByteArray): List<PanelItem> {
        require(bytes.size <= MAX_BYTES)
        val json = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        LayoutProfile.checkStrings(json)
        return JsonReader(json.reader()).use { reader ->
            reader.beginObject()
            require(reader.nextName() == "items")
            reader.beginArray()
            val items = mutableListOf<PanelItem>()
            while (reader.hasNext()) {
                require(items.size < 3)
                items += when (template) {
                    PanelTemplate.AGENDA -> {
                        val obj = fields(reader, setOf("time", "title", "status"))
                        PanelItem.Agenda(obj.plain("time", 12), obj.plain("title", 48), obj.plain("status", 16))
                    }
                    PanelTemplate.CHIPS -> {
                        val obj = fields(reader, setOf("label", "value", "tone"))
                        val tone = obj["tone"]
                        require(tone == null || tone in setOf("neutral", "good", "attention"))
                        PanelItem.Chip(obj.plain("label", 24), obj.plain("value", 32), tone)
                    }
                }
            }
            reader.endArray()
            reader.endObject()
            require(reader.peek() == JsonToken.END_DOCUMENT)
            items
        }
    }
}
