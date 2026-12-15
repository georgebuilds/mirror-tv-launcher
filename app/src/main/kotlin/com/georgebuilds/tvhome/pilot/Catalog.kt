package com.georgebuilds.tvhome.pilot

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.drawable.Drawable
import android.os.Build
import com.georgebuilds.tvhome.core.AppKind
import com.georgebuilds.tvhome.core.CatalogCandidate
import com.georgebuilds.tvhome.core.CatalogResolver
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
    val appKind: AppKind = AppKind.LEANBACK,
    val defaultLabel: String = label,
    val inputBadge: TvInputBadge? = null,
    val owningPackageName: String? = null,
) {
    val hasCustomLabel: Boolean get() = label != defaultLabel
    val defaultHiddenOnHome: Boolean get() = kind == TargetKind.APP && appKind.defaultHiddenOnHome
    val appInfoPackageName: String? get() = if (kind == TargetKind.APP) owningPackageName else null
}

internal data class CatalogSnapshot(
    val apps: List<Target>,
    val inputs: List<Target>,
) {
    val all: List<Target> get() = apps + inputs
    val allAppsOrder: List<Target> get() = inputs + apps
}

@Suppress("DEPRECATION")
private fun PackageManager.queryActivitiesCompat(query: Intent): List<ResolveInfo> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        queryIntentActivities(query, PackageManager.ResolveInfoFlags.of(0L))
    } else {
        queryIntentActivities(query, 0)
    }

internal fun Context.readApps(
    artwork: Boolean = false,
    profile: HomeProfile = HomeProfile(),
): List<Target> {
    val leanbackQuery = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
    val launcherQuery = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    val manager = packageManager
    val collator = Collator.getInstance()
    val defaultIcon = if (artwork) manager.defaultActivityIcon.constantState else null

    val infoByKey = hashMapOf<Pair<AppKind, String>, ResolveInfo>()
    fun collect(query: Intent, kind: AppKind): List<CatalogCandidate> {
        val candidates = mutableListOf<CatalogCandidate>()
        for (item in manager.queryActivitiesCompat(query)) {
            val info = item.activityInfo ?: continue
            val componentKey = ComponentName(info.packageName, info.name).flattenToString()
            infoByKey.putIfAbsent(kind to componentKey, item)
            candidates += CatalogCandidate(
                componentKey = componentKey,
                packageName = info.packageName,
                exported = info.exported,
                enabled = info.isEnabled,
            )
        }
        return candidates
    }

    val leanbackCandidates = collect(leanbackQuery, AppKind.LEANBACK)
    val launcherCandidates = collect(launcherQuery, AppKind.STANDARD)
    val resolved = CatalogResolver.resolve(packageName, leanbackCandidates, launcherCandidates)

    return resolved.mapNotNull { entry ->
        val item = infoByKey[entry.kind to entry.componentKey] ?: return@mapNotNull null
        val info = item.activityInfo ?: return@mapNotNull null
        val component = ComponentName(info.packageName, info.name)
        val launchQuery = if (entry.kind == AppKind.LEANBACK) leanbackQuery else launcherQuery
        val launch = Intent(launchQuery).setComponent(component)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        val defaultLabel = item.loadLabel(manager).toString().takeIf(String::isNotBlank) ?: component.packageName
        val label = profile.displayLabel(entry.componentKey, defaultLabel)
        val banner = if (artwork) runCatching { info.loadBanner(manager) }.getOrNull() else null
        val icon = if (artwork && banner == null) {
            runCatching { item.loadIcon(manager) }.getOrNull()?.takeUnless { it.constantState == defaultIcon }
        } else {
            null
        }
        Target(
            key = entry.componentKey,
            label = label,
            intent = launch,
            banner = banner,
            icon = icon,
            kind = TargetKind.APP,
            appKind = entry.kind,
            defaultLabel = defaultLabel,
            inputBadge = null,
            owningPackageName = component.packageName,
        )
    }.sortedWith(compareBy<Target, String>(collator) { it.label }.thenBy { it.key })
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
            appKind = AppKind.LEANBACK,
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

internal fun List<Target>.relabelFor(profile: HomeProfile): List<Target> {
    val collator = Collator.getInstance()
    val relabeled = map { target ->
        val nextLabel = profile.displayLabel(target.key, target.defaultLabel)
        if (nextLabel == target.label) target else target.copy(label = nextLabel)
    }
    val (apps, inputs) = relabeled.partition { it.kind == TargetKind.APP }
    val sortedApps = apps.sortedWith(compareBy<Target, String>(collator) { it.label }.thenBy { it.key })
    return sortedApps + inputs
}
