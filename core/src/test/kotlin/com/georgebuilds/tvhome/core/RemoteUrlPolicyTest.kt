package com.georgebuilds.tvhome.core

import java.net.URISyntaxException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class RemoteUrlPolicyTest {
    private fun panelError(value: String): Throwable =
        runCatching { RemoteUrlPolicy.panelSource(value) }.exceptionOrNull() ?: error("Accepted $value")

    @Test
    fun panelSourceAcceptsPlainPrivateEndpointsUnchanged() {
        for (url in listOf(
            "http://10.0.2.2/a",
            "https://172.31.255.1:8443/a/b",
            "http://192.168.2.1/",
            "http://192.168.0.201:8789",
            "http://10.0.0.1/a.b/c_d/~e-f/",
        )) {
            assertEquals(url, RemoteUrlPolicy.panelSource(url))
        }
    }

    @Test
    fun panelSourceKeepsTheExistingRejectionsAndMessages() {
        val plain = "Use a plain LAN endpoint without credentials, query or fragment."
        val private = "Use a private IPv4 address."
        val failed = "Failed requirement."
        val cases = mapOf(
            "http://10.0.0.1/" + "a".repeat(170) to failed,
            "http://example.com/x" to failed,
            "http://10.0.0.01/x" to failed,
            "http://[::1]/x" to failed,
            "http://8.8.8.8/test" to private,
            "http://127.0.0.1/test" to private,
            "http://169.254.1.1/test" to private,
            "http://172.32.1.1/test" to private,
            "ftp://10.0.0.1/x" to failed,
            "http://10.0.2.2:65536/test" to failed,
            "http://10.0.2.2:0/test" to failed,
            "http://user@10.0.2.2/test" to plain,
            "http://10.0.2.2/?secret=hidden" to plain,
            "http://10.0.2.2/#token" to plain,
            "http://10.0.2.2/%2f" to plain,
            "http://10.0.2.2/../admin" to plain,
            "http://10.0.2.2/a/./b" to plain,
        )
        for ((url, message) in cases) {
            val error = panelError(url)
            assertEquals(IllegalArgumentException::class, error::class, url)
            assertEquals(message, error.message, url)
        }
        for (url in listOf("http://server_name/x", "http://10.0.2/x", "http://10.0.0.1.5/x", "http://300.1.1.1/x")) {
            assertEquals("Required value was null.", panelError(url).message, url)
        }
        assertFailsWith<URISyntaxException> { RemoteUrlPolicy.panelSource("http://10.0.0.1/a b") }
    }

    @Test
    fun violationAllowsHttpsPublicHostsAndHttpPrivateLiterals() {
        for (url in listOf(
            "https://api.github.com/repos/o/r/contents/a.json?ref=main",
            "https://example.com",
            "https://Example.COM:8443/tv.json",
            "https://8.8.8.8/tv.json",
            "https://192.168.0.10/tv.json",
            "http://192.168.0.201:8789/office.json",
            "http://10.1.2.3/",
        )) {
            assertNull(RemoteUrlPolicy.violation(url, allowQuery = true), url)
        }
        assertNull(RemoteUrlPolicy.violation("https://cdn.example.com/a.json", credentialed = true))
    }

    @Test
    fun violationExplainsEveryRejection() {
        fun reason(url: String, allowQuery: Boolean = false, credentialed: Boolean = false) =
            RemoteUrlPolicy.violation(url, allowQuery, credentialed)
        assertEquals("Use a URL of at most 2048 characters.", reason("https://example.com/" + "a".repeat(2048)))
        assertEquals("Enter a valid URL.", reason("https://example.com/a b"))
        assertEquals("Use an https:// URL.", reason("ftp://example.com/a"))
        assertEquals("Use an https:// URL.", reason("HTTPS://example.com/a"))
        assertEquals("Use an https:// URL.", reason("/relative.json"))
        assertEquals("Remove the user name or password from the URL.", reason("https://u:p@example.com/a"))
        assertEquals("Remove the #fragment from the URL.", reason("https://example.com/a#k"))
        assertEquals("Remove the ?query from the URL.", reason("https://example.com/a?sig=1"))
        assertEquals("Enter a URL with a valid host.", reason("https://under_score.example/a"))
        assertEquals("Enter a URL with a valid host.", reason("http:opaque"))
        assertEquals("Use a port from 1 to 65535.", reason("https://example.com:0/a"))
        assertEquals("Use a port from 1 to 65535.", reason("https://example.com:70000/a"))
        assertEquals("Enter a URL with a valid host.", reason("https://example.com:/a"))
        assertEquals("Remove . and .. from the URL path.", reason("https://example.com/a/../b"))
        assertEquals("Remove . and .. from the URL path.", reason("https://example.com/./b"))
        assertEquals("Loopback addresses are not allowed.", reason("http://127.0.0.1:8080/a"))
        assertEquals("Loopback addresses are not allowed.", reason("https://localhost/a"))
        assertEquals("Loopback addresses are not allowed.", reason("https://tv.LOCALHOST/a"))
        assertEquals("Use a DNS name or an IPv4 address.", reason("https://[::1]/a"))
        assertEquals("Use a DNS name or an IPv4 address.", reason("https://intranet/a"))
        assertEquals("Enter a URL with a valid host.", reason("https://1.2.3/a"))
        assertEquals("Use a DNS name or an IPv4 address.", reason("https://example.com./a"))
        assertEquals("Use a DNS name or an IPv4 address.", reason("https://" + "a".repeat(64) + ".com/a"))
        assertEquals("Use a DNS name or an IPv4 address.", reason("https://010.1.1.1/a"))
        assertEquals("Enter a URL with a valid host.", reason("https://-bad.example.com/a"))
        assertEquals("Use a DNS name or an IPv4 address.", reason("https://" + "a".repeat(62) + "." + "b".repeat(62) + "." + "c".repeat(62) + "." + "d".repeat(62) + ".com/a"))
        assertEquals("Use https://, or http:// only with a private LAN address.", reason("http://example.com/a"))
        assertEquals("Use https://, or http:// only with a private LAN address.", reason("http://8.8.8.8/a"))
        assertEquals("Tokens are sent only over https://.", reason("http://192.168.0.2/a", credentialed = true))
        assertEquals("Use a reachable IPv4 address.", reason("https://0.1.2.3/a"))
        assertEquals("Use a reachable IPv4 address.", reason("https://169.254.0.1/a"))
        assertEquals("Use a reachable IPv4 address.", reason("https://224.0.0.1/a"))
        assertNull(reason("https://169.1.0.1/a"))
        assertNull(reason("https://1.254.0.1/a"))
    }

    @Test
    fun debugLoopbackIsOptInAndCarriesCredentials() {
        for (url in listOf("http://127.0.0.1:8080/a.json", "https://localhost/a.json")) {
            assertNull(RemoteUrlPolicy.violation(url, credentialed = true, allowDebugLoopback = true))
        }
    }
}
