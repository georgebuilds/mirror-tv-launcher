package com.georgebuilds.tvhome.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LanTransferHtmlTest {
    private val darkTokens = WebThemeTokens(
        isDark = true,
        bg = "#0B0F1A",
        surface = "#141A2A",
        art = "#1F2640",
        border = "#1F2640",
        text = "#E4E8F2",
        secondary = "#8A93A8",
        ring = "#9DB2DC",
        accentDeep = "#B5C5E5",
        accentText = "#0B0F1A",
        success = "#88B595",
        danger = "#D17869",
    )

    private val lightTokens = WebThemeTokens(
        isDark = false,
        bg = "#F2F4F8",
        surface = "#E6EBF2",
        art = "#FFFFFF",
        border = "#D8DEE8",
        text = "#0E1422",
        secondary = "#5A6478",
        ring = "#5B72A8",
        accentDeep = "#2C3E66",
        accentText = "#F2F4F8",
        success = "#5A8A6F",
        danger = "#A85547",
    )

    @Test
    fun escapesHtmlAndSanitizesErrors() {
        assertEquals(
            "&amp;&lt;&gt;&quot;&#39;plain",
            LanTransferHtml.escapeHtml("&<>\"'plain"),
        )
        assertEquals("Invalid layout profile.", LanTransferHtml.sanitizeError(null))
        assertEquals("Invalid layout profile.", LanTransferHtml.sanitizeError("  \r\n\t\u0000  "))
        assertEquals("Unknown theme. Fix JSON.", LanTransferHtml.sanitizeError("  Unknown\u0007\ttheme.\n  Fix JSON. "))

        val longError = "a".repeat(158) + "   " + "b".repeat(20)
        val sanitized = LanTransferHtml.sanitizeError(longError)
        assertEquals(160, sanitized.length)
        assertTrue(sanitized.startsWith("a".repeat(158) + " b"))

        val exactBoundary = "x".repeat(160) + "  y"
        assertEquals("x".repeat(160), LanTransferHtml.sanitizeError(exactBoundary))
    }

    @Test
    fun codePageNamesTheEditorAndShowsErrorsSafely() {
        val unlockDark = LanTransferHtml.unlockPage("192.168.1.42:49152", darkTokens)
        assertTrue(unlockDark.contains("action=\"/unlock\""))
        assertTrue(unlockDark.contains("<h1>Edit your TV's Home</h1>"))
        assertTrue(unlockDark.contains("<h2>Enter the code on your TV</h2>"))
        assertTrue(unlockDark.contains("The 8-character code shown on your TV."))
        assertTrue(unlockDark.contains(">Open editor</button>"))
        assertTrue(unlockDark.contains("Local network · 192.168.1.42:49152"))
        assertTrue(unlockDark.contains("--btn:#9DB2DC"))
        // The browser refuses letters that codes never use before the TV counts a try.
        assertTrue(unlockDark.contains("/[01IO]/i"))
        assertTrue(unlockDark.contains("Codes don't use 0, 1, I or O. Check the TV again."))
        assertFalse(unlockDark.contains("class=\"banner err\" id=\"rejected\""))
        assertFalse(unlockDark.contains("https://"))

        val unlockErr = LanTransferHtml.unlockPage("192.168.1.42:49152", lightTokens, "<script>alert(1)</script>")
        assertTrue(unlockErr.contains("--btn:#2C3E66"))
        assertTrue(unlockErr.contains("class=\"banner err\" id=\"rejected\""))
        assertTrue(unlockErr.contains("&lt;script&gt;alert(1)&lt;/script&gt;"))
        assertFalse(unlockErr.contains("<script>alert(1)</script>"))
    }

    @Test
    fun closedAndEndedPagesSayWhatToDoOnTheTv() {
        val locked = LanTransferHtml.lockedPage("192.168.1.42:49152", darkTokens)
        assertTrue(locked.contains("<h2>Session closed</h2>"))
        assertTrue(locked.contains("Too many tries. The TV closed this session. On the TV, choose Start new session."))
        assertFalse(locked.contains("<form"))

        val ended = LanTransferHtml.endedPage("192.168.1.42:49152", lightTokens)
        assertTrue(ended.contains("<h2>Session ended</h2>"))
        assertTrue(ended.contains("This session has ended. On the TV, choose Start new session, then scan the new code."))
        assertFalse(ended.contains("<form"))
    }

    @Test
    fun editorPageInlinesTheEditorAndKeepsTheFileControls() {
        val assets = assertNotNull(EditorAssets.bundled)
        val page = LanTransferHtml.editorPage(
            hostLabel = "192.168.1.42:49152",
            token = "k9Xm2vQp8Lz4wR7nJ3cB1A",
            formattedCode = "K7M4-P9W2",
            tokens = darkTokens,
            assets = assets,
        )
        assertTrue(page.length < 192 * 1024, "Expected editor page < 192 KiB, was ${page.length}")
        assertTrue(page.contains("<div id=\"editor\"></div>"))
        assertTrue(page.contains("MirrorEditorView.start({"))
        assertTrue(page.contains("base:'/t/k9Xm2vQp8Lz4wR7nJ3cB1A/'"))
        assertTrue(page.contains(assets.modelJs))
        assertTrue(page.contains(assets.sealJs))
        assertTrue(page.contains(assets.viewJs))
        assertTrue(page.contains(assets.css))
        assertTrue(page.contains("The visual editor needs JavaScript. You can still download the profile file below."))
        assertTrue(page.contains("<details class=\"card\" id=\"files\">"))
        assertTrue(page.contains("<summary>Work with the file</summary>"))
        assertTrue(page.contains("id=\"open-copy\" data-focus=\"open-copy\" type=\"button\">Open in editor</button>"))
        assertFileControls(page)
        // The page is self-contained: zero external script, stylesheet, image, or link fetches.
        assertFalse(page.contains("<script src="))
        assertFalse(page.contains("<link "))
        assertFalse(page.contains("href=\"https://"))
        assertFalse(page.contains("href=\"http://"))
        // An inlined source must not be able to end its own element early.
        for (source in listOf(assets.modelJs, assets.sealJs, assets.viewJs, assets.css)) {
            assertFalse(source.contains("</"))
            assertFalse(source.contains("<!--"))
        }
    }

    @Test
    fun pageWithoutEditorSourcesKeepsTheFileControlsOpen() {
        val page = LanTransferHtml.editorPage(
            hostLabel = "192.168.1.42:49152",
            token = "k9Xm2vQp8Lz4wR7nJ3cB1A",
            formattedCode = "K7M4-P9W2",
            tokens = darkTokens,
            assets = null,
        )
        assertTrue(page.contains("The editor could not be loaded. You can still use the profile file below."))
        assertTrue(page.contains("<details class=\"card\" id=\"files\" open>"))
        assertFalse(page.contains("MirrorEditorView"))
        assertFalse(page.contains("id=\"editor\""))
        // A saved copy has nowhere to open without the editor.
        assertFalse(page.contains("Open in editor"))
        assertFileControls(page)
    }

    @Test
    fun editorSourcesLoadOnlyWhenAllArePresent() {
        for (missing in listOf("editor.css", "editor-model.js", "sync-seal.js", "editor-view.js")) {
            val assets = EditorAssets.load { path ->
                if (path.endsWith(missing)) null else path.byteInputStream()
            }
            assertNull(assets, missing)
        }
        val assets = assertNotNull(EditorAssets.load { it.byteInputStream() })
        assertEquals("/mirror-editor/editor.css", assets.css)
        assertEquals("/mirror-editor/editor-model.js", assets.modelJs)
        assertEquals("/mirror-editor/sync-seal.js", assets.sealJs)
        assertEquals("/mirror-editor/editor-view.js", assets.viewJs)
    }

    private fun assertFileControls(page: String) {
        assertTrue(page.contains("href=\"/t/k9Xm2vQp8Lz4wR7nJ3cB1A/profile.json\""))
        assertTrue(page.contains("download=\"mirror-layout.json\""))
        assertTrue(page.contains("Send to TV for review"))
        assertTrue(page.contains("curl -fsS -H 'X-Mirror-Code: K7M4-P9W2' http://192.168.1.42:49152/profile.json -o mirror-layout.json"))
        assertTrue(page.contains("curl -fsS -X POST -H 'X-Mirror-Code: K7M4-P9W2' -H 'Content-Type: application/json' --data-binary @mirror-layout.json http://192.168.1.42:49152/profile.json"))
    }
}
