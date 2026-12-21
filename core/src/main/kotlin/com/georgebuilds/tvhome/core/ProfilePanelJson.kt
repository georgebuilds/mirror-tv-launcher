package com.georgebuilds.tvhome.core

import com.georgebuilds.tvhome.core.ProfileJsonInput.Token
import com.georgebuilds.tvhome.core.ProfileJsonInput.Tokens
import com.georgebuilds.tvhome.core.ProfileJsonInput.rejectCredentialKey

/** Strict v1 profile panel decoder over the existing JSON token stream. */
object ProfilePanelJson {
    private val idPattern = Regex("[a-z][a-z0-9-]{0,31}")

    fun readFields(reader: Tokens, names: Set<String>, numeric: String? = null): Map<String, String> {
        val result = mutableMapOf<String, String>()
        reader.beginObject()
        while (reader.hasNext()) {
            val name = reader.nextName()
            rejectCredentialKey(name)
            require(name in names && name !in result) { "Unknown or duplicate panel field." }
            require(reader.peek() == if (name == numeric) Token.NUMBER else Token.STRING)
            result[name] = reader.nextString()
        }
        reader.endObject()
        return result
    }

    fun Map<String, String>.plain(name: String, max: Int): String = getValue(name).also {
        require(it.isNotBlank() && it.length <= max && ProfileLabels.isPlainUnicode(it)) {
            "Invalid panel text."
        }
    }

    fun readPanels(reader: Tokens): List<HookPanel> {
        val panels = mutableListOf<HookPanel>()
        reader.beginArray()
        while (reader.hasNext()) {
            require(panels.size < 2) { "Use at most two panels." }
            val obj = readFields(reader, setOf("id", "title", "template", "source", "refreshSeconds"), "refreshSeconds")
            val id = obj.getValue("id")
            require(id.matches(idPattern) && panels.none { it.id == id })
            val interval = obj.getValue("refreshSeconds").toInt()
            require(interval in 30..900)
            val title = obj.plain("title", 32)
            val template = PanelTemplate.entries.firstOrNull { it.value == obj["template"] }
                ?: throw IllegalArgumentException("Unknown panel template.")
            panels += HookPanel(id, title, template, RemoteUrlPolicy.panelSource(obj.getValue("source")), interval)
        }
        reader.endArray()
        return panels
    }
}
