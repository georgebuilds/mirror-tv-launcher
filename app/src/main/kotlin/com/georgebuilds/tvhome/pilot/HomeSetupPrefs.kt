package com.georgebuilds.tvhome.pilot

import android.content.Context

internal class HomeSetupPrefs(context: Context) {
    private val prefs by lazy {
        context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
    }

    fun isHidden(): Boolean = prefs.getBoolean(KEY_HIDE_HOME_SETUP, false)

    fun setHidden(hidden: Boolean) {
        prefs.edit().putBoolean(KEY_HIDE_HOME_SETUP, hidden).apply()
    }

    internal companion object {
        const val FILE_NAME = "home_setup"
        const val KEY_HIDE_HOME_SETUP = "hideHomeSetup"
    }
}
