package com.georgebuilds.tvhome.pilot

import com.georgebuilds.tvhome.core.PrivateIpv4
import com.georgebuilds.tvhome.core.profilesync.HttpCall
import com.georgebuilds.tvhome.core.profilesync.HttpReply
import com.georgebuilds.tvhome.core.profilesync.SyncError
import com.georgebuilds.tvhome.core.profilesync.SyncHttp
import com.georgebuilds.tvhome.core.profilesync.SyncTransportFailure
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.io.InterruptedIOException
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Dedicated OkHttp transport for Profile Sync pulls.
 *
 * Never follows redirects, never retries connection failures, never caches to disk, never logs,
 * routes RFC 1918 targets directly with [Proxy.NO_PROXY] while respecting the system proxy for
 * public HTTPS hosts, enforces the 512 KiB body cap after transparent gzip decompression, and
 * ignores non-200 response bodies so raw server errors cannot leak secrets or headers.
 */
internal class OkHttpSyncTransport internal constructor(
    private val client: OkHttpClient,
    private val maxBytes: Int = SyncHttp.MAX_BYTES,
) {
    constructor() : this(defaultClient, SyncHttp.MAX_BYTES)
    constructor(maxBytes: Int) : this(defaultClient, maxBytes)

    internal class CancellationHandle {
        private val lock = Any()
        @Volatile private var cancelled = false
        private var activeCall: Call? = null

        val isCancelled: Boolean get() = cancelled

        internal fun attach(call: Call): Boolean = synchronized(lock) {
            if (cancelled) {
                call.cancel()
                false
            } else {
                activeCall = call
                true
            }
        }

        internal fun detach(call: Call) = synchronized(lock) {
            if (activeCall === call) activeCall = null
        }

        fun cancel() {
            val call = synchronized(lock) {
                cancelled = true
                activeCall.also { activeCall = null }
            }
            call?.cancel()
        }
    }

    private val inFlight = mutableSetOf<Call>()

    fun asTransport(cancellation: CancellationHandle? = null): (HttpCall) -> HttpReply = { call ->
        execute(call, cancellation)
    }

    fun execute(call: HttpCall, cancellation: CancellationHandle? = null): HttpReply {
        val request = try {
            buildRequest(call)
        } catch (_: IllegalArgumentException) {
            throw SyncTransportFailure(SyncError.Invalid("Invalid request."))
        }
        val okCall = client.newCall(request)
        if (cancellation != null && !cancellation.attach(okCall)) {
            throw SyncTransportFailure(SyncError.Offline)
        }
        synchronized(inFlight) { inFlight.add(okCall) }
        return try {
            okCall.execute().use { response ->
                val headers = linkedMapOf<String, String>()
                val rawHeaders = response.headers
                for (i in 0 until rawHeaders.size) {
                    headers.putIfAbsent(rawHeaders.name(i).lowercase(Locale.US), rawHeaders.value(i))
                }
                if (call.method.equals("HEAD", ignoreCase = true) || response.code != 200) {
                    HttpReply(response.code, headers, null)
                } else {
                    val body = response.body
                    if (body.contentLength() > maxBytes.toLong()) {
                        throw SyncTransportFailure(SyncError.TooLarge)
                    }
                    val source = body.source()
                    if (source.request(maxBytes + 1L)) {
                        throw SyncTransportFailure(SyncError.TooLarge)
                    }
                    val bytes = source.readByteArray()
                    if (bytes.size > maxBytes) {
                        throw SyncTransportFailure(SyncError.TooLarge)
                    }
                    HttpReply(response.code, headers, bytes)
                }
            }
        } catch (failure: SyncTransportFailure) {
            throw failure
        } catch (_: InterruptedIOException) {
            val error = if (cancellation?.isCancelled == true) SyncError.Offline else SyncError.Timeout
            throw SyncTransportFailure(error)
        } catch (_: IOException) {
            throw SyncTransportFailure(SyncError.Offline)
        } finally {
            cancellation?.detach(okCall)
            synchronized(inFlight) { inFlight.remove(okCall) }
        }
    }

    fun cancelAll() {
        val calls = synchronized(inFlight) { inFlight.toList() }
        calls.forEach(Call::cancel)
    }

    private fun buildRequest(call: HttpCall): Request {
        val builder = Request.Builder().url(call.url)
        when (call.method.uppercase(Locale.US)) {
            "GET" -> builder.get()
            "HEAD" -> builder.head()
            else -> builder.method(call.method, null)
        }
        for ((name, value) in call.headers) {
            builder.header(name, value)
        }
        return builder.build()
    }

    internal class SyncProxySelector(
        private val systemSelector: () -> ProxySelector? = ProxySelector::getDefault,
    ) : ProxySelector() {
        override fun select(uri: URI?): List<Proxy> {
            val host = uri?.host
            if (host != null && isDirectHost(host)) {
                return listOf(Proxy.NO_PROXY)
            }
            return runCatching { systemSelector()?.select(uri) }
                .getOrNull()
                ?.takeIf { it.isNotEmpty() }
                ?: listOf(Proxy.NO_PROXY)
        }

        override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) {
            val host = uri?.host
            if (host != null && isDirectHost(host)) return
            runCatching { systemSelector()?.connectFailed(uri, sa, ioe) }
        }

        internal companion object {
            fun isDirectHost(host: String): Boolean {
                val lower = host.lowercase(Locale.US)
                if (lower == "localhost" || lower.endsWith(".localhost") || lower == "::1" || lower == "[::1]") {
                    return true
                }
                val octets = PrivateIpv4.parseCanonical(host) ?: return false
                return PrivateIpv4.isRfc1918(octets) || PrivateIpv4.isLoopback(octets)
            }
        }
    }

    internal companion object {
        const val CONNECT_TIMEOUT_SECONDS = 5L
        const val READ_TIMEOUT_SECONDS = 10L
        const val CALL_TIMEOUT_SECONDS = 15L

        internal fun baseClientBuilder(
            systemSelector: () -> ProxySelector? = ProxySelector::getDefault,
        ): OkHttpClient.Builder = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS))
            .proxySelector(SyncProxySelector(systemSelector))

        private val defaultClient by lazy { baseClientBuilder().build() }
    }
}
