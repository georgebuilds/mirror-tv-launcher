package com.georgebuilds.tvhome.pilot

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

internal object HomeButtonBinding {
    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var connected = false
    private var activeGeneration = 0L
    private val listeners = linkedSetOf<(Boolean) -> Unit>()

    val isConnected: Boolean
        get() = synchronized(lock) { connected }

    fun onConnected(): Long {
        val snapshot: List<(Boolean) -> Unit>
        val token: Long
        synchronized(lock) {
            activeGeneration++
            token = activeGeneration
            connected = true
            snapshot = listeners.toList()
        }
        notifyListeners(snapshot, true)
        return token
    }

    fun onDisconnected(token: Long) {
        val snapshot: List<(Boolean) -> Unit>
        synchronized(lock) {
            if (token == 0L || token != activeGeneration || !connected) return
            connected = false
            snapshot = listeners.toList()
        }
        notifyListeners(snapshot, false)
    }

    fun observe(listener: (Boolean) -> Unit): () -> Unit {
        synchronized(lock) { listeners.add(listener) }
        return { synchronized(lock) { listeners.remove(listener) } }
    }

    private fun notifyListeners(snapshot: List<(Boolean) -> Unit>, bound: Boolean) {
        if (snapshot.isEmpty()) return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            snapshot.forEach { it(bound) }
        } else {
            main.post { snapshot.forEach { it(bound) } }
        }
    }
}

internal class FossHomeSetupPrefs(context: Context) {
    private val prefs by lazy {
        context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
    }

    fun wasPreviouslyBound(): Boolean = prefs.getBoolean(KEY_PREVIOUSLY_BOUND, false)

    fun markPreviouslyBound() {
        prefs.edit().putBoolean(KEY_PREVIOUSLY_BOUND, true).apply()
    }

    internal companion object {
        const val FILE_NAME = "home_setup_foss"
        const val KEY_PREVIOUSLY_BOUND = "homeButtonPreviouslyBound"
    }
}

class HomeButtonService : AccessibilityService() {
    private var bindingGeneration = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        FossHomeSetupPrefs(this).markPreviouslyBound()
        bindingGeneration = HomeButtonBinding.onConnected()
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_HOME) return false
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            startActivity(Intent(this, HomeScreen::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        return true
    }

    override fun onUnbind(intent: Intent?): Boolean {
        HomeButtonBinding.onDisconnected(bindingGeneration)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        HomeButtonBinding.onDisconnected(bindingGeneration)
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit
}
