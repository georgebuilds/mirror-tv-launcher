package com.georgebuilds.tvhome.pilot

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.AtomicFile
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

class ProfileScreen : Activity() {
    private val store by lazy { LayoutStore(this) }
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var list: ListView
    private lateinit var status: TextView
    private var busy = false
    private var preview: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        list = ListView(this)
        status = TextView(this).apply {
            textSize = 20f
            text = "Layout profile"
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(status)
            addView(list)
        })
        menu()
    }

    private fun menu() {
        val actions = mutableListOf(
            "Export transfer file" to { export(null) },
            "Preview transfer file" to { load(null) },
            "Export with file picker" to { pick(true) },
            "Preview with file picker" to { pick(false) }
        )
        if (store.canUndo()) actions.add("Undo last import" to {
            if (store.undo()) finish() else status.text = "Could not restore the previous layout."
        })
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, actions.map { it.first })
        list.setOnItemClickListener { _, _, position, _ -> if (!busy) actions[position].second() }
        list.requestFocus()
    }

    private fun pick(export: Boolean) {
        val intent = Intent(if (export) Intent.ACTION_CREATE_DOCUMENT else Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
        intent.type = if (export) "application/json" else "*/*"
        if (export) intent.putExtra(Intent.EXTRA_TITLE, "tv-home-layout.json")
        try {
            startActivityForResult(intent, if (export) 1 else 2)
        } catch (_: ActivityNotFoundException) {
            status.text = "No file picker available. Use the transfer file with USB debugging."
        } catch (_: SecurityException) {
            status.text = "File picker unavailable. Use the transfer file with USB debugging."
        }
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

    private fun <T> readOrWrite(action: () -> T, done: (T) -> Unit) {
        busy = true
        status.text = "Reading layout…"
        io.execute {
            val result = try {
                Result.success(action())
            } catch (e: Exception) {
                Result.failure(e)
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                busy = false
                result.onSuccess(done).onFailure {
                    status.text = "Profile error: ${it.localizedMessage ?: "Could not read or write the file."}"
                }
            }
        }
    }

    private fun export(uri: Uri?) = readOrWrite({
        val bytes = LayoutProfile.encode(store.sorted(readApps()))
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

    private fun load(uri: Uri?) = readOrWrite({
        val stream = if (uri == null) File(filesDir, "layout-import.json").inputStream()
            else contentResolver.openInputStream(uri) ?: throw IOException("Cannot open document.")
        val ids = stream.use(LayoutProfile::read)
        ids to Preview.build(store.sorted(readApps()), ids)
    }) { (ids, proposal) -> showPreview(ids, proposal) }

    private fun showPreview(ids: List<String>, proposal: Preview) {
        status.text = "Layout profile"
        val dialog = AlertDialog.Builder(this)
            .setTitle("Preview layout")
            .setMessage(proposal.description())
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Apply") { _, _ ->
                readOrWrite({ Preview.build(store.sorted(readApps()), ids) }) { latest ->
                    if (latest.description() != proposal.description() ||
                        latest.after.map { it.key } != proposal.after.map { it.key }) {
                        showPreview(ids, latest)
                        status.text = "Apps changed. Review the updated preview."
                    } else if (store.applyImport(latest.after.map { it.key })) {
                        finish()
                    } else {
                        status.text = "Could not save the imported layout."
                    }
                }
            }.create()
        preview = dialog
        dialog.setOnDismissListener { preview = null }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus()
    }

    override fun onDestroy() {
        preview?.dismiss()
        io.shutdownNow()
        super.onDestroy()
    }
}
