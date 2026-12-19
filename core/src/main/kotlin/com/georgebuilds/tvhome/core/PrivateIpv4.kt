package com.georgebuilds.tvhome.core

object PrivateIpv4 {
    fun parseCanonical(literal: String): ByteArray? {
        val parts = literal.split('.')
        if (parts.size != 4) return null
        val octets = ByteArray(4)
        for (i in 0 until 4) {
            octets[i] = (octet(parts[i]) ?: return null).toByte()
        }
        return octets
    }

    /** One canonical decimal octet: 0-255 without a sign, leading zeros or other characters. */
    fun octet(part: String): Int? {
        if (part.isEmpty() || part.length > 3) return null
        if (part.length > 1 && part[0] == '0') return null
        var value = 0
        for (ch in part) {
            if (ch !in '0'..'9') return null
            value = value * 10 + (ch - '0')
        }
        return if (value > 255) null else value
    }

    fun isRfc1918(octets: ByteArray): Boolean {
        if (octets.size != 4) return false
        val first = octets[0].toInt() and 0xFF
        val second = octets[1].toInt() and 0xFF
        return first == 10 ||
            (first == 172 && second in 16..31) ||
            (first == 192 && second == 168)
    }

    fun isRfc1918(literal: String): Boolean {
        val octets = parseCanonical(literal) ?: return false
        return isRfc1918(octets)
    }

    fun isLoopback(octets: ByteArray): Boolean =
        octets.size == 4 && (octets[0].toInt() and 0xFF) == 127
}
