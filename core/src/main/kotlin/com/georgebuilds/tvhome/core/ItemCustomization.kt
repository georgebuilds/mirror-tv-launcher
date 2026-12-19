package com.georgebuilds.tvhome.core

enum class ThumbnailFit(val value: String, val label: String) {
    COVER("cover", "Cover"),
    CONTAIN("contain", "Contain"),
    ;

    companion object {
        fun of(value: String): ThumbnailFit? = entries.firstOrNull { it.value == value }
    }
}

sealed interface ThumbnailSource {
    val raw: String

    data class RepoAsset(override val raw: String) : ThumbnailSource

    data class LanUrl(override val raw: String) : ThumbnailSource

    data class LocalAsset(override val raw: String, val id: String) : ThumbnailSource
}

data class ThumbnailSpec(
    val source: String,
    val fit: ThumbnailFit = ThumbnailFit.COVER,
    val background: String? = null,
) {
    val parsedSource: ThumbnailSource = ThumbnailRules.parseSource(source)
        ?: throw IllegalArgumentException("Invalid thumbnail source.")

    init {
        require(background == null || ThumbnailRules.isValidBackground(background)) {
            "Invalid thumbnail background color."
        }
    }

    val isShorthand: Boolean get() = fit == ThumbnailFit.COVER && background == null
}

data class ItemConfig(
    val label: String? = null,
    val thumbnail: ThumbnailSpec? = null,
    val showLabel: Boolean? = null,
) {
    val isEmpty: Boolean get() = label == null && thumbnail == null && showLabel == null
}

sealed interface FieldPatch<out T> {
    data object Inherit : FieldPatch<Nothing>

    data object Clear : FieldPatch<Nothing>

    data class Set<T>(val value: T) : FieldPatch<T>
}

data class ItemPatch(
    val label: FieldPatch<String> = FieldPatch.Inherit,
    val thumbnail: FieldPatch<ThumbnailSpec> = FieldPatch.Inherit,
    val showLabel: FieldPatch<Boolean> = FieldPatch.Inherit,
) {
    val isEmpty: Boolean
        get() = label === FieldPatch.Inherit &&
            thumbnail === FieldPatch.Inherit &&
            showLabel === FieldPatch.Inherit

    val clearsAll: Boolean
        get() = label === FieldPatch.Clear &&
            thumbnail === FieldPatch.Clear &&
            showLabel === FieldPatch.Clear

    fun applyTo(base: ItemConfig?): ItemConfig? {
        val next = ItemConfig(
            label = applyField(base?.label, label),
            thumbnail = applyField(base?.thumbnail, thumbnail),
            showLabel = applyField(base?.showLabel, showLabel),
        )
        return next.takeUnless { it.isEmpty }
    }

    fun mergeWith(delta: ItemPatch): ItemPatch = ItemPatch(
        label = mergeField(label, delta.label),
        thumbnail = mergeField(thumbnail, delta.thumbnail),
        showLabel = mergeField(showLabel, delta.showLabel),
    )

    fun pruneAgainst(remote: ItemConfig?): ItemPatch? {
        val pruned = ItemPatch(
            label = pruneField(label, remote?.label),
            thumbnail = pruneField(thumbnail, remote?.thumbnail),
            showLabel = pruneField(showLabel, remote?.showLabel),
        )
        return pruned.takeUnless { it.isEmpty }
    }

    companion object {
        val CLEAR_ALL = ItemPatch(
            label = FieldPatch.Clear,
            thumbnail = FieldPatch.Clear,
            showLabel = FieldPatch.Clear,
        )

        fun fromConfig(config: ItemConfig): ItemPatch = ItemPatch(
            label = config.label?.let { FieldPatch.Set(it) } ?: FieldPatch.Inherit,
            thumbnail = config.thumbnail?.let { FieldPatch.Set(it) } ?: FieldPatch.Inherit,
            showLabel = config.showLabel?.let { FieldPatch.Set(it) } ?: FieldPatch.Inherit,
        )

        private fun <T> applyField(base: T?, patch: FieldPatch<T>): T? = when (patch) {
            FieldPatch.Inherit -> base
            FieldPatch.Clear -> null
            is FieldPatch.Set -> patch.value
        }

        private fun <T> mergeField(base: FieldPatch<T>, delta: FieldPatch<T>): FieldPatch<T> =
            if (delta === FieldPatch.Inherit) base else delta

        private fun <T> pruneField(patch: FieldPatch<T>, remoteValue: T?): FieldPatch<T> = when (patch) {
            FieldPatch.Inherit -> FieldPatch.Inherit
            FieldPatch.Clear -> if (remoteValue == null) FieldPatch.Inherit else FieldPatch.Clear
            is FieldPatch.Set -> if (patch.value == remoteValue) FieldPatch.Inherit else patch
        }
    }
}

object ThumbnailRules {
    const val MAX_SOURCE_LENGTH = 256
    const val MAX_THUMBNAILS = 64
    const val MAX_BYTES = 512 * 1024
    const val MAX_SOURCE_WIDTH = 1920
    const val MAX_SOURCE_HEIGHT = 1080
    const val TARGET_WIDTH = 480
    const val TARGET_HEIGHT = 270
    const val LOCAL_PREFIX = "local:"

    private val REPO_ASSET_REGEX = Regex(
        "^[A-Za-z0-9][A-Za-z0-9._/-]*\\.(?:png|webp|jpg|jpeg)$",
        RegexOption.IGNORE_CASE,
    )
    private val LOCAL_ASSET_REGEX = Regex("^local:([0-9a-f]{16,64})$")
    private val IMAGE_EXT_REGEX = Regex("\\.(?:png|webp|jpg|jpeg)$", RegexOption.IGNORE_CASE)
    private val HEX_COLOR_REGEX = Regex("^#[0-9A-Fa-f]{6}$")

    fun parseSource(raw: String): ThumbnailSource? {
        if (raw.isEmpty() || raw.length > MAX_SOURCE_LENGTH) return null
        val localMatch = LOCAL_ASSET_REGEX.matchEntire(raw)
        if (localMatch != null) {
            return ThumbnailSource.LocalAsset(raw, localMatch.groupValues[1])
        }
        if (raw.startsWith("http://") || raw.startsWith("https://")) {
            val validLan = runCatching { RemoteUrlPolicy.panelSource(raw) }.isSuccess
            return if (validLan && IMAGE_EXT_REGEX.containsMatchIn(raw)) ThumbnailSource.LanUrl(raw) else null
        }
        if (!REPO_ASSET_REGEX.matches(raw)) return null
        if (raw.split('/').any { it.isEmpty() || it == "." || it == ".." }) return null
        return ThumbnailSource.RepoAsset(raw)
    }

    fun isValidSource(raw: String): Boolean = parseSource(raw) != null

    fun isValidBackground(hex: String): Boolean = HEX_COLOR_REGEX.matches(hex)

    fun isLanThumbnailUrl(raw: String): Boolean = parseSource(raw) is ThumbnailSource.LanUrl

    fun isLocalAssetId(id: String): Boolean = id.length in 16..64 && id.all { it in '0'..'9' || it in 'a'..'f' }
}

data class ThumbnailChange(
    val key: String,
    val before: ThumbnailSpec?,
    val after: ThumbnailSpec?,
    val available: Boolean,
)

data class ItemsDiff(
    val labels: LabelsDiff,
    val thumbnailsAdded: List<ThumbnailChange>,
    val thumbnailsUpdated: List<ThumbnailChange>,
    val thumbnailsRemoved: List<ThumbnailChange>,
    val showLabelChanges: Int,
    val changed: Boolean,
) {
    companion object {
        fun compute(
            current: Map<String, ItemConfig>,
            proposed: Map<String, ItemConfig>,
            availableIds: Set<String>,
            keys: ResolvedKeys = ResolvedKeys.NONE,
        ): ItemsDiff {
            val currentLabels = buildMap {
                for ((k, v) in current) v.label?.let { put(k, it) }
            }
            val proposedLabels = buildMap {
                for ((k, v) in proposed) v.label?.let { put(k, it) }
            }
            val labelsDiff = LabelsDiff.compute(currentLabels, proposedLabels, availableIds, keys)

            val currentThumbs = effectiveField(current, keys) { it.thumbnail }
            val proposedThumbs = effectiveField(proposed, keys) { it.thumbnail }
            val thumbComponents = (currentThumbs.keys + proposedThumbs.keys).sortedBy { comp ->
                (proposedThumbs[comp] ?: currentThumbs.getValue(comp)).first
            }
            val added = mutableListOf<ThumbnailChange>()
            val updated = mutableListOf<ThumbnailChange>()
            val removed = mutableListOf<ThumbnailChange>()
            for (component in thumbComponents) {
                val before = currentThumbs[component]?.second
                val after = proposedThumbs[component]?.second
                if (before == after) continue
                val key = (proposedThumbs[component] ?: currentThumbs.getValue(component)).first
                val change = ThumbnailChange(key, before, after, component in availableIds)
                when {
                    before == null -> added += change
                    after == null -> removed += change
                    else -> updated += change
                }
            }

            val currentShow = effectiveField(current, keys) { it.showLabel }
            val proposedShow = effectiveField(proposed, keys) { it.showLabel }
            val showKeys = currentShow.keys + proposedShow.keys
            val showChanges = showKeys.count { currentShow[it]?.second != proposedShow[it]?.second }

            val anyChanged = labelsDiff.changed ||
                added.isNotEmpty() ||
                updated.isNotEmpty() ||
                removed.isNotEmpty() ||
                showChanges > 0
            return ItemsDiff(
                labels = labelsDiff,
                thumbnailsAdded = added,
                thumbnailsUpdated = updated,
                thumbnailsRemoved = removed,
                showLabelChanges = showChanges,
                changed = anyChanged,
            )
        }

        private fun <T : Any> effectiveField(
            items: Map<String, ItemConfig>,
            keys: ResolvedKeys,
            extract: (ItemConfig) -> T?,
        ): Map<String, Pair<String, T>> {
            val out = hashMapOf<String, Pair<String, T>>()
            for ((key, config) in items.entries.sortedBy { TargetId.isPackageTarget(it.key) }) {
                val value = extract(config) ?: continue
                out.putIfAbsent(keys.canonical(key), key to value)
            }
            return out
        }
    }
}
