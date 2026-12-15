package com.georgebuilds.tvhome.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
    fun unlockAndTransferPagesContainExpectedControlsAndZeroExternalUrls() {
        val unlockDark = LanTransferHtml.unlockPage("192.168.1.42:49152", darkTokens)
        assertTrue(unlockDark.contains("action=\"/unlock\""))
        assertTrue(unlockDark.contains("192.168.1.42:49152"))
        assertTrue(unlockDark.contains("--btn:#9DB2DC"))
        assertFalse(unlockDark.contains("banner err"))
        assertFalse(unlockDark.contains("https://"))

        val unlockErr = LanTransferHtml.unlockPage("192.168.1.42:49152", lightTokens, "<script>alert(1)</script>")
        assertTrue(unlockErr.contains("--btn:#2C3E66"))
        assertTrue(unlockErr.contains("banner err"))
        assertTrue(unlockErr.contains("&lt;script&gt;alert(1)&lt;/script&gt;"))
        assertFalse(unlockErr.contains("<script>alert(1)</script>"))

        val transfer = LanTransferHtml.transferPage(
            hostLabel = "192.168.1.42:49152",
            token = "k9Xm2vQp8Lz4wR7nJ3cB1A",
            formattedCode = "K7M4-P9W2",
            tokens = darkTokens,
        )
        assertTrue(transfer.length < 6 * 1024, "Expected transfer page < 6 KiB, was ${transfer.length}")
        assertTrue(transfer.contains("href=\"/t/k9Xm2vQp8Lz4wR7nJ3cB1A/profile.json\""))
        assertTrue(transfer.contains("download=\"mirror-layout.json\""))
        assertTrue(transfer.contains("curl -fsS -H 'X-Mirror-Code: K7M4-P9W2' http://192.168.1.42:49152/profile.json -o mirror-layout.json"))
        assertTrue(transfer.contains("curl -fsS -X POST -H 'X-Mirror-Code: K7M4-P9W2' -H 'Content-Type: application/json' --data-binary @mirror-layout.json http://192.168.1.42:49152/profile.json"))
        assertFalse(transfer.contains("https://"))
    }
}
