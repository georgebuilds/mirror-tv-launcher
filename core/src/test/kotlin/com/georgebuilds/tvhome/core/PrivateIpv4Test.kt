package com.georgebuilds.tvhome.core

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PrivateIpv4Test {
    @Test
    fun parsesCanonicalIpv4AndRejectsNonCanonical() {
        assertContentEquals(byteArrayOf(0, 0, 0, 0), PrivateIpv4.parseCanonical("0.0.0.0"))
        assertContentEquals(byteArrayOf(10, 0, 2, 15), PrivateIpv4.parseCanonical("10.0.2.15"))
        assertContentEquals(byteArrayOf(172.toByte(), 16, 0, 1), PrivateIpv4.parseCanonical("172.16.0.1"))
        assertContentEquals(byteArrayOf(192.toByte(), 168.toByte(), 255.toByte(), 254.toByte()), PrivateIpv4.parseCanonical("192.168.255.254"))

        val invalid = listOf(
            "",
            "10.0.0",
            "10.0.0.1.2",
            "10..0.1",
            "10.0.0.1000",
            "10.0.0.01",
            "00.0.0.1",
            "10.0.0.256",
            "10.0.0.-1",
            "10.0.0.a",
            "10.0.0.1 ",
            " 10.0.0.1",
            "::1",
            "fe80::1",
        )
        for (value in invalid) {
            assertNull(PrivateIpv4.parseCanonical(value), "Expected null for $value")
        }
    }

    @Test
    fun classifiesRfc1918AndLoopbackRanges() {
        val validRfc1918 = listOf(
            "10.0.0.0",
            "10.255.255.255",
            "172.16.0.0",
            "172.31.255.255",
            "192.168.0.0",
            "192.168.255.255",
        )
        for (ip in validRfc1918) {
            assertTrue(PrivateIpv4.isRfc1918(ip), "Expected RFC 1918 for $ip")
        }

        val nonRfc1918 = listOf(
            "9.255.255.255",
            "11.0.0.1",
            "127.0.0.1",
            "169.254.1.1",
            "100.64.0.1",
            "172.15.255.255",
            "172.32.0.0",
            "192.167.1.1",
            "192.169.1.1",
            "224.0.0.1",
            "8.8.8.8",
            "10.0.0.01",
            "not-an-ip",
        )
        for (ip in nonRfc1918) {
            assertFalse(PrivateIpv4.isRfc1918(ip), "Expected non-RFC1918 for $ip")
        }

        assertFalse(PrivateIpv4.isRfc1918(byteArrayOf(10, 0, 0)))
        assertFalse(PrivateIpv4.isRfc1918(byteArrayOf(10, 0, 0, 1, 2)))

        assertTrue(PrivateIpv4.isLoopback(byteArrayOf(127, 0, 0, 1)))
        assertTrue(PrivateIpv4.isLoopback(byteArrayOf(127, 1, 2, 3)))
        assertFalse(PrivateIpv4.isLoopback(byteArrayOf(10, 0, 0, 1)))
        assertFalse(PrivateIpv4.isLoopback(byteArrayOf(127, 0, 0)))
    }
}
