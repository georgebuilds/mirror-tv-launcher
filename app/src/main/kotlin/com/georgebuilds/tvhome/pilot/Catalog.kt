package com.georgebuilds.tvhome.pilot

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import java.text.Collator

internal data class Target(
    val key: String,
    val label: String,
    val intent: Intent,
    val banner: Drawable? = null,
    val icon: Drawable? = null,
)

internal fun Context.readApps(artwork: Boolean = false): List<Target> {
    val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
    val manager = packageManager
    val collator = Collator.getInstance()
    val defaultIcon = if (artwork) manager.defaultActivityIcon.constantState else null
    return manager.queryIntentActivities(query, 0)
        .filter { it.activityInfo.packageName != packageName && it.activityInfo.exported }
        .map { item ->
            val component = ComponentName(item.activityInfo.packageName, item.activityInfo.name)
            val launch = Intent(query).setComponent(component)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            val label = item.loadLabel(manager)?.toString()?.takeIf(String::isNotBlank) ?: component.packageName
            val banner = if (artwork) runCatching { item.activityInfo.loadBanner(manager) }.getOrNull() else null
            val icon = if (artwork && banner == null) {
                runCatching { item.loadIcon(manager) }.getOrNull()?.takeUnless { it.constantState == defaultIcon }
            } else null
            Target(component.flattenToString(), label, launch, banner, icon)
        }
        .distinctBy { it.key }
        .sortedWith(compareBy<Target, String>(collator) { it.label }.thenBy { it.key })
}

internal fun List<Target>.orderedBy(ids: List<String>): List<Target> {
    val ranks = ids.withIndex().associate { it.value to it.index }
    return sortedBy { ranks[it.key] ?: Int.MAX_VALUE }
}
