package com.georgebuilds.tvhome.core

import com.georgebuilds.tvhome.core.ProfileJsonInput.Token
import com.georgebuilds.tvhome.core.ProfileJsonInput.Tokens
import com.georgebuilds.tvhome.core.ProfileJsonInput.rejectCredentialKey

/** Strict v1 Home layout and item customization decoding for base profiles and overlays. */
object ProfileHomeJson {
    private fun readTargetList(reader: Tokens, allowInput: Boolean, label: String): LinkedHashSet<String> {
        require(reader.peek() == Token.BEGIN_ARRAY) { "Expected a $label array." }
        val ids = linkedSetOf<String>()
        reader.beginArray()
        while (reader.hasNext()) {
            require(reader.peek() == Token.STRING) { "Expected a target ID in $label." }
            val id = reader.nextString()
            val valid = if (allowInput) TargetId.isValidTarget(id) else (TargetId.isComponent(id) || TargetId.isPackageTarget(id))
            require(valid && ids.add(id)) { "Invalid or duplicate target ID in $label." }
        }
        reader.endArray()
        return ids
    }

    private fun readSections(reader: Tokens): List<HomeSection> {
        require(reader.peek() == Token.BEGIN_ARRAY) { "Expected a sections array." }
        val sections = mutableListOf<HomeSection>()
        val seenIds = mutableSetOf<String>()
        val seenItems = mutableSetOf<String>()
        reader.beginArray()
        while (reader.hasNext()) {
            require(sections.size < HomeSections.MAX_SECTIONS) { "Use at most ${HomeSections.MAX_SECTIONS} sections." }
            require(reader.peek() == Token.BEGIN_OBJECT) { "Expected a section object." }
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
                        require(reader.peek() == Token.STRING) { "Expected a section ID." }
                        val value = reader.nextString()
                        require(HomeSections.isValidSectionId(value) && seenIds.add(value)) {
                            "Invalid or duplicate section ID."
                        }
                        id = value
                    }
                    "title" -> {
                        require(reader.peek() == Token.STRING) { "Expected a section title." }
                        title = HomeSections.sanitizeTitle(reader.nextString())
                            ?: throw IllegalArgumentException("Invalid section title.")
                    }
                    "showLabels" -> {
                        require(reader.peek() == Token.BOOLEAN) { "Expected boolean for section showLabels." }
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

    private fun readHeader(reader: Tokens, allowNull: Boolean): HomeHeaderPatch {
        require(reader.peek() == Token.BEGIN_OBJECT) { "Expected a header object." }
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
                    if (reader.peek() == Token.NULL) {
                        require(allowNull) { "Header title cannot be null in base profile." }
                        reader.nextNull()
                        title = FieldPatch.Clear
                    } else {
                        require(reader.peek() == Token.STRING) { "Expected a header title string." }
                        val sanitized = HomeHeader.sanitizeTitle(reader.nextString())
                            ?: throw IllegalArgumentException("Invalid header title.")
                        title = FieldPatch.Set(sanitized)
                    }
                }
                "showTitle" -> {
                    require(reader.peek() == Token.BOOLEAN) { "Expected boolean for showTitle." }
                    showTitle = reader.nextBoolean()
                }
                "subtitle" -> {
                    if (reader.peek() == Token.NULL) {
                        require(allowNull) { "Header subtitle cannot be null in base profile." }
                        reader.nextNull()
                        subtitle = FieldPatch.Clear
                    } else {
                        require(reader.peek() == Token.STRING) { "Expected a header subtitle string." }
                        val sanitized = HomeHeader.sanitizeSubtitle(reader.nextString())
                            ?: throw IllegalArgumentException("Invalid header subtitle.")
                        subtitle = FieldPatch.Set(sanitized)
                    }
                }
                "showSubtitle" -> {
                    require(reader.peek() == Token.BOOLEAN) { "Expected boolean for showSubtitle." }
                    showSubtitle = reader.nextBoolean()
                }
                else -> throw IllegalArgumentException("Unexpected header field: $field.")
            }
        }
        reader.endObject()
        return HomeHeaderPatch(title = title, showTitle = showTitle, subtitle = subtitle, showSubtitle = showSubtitle)
    }

    private fun readVisibility(reader: Tokens): NewAppVisibility {
        require(reader.peek() == Token.STRING) { "Expected show or hide in newApps." }
        val value = reader.nextString()
        return NewAppVisibility.entries.firstOrNull { it.value == value }
            ?: throw IllegalArgumentException("Expected show or hide in newApps.")
    }

    private fun readNewApps(reader: Tokens): NewAppsPolicy {
        require(reader.peek() == Token.BEGIN_OBJECT) { "Expected a newApps object." }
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
                    require(reader.peek() == Token.STRING) { "Expected end or start in newApps position." }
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

    data class ParsedHome(
        val order: List<String>? = null,
        val sections: List<HomeSection>? = null,
        val startFocus: FieldPatch<String> = FieldPatch.Inherit,
        val header: HomeHeaderPatch? = null,
        val hidden: Set<String>? = null,
        val shown: Set<String>? = null,
        val newApps: NewAppsPolicy? = null,
    )

    fun readHome(reader: Tokens, allowNull: Boolean): ParsedHome {
        require(reader.peek() == Token.BEGIN_OBJECT) { "Expected a home object." }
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
                    if (reader.peek() == Token.NULL) {
                        require(allowNull) { "startFocus cannot be null in base profile." }
                        reader.nextNull()
                        startFocus = FieldPatch.Clear
                    } else {
                        require(reader.peek() == Token.STRING) { "Expected a startFocus string." }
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

    private fun readThumbnailSpec(reader: Tokens): ThumbnailSpec {
        if (reader.peek() == Token.STRING) {
            val source = reader.nextString()
            require(ThumbnailRules.parseSource(source) != null) { "Invalid thumbnail source." }
            return ThumbnailSpec(source = source)
        }
        require(reader.peek() == Token.BEGIN_OBJECT) { "Expected a thumbnail string or object." }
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
                    require(reader.peek() == Token.STRING) { "Expected a thumbnail source string." }
                    val raw = reader.nextString()
                    require(ThumbnailRules.parseSource(raw) != null) { "Invalid thumbnail source." }
                    source = raw
                }
                "fit" -> {
                    require(reader.peek() == Token.STRING) { "Expected cover or contain for thumbnail fit." }
                    fit = ThumbnailFit.of(reader.nextString())
                        ?: throw IllegalArgumentException("Expected cover or contain for thumbnail fit.")
                }
                "background" -> {
                    require(reader.peek() == Token.STRING) { "Expected a #RRGGBB thumbnail background." }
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

    fun readItemsPatchMap(reader: Tokens, allowNull: Boolean): LinkedHashMap<String, ItemPatch> {
        require(reader.peek() == Token.BEGIN_OBJECT) { "Expected an items object." }
        val items = linkedMapOf<String, ItemPatch>()
        var thumbCount = 0
        reader.beginObject()
        while (reader.hasNext()) {
            val key = reader.nextName()
            require(key !in items) { "Duplicate items key." }
            require(items.size < ProfileLabels.MAX_ENTRIES) { "Use at most ${ProfileLabels.MAX_ENTRIES} custom items." }
            require(TargetId.isValidTarget(key)) { "Invalid items target ID." }
            if (reader.peek() == Token.NULL) {
                require(allowNull) { "Item entry cannot be null in base profile." }
                reader.nextNull()
                items[key] = ItemPatch.CLEAR_ALL
                continue
            }
            require(reader.peek() == Token.BEGIN_OBJECT) { "Expected an item customization object." }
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
                        if (reader.peek() == Token.NULL) {
                            require(allowNull) { "Item label cannot be null in base profile." }
                            reader.nextNull()
                            label = FieldPatch.Clear
                        } else {
                            require(reader.peek() == Token.STRING) { "Expected a custom label string." }
                            val sanitized = ProfileLabels.sanitize(reader.nextString())
                                ?: throw IllegalArgumentException("Invalid custom label.")
                            label = FieldPatch.Set(sanitized)
                        }
                    }
                    "thumbnail" -> {
                        if (reader.peek() == Token.NULL) {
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
                        if (reader.peek() == Token.NULL) {
                            require(allowNull) { "Item showLabel cannot be null in base profile." }
                            reader.nextNull()
                            showLabel = FieldPatch.Clear
                        } else {
                            require(reader.peek() == Token.BOOLEAN) { "Expected boolean for showLabel." }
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
}
