package com.georgebuilds.tvhome.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LanAddressSelectorTest {
    private fun iface(
        name: String,
        addresses: List<String>,
        isUp: Boolean = true,
        isLoopback: Boolean = false,
        isVirtual: Boolean = false,
        isPointToPoint: Boolean = false,
    ) = NetworkInterfaceCandidate(
        name = name,
        isUp = isUp,
        isLoopback = isLoopback,
        isVirtual = isVirtual,
        isPointToPoint = isPointToPoint,
        ipv4Addresses = addresses,
    )

    @Test
    fun ranksEthernetBeforeWifiBeforeOtherAndDeduplicates() {
        val candidates = listOf(
            iface("usb0", listOf("172.16.5.2")),
            iface("wlan0", listOf("192.168.1.42", "192.168.1.10")),
            iface("wl0", listOf("192.168.1.42")),
            iface("en0", listOf("10.0.10.25")),
            iface("eth0", listOf("10.0.10.24")),
            iface("eth1", listOf("10.0.10.24")),
        )
        val selected = LanAddressSelector.selectAll(candidates)
        assertEquals(
            listOf(
                SelectedLanAddress("en0", LanInterfaceKind.ETHERNET, "10.0.10.25"),
                SelectedLanAddress("eth0", LanInterfaceKind.ETHERNET, "10.0.10.24"),
                SelectedLanAddress("wl0", LanInterfaceKind.WIFI, "192.168.1.42"),
                SelectedLanAddress("wlan0", LanInterfaceKind.WIFI, "192.168.1.10"),
                SelectedLanAddress("usb0", LanInterfaceKind.OTHER, "172.16.5.2"),
            ),
            selected,
        )
        assertEquals("Ethernet", LanInterfaceKind.ETHERNET.label)
        assertEquals("Wi-Fi", LanInterfaceKind.WIFI.label)
        assertEquals("Local network", LanInterfaceKind.OTHER.label)
    }

    @Test
    fun filtersDownVirtualLoopbackP2pExcludedPrefixesAndNonPrivateIps() {
        val candidates = listOf(
            iface("eth0", listOf("10.0.0.1"), isUp = false),
            iface("eth1", listOf("10.0.0.2"), isLoopback = true),
            iface("eth2", listOf("10.0.0.3"), isVirtual = true),
            iface("eth3", listOf("10.0.0.4"), isPointToPoint = true),
            iface("tun0", listOf("10.8.0.2")),
            iface("tap0", listOf("10.8.0.3")),
            iface("ppp0", listOf("10.8.0.4")),
            iface("wg0", listOf("10.8.0.5")),
            iface("rmnet0", listOf("10.8.0.6")),
            iface("ccmni0", listOf("10.8.0.7")),
            iface("pdp0", listOf("10.8.0.8")),
            iface("clat4", listOf("192.0.0.4")),
            iface("v4-rmnet0", listOf("10.8.0.9")),
            iface("lo", listOf("127.0.0.1")),
            iface("docker0", listOf("172.17.0.1")),
            iface("virbr0", listOf("192.168.122.1")),
            iface("br-1234", listOf("172.18.0.1")),
            iface("p2p-wlan0-0", listOf("192.168.49.1")),
            iface("WLAN0", listOf("8.8.8.8", "169.254.10.2", "100.64.1.1", "127.0.0.1")),
        )
        assertTrue(LanAddressSelector.selectAll(candidates).isEmpty())
    }
}
