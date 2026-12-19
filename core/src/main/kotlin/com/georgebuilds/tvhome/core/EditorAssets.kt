package com.georgebuilds.tvhome.core

import java.io.InputStream

/** The phone editor's browser sources, which the page inlines. */
class EditorAssets(val css: String, val modelJs: String, val sealJs: String, val viewJs: String) {
    companion object {
        private const val DIRECTORY = "/mirror-editor/"

        /** Returns null when any source is missing, so the page can fall back to the file controls. */
        fun load(open: (String) -> InputStream?): EditorAssets? {
            fun text(name: String): String? =
                open(DIRECTORY + name)?.use { it.readBytes().toString(Charsets.UTF_8) }
            val css = text("editor.css") ?: return null
            val modelJs = text("editor-model.js") ?: return null
            val sealJs = text("sync-seal.js") ?: return null
            val viewJs = text("editor-view.js") ?: return null
            return EditorAssets(css, modelJs, sealJs, viewJs)
        }

        val bundled: EditorAssets? by lazy { load { EditorAssets::class.java.getResourceAsStream(it) } }
    }
}
