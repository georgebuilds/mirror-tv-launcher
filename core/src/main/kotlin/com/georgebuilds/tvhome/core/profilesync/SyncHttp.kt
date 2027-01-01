package com.georgebuilds.tvhome.core.profilesync

/** HTTP rules shared by every provider: size cap, encoding, validators and status mapping. */
object SyncHttp {
    /** Matches the limit enforced by [com.georgebuilds.tvhome.core.ProfileJsonInput.readSource]. */
    const val MAX_BYTES = 512 * 1024
    const val MAX_HEADER_VALUE_LENGTH = 256
    const val DEFAULT_RATE_LIMIT_WAIT_MS = 60_000L
    const val MAX_RATE_LIMIT_WAIT_MS = 24 * 60 * 60_000L
    private const val UNRESERVED = "-._~"
    private const val HEX = "0123456789ABCDEF"

    /** GitHub requires a User-Agent. It names the app and version, never a device. */
    fun userAgent(versionName: String) = "MirrorTV/$versionName (+https://georgebuilds.github.io/mirror-tv-launcher/)"

    /** Percent-encodes every UTF-8 byte except RFC 3986 unreserved characters, so `/` becomes `%2F`. */
    fun encodeComponent(value: String): String {
        val out = StringBuilder(value.length)
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val v = byte.toInt() and 0xFF
            val ch = v.toChar()
            if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch in UNRESERVED) {
                out.append(ch)
            } else {
                out.append('%').append(HEX[v ushr 4]).append(HEX[v and 0x0F])
            }
        }
        return out.toString()
    }

    /** Encodes each `/`-separated segment of [path] and keeps the slashes. */
    fun encodePath(path: String): String = path.split('/').joinToString("/") { encodeComponent(it) }

    /** A server-supplied validator is echoed back only when it is a short, printable, single-line value. */
    internal fun validator(value: String?): String? = value?.takeIf {
        it.length in 1..MAX_HEADER_VALUE_LENGTH && it.trim() == it && it.all { ch -> ch in ' '..'~' }
    }

    internal fun baseHeaders(attempt: SyncAttempt): MutableList<Pair<String, String>> =
        mutableListOf("User-Agent" to attempt.userAgent)

    internal fun ifNoneMatch(headers: MutableList<Pair<String, String>>, validators: Validators) {
        validator(validators.etag)?.let { headers += "If-None-Match" to it }
    }

    internal fun fetched(reply: HttpReply, maxBytes: Int = MAX_BYTES): ProviderStep {
        val bytes = reply.body ?: ByteArray(0)
        if (bytes.size > maxBytes) return ProviderStep.Failed(SyncError.TooLarge)
        return ProviderStep.Fetched(
            bytes,
            Validators(validator(reply.header("etag")), validator(reply.header("last-modified")), GitBlob.sha1(bytes)),
        )
    }

    internal fun notModified(reply: HttpReply, validators: Validators): ProviderStep =
        ProviderStep.NotModified(validators.copy(etag = validator(reply.header("etag")) ?: validators.etag))

    internal fun failed(reply: HttpReply, nowMs: Long): ProviderStep = ProviderStep.Failed(error(reply, nowMs))

    /** Maps a non-success status to an error code. Bodies are ignored, because an error body could echo a header. */
    fun error(reply: HttpReply, nowMs: Long): SyncError = when (val code = reply.code) {
        301, 302, 303, 307, 308 -> SyncError.Redirected(code)
        401 -> SyncError.Auth(code)
        403, 429 -> rateLimitUntil(reply, nowMs)?.let { SyncError.RateLimited(it) } ?: SyncError.Auth(code)
        404, 410 -> SyncError.NotFound
        else -> SyncError.Server(code)
    }

    /**
     * When a 403 or 429 is a rate limit, returns the time to wait until, clamped to the next 24 hours.
     * `Retry-After` (seconds) wins; otherwise an exhausted `x-ratelimit-remaining` / `RateLimit-Remaining`
     * (or any 429) waits for `x-ratelimit-reset` / `RateLimit-Reset` (epoch seconds), or one minute.
     */
    fun rateLimitUntil(reply: HttpReply, nowMs: Long): Long? {
        val retryAfter = reply.header("retry-after")?.trim()?.toLongOrNull()
        if (retryAfter != null && retryAfter >= 0) {
            return nowMs + minOf(retryAfter, MAX_RATE_LIMIT_WAIT_MS / 1000) * 1000
        }
        val remaining = (reply.header("x-ratelimit-remaining") ?: reply.header("ratelimit-remaining"))?.trim()
        if (remaining != "0" && reply.code != 429) return null
        val reset = (reply.header("x-ratelimit-reset") ?: reply.header("ratelimit-reset"))?.trim()?.toLongOrNull()
        val until = if (reset == null) nowMs + DEFAULT_RATE_LIMIT_WAIT_MS else reset.coerceIn(0, Long.MAX_VALUE / 1000) * 1000
        return until.coerceIn(nowMs, nowMs + MAX_RATE_LIMIT_WAIT_MS)
    }
}
