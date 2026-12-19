package com.georgebuilds.tvhome.core.profilesync

/** Cache validators from the last successful fetch. [blobId] is the git blob ID ([GitBlob.sha1]) of the bytes. */
data class Validators(val etag: String? = null, val lastModified: String? = null, val blobId: String? = null)

/** One HTTP request a provider wants made. Headers are never printed, and the query values are redacted. */
data class HttpCall(val method: String, val url: String, val headers: List<Pair<String, String>>) {
    fun header(name: String): String? = headers.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second

    override fun toString() = "HttpCall($method ${SyncRedaction.url(url)})"
}

/** A transport's answer. Header names are lower case. Error bodies are never stored or displayed. */
class HttpReply(val code: Int, val headers: Map<String, String>, val body: ByteArray?) {
    fun header(name: String): String? = headers[name.lowercase()]

    override fun toString() = "HttpReply($code)"
}

/** One step of a provider's request machine. */
sealed interface ProviderStep {
    data class Request(val call: HttpCall) : ProviderStep

    data class NotModified(val validators: Validators) : ProviderStep

    /** New bytes and the validators to store with them. [Validators.blobId] is always the bytes' git blob ID. */
    class Fetched(val bytes: ByteArray, val validators: Validators) : ProviderStep {
        override fun toString() = "Fetched(${bytes.size} bytes, blob ${validators.blobId?.let(GitBlob::short)})"
    }

    data class Failed(val error: SyncError) : ProviderStep
}

/** Why a pull did not produce bytes. Errors carry codes only, never server or transport messages. */
sealed interface SyncError {
    data object Offline : SyncError

    data object Timeout : SyncError

    /** 401, or 403 without a rate-limit signal. */
    data class Auth(val code: Int) : SyncError

    /** 404 or 410. GitHub also answers 404 for a private repository the token cannot read. */
    data object NotFound : SyncError

    data class RateLimited(val untilMs: Long) : SyncError

    /** The body is larger than [SyncHttp.MAX_BYTES]. */
    data object TooLarge : SyncError

    /** Redirects are never followed, so a credential cannot leak to another host. */
    data class Redirected(val code: Int) : SyncError

    /** 5xx, or any other status the providers do not expect. */
    data class Server(val code: Int) : SyncError

    /** The source is not valid, or (reported by the app) the strict profile parser rejected the bytes. */
    data class Invalid(val reason: String) : SyncError

    /** The stored token could not be read or is not usable, so it must be entered again. */
    data object NeedsCredential : SyncError
}

/**
 * Inputs shared by every step of one pull.
 *
 * @param validators what the TV stored after its last fetch; pass `Validators()` for an unconditional Sync now.
 * @param userAgent sent on every request ([SyncHttp.userAgent]).
 * @param allowDebugLoopback lets instrumentation reach an in-process server on loopback.
 */
class SyncAttempt(
    val validators: Validators,
    val secret: SyncSecret?,
    val nowMs: Long,
    val userAgent: String,
    val allowDebugLoopback: Boolean = false,
) {
    override fun toString() = "SyncAttempt($validators, secret=${secret != null})"
}

/** Thrown by a transport when no HTTP reply exists, for example [SyncError.Offline] or [SyncError.Timeout]. */
class SyncTransportFailure(val error: SyncError) : RuntimeException(null, null, false, false)
