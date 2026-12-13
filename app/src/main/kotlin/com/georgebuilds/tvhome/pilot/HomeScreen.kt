package com.georgebuilds.tvhome.pilot

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.ViewConfiguration
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import com.georgebuilds.tvhome.core.FocusAnchor
import com.georgebuilds.tvhome.core.HomeDirection
import com.georgebuilds.tvhome.core.HomeNavigation
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.ProfileImport
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.function.IntConsumer

class HomeScreen : Activity() {
    private lateinit var home: HomeView
    private val store by lazy { LayoutStore(this) }
    private val io = Executors.newSingleThreadExecutor()
    private var pending: Future<*>? = null
    private var generation = 0
    private var resumed = false
    private var apps = emptyList<Target>()
    internal val installedComponentIds get() = apps.map { it.key }
    private var panelSession: HomePanels? = null
    private var active = HomeProfile()
    private var anchor = FocusAnchor(SETTINGS_KEY, 0)
    private var lastApp = 0
    private var page = 0
    private var message: Int? = R.string.home_loading
    private var beforeMove: List<Target>? = null
    private var saving = false
    private var press: Int? = null
    private var pressTarget: String? = null
    private var held = false
    private var unregisterBack: (() -> Unit)? = null

    private val beginMove = Runnable {
        val selected = apps.getOrNull(home.focusedIndex) ?: return@Runnable
        if (selected.key == pressTarget && beforeMove == null && !saving) {
            held = true
            beforeMove = apps
            if (Build.VERSION.SDK_INT >= 33) registerMoveBack()
            show(home.focusedIndex)
        }
    }

    private val packageChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (beforeMove == null && !saving) refresh()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        anchor = FocusAnchor(
            savedInstanceState?.getString("target") ?: SETTINGS_KEY,
            savedInstanceState?.getInt("position") ?: 0,
        )
        lastApp = savedInstanceState?.getInt("lastApp") ?: 0
        home = HomeView(this).apply {
            onFocus = IntConsumer(::remember)
            onActivate = IntConsumer { index -> if (beforeMove == null && !saving) activate(index) }
        }
        setContentView(home)
        show(HomeNavigation.SETTINGS)
    }

    private fun keyAt(index: Int): String? = when (index) {
        HomeNavigation.SETTINGS -> SETTINGS_KEY
        HomeNavigation.PROFILE -> PROFILE_KEY
        else -> apps.getOrNull(index)?.key
    }

    private fun restore(): Int = when (anchor.key) {
        SETTINGS_KEY -> HomeNavigation.SETTINGS
        PROFILE_KEY -> HomeNavigation.PROFILE
        else -> anchor.restore(apps.map { it.key }) ?: HomeNavigation.SETTINGS
    }

    private fun remember(index: Int) {
        val key = keyAt(index) ?: return
        if (index >= 0) lastApp = index
        anchor = FocusAnchor(key, lastApp)
    }

    private fun show(index: Int) {
        val lastPage = ((apps.size - 1).coerceAtLeast(0)) / HomeNavigation.PAGE_SIZE
        page = if (index >= 0) index / HomeNavigation.PAGE_SIZE else page.coerceAtMost(lastPage)
        val hint = when {
            saving -> getString(R.string.home_saving)
            beforeMove != null -> getString(R.string.home_moving, apps.getOrNull(index)?.label.orEmpty())
            message != null -> getString(checkNotNull(message))
            else -> getString(R.string.home_remote_hint)
        }
        home.show(apps, active.appearance, page, index, beforeMove != null, hint, panels = active.panels)
    }

    private fun moveFocus(direction: HomeDirection) {
        val nav = HomeNavigation(apps.size, active.appearance.layout, active.appearance.railPosition)
        val from = home.focusedIndex
        val to = if (beforeMove != null) nav.move(from, direction) else nav.step(from, lastApp, direction)
        if (from == to) return
        val isMove = beforeMove != null
        if (isMove) apps = apps.toMutableList().apply { add(to, removeAt(from)) }
        remember(to)
        if (isMove || (to >= 0 && to / HomeNavigation.PAGE_SIZE != page)) show(to)
        else home.select(to)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER ||
            code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && press == null && !saving) {
                press = code
                pressTarget = keyAt(home.focusedIndex)
                held = false
                if (beforeMove == null) home.postDelayed(beginMove, ViewConfiguration.getLongPressTimeout().toLong())
            } else if (event.action == KeyEvent.ACTION_UP && press == code) {
                val selected = home.focusedIndex
                val tap = !event.isCanceled && !held && keyAt(selected) == pressTarget
                clearPress()
                if (tap && beforeMove != null) finishMove(save = true)
                else if (tap) activate(selected)
            }
            return true
        }
        val direction = when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT -> HomeDirection.LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> HomeDirection.RIGHT
            KeyEvent.KEYCODE_DPAD_UP -> HomeDirection.UP
            KeyEvent.KEYCODE_DPAD_DOWN -> HomeDirection.DOWN
            else -> null
        }
        if (direction == null) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN && !saving) {
            if (beforeMove == null || event.repeatCount == 0) moveFocus(direction)
        }
        return true
    }

    private fun clearPress() {
        home.removeCallbacks(beginMove)
        press = null
        pressTarget = null
        held = false
    }

    @android.annotation.TargetApi(33)
    private fun registerMoveBack() {
        val callback = OnBackInvokedCallback { finishMove(save = false) }
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
        unregisterBack = { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(callback) }
    }

    private fun finishMove(save: Boolean) {
        val previous = beforeMove ?: return
        beforeMove = null
        unregisterBack?.invoke()
        unregisterBack = null
        clearPress()
        if (!save || apps == previous) {
            apps = previous
            show(restore())
            if (resumed) refresh()
            return
        }
        saving = true
        show(restore())
        val expected = active
        val result = expected.copy(order = ProfileImport(apps.map { it.key }, null).mergeOrder(expected, apps.map { it.key }))
        io.execute {
            val applied = runCatching { store.saveOrder(expected, result.order) }.getOrDefault(LayoutStore.Result.FAILED)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                saving = false
                if (applied == LayoutStore.Result.SAVED) active = result
                else {
                    apps = previous
                    Toast.makeText(this, R.string.home_save_error, Toast.LENGTH_LONG).show()
                }
                show(restore())
                if (resumed) refresh()
            }
        }
    }

    @android.annotation.SuppressLint("GestureBackNavigation")
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (beforeMove != null) finishMove(save = false) else super.onBackPressed()
    }

    private fun activate(index: Int) {
        remember(index)
        val intent = when (index) {
            HomeNavigation.SETTINGS -> Intent(Settings.ACTION_SETTINGS)
            HomeNavigation.PROFILE -> Intent(this, ProfileScreen::class.java)
            else -> apps.getOrNull(index)?.intent ?: return
        }
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            unavailable()
        } catch (_: SecurityException) {
            unavailable()
        }
    }

    private fun unavailable() {
        Toast.makeText(this, R.string.unavailable, Toast.LENGTH_SHORT).show()
        refresh()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        registerReceiver(packageChanges, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        })
        if (!saving) refresh()
    }

    internal fun refresh() {
        pending?.cancel(true)
        val request = ++generation
        pending = io.submit {
            val result = runCatching {
                val scope = store.panelScope()
                scope to readApps(artwork = true).orderedBy(scope.profile.order)
            }
            runOnUiThread {
                if (request != generation || !resumed || beforeMove != null || saving || isDestroyed) return@runOnUiThread
                result.onSuccess { (scope, installed) ->
                    active = scope.profile
                    bindPanels(scope)
                    apps = installed
                    message = if (apps.isEmpty()) R.string.home_empty else null
                }.onFailure { message = R.string.home_refresh_error }
                show(restore())
            }
        }
    }

    private fun bindPanels(scope: LayoutStore.PanelScope) {
        if (panelSession?.scope == scope) return
        stopPanels()
        if (scope.profile.panels.isEmpty()) return
        if (Build.VERSION.SDK_INT >= 37 && checkSelfPermission(android.Manifest.permission.ACCESS_LOCAL_NETWORK)
            != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        panelSession = HomePanels(scope, store, home::updatePanel).also { it.start() }
    }

    private fun stopPanels() {
        panelSession?.close()
        panelSession = null
        home.clearPanels()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus && ::home.isInitialized) clearPress()
    }

    override fun onPause() {
        resumed = false
        stopPanels()
        unregisterReceiver(packageChanges)
        ++generation
        pending?.cancel(true)
        finishMove(save = false)
        clearPress()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("target", anchor.key)
        outState.putInt("position", anchor.position)
        outState.putInt("lastApp", lastApp)
    }

    override fun onDestroy() {
        pending?.cancel(true)
        io.shutdown()
        super.onDestroy()
    }

    private companion object {
        const val SETTINGS_KEY = "settings"
        const val PROFILE_KEY = "profile"
    }
}
