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
    return label to {
        try {
            activity.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, R.string.home_button_unavailable, Toast.LENGTH_LONG).show()
        }
    }
}
