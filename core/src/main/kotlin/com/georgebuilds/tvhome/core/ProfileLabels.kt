package com.georgebuilds.tvhome.core

object ProfileLabels {
    const val MAX_LABEL_LENGTH = 32
    const val MAX_ENTRIES = 256

    private val DISALLOWED_TYPES = setOf(
        Character.FORMAT.toInt(),
        Character.SURROGATE.toInt(),
        Character.LINE_SEPARATOR.toInt(),
        Character.PARAGRAPH_SEPARATOR.toInt(),
    )

    /** Returns trimmed canonical label, or null if invalid. */
    fun sanitize(raw: String): String? {
        if (!isPlainUnicode(raw)) return null
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_LABEL_LENGTH) return null
        return trimmed
    }

    fun isPlainUnicode(value: String): Boolean = value.codePoints().noneMatch { cp ->
        Character.isISOControl(cp) || Character.getType(cp) in DISALLOWED_TYPES
    }
}
