package com.georgebuilds.tvhome.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LanTransferAuthTest {
    @Test
    fun generatesDeterministicCredentialsAndFormatsCode() {
        var next = 0
        val creds = LanTransferAuth.generateCredentials { buf ->
            for (i in buf.indices) {
                buf[i] = (next++).toByte()
            }
        }
        assertEquals(22, creds.token.length)
        assertFalse('=' in creds.token)
        assertEquals(8, creds.rawCode.length)
        assertTrue(creds.rawCode.all { it in LanTransferAuth.CODE_ALPHABET })
        assertEquals("${creds.rawCode.substring(0, 4)}-${creds.rawCode.substring(4, 8)}", creds.formattedCode)
        assertEquals("K7M4-P9W2", LanTransferAuth.formatCode("K7M4P9W2"))
        assertFailsWith<IllegalArgumentException> { LanTransferAuth.formatCode("SHORT") }
    }

    @Test
    fun normalizesValidCodesAndRejectsAmbiguousOrWrongLength() {
        assertEquals("K7M4P9W2", LanTransferAuth.normalizeCode("K7M4-P9W2"))
        assertEquals("K7M4P9W2", LanTransferAuth.normalizeCode("  k7m4 p9w2 \t\r\n"))
        assertEquals("23456789", LanTransferAuth.normalizeCode("2345-6789"))
        assertEquals("ABCDEFGH", LanTransferAuth.normalizeCode("abcdefgh"))

        assertEquals(32, LanTransferAuth.CODE_ALPHABET.length)
        assertEquals("L7M4P9W2", LanTransferAuth.normalizeCode("L7M4-P9W2"))

        // Ambiguous characters 0/O, 1/I, wrong length, punctuation.
        for (bad in listOf(
            "",
            "K7M4-P9W",
            "K7M4-P9W2X",
            "07M4-P9W2",
            "O7M4-P9W2",
            "o7m4-p9w2",
            "17M4-P9W2",
            "I7M4-P9W2",
            "i7m4-p9w2",
            "K7M4_P9W2",
            "K7M4~P9W2",
        )) {
            assertNull(LanTransferAuth.normalizeCode(bad), "Expected null for $bad")
        }
    }

    @Test
    fun constantTimeEqualsMatchesExactBytesOnly() {
        assertTrue(LanTransferAuth.constantTimeEquals("", ""))
        assertTrue(LanTransferAuth.constantTimeEquals("K7M4P9W2", "K7M4P9W2"))
        assertFalse(LanTransferAuth.constantTimeEquals("K7M4P9W2", "K7M4P9W3"))
        assertFalse(LanTransferAuth.constantTimeEquals("K7M4P9W2", "K7M4P9W"))
        assertFalse(LanTransferAuth.constantTimeEquals("K7M4", "K7M4P9W2"))
    }
}
