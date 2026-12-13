package com.georgebuilds.tvhome.pilot

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.provider.Settings
import android.widget.Toast

internal fun distributionSettings(activity: Activity): Pair<String, () -> Unit>? {
    val service = ComponentName(activity, HomeButtonService::class.java)
    val enabled = Settings.Secure.getString(activity.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        .orEmpty().split(':').any { ComponentName.unflattenFromString(it) == service }
    val label = activity.getString(if (enabled) R.string.home_button_on else R.string.home_button_off)
    return label to { openAccessibilitySettings(activity) }
}

private fun openAccessibilitySettings(activity: Activity) {
    // Android TV 8 exports this page without the standard Settings intent filter.
    val legacyPage = Intent().setClassName(
        "com.android.tv.settings", "com.android.tv.settings.system.AccessibilityActivity",
    )
    for (intent in listOf(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS), legacyPage)) {
        try {
            activity.startActivity(intent)
            return
        } catch (_: ActivityNotFoundException) {
            // Try the next system entry point.
        } catch (_: SecurityException) {
            // Some OEMs reserve a Settings entry point for system callers.
        }
    }
    Toast.makeText(activity, R.string.home_button_unavailable, Toast.LENGTH_LONG).show()
}
