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
import java.text.Collator

internal data class Target(
    val key: String,
    val label: String,
    val intent: Intent,
    val kind: AppKind = AppKind.LEANBACK,
    val appInfoPackageName: String? = null,
    val banner: Drawable? = null,
    val icon: Drawable? = null,
)

@Suppress("DEPRECATION")
private fun PackageManager.queryActivitiesCompat(query: Intent): List<ResolveInfo> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        queryIntentActivities(query, PackageManager.ResolveInfoFlags.of(0L))
    } else {
        queryIntentActivities(query, 0)
    }

internal fun Context.readApps(artwork: Boolean = false): List<Target> {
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
        val label = item.loadLabel(manager).toString().takeIf(String::isNotBlank) ?: component.packageName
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
            kind = entry.kind,
            appInfoPackageName = component.packageName,
            banner = banner,
            icon = icon,
        )
    }.sortedWith(compareBy<Target, String>(collator) { it.label }.thenBy { it.key })
}

internal fun List<Target>.orderedBy(ids: List<String>): List<Target> {
    val ranks = ids.withIndex().associate { it.value to it.index }
    return sortedBy { ranks[it.key] ?: Int.MAX_VALUE }
}
