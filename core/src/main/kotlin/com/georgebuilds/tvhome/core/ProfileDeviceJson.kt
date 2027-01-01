package com.georgebuilds.tvhome.core

import com.georgebuilds.tvhome.core.ProfileAppearanceJson.ParsedAppearance
import com.georgebuilds.tvhome.core.ProfileHomeJson.ParsedHome
import com.georgebuilds.tvhome.core.ProfileJsonInput.Token
import com.georgebuilds.tvhome.core.ProfileJsonInput.Tokens
import com.georgebuilds.tvhome.core.ProfileJsonInput.rejectCredentialKey

/** Strict v1 declarations for device matching and per-device profile patches. */
object ProfileDeviceJson {
    private fun readDeviceMatch(reader: Tokens): DeviceMatch {
        require(reader.peek() == Token.BEGIN_OBJECT) { "Expected a device match object." }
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
                    require(reader.peek() == Token.STRING) { "Expected a device tvName string." }
                    val value = reader.nextString()
                    require(FleetProfile.isValidDeviceId(value)) { "Invalid device tvName." }
                    tvName = value
                }
                "deviceCodename" -> {
                    require(reader.peek() == Token.STRING) { "Expected a device codename string." }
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

    private fun readProfilePatch(reader: Tokens): ProfilePatch {
        require(reader.peek() == Token.BEGIN_OBJECT) { "Expected a device set object." }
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
                "home" -> parsedHome = ProfileHomeJson.readHome(reader, allowNull = true)
                "items" -> items = ProfileHomeJson.readItemsPatchMap(reader, allowNull = true).toMap()
                "appearance" -> parsedApp = ProfileAppearanceJson.readAppearance(reader, allowReset = true)
                "panels" -> panels = ProfilePanelJson.readPanels(reader)
                "screenRest" -> screenRest = ProfileJsonInput.readScreenRestPatch(reader)
                "schedule" -> schedule = ProfileAppearanceJson.readSchedule(reader)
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
            wallpaper = parsedApp?.wallpaper ?: FieldPatch.Inherit,
            cardOpacityPercent = parsedApp?.cardOpacityPercent,
            panels = panels,
            screenRest = screenRest?.takeUnless { it.isEmpty },
            schedule = schedule,
        )
    }

    fun readDevices(reader: Tokens): List<DeviceOverlay> {
        require(reader.peek() == Token.BEGIN_ARRAY) { "Expected a devices array." }
        val overlays = mutableListOf<DeviceOverlay>()
        val seenIds = mutableSetOf<String>()
        reader.beginArray()
        while (reader.hasNext()) {
            require(overlays.size < FleetProfile.MAX_OVERLAYS) { "Use at most ${FleetProfile.MAX_OVERLAYS} device overlays." }
            require(reader.peek() == Token.BEGIN_OBJECT) { "Expected a device overlay object." }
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
                        require(reader.peek() == Token.STRING) { "Expected a device overlay ID." }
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
}
