package com.georgebuilds.tvhome.core

enum class TransferPhase {
    LISTENING,
    HANDOFF,
    EXPIRED,
    LOCKED,
    CLOSED,
}

enum class AuthResult {
    OK,
    REJECTED,
    LOCKED,
    UNAVAILABLE,
}

enum class ValidationErrorResult {
    KEEP_OPEN,
    CLOSED_BY_LIMIT,
    EXPIRED,
    UNAVAILABLE,
}

class LanTransferSession(
    val credentials: LanCredentials,
    val bindIp: String,
    val port: Int,
    expiresAtMs: Long,
    hardCapAtMs: Long = expiresAtMs + (HARD_CAP_MS - DEFAULT_TTL_MS),
) {
    private val capAtMs: Long = maxOf(hardCapAtMs, expiresAtMs)
    private var deadlineAtMs: Long = expiresAtMs
    private val editorPeers = hashSetOf<String>()
    private var phase: TransferPhase = TransferPhase.LISTENING
    private var downloadedCount: Int = 0
    private var authFailures: Int = 0
    private var validationErrors: Int = 0

    /** When the session ends unless an authenticated editor request restarts the idle window. */
    val expiresAtMs: Long
        @Synchronized get() = deadlineAtMs

    @Synchronized
    fun phase(): TransferPhase = phase

    @Synchronized
    fun downloadedCount(): Int = downloadedCount

    @Synchronized
    fun authFailures(): Int = authFailures

    @Synchronized
    fun validationErrors(): Int = validationErrors

    @Synchronized
    fun remainingMs(nowMs: Long): Long = (deadlineAtMs - nowMs).coerceAtLeast(0L)

    @Synchronized
    fun capRemainingMs(nowMs: Long): Long = (capAtMs - nowMs).coerceAtLeast(0L)

    /**
     * Restarts the idle window for an authenticated editor request. It does not revive an ended
     * session, does not shorten the current window and does not pass the hard cap.
     */
    @Synchronized
    fun extend(nowMs: Long): Boolean {
        checkExpiry(nowMs)
        if (phase != TransferPhase.LISTENING) return false
        deadlineAtMs = maxOf(deadlineAtMs, minOf(nowMs + DEFAULT_TTL_MS, capAtMs))
        return true
    }

    /** Records a phone that loaded the editor. Returns true when the number of phones changed. */
    @Synchronized
    fun recordEditor(peer: String): Boolean = editorPeers.add(peer)

    @Synchronized
    fun editorCount(): Int = editorPeers.size

    @Synchronized
    fun checkExpiry(nowMs: Long): Boolean {
        if (phase == TransferPhase.LISTENING && nowMs >= deadlineAtMs) {
            phase = TransferPhase.EXPIRED
        }
        return phase == TransferPhase.EXPIRED
    }

    @Synchronized
    fun verifyToken(candidate: String, nowMs: Long): AuthResult {
        checkExpiry(nowMs)
        if (phase != TransferPhase.LISTENING) return AuthResult.UNAVAILABLE
        if (LanTransferAuth.constantTimeEquals(credentials.token, candidate)) return AuthResult.OK
        return recordStrikeLocked()
    }

    /**
     * Checks [candidate] and, when it matches, restarts the idle window under the same lock, so a
     * handoff or close cannot land between the two.
     */
    @Synchronized
    fun verifyTokenAndExtend(candidate: String, nowMs: Long): AuthResult {
        val auth = verifyToken(candidate, nowMs)
        if (auth == AuthResult.OK) extend(nowMs)
        return auth
    }

    @Synchronized
    fun verifyCode(candidate: String, nowMs: Long): AuthResult {
        checkExpiry(nowMs)
        if (phase != TransferPhase.LISTENING) return AuthResult.UNAVAILABLE
        val normalized = LanTransferAuth.normalizeCode(candidate)
        if (normalized != null && LanTransferAuth.constantTimeEquals(credentials.rawCode, normalized)) {
            return AuthResult.OK
        }
        return recordStrikeLocked()
    }

    @Synchronized
    fun recordAuthFailure(nowMs: Long): AuthResult {
        checkExpiry(nowMs)
        if (phase != TransferPhase.LISTENING) return AuthResult.UNAVAILABLE
        return recordStrikeLocked()
    }

    @Synchronized
    fun recordDownload(nowMs: Long): Boolean {
        checkExpiry(nowMs)
        if (phase != TransferPhase.LISTENING) return false
        downloadedCount++
        return true
    }

    @Synchronized
    fun recordValidationError(nowMs: Long): ValidationErrorResult {
        val wasListening = phase == TransferPhase.LISTENING
        if (checkExpiry(nowMs)) {
            return if (wasListening) ValidationErrorResult.EXPIRED else ValidationErrorResult.UNAVAILABLE
        }
        if (!wasListening) return ValidationErrorResult.UNAVAILABLE
        validationErrors++
        if (validationErrors >= MAX_VALIDATION_ERRORS) {
            phase = TransferPhase.CLOSED
            return ValidationErrorResult.CLOSED_BY_LIMIT
        }
        return ValidationErrorResult.KEEP_OPEN
    }

    @Synchronized
    fun tryClaimHandoff(nowMs: Long): Boolean {
        checkExpiry(nowMs)
        if (phase != TransferPhase.LISTENING) return false
        phase = TransferPhase.HANDOFF
        return true
    }

    @Synchronized
    fun close() {
        phase = TransferPhase.CLOSED
    }

    private fun recordStrikeLocked(): AuthResult {
        authFailures++
        if (authFailures >= MAX_AUTH_FAILURES) {
            phase = TransferPhase.LOCKED
            return AuthResult.LOCKED
        }
        return AuthResult.REJECTED
    }

    companion object {
        const val DEFAULT_TTL_MS = 5 * 60_000L
        const val HARD_CAP_MS = 20 * 60_000L
        const val MAX_AUTH_FAILURES = 5
        const val MAX_VALIDATION_ERRORS = 20
        const val MAX_BODY_BYTES = 512 * 1024
    }
}
