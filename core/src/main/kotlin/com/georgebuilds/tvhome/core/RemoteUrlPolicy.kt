package com.georgebuilds.tvhome.core

import java.net.URI
import java.net.URISyntaxException

/**
 * The one URL policy for every request the TV makes on its own: LAN panels and Profile Sync sources.
 *
 * - `https://` may reach a public DNS name or a canonical IPv4 literal.
 * - `http://` may reach only a canonical RFC 1918 IPv4 literal, so plain traffic stays on the LAN.
 * - Credentials are never sent over `http://`.
 * - Userinfo and fragments are always rejected. A query is allowed only when the caller opts in.
 * - Loopback is rejected unless the caller passes the debug loopback flag (instrumentation only).
 */
object RemoteUrlPolicy {
    const val MAX_URL_LENGTH = 2048
    const val MAX_PANEL_SOURCE_LENGTH = 180
    private const val MAX_HOST_LENGTH = 253
    private val panelPath = Regex("(/[a-zA-Z0-9._~-]+)*/?")
    private val dnsLabel = Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?")
    private val allDigits = Regex("[0-9]+")

    /**
     * Validates a LAN panel `source`: `http` or `https` to a canonical RFC 1918 IPv4 literal with a plain
     * path and no userinfo, query or fragment. Returns [value] unchanged or throws, with the same
     * exceptions and messages the panel parser has always reported.
     */
    fun panelSource(value: String): String {
        require(value.length <= MAX_PANEL_SOURCE_LENGTH)
        val uri = URI(value)
        val host = requireNotNull(uri.host)
        require(host.split('.').all { PrivateIpv4.octet(it) != null })
        require(PrivateIpv4.isRfc1918(host)) { "Use a private IPv4 address." }
        require(uri.scheme in setOf("http", "https") && (uri.port == -1 || uri.port in 1..65535))
        val authority = if (uri.port == -1) host else "$host:${uri.port}"
        require(uri.rawAuthority == authority && uri.rawQuery == null && uri.rawFragment == null &&
            uri.rawPath.matches(panelPath) && uri.rawPath.split('/').none { it == "." || it == ".." }) {
            "Use a plain LAN endpoint without credentials, query or fragment."
        }
        return value
    }

    /**
     * Returns a short user-facing reason when [url] may not be fetched, or null when it may.
     *
     * @param allowQuery accept a `?query` (signed or static HTTP sources); it is redacted in every display string.
     * @param credentialed a token will be attached, so the URL must use `https://` (or debug loopback).
     * @param allowDebugLoopback accept `127.0.0.0/8` and `localhost`, mirroring the debug LAN bridge.
     */
    fun violation(
        url: String,
        allowQuery: Boolean = false,
        credentialed: Boolean = false,
        allowDebugLoopback: Boolean = false,
    ): String? {
        if (url.length > MAX_URL_LENGTH) return "Use a URL of at most $MAX_URL_LENGTH characters."
        val uri = try {
            URI(url)
        } catch (_: URISyntaxException) {
            return "Enter a valid URL."
        }
        val scheme = uri.scheme
        if (scheme != "https" && scheme != "http") return "Use an https:// URL."
        if (uri.rawUserInfo != null) return "Remove the user name or password from the URL."
        if (uri.rawFragment != null) return "Remove the #fragment from the URL."
        if (uri.rawQuery != null && !allowQuery) return "Remove the ?query from the URL."
        val host = uri.host ?: return "Enter a URL with a valid host."
        if (uri.port != -1 && uri.port !in 1..65535) return "Use a port from 1 to 65535."
        val authority = if (uri.port == -1) host else "$host:${uri.port}"
        if (uri.rawAuthority != authority) return "Enter a URL with a valid host."
        if (uri.rawPath.split('/').any { it == "." || it == ".." }) return "Remove . and .. from the URL path."
        val octets = PrivateIpv4.parseCanonical(host)
        if (isLoopback(host, octets)) {
            return if (allowDebugLoopback) null else "Loopback addresses are not allowed."
        }
        if (octets == null && !isDnsName(host)) return "Use a DNS name or an IPv4 address."
        if (scheme == "http") {
            if (octets == null || !PrivateIpv4.isRfc1918(octets)) {
                return "Use https://, or http:// only with a private LAN address."
            }
            if (credentialed) return "Tokens are sent only over https://."
            return null
        }
        if (octets != null && !isUsableUnicast(octets)) return "Use a reachable IPv4 address."
        return null
    }

    private fun isLoopback(host: String, octets: ByteArray?): Boolean {
        if (octets != null) return PrivateIpv4.isLoopback(octets)
        val lower = host.lowercase()
        return lower == "localhost" || lower.endsWith(".localhost")
    }

    /** A dotted name of LDH labels whose last label is not all digits, so `010.1.1.1` is not a DNS name. */
    private fun isDnsName(host: String): Boolean {
        if (host.length > MAX_HOST_LENGTH) return false
        val labels = host.split('.')
        if (labels.size < 2) return false
        if (allDigits.matches(labels.last())) return false
        return labels.all { dnsLabel.matches(it) }
    }

    /** Rejects 0.0.0.0/8, link-local 169.254.0.0/16 and multicast or reserved 224.0.0.0 and above. */
    private fun isUsableUnicast(octets: ByteArray): Boolean {
        val first = octets[0].toInt() and 0xFF
        val second = octets[1].toInt() and 0xFF
        return first != 0 && first < 224 && !(first == 169 && second == 254)
    }
}
