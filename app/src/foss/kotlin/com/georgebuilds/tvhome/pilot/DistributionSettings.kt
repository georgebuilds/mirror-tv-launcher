package com.georgebuilds.tvhome.pilot

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import com.georgebuilds.tvhome.core.HomeSetupCard

internal fun readAlternateRoute(context: Context): AlternateRouteSnapshot {
    val enabled = isHomeButtonServiceEnabled(context)
    val bound = HomeButtonBinding.isConnected
    val previouslyBound = FossHomeSetupPrefs(context).wasPreviouslyBound()
    return AlternateRouteSnapshot(
        supported = true,
        previouslyBound = previouslyBound,
        enabled = enabled,
        bound = bound,
    )
}

internal fun observeAlternateRoute(listener: (Boolean) -> Unit): () -> Unit =
    HomeButtonBinding.observe(listener)

internal fun alternateCardContent(context: Context, card: HomeSetupCard): HomeSetupCardContent? {
    val skip = context.getString(R.string.home_setup_skip)
    return when (card) {
        is HomeSetupCard.AlternateTest -> {
            val otherName = card.otherHomeLabel ?: context.getString(R.string.home_button_test_default_oem)
            HomeSetupCardContent(
                title = context.getString(R.string.home_button_test_title),
                lines = listOf(
                    context.getString(R.string.home_button_test_body, otherName),
                    context.getString(R.string.home_button_test_step),
                ),
                primaryLabel = context.getString(R.string.home_button_open_accessibility),
                skipLabel = skip,
            )
        }
        HomeSetupCard.AlternateWaiting -> HomeSetupCardContent(
            title = context.getString(R.string.home_button_waiting_title),
            lines = listOf(context.getString(R.string.home_button_waiting_body)),
            primaryLabel = context.getString(R.string.home_button_open_accessibility),
            skipLabel = skip,
        )
        HomeSetupCard.AlternateWaitingTimedOut -> HomeSetupCardContent(
            title = context.getString(R.string.home_button_waiting_timeout_title),
            lines = listOf(context.getString(R.string.home_button_waiting_body)),
            primaryLabel = context.getString(R.string.home_button_open_accessibility),
            skipLabel = skip,
            politeAnnouncement = true,
        )
        HomeSetupCard.AlternateSettingsUnavailable -> HomeSetupCardContent(
            title = context.getString(R.string.home_button_unavailable),
            lines = listOf(context.getString(R.string.home_button_test_step)),
            primaryLabel = context.getString(R.string.device_settings),
            skipLabel = skip,
            politeAnnouncement = true,
        )
        else -> null
    }
}

internal fun launchAlternateSettings(activity: Activity): Boolean {
    // Android TV 8 exports this page without the standard Settings intent filter.
    val legacyPage = Intent().setClassName(
        "com.android.tv.settings",
        "com.android.tv.settings.system.AccessibilityActivity",
    )
    for (intent in listOf(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS), legacyPage)) {
        try {
            activity.startActivity(intent)
            return true
        } catch (_: ActivityNotFoundException) {
            // Try the next system entry point.
        } catch (_: SecurityException) {
            // Some OEMs reserve a Settings entry point for system callers.
        }
    }
    return false
}

internal fun distributionMenuSection(
    activity: Activity,
    reopenHomeSetup: () -> Unit,
): DistributionMenuSection {
    val route = readAlternateRoute(activity)
    val (labelRes, rowViewId) = when {
        route.bound -> R.string.home_button_on to R.id.home_button_row_on
        route.enabled -> R.string.home_button_waiting to R.id.home_button_row_waiting
        else -> R.string.home_button_off to R.id.home_button_row_off
    }
    val actions = mutableListOf(
        DistributionMenuAction(
            id = "distribution",
            label = activity.getString(labelRes),
            onActivate = {
                if (!launchAlternateSettings(activity)) {
                    Toast.makeText(activity, R.string.home_button_unavailable, Toast.LENGTH_LONG).show()
                }
            },
            viewId = rowViewId,
        ),
    )
    if (!route.bound) {
        actions += DistributionMenuAction(
            id = "distribution_test",
            label = activity.getString(R.string.home_button_reopen_test),
            onActivate = reopenHomeSetup,
        )
    }
    return DistributionMenuSection(
        actions = actions,
        note = activity.getString(R.string.home_button_restricted_help),
    )
}

private fun isHomeButtonServiceEnabled(context: Context): Boolean {
    val service = ComponentName(context, HomeButtonService::class.java)
    val masterOn = runCatching {
        Settings.Secure.getInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1
    }.getOrDefault(false)
    if (!masterOn) return false
    val listed = runCatching {
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
    }.getOrNull().orEmpty()
    return listed.split(':').any { ComponentName.unflattenFromString(it) == service }
}
