package com.georgebuilds.tvhome.pilot

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import android.widget.Toast

internal fun distributionSettings(activity: Activity): Pair<String, () -> Unit>? {
    val service = ComponentName(activity, HomeButtonService::class.java)
    val manager = activity.getSystemService(AccessibilityManager::class.java)
    val enabled = manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
        .any { ComponentName.unflattenFromString(it.id) == service }
    val label = activity.getString(if (enabled) R.string.home_button_on else R.string.home_button_off)
    return label to {
        try {
            activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, R.string.home_button_unavailable, Toast.LENGTH_LONG).show()
        }
    }
}
