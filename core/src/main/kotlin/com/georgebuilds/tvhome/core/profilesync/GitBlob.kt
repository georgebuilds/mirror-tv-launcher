package com.georgebuilds.tvhome.core.profilesync

import java.security.MessageDigest

/**
 * The provider-agnostic fingerprint of a profile file: its git blob ID, `sha1("blob <len>\u0000" + bytes)`.
 * It equals GitHub's blob `sha` and GitLab's `X-Gitlab-Blob-Id`, so `git log --find-object` finds the commit.
 */
object GitBlob {
    const val SHORT_LENGTH = 7
    private const val HEX = "0123456789abcdef"

    fun sha1(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-1")
        digest.update("blob ${bytes.size}\u0000".toByteArray(Charsets.US_ASCII))
        return hex(digest.digest(bytes))
    }

    /** The first seven hex characters, as `git log --oneline` shows them. */
    fun short(blobId: String): String = blobId.take(SHORT_LENGTH)

    internal fun hex(bytes: ByteArray): String {
        val out = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            out.append(HEX[v ushr 4]).append(HEX[v and 0x0F])
        }
        return out.toString()
    }
}
