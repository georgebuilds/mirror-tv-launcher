package com.georgebuilds.tvhome.core

/**
 * Optional customization for the Home screen header title and subtitle under `home.header`.
 */
data class HomeHeader(
    val title: String? = null,
    val showTitle: Boolean = true,
    val subtitle: String? = null,
    val showSubtitle: Boolean = true,
) {
    val isDefault: Boolean
        get() = title == null && showTitle && subtitle == null && showSubtitle

    companion object {
        const val MAX_TITLE_LENGTH = 40
        const val MAX_SUBTITLE_LENGTH = 96

        val DEFAULT = HomeHeader()

        fun sanitizeTitle(raw: String): String? = sanitizeText(raw, MAX_TITLE_LENGTH)

        fun sanitizeSubtitle(raw: String): String? = sanitizeText(raw, MAX_SUBTITLE_LENGTH)

        private fun sanitizeText(raw: String, maxLength: Int): String? {
            if (!ProfileLabels.isPlainUnicode(raw)) return null
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.length > maxLength) return null
            return trimmed
        }
    }
}

/**
 * Field-level patch for `home.header` inside device overlays (`devices[].set.home.header`)
 * and per-TV overrides. `title` and `subtitle` support tri-state inheritance/set/clear (`null`).
 */
data class HomeHeaderPatch(
    val title: FieldPatch<String> = FieldPatch.Inherit,
    val showTitle: Boolean? = null,
    val subtitle: FieldPatch<String> = FieldPatch.Inherit,
    val showSubtitle: Boolean? = null,
) {
    val isEmpty: Boolean
        get() = title === FieldPatch.Inherit &&
            showTitle == null &&
            subtitle === FieldPatch.Inherit &&
            showSubtitle == null

    fun applyTo(base: HomeHeader): HomeHeader = HomeHeader(
        title = when (title) {
            FieldPatch.Inherit -> base.title
            FieldPatch.Clear -> null
            is FieldPatch.Set -> title.value
        },
        showTitle = showTitle ?: base.showTitle,
        subtitle = when (subtitle) {
            FieldPatch.Inherit -> base.subtitle
            FieldPatch.Clear -> null
            is FieldPatch.Set -> subtitle.value
        },
        showSubtitle = showSubtitle ?: base.showSubtitle,
    )

    fun mergeWith(delta: HomeHeaderPatch): HomeHeaderPatch = HomeHeaderPatch(
        title = if (delta.title === FieldPatch.Inherit) title else delta.title,
        showTitle = delta.showTitle ?: showTitle,
        subtitle = if (delta.subtitle === FieldPatch.Inherit) subtitle else delta.subtitle,
        showSubtitle = delta.showSubtitle ?: showSubtitle,
    )

    fun pruneAgainst(remote: HomeHeader): HomeHeaderPatch? {
        val nextTitle = pruneField(title, remote.title)
        val nextShowTitle = showTitle?.takeIf { it != remote.showTitle }
        val nextSubtitle = pruneField(subtitle, remote.subtitle)
        val nextShowSubtitle = showSubtitle?.takeIf { it != remote.showSubtitle }
        return HomeHeaderPatch(
            title = nextTitle,
            showTitle = nextShowTitle,
            subtitle = nextSubtitle,
            showSubtitle = nextShowSubtitle,
        ).takeUnless { it.isEmpty }
    }

    private fun pruneField(patch: FieldPatch<String>, remote: String?): FieldPatch<String> = when (patch) {
        FieldPatch.Inherit -> FieldPatch.Inherit
        FieldPatch.Clear -> if (remote == null) FieldPatch.Inherit else FieldPatch.Clear
        is FieldPatch.Set -> if (patch.value == remote) FieldPatch.Inherit else patch
    }

    companion object {
        val EMPTY = HomeHeaderPatch()

        fun diff(before: HomeHeader, after: HomeHeader): HomeHeaderPatch? {
            val patch = HomeHeaderPatch(
                title = diffField(before.title, after.title),
                showTitle = if (before.showTitle != after.showTitle) after.showTitle else null,
                subtitle = diffField(before.subtitle, after.subtitle),
                showSubtitle = if (before.showSubtitle != after.showSubtitle) after.showSubtitle else null,
            )
            return patch.takeUnless { it.isEmpty }
        }

        private fun diffField(before: String?, after: String?): FieldPatch<String> = when {
            before == after -> FieldPatch.Inherit
            after == null -> FieldPatch.Clear
            else -> FieldPatch.Set(after)
        }
    }
}
