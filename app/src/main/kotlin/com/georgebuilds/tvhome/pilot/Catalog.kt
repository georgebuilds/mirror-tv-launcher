package com.georgebuilds.tvhome.pilot

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import java.text.Collator

internal data class Target(val key: String, val label: String, val intent: Intent) {
    val isApp get() = key.contains('/')
    override fun toString() = label
}

internal fun Context.readApps(): List<Target> {
    val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
    val collator = Collator.getInstance()
    return packageManager.queryIntentActivities(query, 0)
        .filter { it.activityInfo.packageName != packageName && it.activityInfo.exported }
        .map {
            val component = ComponentName(it.activityInfo.packageName, it.activityInfo.name)
            val launch = Intent(query).setComponent(component)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            Target(component.flattenToString(), it.loadLabel(packageManager).toString(), launch)
        }
        .distinctBy { it.key }
        .sortedWith(compareBy<Target, String>(collator) { it.label }.thenBy { it.key })
}
