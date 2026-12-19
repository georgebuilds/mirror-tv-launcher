package com.georgebuilds.tvhome.core

data class HomeSection(
    val id: String,
    val title: String,
    val items: List<String>,
    val showLabels: Boolean? = null,
) {
    init {
        require(HomeSections.isValidSectionId(id)) { "Invalid section ID." }
        require(HomeSections.sanitizeTitle(title) == title) { "Invalid section title." }
        require(items.toSet().size == items.size) { "Duplicate item in section." }
    }
}

data class HomePage(
    val sectionId: String?,
    val sectionTitle: String?,
    val sectionPageIndex: Int,
    val sectionPageCount: Int,
    val startIndex: Int,
    val itemCount: Int,
    val sectionShowLabels: Boolean? = null,
) {
    val endIndexExclusive: Int get() = startIndex + itemCount

    val headerText: String?
        get() = when {
            sectionTitle == null -> null
            sectionPageCount > 1 -> "$sectionTitle ${sectionPageIndex + 1}/$sectionPageCount"
            else -> sectionTitle
        }
}

data class HomePageLayout<T>(
    val visibleItems: List<T>,
    val pages: List<HomePage>,
    val sectionByComponent: Map<String, String?>,
)

object HomeSections {
    const val MAX_SECTIONS = 8
    const val MAX_TITLE_LENGTH = 24
    const val MORE_SECTION_TITLE = "More"

    private val SECTION_ID_REGEX = Regex("[a-z][a-z0-9-]{0,31}")

    fun isValidSectionId(value: String): Boolean = SECTION_ID_REGEX.matches(value)

    fun sanitizeTitle(raw: String): String? {
        if (!ProfileLabels.isPlainUnicode(raw)) return null
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_TITLE_LENGTH) return null
        return trimmed
    }

    fun isValidStartFocus(value: String, sections: List<HomeSection>): Boolean {
        if (TargetId.isValidTarget(value)) return true
        val sectionId = TargetId.sectionIdOf(value) ?: return false
        return sections.any { it.id == sectionId }
    }

    fun flatPages(itemCount: Int, pageSize: Int = HomeNavigation.PAGE_SIZE): List<HomePage> {
        if (itemCount <= 0) return emptyList()
        val total = (itemCount + pageSize - 1) / pageSize
        return List(total) { pageIdx ->
            val start = pageIdx * pageSize
            val count = minOf(pageSize, itemCount - start)
            HomePage(
                sectionId = null,
                sectionTitle = null,
                sectionPageIndex = pageIdx,
                sectionPageCount = total,
                startIndex = start,
                itemCount = count,
            )
        }
    }

    /**
     * Builds rendered items and 6-tile pages for [profile].
     *
     * When `profile.sections` is empty, arranges [visibleTargets] with `profile.arrange` and slices
     * them into untitled flat pages. When `profile.sections` is non-empty, groups visible targets
     * by section (exact component keys win over `pkg:` keys), skips sections with no visible items,
     * collects remaining installed visible items under an implicit `More` section (placed at start
     * or end per `newApps.position`), and slices each section on page boundaries.
     */
    fun <T> buildPages(
        profile: HomeProfile,
        visibleTargets: List<T>,
        keyOf: (T) -> String,
        keys: ResolvedKeys = ResolvedKeys.NONE,
        pageSize: Int = HomeNavigation.PAGE_SIZE,
    ): HomePageLayout<T> {
        if (profile.sections.isEmpty()) {
            val ordered = profile.arrange(visibleTargets, keyOf, keys)
            val pages = flatPages(ordered.size, pageSize)
            return HomePageLayout(ordered, pages, emptyMap())
        }
        val byKey = visibleTargets.associateBy(keyOf)
        val claimedBySection = linkedMapOf<String, String>()
        for (section in profile.sections) {
            for (itemKey in section.items) {
                if (!TargetId.isPackageTarget(itemKey) && itemKey in byKey) {
                    claimedBySection.putIfAbsent(itemKey, section.id)
                }
            }
        }
        for (section in profile.sections) {
            for (itemKey in section.items) {
                if (TargetId.isPackageTarget(itemKey)) {
                    val canonical = keys.canonical(itemKey)
                    if (canonical in byKey) {
                        claimedBySection.putIfAbsent(canonical, section.id)
                    }
                }
            }
        }

        val namedBuckets = mutableListOf<Triple<HomeSection?, String, List<T>>>()
        for (section in profile.sections) {
            val added = hashSetOf<String>()
            val bucket = mutableListOf<T>()
            for (itemKey in section.items) {
                val canonical = keys.canonical(itemKey)
                if (claimedBySection[canonical] == section.id && added.add(canonical)) {
                    bucket += byKey.getValue(canonical)
                }
            }
            if (bucket.isNotEmpty()) {
                namedBuckets += Triple(section, section.title, bucket)
            }
        }

        val unnamed = visibleTargets.filter { keyOf(it) !in claimedBySection }
        val allBuckets = mutableListOf<Triple<HomeSection?, String, List<T>>>()
        if (unnamed.isNotEmpty() && profile.newApps.position == NewAppPosition.START) {
            allBuckets += Triple(null, MORE_SECTION_TITLE, unnamed)
        }
        allBuckets += namedBuckets
        if (unnamed.isNotEmpty() && profile.newApps.position == NewAppPosition.END) {
            allBuckets += Triple(null, MORE_SECTION_TITLE, unnamed)
        }

        val rendered = mutableListOf<T>()
        val pages = mutableListOf<HomePage>()
        val sectionByComponent = linkedMapOf<String, String?>()
        for ((section, title, bucket) in allBuckets) {
            val totalSectionPages = (bucket.size + pageSize - 1) / pageSize
            for (subIdx in 0 until totalSectionPages) {
                val sliceStart = subIdx * pageSize
                val sliceEnd = minOf(sliceStart + pageSize, bucket.size)
                val startIndex = rendered.size
                for (i in sliceStart until sliceEnd) {
                    val item = bucket[i]
                    rendered += item
                    sectionByComponent[keyOf(item)] = section?.id
                }
                pages += HomePage(
                    sectionId = section?.id,
                    sectionTitle = title,
                    sectionPageIndex = subIdx,
                    sectionPageCount = totalSectionPages,
                    startIndex = startIndex,
                    itemCount = sliceEnd - sliceStart,
                    sectionShowLabels = section?.showLabels,
                )
            }
        }
        return HomePageLayout(rendered, pages, sectionByComponent)
    }

    fun pageIndexOf(pages: List<HomePage>, itemIndex: Int): Int {
        for (i in pages.indices) {
            val p = pages[i]
            if (itemIndex in p.startIndex until p.endIndexExclusive) return i
        }
        return 0
    }

    /**
     * Resolves `home.startFocus` to a visible item index, or null when unset or unavailable.
     * Supports target IDs (`pkg:`, component, `input:`) and `section:<id>` references.
     */
    fun resolveStartFocus(
        startFocus: String?,
        visibleKeys: List<String>,
        pages: List<HomePage>,
        keys: ResolvedKeys = ResolvedKeys.NONE,
    ): Int? {
        if (startFocus == null || visibleKeys.isEmpty()) return null
        val sectionId = TargetId.sectionIdOf(startFocus)
        if (sectionId != null) {
            return pages.firstOrNull { it.sectionId == sectionId }?.startIndex
        }
        val exactIndex = visibleKeys.indexOf(startFocus)
        if (exactIndex >= 0) return exactIndex
        val canonical = keys.canonical(startFocus)
        val canonicalIndex = visibleKeys.indexOf(canonical)
        return canonicalIndex.takeIf { it >= 0 }
    }

    /**
     * Applies a Hold-OK move of a single visible item from [fromIndex] to [toIndex] onto [sections],
     * preserving unavailable/hidden items and moving items cleanly across sections or into `More`.
     */
    fun moveVisibleItem(
        sections: List<HomeSection>,
        visibleKeys: List<String>,
        pages: List<HomePage>,
        fromIndex: Int,
        toIndex: Int,
        keys: ResolvedKeys = ResolvedKeys.NONE,
    ): List<HomeSection> {
        if (fromIndex !in visibleKeys.indices || toIndex !in visibleKeys.indices || fromIndex == toIndex) {
            return sections
        }
        val movedComponent = visibleKeys[fromIndex]
        val destinationSectionId = pages[pageIndexOf(pages, toIndex)].sectionId

        val visibleBySection = linkedMapOf<String?, MutableList<String>>()
        for (page in pages) {
            val list = visibleBySection.getOrPut(page.sectionId) { mutableListOf() }
            for (i in page.startIndex until page.endIndexExclusive) {
                list += visibleKeys[i]
            }
        }
        val sourceSectionId = pages[pageIndexOf(pages, fromIndex)].sectionId
        val destList = visibleBySection.getOrPut(destinationSectionId) { mutableListOf() }
        val destLocalIndex = computeLocalIndexInSection(pages, toIndex, destinationSectionId)
        val sourceList = visibleBySection.getValue(sourceSectionId)
        sourceList.remove(movedComponent)
        val insertAt = destLocalIndex.coerceIn(0, destList.size)
        destList.add(insertAt, movedComponent)

        return sections.map { section ->
            val desiredVisible = visibleBySection[section.id].orEmpty()
            val updatedItems = rewriteSectionItems(
                existingItems = section.items,
                desiredVisible = desiredVisible,
                removedComponent = if (sourceSectionId == section.id && destinationSectionId != section.id) movedComponent else null,
                keys = keys,
            )
            section.copy(items = updatedItems)
        }
    }

    private fun computeLocalIndexInSection(pages: List<HomePage>, globalIndex: Int, sectionId: String?): Int {
        val targetPageIdx = pageIndexOf(pages, globalIndex)
        var offset = 0
        for (i in 0 until targetPageIdx) {
            if (pages[i].sectionId == sectionId) offset += pages[i].itemCount
        }
        return offset + (globalIndex - pages[targetPageIdx].startIndex)
    }

    private fun rewriteSectionItems(
        existingItems: List<String>,
        desiredVisible: List<String>,
        removedComponent: String?,
        keys: ResolvedKeys,
    ): List<String> {
        val desiredSet = desiredVisible.toHashSet()
        val desiredKeys = desiredVisible.map { TargetResolver.preferredKey(it, keys) }.iterator()
        val filled = hashSetOf<String>()
        val result = mutableListOf<String>()
        for (key in existingItems) {
            val component = keys.canonical(key)
            when {
                component == removedComponent -> Unit
                component !in desiredSet -> result += key
                filled.add(component) -> result += desiredKeys.next()
            }
        }
        while (desiredKeys.hasNext()) {
            result += desiredKeys.next()
        }
        return result
    }
}
