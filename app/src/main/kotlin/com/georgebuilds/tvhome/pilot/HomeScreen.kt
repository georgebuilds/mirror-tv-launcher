package com.georgebuilds.tvhome.pilot

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.os.Build
import android.view.KeyEvent
import android.view.ViewConfiguration
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.ArrayAdapter
import android.widget.ListView
import android.widget.Toast
import com.georgebuilds.tvhome.core.FocusAnchor
import java.util.concurrent.Executors
import java.util.concurrent.Future

class HomeScreen : Activity() {
    private lateinit var list: ListView
    private var targets = emptyList<Target>()
    private var anchor = FocusAnchor(null, 0)
    private val executor = Executors.newSingleThreadExecutor()
    private var pending: Future<*>? = null
    private var generation = 0

    private val store by lazy { LayoutStore(this) }
    private lateinit var hint: TextView
    private var original: List<Target>? = null
    private var movingKey: String? = null
    private var pressedKey: Int? = null
    private var pressedTargetKey: String? = null
    private var held = false
    private val enterMove = Runnable {
        val target = list.selectedItem as? Target ?: return@Runnable
        if (original == null && target.isApp && target.key == pressedTargetKey) {
            held = true
            original = targets
            movingKey = target.key
            hint.text = "Move ${target.label} with Up or Down. OK saves. Back cancels."
            if (Build.VERSION.SDK_INT >= 33) registerMoveBack()
        }
    }
    private var unregisterBack: (() -> Unit)? = null

    @android.annotation.TargetApi(33)
    private fun registerMoveBack() {
        val callback = OnBackInvokedCallback { finishMove(false) }
        onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, callback)
        unregisterBack = { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(callback) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        anchor = FocusAnchor(savedInstanceState?.getString("target"), savedInstanceState?.getInt("position") ?: 0)
        list = ListView(this)
        hint = TextView(this).apply { text = "Hold OK on an app to move it." }
        list.setOnItemClickListener { _, _, position, _ -> if (original == null) activate(targets[position]) }
        list.setOnKeyListener { _, code, event -> handleKey(code, event) }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(hint)
            addView(list)
        })
    }

    private fun handleKey(code: Int, event: KeyEvent): Boolean {
        if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER ||
            code == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && pressedKey == null) {
                pressedKey = code
                pressedTargetKey = (list.selectedItem as? Target)?.key
                held = false
                if (original == null) list.postDelayed(enterMove, ViewConfiguration.getLongPressTimeout().toLong())
            } else if (event.action == KeyEvent.ACTION_UP && pressedKey == code) {
                val target = (list.selectedItem as? Target)?.takeIf { it.key == pressedTargetKey }
                val tap = !event.isCanceled && !held
                resetPress()
                if (tap && original != null) finishMove(true)
                else if (tap && target != null) activate(target)
            }
            return true
        }
        if (original != null) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                when (code) {
                    KeyEvent.KEYCODE_DPAD_UP -> move(-1)
                    KeyEvent.KEYCODE_DPAD_DOWN -> move(1)
                    else -> return code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT
                }
            }
            return code in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT
        }
        return false
    }

    private fun resetPress() {
        list.removeCallbacks(enterMove)
        pressedKey = null
        pressedTargetKey = null
        held = false
    }

    private fun move(delta: Int) {
        val from = targets.indexOfFirst { it.key == movingKey }
        val to = from + delta
        if (targets.getOrNull(to)?.isApp != true) return
        val rows = targets.toMutableList()
        rows.add(to, rows.removeAt(from))
        show(rows, FocusAnchor(movingKey, to))
    }

    private fun finishMove(save: Boolean, reload: Boolean = true) {
        val before = original ?: return
        val saved = save && store.save(targets.filter { it.isApp }.map { it.key })
        if (save && !saved) Toast.makeText(this, "Could not save order", Toast.LENGTH_LONG).show()
        show(if (saved) targets else before, FocusAnchor(movingKey, 1))
        original = null
        movingKey = null
        hint.text = "Hold OK on an app to move it."
        unregisterBack?.invoke()
        unregisterBack = null
        resetPress()
        if (reload) refresh()
    }

    // API 26-32 deliver Back here. Newer versions use the callback registered in move mode.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (original != null) finishMove(false) else super.onBackPressed()
    }

    private fun activate(target: Target) {
        anchor = FocusAnchor(target.key, targets.indexOf(target))
        try {
            startActivity(target.intent)
        } catch (_: ActivityNotFoundException) {
            unavailable()
        } catch (_: SecurityException) {
            unavailable()
        }
    }

    private fun show(rows: List<Target>, selection: FocusAnchor) {
        targets = rows
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, rows)
        list.requestFocus()
        selection.restore(rows.map { it.key })?.let(list::setSelection)
    }

    private val packageChanges = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // Keep the draft stable while moving. Finishing the gesture reads the latest catalog.
            if (original == null) refresh()
        }
    }

    override fun onResume() {
        super.onResume()
        val changes = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        registerReceiver(packageChanges, changes)
        refresh()
    }

    private fun unavailable() {
        Toast.makeText(this, R.string.unavailable, Toast.LENGTH_SHORT).show()
        refresh()
    }

    private fun refresh() {
        pending?.cancel(true)
        val request = ++generation
        pending = executor.submit {
            val snapshot = readTargets()
            runOnUiThread {
                if (request != generation) return@runOnUiThread
                rememberSelection()
                if (original == null) show(snapshot, anchor)
            }
        }
    }

    private fun readTargets(): List<Target> {
        val settings = Target("settings", getString(R.string.device_settings), Intent(Settings.ACTION_SETTINGS))
        val profile = Target("profile", "Layout profile", Intent(this, ProfileScreen::class.java))
        return listOf(settings) + store.sorted(readApps()) + profile
    }

    private fun rememberSelection() {
        val position = list.selectedItemPosition
        targets.getOrNull(position)?.let { anchor = FocusAnchor(it.key, position) }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus && ::list.isInitialized) resetPress()
    }

    override fun onPause() {
        unregisterReceiver(packageChanges)
        rememberSelection()
        generation++
        pending?.cancel(true)
        finishMove(false, reload = false)
        resetPress()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        rememberSelection()
        outState.putString("target", anchor.key)
        outState.putInt("position", anchor.position)
    }

    override fun onDestroy() {
        executor.shutdownNow()
        super.onDestroy()
    }
}
