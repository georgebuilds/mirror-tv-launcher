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
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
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

        private val ranks = before.mapIndexed { index, app -> app.key to index + 1 }.toMap()
        private val duplicates = before.groupingBy { it.label }.eachCount()
        val pageCount = ((after.size + unavailable.size - 1).coerceAtLeast(0) / HomeNavigation.PAGE_SIZE) + 1

        fun description(page: Int): String = buildString {
            if (current.appearance != proposed.appearance) {
                appendLine("Theme: ${proposed.appearance.theme.value}. Layout: ${proposed.appearance.layout.value}. Rail: ${proposed.appearance.railPosition.value}. Panels: ${proposed.appearance.panelPlacement.value}.")
                appendLine()
            }
            for (panel in proposed.panels) {
                appendLine("${panel.title} · ${panel.template.value} · GET every ${panel.refreshSeconds}s")
                appendLine(panel.source)
            }
            if (current.panels.isNotEmpty() && proposed.panels.isEmpty()) appendLine("Remove LAN panels")
            if (after.isEmpty()) appendLine("No TV apps installed.")
            val first = page * HomeNavigation.PAGE_SIZE
            val end = minOf(first + HomeNavigation.PAGE_SIZE, after.size + unavailable.size)
            if (first < after.size) appendLine("Proposed order")
            for (index in first until minOf(end, after.size)) {
                val app = after[index]
                append("${index + 1}. ${app.label}")
                if (duplicates[app.label] != 1) append(" (${app.key})")
                if (ranks[app.key] != index + 1) append("  (was ${ranks[app.key]})")
                appendLine()
            }
            if (end > after.size) {
                appendLine("Unavailable:")
                for (index in maxOf(first, after.size) until end) appendLine(unavailable[index - after.size])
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
        distributionSettings(this)?.let(actions::add)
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
        val bytes = LayoutProfile.encode(profile.copy(order = ProfileImport(emptyList(), null).mergeOrder(profile, ids)))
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

    private fun showReview(
        imported: ProfileImport?,
        candidate: Proposal,
        changed: Boolean = false,
        saveFailed: Boolean = false,
    ) {
        status.setText(R.string.layout_profile)
        val dialog = AlertDialog.Builder(this)
            .setTitle(when {
                saveFailed -> "Could not save. Review and retry."
                changed -> "Apps or profile changed. Review again."
                else -> "Preview layout"
            })
            .setView(reviewBody(candidate))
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

    private fun reviewBody(candidate: Proposal): LinearLayout {
        val message = TextView(this).apply {
            textSize = 16f
            accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        val scroll = ScrollView(this).apply { addView(message) }
        val padding = (24 * resources.displayMetrics.density).toInt()
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, 0, padding, 0)
        }
        if (candidate.pageCount == 1) {
            message.text = candidate.description(0)
            body.addView(scroll)
            return body
        }

        val paging = LinearLayout(this)
        val previous = Button(this).apply { text = "Previous page" }
        val next = Button(this).apply { text = "Next page" }
        var page = 0
        fun showPage() {
            message.text = getString(R.string.home_pages, page + 1, candidate.pageCount) +
                "\n" + candidate.description(page)
            scroll.scrollTo(0, 0)
            previous.isEnabled = page > 0
            next.isEnabled = page < candidate.pageCount - 1
            if (page == 0 && previous.hasFocus()) next.requestFocus()
            if (page == candidate.pageCount - 1 && next.hasFocus()) previous.requestFocus()
        }
        previous.setOnClickListener { page--; showPage() }
        next.setOnClickListener { page++; showPage() }
        paging.addView(previous)
        paging.addView(next)
        body.addView(paging)
        body.addView(scroll)
        showPage()
        return body
    }

    private fun apply(imported: ProfileImport?, candidate: Proposal) = runIo("Saving profile…", {
        val latest = proposal(imported)
        val result = if (candidate.matches(latest)) store.apply(latest.current, latest.proposed)
            else LayoutStore.Result.CHANGED
        result to latest
    }) { (result, latest) ->
        when (result) {
            LayoutStore.Result.SAVED -> {
                if (latest.proposed.panels.isNotEmpty() && android.os.Build.VERSION.SDK_INT >= 37 &&
                    checkSelfPermission(android.Manifest.permission.ACCESS_LOCAL_NETWORK) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(arrayOf(android.Manifest.permission.ACCESS_LOCAL_NETWORK), 37)
                } else finish()
            }
            LayoutStore.Result.CHANGED -> reviewAfterChange(imported, latest)
            LayoutStore.Result.FAILED -> showReview(imported, latest, saveFailed = true)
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
        val nav = HomeNavigation(candidate.after.size, layout, candidate.proposed.appearance.railPosition)
        var lastApp = 0
        var page = 0
        fun show(index: Int) {
            if (index >= 0) page = index / HomeNavigation.PAGE_SIZE
            home.show(candidate.after, candidate.proposed.appearance, page, index, false,
                "Preview only. Press Back to return to review.", preview = true, panels = candidate.proposed.panels)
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

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 37) finish()
    }

    override fun onDestroy() {
        homeDialog?.dismiss()
        reviewDialog?.dismiss()
        io.shutdown()
        super.onDestroy()
    }
}
