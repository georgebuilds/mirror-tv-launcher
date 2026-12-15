package com.georgebuilds.tvhome.core

import java.util.Base64

data class LanCredentials(
    val token: String,
    val rawCode: String,
    val formattedCode: String,
)

object LanTransferAuth {
    const val CODE_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
    private const val TOKEN_BYTES = 16
    private const val CODE_LENGTH = 8

    fun formatCode(raw8: String): String {
        require(raw8.length == CODE_LENGTH) { "Session code must be 8 characters." }
        return "${raw8.substring(0, 4)}-${raw8.substring(4, 8)}"
    }

    fun normalizeCode(input: String): String? {
        val out = StringBuilder(CODE_LENGTH)
        for (ch in input) {
            if (ch == '-' || ch == ' ' || ch == '\t' || ch == '\r' || ch == '\n') continue
            val upper = if (ch in 'a'..'z') ch - ('a' - 'A') else ch
            if (upper !in CODE_ALPHABET) return null
            out.append(upper)
        }
        return if (out.length == CODE_LENGTH) out.toString() else null
    }

    fun generateCredentials(nextBytes: (ByteArray) -> Unit): LanCredentials {
        val tokenBytes = ByteArray(TOKEN_BYTES)
        nextBytes(tokenBytes)
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes)

        val codeBytes = ByteArray(CODE_LENGTH)
        nextBytes(codeBytes)
        val rawCode = CharArray(CODE_LENGTH) { index ->
            CODE_ALPHABET[codeBytes[index].toInt() and 0x1F]
        }.concatToString()
        return LanCredentials(token = token, rawCode = rawCode, formattedCode = formatCode(rawCode))
    }

    fun constantTimeEquals(expected: String, actual: String): Boolean {
        val a = expected.toByteArray(Charsets.UTF_8)
        val b = actual.toByteArray(Charsets.UTF_8)
        var diff = a.size xor b.size
        val limit = maxOf(a.size, b.size)
        for (i in 0 until limit) {
            val left = if (i < a.size) a[i].toInt() and 0xFF else 0
            val right = if (i < b.size) b[i].toInt() and 0xFF else 0
            diff = diff or (left xor right)
        }
        return diff == 0
    }
}
