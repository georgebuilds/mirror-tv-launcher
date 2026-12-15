package com.georgebuilds.tvhome.pilot

import android.app.Activity
import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.georgebuilds.tvhome.core.HomeCandidate
import com.georgebuilds.tvhome.core.HomeResolution
import com.georgebuilds.tvhome.core.HomeRoleState
import com.georgebuilds.tvhome.core.NativeSetupTarget

internal data class HomeSnapshot(
    val resolution: HomeResolution,
    val roleState: HomeRoleState,
    val homeSettingsAvailable: Boolean,
)

internal fun Context.probeHomeSnapshot(): HomeSnapshot {
    val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
    val pm = packageManager
    val mirrorComponent = ComponentName(this, HomeScreen::class.java).flattenToString()

    var queryFailed = false
    val resolved = runCatching { resolveDefaultActivity(pm, homeIntent) }.getOrElse {
        queryFailed = true
        null
    }
    val rawCandidates = runCatching { queryDefaultActivities(pm, homeIntent) }.getOrElse {
        queryFailed = true
        emptyList()
    }

    val resolvedInfo = resolved?.activityInfo
    val resolvedIsResolver = resolvedInfo != null && isPlatformResolverOrChooser(resolvedInfo.packageName, resolvedInfo.name)
    val resolvedComponent = resolvedInfo?.let { ComponentName(it.packageName, it.name).flattenToString() }

    val candidates = rawCandidates.mapNotNull { info ->
        val ai = info.activityInfo ?: return@mapNotNull null
        if (isPlatformResolverOrChooser(ai.packageName, ai.name)) return@mapNotNull null
        val component = ComponentName(ai.packageName, ai.name).flattenToString()
        val rawLabel = runCatching { info.loadLabel(pm)?.toString()?.trim() }.getOrNull()
        val label = rawLabel?.takeIf {
            it.isNotEmpty() && it != ai.packageName && it != ai.name && !(it.contains('.') && !it.contains(' '))
        }
        HomeCandidate(component = component, priority = info.priority, label = label)
    }

    val resolution = HomeResolution.classify(
        mirrorComponent = mirrorComponent,
        resolvedComponent = resolvedComponent,
        resolvedIsResolverOrChooser = resolvedIsResolver,
        candidates = candidates,
        queryFailed = queryFailed,
    )
    val roleState = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        HomeRoleApi29.readRoleState(this)
    } else {
        HomeRoleState.UNAVAILABLE
    }
    val homeSettingsAvailable = runCatching {
        resolveDefaultActivity(pm, Intent(Settings.ACTION_HOME_SETTINGS))?.activityInfo != null
    }.getOrDefault(false)

    return HomeSnapshot(
        resolution = resolution,
        roleState = roleState,
        homeSettingsAvailable = homeSettingsAvailable,
    )
}

internal object NativeHomeLauncher {
    enum class LaunchResult {
        LAUNCHED_ROLE,
        LAUNCHED_HOME_SETTINGS,
        FAILED_BOTH,
        FAILED_HOME_SETTINGS,
    }

    fun launch(
        activity: Activity,
        target: NativeSetupTarget,
        roleRequestCode: Int,
        homeSettingsRequestCode: Int,
    ): LaunchResult {
        if (target == NativeSetupTarget.ROLE_REQUEST) {
            val roleIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                HomeRoleApi29.createRequestIntent(activity)
            } else {
                null
            }
            if (roleIntent != null && startForResult(activity, roleIntent, roleRequestCode)) {
                return LaunchResult.LAUNCHED_ROLE
            }
            return if (startForResult(activity, Intent(Settings.ACTION_HOME_SETTINGS), homeSettingsRequestCode)) {
                LaunchResult.LAUNCHED_HOME_SETTINGS
            } else {
                LaunchResult.FAILED_BOTH
            }
        }
        return if (startForResult(activity, Intent(Settings.ACTION_HOME_SETTINGS), homeSettingsRequestCode)) {
            LaunchResult.LAUNCHED_HOME_SETTINGS
        } else {
            LaunchResult.FAILED_HOME_SETTINGS
        }
    }

    fun launchDeviceSettings(activity: Activity): Boolean = try {
        activity.startActivity(Intent(Settings.ACTION_SETTINGS))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    fun launchAppInfo(activity: Activity, packageName: String): Boolean {
        if (packageName.isBlank()) return false
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", packageName, null),
        )
        return try {
            activity.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun startForResult(activity: Activity, intent: Intent, requestCode: Int): Boolean = try {
        activity.startActivityForResult(intent, requestCode)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }
}

private fun isPlatformResolverOrChooser(packageName: String, className: String): Boolean =
    packageName == "android" ||
        className == "com.android.internal.app.ResolverActivity" ||
        className == "com.android.internal.app.ChooserActivity" ||
        className == "com.android.intentresolver.ResolverActivity" ||
        className == "com.android.intentresolver.ChooserActivity"

@Suppress("DEPRECATION")
internal fun resolveDefaultActivity(pm: PackageManager, intent: Intent): ResolveInfo? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        pm.resolveActivity(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
    } else {
        pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
    }

@Suppress("DEPRECATION")
private fun queryDefaultActivities(pm: PackageManager, intent: Intent): List<ResolveInfo> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
    } else {
        pm.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
    }

@android.annotation.TargetApi(29)
private object HomeRoleApi29 {
    fun readRoleState(context: Context): HomeRoleState = runCatching {
        val roles = context.getSystemService(RoleManager::class.java) ?: return HomeRoleState.UNAVAILABLE
        if (!roles.isRoleAvailable(RoleManager.ROLE_HOME)) return HomeRoleState.UNAVAILABLE
        if (roles.isRoleHeld(RoleManager.ROLE_HOME)) HomeRoleState.HELD else HomeRoleState.UNHELD
    }.getOrDefault(HomeRoleState.UNAVAILABLE)

    fun createRequestIntent(context: Context): Intent? = runCatching {
        val roles = context.getSystemService(RoleManager::class.java) ?: return null
        if (!roles.isRoleAvailable(RoleManager.ROLE_HOME) || roles.isRoleHeld(RoleManager.ROLE_HOME)) return null
        roles.createRequestRoleIntent(RoleManager.ROLE_HOME)
    }.getOrNull()
}
