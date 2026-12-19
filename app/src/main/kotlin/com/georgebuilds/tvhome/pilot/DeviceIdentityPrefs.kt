package com.georgebuilds.tvhome.pilot

import android.content.Context
import android.os.Build
import com.georgebuilds.tvhome.core.DeviceIdentity
import com.georgebuilds.tvhome.core.FleetProfile

internal class DeviceIdentityPrefs(
    context: Context,
    private val codenameProvider: () -> String = { Build.DEVICE.orEmpty() },
) {
    private val prefs by lazy {
        context.applicationContext.getSharedPreferences(HomeSetupPrefs.FILE_NAME, Context.MODE_PRIVATE)
    }

    fun tvName(): String? = prefs.getString(KEY_TV_NAME, null)?.takeIf(FleetProfile::isValidDeviceId)

    fun deviceCodename(): String = codenameProvider()

    fun identity(): DeviceIdentity = DeviceIdentity(tvName = tvName(), deviceCodename = deviceCodename())

    fun setTvName(name: String?): Boolean {
        require(name == null || FleetProfile.isValidDeviceId(name)) { "Invalid device tvName." }
        val editor = prefs.edit()
        if (name == null) editor.remove(KEY_TV_NAME) else editor.putString(KEY_TV_NAME, name)
        return runCatching { editor.commit() }.getOrDefault(false)
    }

    internal companion object {
        const val KEY_TV_NAME = "tvName"
    }
}
