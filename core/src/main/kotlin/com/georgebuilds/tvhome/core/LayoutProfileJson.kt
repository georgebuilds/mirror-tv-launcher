package com.georgebuilds.tvhome.core

/** Canonical v1 JSON writing for complete profiles and stored local overrides. */
object LayoutProfileJson {
    private fun newAppsJson(policy: NewAppsPolicy) = mapOf(
        "tv" to policy.tv.value,
        "standard" to policy.standard.value,
        "position" to policy.position.value,
    )

    private fun screenRestJson(rest: AmbientConfig) = mapOf(
        "idleMinutes" to rest.idleMinutes,
        "showClock" to rest.showClock,
        "showPanels" to rest.showPanels,
    )

    private fun screenRestPatchJson(patch: ScreenRestPatch): Map<String, Any?> = buildMap {
        patch.idleMinutes?.let { put("idleMinutes", it) }
        patch.showClock?.let { put("showClock", it) }
        patch.showPanels?.let { put("showPanels", it) }
    }

    private fun headerJson(header: HomeHeader): Map<String, Any?> = buildMap {
        header.title?.let { put("title", it) }
        if (!header.showTitle) put("showTitle", false)
        header.subtitle?.let { put("subtitle", it) }
        if (!header.showSubtitle) put("showSubtitle", false)
    }

    private fun headerPatchJson(patch: HomeHeaderPatch): Map<String, Any?> = buildMap {
        when (val t = patch.title) {
            FieldPatch.Inherit -> Unit
            FieldPatch.Clear -> put("title", null)
            is FieldPatch.Set -> put("title", t.value)
        }
        patch.showTitle?.let { put("showTitle", it) }
        when (val s = patch.subtitle) {
            FieldPatch.Inherit -> Unit
            FieldPatch.Clear -> put("subtitle", null)
            is FieldPatch.Set -> put("subtitle", s.value)
        }
        patch.showSubtitle?.let { put("showSubtitle", it) }
    }

    private fun sectionJson(section: HomeSection): Map<String, Any?> = buildMap {
        put("id", section.id)
        put("title", section.title)
        section.showLabels?.let { put("showLabels", it) }
        put("items", section.items)
    }

    private fun thumbnailJsonValue(spec: ThumbnailSpec): Any = if (spec.isShorthand) {
        spec.source
    } else {
        buildMap {
            put("source", spec.source)
            put("fit", spec.fit.value)
            spec.background?.let { put("background", it) }
        }
    }

    private fun itemConfigJson(cfg: ItemConfig): Map<String, Any?> = buildMap {
        cfg.label?.let { put("label", it) }
        cfg.thumbnail?.let { put("thumbnail", thumbnailJsonValue(it)) }
        cfg.showLabel?.let { put("showLabel", it) }
    }

    private fun itemsJson(items: Map<String, ItemConfig>): Map<String, Any?> = buildMap {
        for ((key, value) in items.toSortedMap()) {
            if (!value.isEmpty) put(key, itemConfigJson(value))
        }
    }

    private fun itemPatchJsonValue(patch: ItemPatch): Map<String, Any?>? {
        if (patch.clearsAll) return null
        return buildMap {
            when (val l = patch.label) {
                FieldPatch.Inherit -> Unit
                FieldPatch.Clear -> put("label", null)
                is FieldPatch.Set -> put("label", l.value)
            }
            when (val t = patch.thumbnail) {
                FieldPatch.Inherit -> Unit
                FieldPatch.Clear -> put("thumbnail", null)
                is FieldPatch.Set -> put("thumbnail", thumbnailJsonValue(t.value))
            }
            when (val s = patch.showLabel) {
                FieldPatch.Inherit -> Unit
                FieldPatch.Clear -> put("showLabel", null)
                is FieldPatch.Set -> put("showLabel", s.value)
            }
        }
    }

    private fun scheduleJson(windows: List<ScheduleWindow>): List<Map<String, Any?>> = windows.map { window ->
        buildMap {
            put("id", window.id)
            if (window.days != ScheduleDay.ALL) {
                put("days", ScheduleDay.entries.filter(window.days::contains).map { it.value })
            }
            put("from", window.fromText)
            put("to", window.toText)
            val set = buildMap {
                window.set.theme?.let { put("theme", it.value) }
                window.set.colorMode?.let { put("colorMode", it.value) }
                window.set.screenRest?.takeUnless { it.isEmpty }?.let { put("screenRest", screenRestPatchJson(it)) }
            }
            put("set", set)
        }
    }

    private fun panelJson(panel: HookPanel) = mapOf(
        "id" to panel.id,
        "title" to panel.title,
        "template" to panel.template.value,
        "source" to panel.source,
        "refreshSeconds" to panel.refreshSeconds,
    )

    fun patchDocument(patch: ProfilePatch): Map<String, Any?> = buildMap {
        val homeObj = buildMap<String, Any?> {
            patch.order?.let { put("order", it) }
            patch.sections?.let { put("sections", it.map(::sectionJson)) }
            when (val sf = patch.startFocus) {
                FieldPatch.Inherit -> Unit
                FieldPatch.Clear -> put("startFocus", null)
                is FieldPatch.Set -> put("startFocus", sf.value)
            }
            patch.header?.takeUnless { it.isEmpty }?.let { put("header", headerPatchJson(it)) }
            patch.hidden?.let { put("hidden", it.sorted()) }
            patch.shown?.let { put("shown", it.sorted()) }
            patch.newApps?.let { put("newApps", newAppsJson(it)) }
        }
        if (homeObj.isNotEmpty()) put("home", homeObj)

        patch.items?.takeIf { it.isNotEmpty() }?.let { items ->
            put("items", items.toSortedMap().mapValues { (_, value) -> itemPatchJsonValue(value) })
        }

        val appObj = buildMap<String, Any?> {
            patch.theme?.let { put("theme", it.value) }
            patch.colorMode?.let { put("colorMode", it.value) }
            patch.layout?.let { put("layout", it.value) }
            patch.railPosition?.let { put("railPosition", it.value) }
            patch.panelPlacement?.let { put("panelPlacement", it.value) }
            patch.font?.let { put("font", if (it == HomeFont.THEME_DEFAULT) null else it.value) }
            patch.cardOpacityPercent?.let { put("cardOpacityPercent", it) }
            when (val wallpaper = patch.wallpaper) {
                FieldPatch.Inherit -> Unit
                FieldPatch.Clear -> put("wallpaper", null)
                is FieldPatch.Set -> put("wallpaper", wallpaper.value.toJson())
            }
            val tilesObj = buildMap<String, Any?> {
                patch.tileRadius?.let { put("radius", if (it == TileCornerRadius.THEME_DEFAULT) null else it.value) }
                patch.tileShadow?.let { put("shadow", if (it == TileShadow.THEME_DEFAULT) null else it.value) }
                patch.tileLabels?.let { put("showLabels", it) }
            }
            if (tilesObj.isNotEmpty()) put("tiles", tilesObj)
        }
        if (appObj.isNotEmpty()) put("appearance", appObj)

        patch.panels?.let { put("panels", it.map(::panelJson)) }
        patch.screenRest?.takeUnless { it.isEmpty }?.let { put("screenRest", screenRestPatchJson(it)) }
        patch.schedule?.let { put("schedule", scheduleJson(it)) }
    }

    private fun overlayDocument(overlay: DeviceOverlay): Map<String, Any?> {
        val matchObj = buildMap<String, Any?> {
            overlay.match.tvName?.let { put("tvName", it) }
            overlay.match.deviceCodename?.let { put("deviceCodename", it) }
        }
        return mapOf(
            "id" to overlay.id,
            "match" to matchObj,
            "set" to patchDocument(overlay.set),
        )
    }

    fun document(doc: FleetDocument): Map<String, Any?> {
        val profile = doc.base
        val homeObj = buildMap<String, Any?> {
            if (profile.sections.isNotEmpty()) {
                put("sections", profile.sections.map(::sectionJson))
            } else if (profile.order.isNotEmpty()) {
                put("order", profile.order)
            }
            profile.startFocus?.let { put("startFocus", it) }
            if (!profile.header.isDefault) put("header", headerJson(profile.header))
            if (profile.hidden.isNotEmpty()) put("hidden", profile.hidden.sorted())
            if (profile.shown.isNotEmpty()) put("shown", profile.shown.sorted())
            if (!profile.newApps.isDefault) put("newApps", newAppsJson(profile.newApps))
        }
        val appearance = profile.appearance
        val appearanceObj = buildMap {
            put("theme", appearance.theme.value)
            put("colorMode", appearance.colorMode.value)
            put("layout", appearance.layout.value)
            put("railPosition", appearance.railPosition.value)
            if (appearance.panelPlacement != PanelPlacement.TOP) put("panelPlacement", appearance.panelPlacement.value)
            if (appearance.font != HomeFont.THEME_DEFAULT) put("font", appearance.font.value)
            appearance.wallpaper?.let { put("wallpaper", it.toJson()) }
            if (appearance.cardOpacityPercent != HomeAppearance.DEFAULT_CARD_OPACITY_PERCENT) {
                put("cardOpacityPercent", appearance.cardOpacityPercent)
            }
            if (!appearance.tiles.isDefault) {
                put("tiles", buildMap {
                    if (appearance.tiles.radius != TileCornerRadius.THEME_DEFAULT) {
                        put("radius", appearance.tiles.radius.value)
                    }
                    if (appearance.tiles.shadow != TileShadow.THEME_DEFAULT) {
                        put("shadow", appearance.tiles.shadow.value)
                    }
                    if (!appearance.tiles.showLabels) put("showLabels", false)
                })
            }
        }

        return buildMap {
            doc.schemaUrl?.let { put("\$schema", it) }
            put("version", CANONICAL_PROFILE_VERSION)
            doc.meta?.takeUnless { it.isEmpty }?.let { meta ->
                put("meta", buildMap {
                    meta.name?.let { put("name", it) }
                    meta.revision?.let { put("revision", it) }
                    meta.source?.let { put("source", it) }
                })
            }
            if (homeObj.isNotEmpty()) put("home", homeObj)
            val itemsObj = itemsJson(profile.items)
            if (itemsObj.isNotEmpty()) put("items", itemsObj)
            put("appearance", appearanceObj)
            if (profile.panels.isNotEmpty()) put("panels", profile.panels.map(::panelJson))
            if (!profile.screenRest.isDefault) put("screenRest", screenRestJson(profile.screenRest))
            if (profile.schedule.isNotEmpty()) put("schedule", scheduleJson(profile.schedule))
            if (doc.devices.isNotEmpty()) put("devices", doc.devices.map(::overlayDocument))
        }
    }

    fun encode(doc: FleetDocument): ByteArray =
        (JsonText.encodeProfile(document(doc)) + "\n").toByteArray(Charsets.UTF_8)
}
