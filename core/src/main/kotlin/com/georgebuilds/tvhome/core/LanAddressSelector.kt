package com.georgebuilds.tvhome.core

import java.util.Locale

enum class LanInterfaceKind(val label: String, val rank: Int) {
    ETHERNET("Ethernet", 0),
    WIFI("Wi-Fi", 1),
    OTHER("Local network", 2),
}

data class NetworkInterfaceCandidate(
    val name: String,
    val isUp: Boolean,
    val isLoopback: Boolean,
    val isVirtual: Boolean,
    val isPointToPoint: Boolean,
    val ipv4Addresses: List<String>,
)

data class SelectedLanAddress(
    val interfaceName: String,
    val kind: LanInterfaceKind,
    val ipv4: String,
)

object LanAddressSelector {
    private val EXCLUDED_PREFIXES = listOf(
        "tun",
        "tap",
        "ppp",
        "wg",
        "rmnet",
        "ccmni",
        "pdp",
        "clat",
        "v4-",
        "lo",
        "docker",
        "virbr",
        "br-",
        "p2p-",
    )

    fun selectAll(candidates: List<NetworkInterfaceCandidate>): List<SelectedLanAddress> {
        val matches = mutableListOf<SelectedLanAddress>()
        for (candidate in candidates) {
            if (!candidate.isUp || candidate.isLoopback || candidate.isVirtual || candidate.isPointToPoint) {
                continue
            }
            val lower = candidate.name.lowercase(Locale.US)
            if (EXCLUDED_PREFIXES.any { lower.startsWith(it) }) continue
            val kind = classify(lower)
            for (address in candidate.ipv4Addresses) {
                if (PrivateIpv4.isRfc1918(address)) {
                    matches += SelectedLanAddress(candidate.name, kind, address)
                }
            }
        }
        matches.sortWith(compareBy<SelectedLanAddress>({ it.kind.rank }, { it.interfaceName }, { it.ipv4 }))
        val seen = hashSetOf<String>()
        return matches.filter { seen.add(it.ipv4) }
    }

    private fun classify(lowerName: String): LanInterfaceKind = when {
        lowerName.startsWith("eth") || lowerName.startsWith("en") -> LanInterfaceKind.ETHERNET
        lowerName.startsWith("wlan") || lowerName.startsWith("wl") -> LanInterfaceKind.WIFI
        else -> LanInterfaceKind.OTHER
    }
}
