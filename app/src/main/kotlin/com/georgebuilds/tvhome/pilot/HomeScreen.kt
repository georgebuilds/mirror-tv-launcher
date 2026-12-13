package com.georgebuilds.tvhome.pilot

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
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
import java.text.Collator
import java.util.concurrent.Executors
import java.util.concurrent.Future

class HomeScreen : Activity() {
    private data class Target(val key: String, val label: String, val intent: Intent) {
        override fun toString() = label
    }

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
    private var pressedTarget: Target? = null
    private var held = false
    private val enterMove = Runnable {
        val target = pressedTarget ?: return@Runnable
        if (original == null && target.key != "settings" && target == list.selectedItem) {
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
                pressedTarget = list.selectedItem as? Target
                held = false
                if (original == null) list.postDelayed(enterMove, ViewConfiguration.getLongPressTimeout().toLong())
            } else if (event.action == KeyEvent.ACTION_UP && pressedKey == code) {
                val target = pressedTarget
                val tap = !event.isCanceled && !held
                resetPress()
                if (tap && original != null) finishMove(true)
                else if (tap && target != null && target == list.selectedItem) activate(target)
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
        pressedTarget = null
        held = false
    }

    private fun move(delta: Int) {
        val from = targets.indexOfFirst { it.key == movingKey }
        val to = from + delta
        if (to !in 1 until targets.size) return
        val rows = targets.toMutableList()
        rows.add(to, rows.removeAt(from))
        show(rows, FocusAnchor(movingKey, to))
    }

    private fun finishMove(save: Boolean) {
        val before = original ?: return
        val saved = save && store.save(targets.drop(1).map { it.key })
        if (save && !saved) Toast.makeText(this, "Could not save order", Toast.LENGTH_LONG).show()
        show(if (saved) targets else before, FocusAnchor(movingKey, 1))
        original = null
        movingKey = null
        hint.text = "Hold OK on an app to move it."
        unregisterBack?.invoke()
        unregisterBack = null
        resetPress()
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

    override fun onResume() {
        super.onResume()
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
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
        val collator = Collator.getInstance()
        val apps = packageManager.queryIntentActivities(query, 0)
            .filter { it.activityInfo.packageName != packageName && it.activityInfo.exported }
            .map {
                val component = ComponentName(it.activityInfo.packageName, it.activityInfo.name)
                val launch = Intent(query).setComponent(component)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
                Target(component.flattenToString(), it.loadLabel(packageManager).toString(), launch)
            }
            .distinctBy { it.key }
            .sortedWith(compareBy<Target, String>(collator) { it.label }.thenBy { it.key })
        return listOf(Target("settings", getString(R.string.device_settings), Intent(Settings.ACTION_SETTINGS))) + orderedApps(apps)
    }

    private fun orderedApps(apps: List<Target>): List<Target> {
        val rank = store.order().withIndex().associate { it.value to it.index }
        return apps.sortedBy { rank[it.key] ?: Int.MAX_VALUE }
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
        rememberSelection()
        generation++
        pending?.cancel(true)
        finishMove(false)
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
