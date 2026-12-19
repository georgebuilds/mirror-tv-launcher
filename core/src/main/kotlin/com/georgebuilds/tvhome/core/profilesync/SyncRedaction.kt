package com.georgebuilds.tvhome.core.profilesync

import java.security.MessageDigest

/** Display and storage helpers that never reveal a credential, a userinfo part or a query value. */
object SyncRedaction {
    const val REDACTED = "***"

    /**
     * Returns [url] without its fragment, with any userinfo replaced by `***@` and every query value
     * replaced by `***` (names are kept: `?X-Amz-Signature=***`). Works on any string, valid URL or not.
     */
    fun url(url: String): String {
        var value = url.substringBefore('#')
        val schemeEnd = value.indexOf("://")
        if (schemeEnd >= 0) {
            val authorityStart = schemeEnd + 3
            val authorityEnd = value.indexOfAny(charArrayOf('/', '?'), authorityStart).let { if (it < 0) value.length else it }
            val at = value.lastIndexOf('@', authorityEnd - 1)
            if (at >= authorityStart) value = value.substring(0, authorityStart) + "$REDACTED@" + value.substring(at + 1)
        }
        val question = value.indexOf('?')
        if (question < 0) return value
        val params = value.substring(question + 1).split('&').joinToString("&") { param ->
            val name = param.substringBefore('=')
            if (name.isEmpty()) REDACTED else "$name=$REDACTED"
        }
        return value.substring(0, question) + "?" + params
    }

    /** `scheme://host[:port]` of [url], redacted, without path or query. */
    fun origin(url: String): String {
        val redacted = url(url)
        val schemeEnd = redacted.indexOf("://")
        if (schemeEnd < 0) return redacted.substringBefore('/').substringBefore('?')
        val end = redacted.indexOfAny(charArrayOf('/', '?'), schemeEnd + 3)
        return if (end < 0) redacted else redacted.substring(0, end)
    }

    /** First 16 lowercase hex characters of SHA-256, used to fingerprint a value without storing it. */
    fun digest(value: String): String =
        GitBlob.hex(MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))).take(16)

    /** The kind of token from its well-known prefix, recorded beside the encrypted token (never its characters). */
    fun credentialKind(secret: SyncSecret): CredentialKind =
        CredentialKind.entries.firstOrNull { it.prefix != null && secret.startsWith(it.prefix) } ?: CredentialKind.OTHER
}

enum class CredentialKind(val value: String, val prefix: String?) {
    GITHUB_FINE_GRAINED("github_fine_grained", "github_pat_"),
    GITHUB_CLASSIC("github_classic", "ghp_"),
    GITLAB_PERSONAL("gitlab_personal", "glpat-"),
    OTHER("other", null),
}
