package com.georgebuilds.tvhome.core

object TargetId {
    const val INPUT_PREFIX = "input:"
    const val MAX_INPUT_RAW_LENGTH = 250
    const val PACKAGE_PREFIX = "pkg:"
    const val MAX_PACKAGE_TARGET_LENGTH = 255
    const val SECTION_PREFIX = "section:"

    fun inputKey(rawInputId: String): String = INPUT_PREFIX + rawInputId

    fun isInputId(id: String): Boolean {
        if (!id.startsWith(INPUT_PREFIX)) return false
        val raw = id.substring(INPUT_PREFIX.length)
        if (raw.isEmpty() || raw.length > MAX_INPUT_RAW_LENGTH) return false
        for (i in raw.indices) {
            if (!isAllowedInputChar(raw[i])) return false
        }
        return true
    }

    private fun isAllowedInputChar(ch: Char): Boolean =
        ch in 'a'..'z' ||
            ch in 'A'..'Z' ||
            ch in '0'..'9' ||
            ch == '.' ||
            ch == '_' ||
            ch == '/' ||
            ch == '$' ||
            ch == ':' ||
            ch == '@' ||
            ch == '+' ||
            ch == '-'

    fun isComponent(id: String): Boolean {
        val parts = id.split('/')
        return parts.size == 2 && parts.all(::isDottedName)
    }

    private fun isDottedName(part: String): Boolean = part.split('.').all { segment ->
        segment.isNotEmpty() &&
            Character.isJavaIdentifierStart(segment.codePointAt(0)) &&
            segment.codePoints().allMatch {
                Character.isJavaIdentifierPart(it) && !Character.isIdentifierIgnorable(it)
            }
    }

    fun packageKey(packageName: String): String = PACKAGE_PREFIX + packageName

    /**
     * A package target: `pkg:` and a package name with the same segment rules as the package
     * half of [isComponent], at most [MAX_PACKAGE_TARGET_LENGTH] characters in total.
     */
    fun isPackageTarget(id: String): Boolean =
        id.startsWith(PACKAGE_PREFIX) &&
            id.length <= MAX_PACKAGE_TARGET_LENGTH &&
            isDottedName(id.substring(PACKAGE_PREFIX.length))

    fun isValidTarget(id: String): Boolean = isComponent(id) || isInputId(id) || isPackageTarget(id)

    fun sectionRef(sectionId: String): String = SECTION_PREFIX + sectionId

    fun sectionIdOf(id: String): String? {
        if (!id.startsWith(SECTION_PREFIX)) return null
        val sectionId = id.substring(SECTION_PREFIX.length)
        return sectionId.takeIf(HomeSections::isValidSectionId)
    }

    fun isSectionRef(id: String): Boolean = sectionIdOf(id) != null

    /** The package a component or package target names, or null for TV inputs and invalid IDs. */
    fun packageOf(id: String): String? = when {
        isPackageTarget(id) -> id.substring(PACKAGE_PREFIX.length)
        isComponent(id) -> id.substringBefore('/')
        else -> null
    }
}
