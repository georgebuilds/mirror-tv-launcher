package com.georgebuilds.tvhome.pilot

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Bundle
import android.util.AtomicFile
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import com.georgebuilds.tvhome.core.HomeDirection
import com.georgebuilds.tvhome.core.HomeNavigation
import com.georgebuilds.tvhome.core.HomeProfile
import com.georgebuilds.tvhome.core.ProfileImport
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

class ProfileScreen : Activity() {
    private val store by lazy { LayoutStore(this) }
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var list: ListView
    private lateinit var status: TextView
    private var busy = false
    private var reviewDialog: AlertDialog? = null
    private var homeDialog: Dialog? = null
    private val debugTransfer get() = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

    private data class Proposal(
        val current: HomeProfile,
        val proposed: HomeProfile,
        val before: List<Target>,
        val after: List<Target>,
        val unavailable: List<String>,
    ) {
        fun matches(other: Proposal): Boolean =
            current == other.current && proposed == other.proposed && unavailable == other.unavailable &&
                before.map { it.key to it.label } == other.before.map { it.key to it.label }

        fun description(): String = buildString {
            if (current.appearance != proposed.appearance) {
                appendLine("Theme: ${proposed.appearance.theme.value}. Layout: ${proposed.appearance.layout.value}.")
                appendLine()
            }
            appendLine("Proposed order")
            val ranks = before.mapIndexed { index, app -> app.key to index + 1 }.toMap()
            val duplicates = before.groupingBy { it.label }.eachCount()
            after.forEachIndexed { index, app ->
                append("${index + 1}. ${app.label}")
                if (duplicates[app.label] != 1) append(" (${app.key})")
                if (ranks[app.key] != index + 1) append("  (was ${ranks[app.key]})")
                appendLine()
            }
            if (after.isEmpty()) appendLine("No TV apps installed.")
            if (unavailable.isNotEmpty()) {
                appendLine()
                appendLine("Unavailable:")
                unavailable.forEach { appendLine(it) }
            }
        }.trimEnd()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        list = ListView(this)
        status = TextView(this).apply {
            textSize = 20f
            text = getString(R.string.layout_profile)
            accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(status)
            addView(list)
        })
        showMenu(canUndo = false)
    }

    override fun onResume() {
        super.onResume()
        if (!busy) runIo("Reading profiles…", store::canUndo) {
            showMenu(it)
            status.setText(R.string.layout_profile)
        }
    }

    private fun showMenu(canUndo: Boolean) {
        val selected = list.selectedItem as? String
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (debugTransfer) {
            actions += "Export transfer file" to { export(null) }
            actions += "Preview transfer file" to { load(null) }
        }
        actions += "Export with file picker" to { pick(true) }
        actions += "Preview with file picker" to { pick(false) }
        if (canUndo) actions += "Undo last import" to ::undoImport
        actions += "Reset to default layout" to { review(null) }
        val labels = actions.map { it.first }
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)
        list.setOnItemClickListener { _, _, position, _ -> if (!busy) actions[position].second() }
        list.requestFocus()
        list.setSelection(labels.indexOf(selected).coerceAtLeast(0))
    }

    private fun undoImport() = runIo("Restoring layout…", store::undo) { restored ->
        if (restored) finish() else status.text = "Could not restore the previous layout."
    }

    private fun pick(export: Boolean) {
        val action = if (export) Intent.ACTION_CREATE_DOCUMENT else Intent.ACTION_OPEN_DOCUMENT
        val intent = Intent(action).addCategory(Intent.CATEGORY_OPENABLE)
        intent.type = if (export) "application/json" else "*/*"
        if (export) intent.putExtra(Intent.EXTRA_TITLE, "mirror-layout.json")
        try {
            startActivityForResult(intent, if (export) 1 else 2)
        } catch (_: ActivityNotFoundException) {
            pickerUnavailable()
        } catch (_: SecurityException) {
            pickerUnavailable()
        }
    }

    private fun pickerUnavailable() {
        status.text = if (debugTransfer) "No file picker available. Use the transfer file with USB debugging."
            else "No file picker available on this TV."
    }

    @Deprecated("Platform activity result callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        if (uri.scheme != "content") {
            status.text = "Select a document from a local file provider."
            return
        }
        if (requestCode == 1) export(uri) else if (requestCode == 2) load(uri)
    }

    private fun <T> runIo(message: String, action: () -> T, done: (T) -> Unit) {
        if (busy) return
        busy = true
        status.text = message
        io.execute {
            val result = runCatching(action)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busy = false
                result.onSuccess(done).onFailure {
                    status.text = "Profile error: ${it.localizedMessage ?: "Could not read or write the file."}"
                }
            }
        }
    }

    private fun export(uri: Uri?) = runIo("Exporting profile…", {
        val profile = store.active()
        val ids = readApps().orderedBy(profile.order).map { it.key }
        val bytes = LayoutProfile.encode(ProfileImport(emptyList(), null).propose(profile, ids))
        if (uri == null) {
            val file = AtomicFile(File(filesDir, "layout-export.json"))
            val stream = file.startWrite()
            try {
                stream.write(bytes)
                file.finishWrite(stream)
            } catch (e: IOException) {
                file.failWrite(stream)
                throw e
            }
        } else {
            val stream = contentResolver.openOutputStream(uri, "wt") ?: throw IOException("Cannot open document.")
            stream.use { it.write(bytes) }
        }
    }) {
        status.text = if (uri == null) "Exported layout-export.json" else "Exported layout profile"
    }

    private fun load(uri: Uri?) = runIo("Reading profile…", {
        val stream = if (uri == null) File(filesDir, "layout-import.json").inputStream()
            else contentResolver.openInputStream(uri) ?: throw IOException("Cannot open document.")
        val imported = stream.use(LayoutProfile::read)
        imported to proposal(imported)
    }) { (imported, candidate) -> showReview(imported, candidate) }

    private fun review(imported: ProfileImport?) = runIo("Preparing preview…", { proposal(imported) }) {
        showReview(imported, it)
    }

    private fun proposal(imported: ProfileImport?): Proposal {
        val current = store.active()
        val catalog = readApps(artwork = true)
        val before = catalog.orderedBy(current.order)
        val installed = before.map { it.key }
        val proposed = imported?.propose(current, installed) ?: HomeProfile()
        return Proposal(current, proposed, before, catalog.orderedBy(proposed.order), imported?.order.orEmpty() - installed.toSet())
    }

    private fun showReview(imported: ProfileImport?, candidate: Proposal, changed: Boolean = false) {
        status.setText(R.string.layout_profile)
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (changed) "Apps or profile changed. Review again." else "Preview layout")
            .setMessage(candidate.description())
            .setNegativeButton("Cancel", null)
            .setNeutralButton("See on Home", null)
            .setPositiveButton("Apply") { _, _ -> apply(imported, candidate) }
            .create()
        reviewDialog = dialog
        dialog.setOnDismissListener { reviewDialog = null }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus()
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { showHome(candidate) }
    }

    private fun apply(imported: ProfileImport?, candidate: Proposal) = runIo("Saving profile…", {
        val latest = proposal(imported)
        val result = if (candidate.matches(latest)) store.apply(latest.current, latest.proposed)
            else LayoutStore.Result.CHANGED
        result to latest
    }) { (result, latest) ->
        when (result) {
            LayoutStore.Result.SAVED -> finish()
            LayoutStore.Result.CHANGED -> reviewAfterChange(imported, latest)
            LayoutStore.Result.FAILED -> status.text = "Could not save the imported layout."
        }
    }

    private fun reviewAfterChange(imported: ProfileImport?, previous: Proposal) =
        runIo("Refreshing preview…", { proposal(imported) }) { current ->
            showReview(imported, if (previous.matches(current)) previous else current, changed = true)
        }

    private fun showHome(candidate: Proposal) {
        val dialog = Dialog(this, android.R.style.Theme_Material_NoActionBar)
        val home = HomeView(this)
        val layout = candidate.proposed.appearance.layout
        val nav = HomeNavigation(candidate.after.size, layout)
        var lastApp = 0
        var page = 0
        fun show(index: Int) {
            if (index >= 0) page = index / HomeNavigation.PAGE_SIZE
            home.show(candidate.after, candidate.proposed.appearance, page, index, false,
                "Preview only. Press Back to return to review.", preview = true)
        }
        show(if (candidate.after.isEmpty()) HomeNavigation.SETTINGS else 0)
        dialog.setContentView(home)
        dialog.setOnKeyListener { _, key, event ->
            val direction = when (key) {
                KeyEvent.KEYCODE_DPAD_LEFT -> HomeDirection.LEFT
                KeyEvent.KEYCODE_DPAD_RIGHT -> HomeDirection.RIGHT
                KeyEvent.KEYCODE_DPAD_UP -> HomeDirection.UP
                KeyEvent.KEYCODE_DPAD_DOWN -> HomeDirection.DOWN
                else -> null
            }
            if (direction == null) false
            else {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    val to = nav.step(home.focusedIndex, lastApp, direction)
                    if (to >= 0) lastApp = to
                    if (to >= 0 && to / HomeNavigation.PAGE_SIZE != page) show(to)
                    else home.select(to)
                }
                true
            }
        }
        dialog.setOnDismissListener {
            homeDialog = null
            reviewDialog?.getButton(AlertDialog.BUTTON_NEUTRAL)?.requestFocus()
        }
        homeDialog = dialog
        dialog.show()
        dialog.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
    }

    override fun onDestroy() {
        homeDialog?.dismiss()
        reviewDialog?.dismiss()
        io.shutdown()
        super.onDestroy()
    }
}
