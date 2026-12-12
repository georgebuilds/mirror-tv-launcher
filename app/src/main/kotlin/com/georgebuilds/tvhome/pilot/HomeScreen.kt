package com.georgebuilds.tvhome.pilot

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        anchor = FocusAnchor(savedInstanceState?.getString("target"), savedInstanceState?.getInt("position") ?: 0)
        list = ListView(this)
        list.setOnItemClickListener { _, _, position, _ ->
            val target = targets[position]
            anchor = FocusAnchor(target.key, position)
            try {
                startActivity(target.intent)
            } catch (_: ActivityNotFoundException) {
                unavailable()
            } catch (_: SecurityException) {
                unavailable()
            }
        }
        setContentView(list)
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
                targets = snapshot
                list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, snapshot)
                list.requestFocus()
                anchor.restore(snapshot.map { it.key })?.let(list::setSelection)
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
        return listOf(Target("settings", getString(R.string.device_settings), Intent(Settings.ACTION_SETTINGS))) + apps
    }

    private fun rememberSelection() {
        val position = list.selectedItemPosition
        targets.getOrNull(position)?.let { anchor = FocusAnchor(it.key, position) }
    }

    override fun onPause() {
        rememberSelection()
        generation++
        pending?.cancel(true)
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
