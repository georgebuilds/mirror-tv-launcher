package com.georgebuilds.tvhome.pilot

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.TvInputBadge
import com.georgebuilds.tvhome.core.TvInputPort
import java.text.Collator

internal enum class TargetKind { APP, TV_INPUT }

internal data class Target(
    val key: String,
    val label: String,
    val intent: Intent,
    val banner: Drawable? = null,
    val icon: Drawable? = null,
    val kind: TargetKind = TargetKind.APP,
    val defaultLabel: String = label,
    val inputBadge: TvInputBadge? = null,
    val owningPackageName: String? = null,
) {
    val hasCustomLabel: Boolean get() = label != defaultLabel
}

internal data class CatalogSnapshot(
    val apps: List<Target>,
    val inputs: List<Target>,
) {
    val all: List<Target> get() = apps + inputs
    val allAppsOrder: List<Target> get() = inputs + apps
}

internal fun Context.readApps(
    artwork: Boolean = false,
    profile: HomeProfile = HomeProfile(),
): List<Target> {
    val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
    val manager = packageManager
    val collator = Collator.getInstance()
    val defaultIcon = if (artwork) manager.defaultActivityIcon.constantState else null
    return manager.queryIntentActivities(query, 0)
        .filter { it.activityInfo.packageName != packageName && it.activityInfo.exported }
        .map { item ->
            val component = ComponentName(item.activityInfo.packageName, item.activityInfo.name)
            val key = component.flattenToString()
            val launch = Intent(query).setComponent(component)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            val defaultLabel = item.loadLabel(manager).toString().takeIf(String::isNotBlank) ?: component.packageName
            val label = profile.displayLabel(key, defaultLabel)
            val banner = if (artwork) runCatching { item.activityInfo.loadBanner(manager) }.getOrNull() else null
            val icon = if (artwork && banner == null) {
                runCatching { item.loadIcon(manager) }.getOrNull()?.takeUnless { it.constantState == defaultIcon }
            } else null
            Target(
                key = key,
                label = label,
                intent = launch,
                banner = banner,
                icon = icon,
                kind = TargetKind.APP,
                defaultLabel = defaultLabel,
                inputBadge = null,
                owningPackageName = component.packageName,
            )
        }
        .distinctBy { it.key }
        .sortedWith(compareBy<Target, String>(collator) { it.label }.thenBy { it.key })
}

internal fun Context.readCatalog(
    profile: HomeProfile = HomeProfile(),
    artwork: Boolean = false,
    inputSource: TvInputDataSource = defaultTvInputDataSource(this),
): CatalogSnapshot {
    val apps = readApps(artwork = artwork, profile = profile)
    val discovered = inputSource.readInputs(this).distinctBy { it.key }
    val disambiguated = TvInputPort.disambiguateLabels(discovered.map { it.key to it.rawLabel })
    val inputs = discovered.map { input ->
        val defaultLabel = disambiguated[input.key] ?: input.rawLabel
        val badge = TvInputPort.badgeFor(input.typeCode, defaultLabel)
        val label = profile.displayLabel(input.key, defaultLabel)
        Target(
            key = input.key,
            label = label,
            intent = input.intent,
            banner = null,
            icon = null,
            kind = TargetKind.TV_INPUT,
            defaultLabel = defaultLabel,
            inputBadge = badge,
            owningPackageName = input.owningPackageName,
        )
    }.sortedWith(
        compareBy<Target>(
            { it.inputBadge?.sortGroup ?: Int.MAX_VALUE },
            { it.inputBadge?.portNumber ?: 0 },
            { it.defaultLabel },
            { it.key },
        ),
    )
    return CatalogSnapshot(apps = apps, inputs = inputs)
}

internal fun List<Target>.orderedBy(ids: List<String>): List<Target> {
    val ranks = ids.withIndex().associate { it.value to it.index }
    return sortedBy { ranks[it.key] ?: Int.MAX_VALUE }
}
