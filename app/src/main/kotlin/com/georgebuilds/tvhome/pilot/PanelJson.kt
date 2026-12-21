package com.georgebuilds.tvhome.pilot

import android.util.JsonReader
import android.util.JsonToken
import com.georgebuilds.tvhome.core.HookPanel
import com.georgebuilds.tvhome.core.PanelTemplate
import com.georgebuilds.tvhome.core.ProfileJsonInput
import com.georgebuilds.tvhome.core.ProfileLabels
import com.georgebuilds.tvhome.core.ProfilePanelJson
import com.georgebuilds.tvhome.core.ProfilePanelJson.plain
import com.georgebuilds.tvhome.core.ProfilePanelJson.readFields
import com.georgebuilds.tvhome.core.RemoteUrlPolicy
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer

internal sealed interface PanelItem {
    data class Agenda(val time: String, val title: String, val status: String) : PanelItem
    data class Chip(val label: String, val value: String, val tone: String?) : PanelItem
}

internal object PanelJson {
    const val MAX_BYTES = 16 * 1024
    private val idPattern = Regex("[a-z][a-z0-9-]{0,31}")

    fun document(panel: HookPanel) = JSONObject()
        .put("id", panel.id).put("title", panel.title).put("template", panel.template.value)
        .put("source", panel.source).put("refreshSeconds", panel.refreshSeconds)

    // A numeric canonical host never needs DNS. The shared policy restricts the URL grammar before HTTP.
    fun source(value: String): String = RemoteUrlPolicy.panelSource(value)

    fun panels(reader: JsonReader): List<HookPanel> =
        ProfilePanelJson.readPanels(AndroidProfileJsonTokens(reader))

    fun readStoredPanels(array: JSONArray): List<HookPanel> {
        val panels = mutableListOf<HookPanel>()
        for (i in 0 until array.length()) {
            require(panels.size < 2) { "Use at most two panels." }
            val obj = array.getJSONObject(i)
            val id = obj.getString("id")
            require(id.matches(idPattern) && panels.none { it.id == id })
            val interval = obj.getInt("refreshSeconds")
            require(interval in 30..900)
            val title = obj.getString("title")
            require(title.isNotBlank() && title.length <= 32 && ProfileLabels.isPlainUnicode(title))
            val template = PanelTemplate.entries.firstOrNull { it.value == obj.getString("template") }
                ?: throw IllegalArgumentException("Unknown panel template.")
            panels += HookPanel(id, title, template, source(obj.getString("source")), interval)
        }
        return panels
    }

    fun feed(template: PanelTemplate, bytes: ByteArray): List<PanelItem> {
        require(bytes.size <= MAX_BYTES)
        val json = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        ProfileJsonInput.checkStrings(json)
        return JsonReader(json.reader()).use { reader ->
            val tokens = AndroidProfileJsonTokens(reader)
            reader.beginObject()
            require(reader.nextName() == "items")
            reader.beginArray()
            val items = mutableListOf<PanelItem>()
            while (reader.hasNext()) {
                require(items.size < 3)
                items += when (template) {
                    PanelTemplate.AGENDA -> {
                        val obj = readFields(tokens, setOf("time", "title", "status"))
                        PanelItem.Agenda(obj.plain("time", 12), obj.plain("title", 48), obj.plain("status", 16))
                    }
                    PanelTemplate.CHIPS -> {
                        val obj = readFields(tokens, setOf("label", "value", "tone"))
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
