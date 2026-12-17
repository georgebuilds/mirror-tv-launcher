package com.georgebuilds.tvhome.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EditorSessionTest {
    private val creds = LanCredentials("k9Xm2vQp8Lz4wR7nJ3cB1A", "K7M4P9W2", "K7M4-P9W2")
    private val minute = 60_000L

    private fun newSession() =
        LanTransferSession(creds, "192.168.1.42", 49152, LanTransferSession.DEFAULT_TTL_MS)

    @Test
    fun editorRequestsRestartTheIdleWindowUpToTheHardCap() {
        val session = newSession()
        assertEquals(20 * minute, session.capRemainingMs(0L))
        assertEquals(5 * minute, session.expiresAtMs)

        assertTrue(session.extend(4 * minute))
        assertEquals(9 * minute, session.expiresAtMs)
        assertEquals(5 * minute, session.remainingMs(4 * minute))
        assertEquals(16 * minute, session.capRemainingMs(4 * minute))

        assertTrue(session.extend(8 * minute))
        assertTrue(session.extend(12 * minute))
        assertTrue(session.extend(16 * minute))
        assertEquals(20 * minute, session.expiresAtMs)
        assertTrue(session.extend(19 * minute))
        assertEquals(20 * minute, session.expiresAtMs)
        assertTrue(session.checkExpiry(20 * minute))
        assertEquals(0L, session.capRemainingMs(21 * minute))
    }

    @Test
    fun anExtensionNeitherShortensNorRevivesASession() {
        val session = LanTransferSession(creds, "192.168.1.42", 49152, 9 * minute, hardCapAtMs = minute)
        // A cap below the first window is raised to it, so the window stays as it was.
        assertEquals(9 * minute, session.capRemainingMs(0L))
        assertTrue(session.extend(0L))
        assertEquals(9 * minute, session.expiresAtMs)

        assertFalse(session.extend(9 * minute))
        assertEquals(TransferPhase.EXPIRED, session.phase())
        assertEquals(9 * minute, session.expiresAtMs)

        val closed = newSession()
        closed.close()
        assertFalse(closed.extend(1L))
    }

    @Test
    fun countsEachPhoneThatLoadedTheEditorOnce() {
        val session = newSession()
        assertEquals(0, session.editorCount())
        assertTrue(session.recordEditor("192.168.1.20"))
        assertFalse(session.recordEditor("192.168.1.20"))
        assertTrue(session.recordEditor("192.168.1.21"))
        assertEquals(2, session.editorCount())
    }
}
