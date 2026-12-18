package com.georgebuilds.tvhome.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LanTransferSessionTest {
    private val creds = LanCredentials(
        token = "k9Xm2vQp8Lz4wR7nJ3cB1A",
        rawCode = "K7M4P9W2",
        formattedCode = "K7M4-P9W2",
    )

    private fun newSession(expiresAtMs: Long = 300_000L) = LanTransferSession(
        credentials = creds,
        bindIp = "192.168.1.42",
        port = 49152,
        expiresAtMs = expiresAtMs,
    )

    @Test
    fun tracksCountdownAndExpiryTransitions() {
        val session = newSession(expiresAtMs = 300_000L)
        assertEquals("192.168.1.42", session.bindIp)
        assertEquals(49152, session.port)
        assertEquals(TransferPhase.LISTENING, session.phase())
        assertEquals(300_000L, session.remainingMs(0L))
        assertEquals(100_000L, session.remainingMs(200_000L))
        assertEquals(0L, session.remainingMs(350_000L))
        assertFalse(session.checkExpiry(299_999L))
        assertEquals(TransferPhase.LISTENING, session.phase())

        assertTrue(session.checkExpiry(300_000L))
        assertEquals(TransferPhase.EXPIRED, session.phase())
        assertTrue(session.checkExpiry(301_000L))
        assertEquals(AuthResult.UNAVAILABLE, session.verifyToken(creds.token, 301_000L))
        assertEquals(AuthResult.UNAVAILABLE, session.verifyCode(creds.formattedCode, 301_000L))
        assertEquals(AuthResult.UNAVAILABLE, session.recordAuthFailure(301_000L))
        assertFalse(session.recordDownload(301_000L))
        assertEquals(ValidationErrorResult.UNAVAILABLE, session.recordValidationError(301_000L))
        assertFalse(session.tryClaimHandoff(301_000L))

        val expiringOnValidation = newSession(expiresAtMs = 300_000L)
        assertEquals(ValidationErrorResult.EXPIRED, expiringOnValidation.recordValidationError(300_000L))
        assertEquals(TransferPhase.EXPIRED, expiringOnValidation.phase())
        assertEquals(0, expiringOnValidation.validationErrors())
        assertEquals(ValidationErrorResult.UNAVAILABLE, expiringOnValidation.recordValidationError(301_000L))
    }

    @Test
    fun verifyTokenAndExtendRestartsTheWindowOnlyForAMatchingTokenOnAnOpenSession() {
        val session = newSession(expiresAtMs = 300_000L)
        assertEquals(AuthResult.REJECTED, session.verifyTokenAndExtend("wrong", 1_000L))
        assertEquals(300_000L, session.expiresAtMs)
        assertEquals(1, session.authFailures())

        assertEquals(AuthResult.OK, session.verifyTokenAndExtend(creds.token, 1_000L))
        assertEquals(301_000L, session.expiresAtMs)

        assertTrue(session.tryClaimHandoff(2_000L))
        assertEquals(AuthResult.UNAVAILABLE, session.verifyTokenAndExtend(creds.token, 3_000L))
        assertEquals(301_000L, session.expiresAtMs)
    }

    @Test
    fun verifiesTokenCodeAndLocksAfterFiveMixedFailures() {
        val session = newSession()
        assertEquals(AuthResult.OK, session.verifyToken(creds.token, 1_000L))
        assertEquals(AuthResult.OK, session.verifyCode("k7m4 p9w2", 1_000L))
        assertEquals(0, session.authFailures())

        assertEquals(AuthResult.REJECTED, session.verifyToken("wrong-token", 1_000L))
        assertEquals(AuthResult.REJECTED, session.verifyCode("INVALID!", 1_000L))
        assertEquals(AuthResult.REJECTED, session.verifyCode("2222-2222", 1_000L))
        assertEquals(AuthResult.REJECTED, session.recordAuthFailure(1_000L))
        assertEquals(4, session.authFailures())
        assertEquals(TransferPhase.LISTENING, session.phase())

        // 5th failure locks immediately.
        assertEquals(AuthResult.LOCKED, session.verifyToken("still-wrong", 1_000L))
        assertEquals(5, session.authFailures())
        assertEquals(TransferPhase.LOCKED, session.phase())

        // Even valid credentials fail once locked.
        assertEquals(AuthResult.UNAVAILABLE, session.verifyToken(creds.token, 1_000L))
        assertEquals(AuthResult.UNAVAILABLE, session.verifyCode(creds.formattedCode, 1_000L))
        assertFalse(session.checkExpiry(999_999L))
    }

    @Test
    fun recordsRepeatableDownloadsValidationCapAndAtomicHandoff() {
        val session = newSession()
        assertTrue(session.recordDownload(1_000L))
        assertTrue(session.recordDownload(2_000L))
        assertEquals(2, session.downloadedCount())

        // Up to 19 validation errors keep session alive.
        repeat(LanTransferSession.MAX_VALIDATION_ERRORS - 1) {
            assertEquals(ValidationErrorResult.KEEP_OPEN, session.recordValidationError(3_000L))
        }
        assertEquals(19, session.validationErrors())
        assertEquals(TransferPhase.LISTENING, session.phase())

        // Claim handoff atomically; second concurrent claim or validation error sees UNAVAILABLE.
        assertTrue(session.tryClaimHandoff(4_000L))
        assertEquals(TransferPhase.HANDOFF, session.phase())
        assertFalse(session.tryClaimHandoff(4_000L))
        assertFalse(session.recordDownload(4_000L))
        assertEquals(ValidationErrorResult.UNAVAILABLE, session.recordValidationError(4_000L))
        assertEquals(19, session.validationErrors())
        assertEquals(TransferPhase.HANDOFF, session.phase())

        // Separate session hits 20th validation error and closes.
        val errSession = newSession()
        repeat(LanTransferSession.MAX_VALIDATION_ERRORS - 1) {
            assertEquals(ValidationErrorResult.KEEP_OPEN, errSession.recordValidationError(1_000L))
        }
        assertEquals(ValidationErrorResult.CLOSED_BY_LIMIT, errSession.recordValidationError(1_000L))
        assertEquals(TransferPhase.CLOSED, errSession.phase())
        assertEquals(ValidationErrorResult.UNAVAILABLE, errSession.recordValidationError(1_000L))

        // Explicit close is idempotent.
        val closeSession = newSession()
        closeSession.close()
        assertEquals(TransferPhase.CLOSED, closeSession.phase())
        closeSession.close()
        assertEquals(TransferPhase.CLOSED, closeSession.phase())
    }
}
