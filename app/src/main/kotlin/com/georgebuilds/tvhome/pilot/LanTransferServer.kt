package com.georgebuilds.tvhome.pilot

import com.georgebuilds.tvhome.core.BodyReadResult
import com.georgebuilds.tvhome.core.EditorModel
import com.georgebuilds.tvhome.core.HeadParseResult
import com.georgebuilds.tvhome.core.HomeAppearance
import com.georgebuilds.tvhome.core.HomeColorMode
import com.georgebuilds.tvhome.core.LanAddressSelector
import com.georgebuilds.tvhome.core.LanCredentials
import com.georgebuilds.tvhome.core.LanTransferHtml
import com.georgebuilds.tvhome.core.LanTransferHttp
import com.georgebuilds.tvhome.core.LanTransferSession
import com.georgebuilds.tvhome.core.NetworkInterfaceCandidate
import com.georgebuilds.tvhome.core.PrivateIpv4
import com.georgebuilds.tvhome.core.ProfileImport
import com.georgebuilds.tvhome.core.ProfileSyncPostAction
import com.georgebuilds.tvhome.core.RouteAction
import com.georgebuilds.tvhome.core.SelectedLanAddress
import com.georgebuilds.tvhome.core.TransferPhase
import com.georgebuilds.tvhome.core.ValidationErrorResult
import com.georgebuilds.tvhome.core.WebThemeTokens
import com.georgebuilds.tvhome.core.profilesync.SyncSeal
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal object LanInterfaces {
    fun discover(): List<SelectedLanAddress> {
        val interfaces = try {
            NetworkInterface.getNetworkInterfaces()?.let { Collections.list(it) }.orEmpty()
        } catch (_: SocketException) {
            return emptyList()
        }
        val candidates = mutableListOf<NetworkInterfaceCandidate>()
        for (iface in interfaces) {
            val candidate = try {
                val ipv4s = Collections.list(iface.inetAddresses)
                    .filterIsInstance<Inet4Address>()
                    .mapNotNull { it.hostAddress }
                NetworkInterfaceCandidate(
                    name = iface.name.orEmpty(),
                    isUp = iface.isUp,
                    isLoopback = iface.isLoopback,
                    isVirtual = iface.isVirtual,
                    isPointToPoint = iface.isPointToPoint,
                    ipv4Addresses = ipv4s,
                )
            } catch (_: SocketException) {
                null
            }
            if (candidate != null) candidates += candidate
        }
        return LanAddressSelector.selectAll(candidates)
    }
}

internal fun HomePalette.toWebThemeTokens(appearance: HomeAppearance): WebThemeTokens = WebThemeTokens(
    isDark = appearance.colorMode == HomeColorMode.DARK,
    bg = colorHex(background),
    surface = colorHex(surface),
    art = colorHex(art),
    border = colorHex(border),
    text = colorHex(text),
    secondary = colorHex(secondaryText),
    ring = colorHex(ring),
    focusFill = colorHex(focusFill),
    accentDeep = colorHex(accentDeep),
    accentText = colorHex(accentText),
    success = colorHex(success),
    danger = colorHex(danger),
    warning = colorHex(warning),
)

private fun colorHex(argb: Int): String = String.format(Locale.US, "#%06X", argb and 0xFFFFFF)

internal class LanTransferServer(
    bindAddress: InetAddress,
    credentials: LanCredentials,
    private val webTokens: WebThemeTokens,
    enableDebugLoopbackBridge: Boolean,
    private val exportProfile: () -> ByteArray,
    private val parseProfile: (ByteArray) -> ProfileImport,
    private val editorModel: () -> EditorModel,
    private val listener: Listener,
    ttlMs: Long = LanTransferSession.DEFAULT_TTL_MS,
    private val nowMs: () -> Long = System::currentTimeMillis,
    sealKey: ByteArray = SyncSeal.newKey(),
    private val initialTab: String? = null,
    private val profileSyncHandler: ProfileSyncLanHandler? = null,
    private val uploadThumbnail: ((ByteArray) -> String)? = null,
    private val readThumbnail: ((String) -> ByteArray?)? = null,
) : Closeable {

    interface Listener {
        fun onDownloaded(count: Int)
        /** Another phone loaded the editor; [count] is how many have. */
        fun onEditorsChanged(count: Int)
        fun onValidationError(reason: String)
        /** [fromEditor] is true when the phone editor's **Review & send** posted it, not a file or `curl`. */
        fun onProfileReceived(imported: ProfileImport, fromEditor: Boolean)
        fun onProfileSyncReceived(pending: PendingProfileSyncSave) {
            pending.wipe()
        }
        fun onLocked()
        fun onStopped()
    }

    private val sessionSealKey: ByteArray = sealKey.copyOf()

    private val primaryIsLoopback: Boolean
    private val primarySocket: ServerSocket
    private val debugLoopbackSocket: ServerSocket?
    val session: LanTransferSession

    private val workers = ThreadPoolExecutor(
        WORKER_THREADS,
        WORKER_THREADS,
        0L,
        TimeUnit.MILLISECONDS,
        ArrayBlockingQueue(QUEUE_CAPACITY),
    ) { runnable ->
        Thread(runnable, "mirror-lan-worker").apply { isDaemon = true }
    }

    private val activeClients = mutableSetOf<Socket>()
    private val acceptThreads = mutableListOf<Thread>()

    @Volatile
    private var closed = false

    @Volatile
    private var stoppedNotified = false

    init {
        val ipv4 = bindAddress as? Inet4Address
            ?: throw IllegalArgumentException("LAN transfer requires an IPv4 address.")
        val isLoopback = PrivateIpv4.isLoopback(ipv4.address)
        require(PrivateIpv4.isRfc1918(ipv4.address) || (enableDebugLoopbackBridge && isLoopback)) {
            "LAN transfer requires a private IPv4 interface."
        }
        primaryIsLoopback = isLoopback

        val (mainSock, bridgeSock) = bindSockets(ipv4, isLoopback, enableDebugLoopbackBridge)
        primarySocket = mainSock
        debugLoopbackSocket = bridgeSock

        val bindIp = ipv4.hostAddress ?: throw IOException("Missing IPv4 address.")
        val startedAtMs = nowMs()
        session = LanTransferSession(
            credentials = credentials,
            bindIp = bindIp,
            port = primarySocket.localPort,
            expiresAtMs = startedAtMs + ttlMs,
            hardCapAtMs = startedAtMs + LanTransferSession.HARD_CAP_MS,
        )
    }

    val port: Int get() = session.port
    val localAddressUrl: String get() = "http://${session.bindIp}:${session.port}"
    val qrUrl: String get() = "$localAddressUrl/t/${session.credentials.token}#${SyncSeal.fragment(sessionSealKey, initialTab)}"

    fun start() {
        startAcceptLoop(primarySocket, fromLoopback = primaryIsLoopback, name = "mirror-lan-accept")
        debugLoopbackSocket?.let { loopback ->
            startAcceptLoop(loopback, fromLoopback = true, name = "mirror-lan-accept-debug")
        }
    }

    private fun startAcceptLoop(serverSocket: ServerSocket, fromLoopback: Boolean, name: String) {
        val thread = Thread({
            while (!closed && !serverSocket.isClosed) {
                val client = try {
                    serverSocket.accept()
                } catch (_: SocketTimeoutException) {
                    if (session.checkExpiry(nowMs())) {
                        shutdownAfterTerminal(notifyLocked = false)
                        break
                    }
                    continue
                } catch (_: IOException) {
                    break
                }
                if (closed) {
                    closeQuietly(client)
                    break
                }
                try {
                    workers.execute { handleClient(client, fromLoopback) }
                } catch (_: RejectedExecutionException) {
                    closeQuietly(client)
                }
            }
        }, name).apply { isDaemon = true }
        synchronized(acceptThreads) { acceptThreads += thread }
        thread.start()
    }

    private fun handleClient(socket: Socket, fromLoopback: Boolean) {
        synchronized(activeClients) {
            if (closed) {
                closeQuietly(socket)
                return
            }
            activeClients += socket
        }
        try {
            val peer = socket.inetAddress as? Inet4Address
            val peerAllowed = peer != null && if (fromLoopback) {
                PrivateIpv4.isLoopback(peer.address)
            } else {
                PrivateIpv4.isRfc1918(peer.address)
            }
            if (!peerAllowed) return

            socket.soTimeout = SOCKET_IO_TIMEOUT_MS
            val deadlineNanos = System.nanoTime() + REQUEST_DEADLINE_NANOS
            val input = DeadlineInputStream(socket.getInputStream(), socket, deadlineNanos)
            val output = socket.getOutputStream()

            val head = when (val parsed = LanTransferHttp.readRequestHead(input)) {
                is HeadParseResult.Error -> {
                    writeResponse(socket, output, parsed.response)
                    return
                }
                is HeadParseResult.Ok -> parsed.head
            }

            val primaryHost = "${session.bindIp}:${session.port}"
            val loopbackHost = "127.0.0.1:${session.port}"
            val allowedHost = if (fromLoopback && head.headers["host"] == loopbackHost) {
                loopbackHost
            } else {
                primaryHost
            }

            when (val action = LanTransferHttp.evaluateHead(head, allowedHost, session, webTokens, nowMs())) {
                is RouteAction.Respond -> {
                    if (action.shouldCloseServer) {
                        closeServerSockets()
                        try {
                            writeResponse(socket, output, action.response)
                        } finally {
                            val locked = session.phase() == TransferPhase.LOCKED
                            shutdownAfterTerminal(notifyLocked = locked)
                        }
                    } else {
                        writeResponse(socket, output, action.response)
                    }
                }
                RouteAction.SendEditorModel -> sendEditorModel(socket, output, peer.hostAddress.orEmpty())
                RouteAction.SendProfileSyncState -> sendProfileSyncState(socket, output)
                RouteAction.ExportProfile -> {
                    // Export reads storage and installed apps, so a failure there must not end the worker thread.
                    val bytes = runCatching(exportProfile).getOrElse {
                        writeResponse(socket, output, LanTransferHttp.jsonError(500, "Internal Server Error", "Could not read Home."))
                        return
                    }
                    if (!session.recordDownload(nowMs())) {
                        writeResponse(socket, output, LanTransferHttp.unavailableResponse(session.phase()))
                        return
                    }
                    listener.onDownloaded(session.downloadedCount())
                    writeResponse(socket, output, LanTransferHttp.profileDownloadResponse(bytes))
                }
                is RouteAction.ReadUnlockBody -> {
                    if (action.expectContinue) {
                        output.write(LanTransferHttp.CONTINUE_100_BYTES)
                        output.flush()
                    }
                    when (val body = LanTransferHttp.readBody(input, action.framing, action.contentLength, LanTransferHttp.MAX_UNLOCK_BODY_BYTES)) {
                        is BodyReadResult.Error -> writeResponse(socket, output, body.response)
                        is BodyReadResult.Ok -> {
                            val result = LanTransferHttp.handleUnlockBody(body.bytes, allowedHost, session, webTokens, nowMs())
                            if (result.shouldCloseServer) {
                                closeServerSockets()
                                try {
                                    writeResponse(socket, output, result.response)
                                } finally {
                                    shutdownAfterTerminal(notifyLocked = session.phase() == TransferPhase.LOCKED)
                                }
                            } else {
                                writeResponse(socket, output, result.response)
                            }
                        }
                    }
                }
                is RouteAction.ReadProfileBody -> {
                    if (action.expectContinue) {
                        output.write(LanTransferHttp.CONTINUE_100_BYTES)
                        output.flush()
                    }
                    when (val body = LanTransferHttp.readBody(input, action.framing, action.contentLength, LanTransferHttp.MAX_PROFILE_BODY_BYTES)) {
                        is BodyReadResult.Error -> writeResponse(socket, output, body.response)
                        is BodyReadResult.Ok -> handleProfileUpload(socket, output, body.bytes, action.fromEditor)
                    }
                }
                is RouteAction.ReadProfileSyncBody -> {
                    if (action.expectContinue) {
                        output.write(LanTransferHttp.CONTINUE_100_BYTES)
                        output.flush()
                    }
                    when (
                        val body = LanTransferHttp.readBody(
                            input,
                            action.framing,
                            action.contentLength,
                            LanTransferHttp.MAX_PROFILE_SYNC_BODY_BYTES,
                        )
                    ) {
                        is BodyReadResult.Error -> writeResponse(socket, output, body.response)
                        is BodyReadResult.Ok -> handleProfileSyncPost(socket, output, action.action, body.bytes)
                    }
                }
                is RouteAction.ReadThumbnailBody -> {
                    if (action.expectContinue) {
                        output.write(LanTransferHttp.CONTINUE_100_BYTES)
                        output.flush()
                    }
                    when (
                        val body = LanTransferHttp.readBody(
                            input,
                            action.framing,
                            action.contentLength,
                            LanTransferHttp.MAX_THUMBNAIL_BODY_BYTES,
                        )
                    ) {
                        is BodyReadResult.Error -> writeResponse(socket, output, body.response)
                        is BodyReadResult.Ok -> handleThumbnailUpload(socket, output, body.bytes)
                    }
                }
                is RouteAction.SendThumbnail -> sendThumbnail(socket, output, action.id)
            }
        } catch (_: IOException) {
            // Peer closed early or timed out.
        } finally {
            synchronized(activeClients) { activeClients.remove(socket) }
            closeQuietly(socket)
        }
    }

    private fun handleThumbnailUpload(socket: Socket, output: java.io.OutputStream, body: ByteArray) {
        val uploader = uploadThumbnail ?: run {
            writeResponse(socket, output, LanTransferHttp.jsonError(404, "Not Found", "Thumbnail upload unavailable."))
            return
        }
        try {
            val id = uploader(body)
            val json = "{\"ok\":true,\"id\":\"$id\",\"source\":\"local:$id\"}"
            writeResponse(socket, output, LanTransferHttp.jsonResponse(json))
        } catch (error: IllegalArgumentException) {
            val reason = LanTransferHtml.sanitizeError(error.message)
            writeResponse(socket, output, LanTransferHttp.jsonError(400, "Bad Request", reason))
        } catch (_: Exception) {
            writeResponse(socket, output, LanTransferHttp.jsonError(500, "Internal Server Error", "Could not save thumbnail."))
        }
    }

    private fun sendThumbnail(socket: Socket, output: java.io.OutputStream, id: String) {
        val reader = readThumbnail
        val bytes = if (reader != null) runCatching { reader(id) }.getOrNull() else null
        if (bytes == null) {
            writeResponse(socket, output, LanTransferHttp.jsonError(404, "Not Found", "Thumbnail not found."))
        } else {
            writeResponse(socket, output, LanTransferHttp.thumbnailResponse(bytes))
        }
    }

    private fun sendEditorModel(socket: Socket, output: java.io.OutputStream, peer: String) {
        // The model reads the installed apps, so a failure there must not end the worker thread.
        val model = runCatching(editorModel).getOrElse {
            writeResponse(socket, output, LanTransferHttp.jsonError(500, "Internal Server Error", "Could not read Home."))
            return
        }
        val load = LanTransferHttp.editorModelResponse(model, peer, session, nowMs())
        if (load.devicesChanged) listener.onEditorsChanged(session.editorCount())
        writeResponse(socket, output, load.response)
    }

    private fun sendProfileSyncState(socket: Socket, output: java.io.OutputStream) {
        val handler = profileSyncHandler ?: run {
            writeResponse(socket, output, LanTransferHttp.jsonError(404, "Not Found", "Profile Sync unavailable."))
            return
        }
        val json = runCatching(handler::buildStateJson).getOrElse {
            writeResponse(socket, output, LanTransferHttp.jsonError(500, "Internal Server Error", "Could not read Profile Sync settings."))
            return
        }
        writeResponse(socket, output, LanTransferHttp.jsonResponse(json))
    }

    private fun handleProfileSyncPost(
        socket: Socket,
        output: java.io.OutputStream,
        action: ProfileSyncPostAction,
        body: ByteArray,
    ) {
        val handler = profileSyncHandler ?: run {
            writeResponse(socket, output, LanTransferHttp.jsonError(404, "Not Found", "Profile Sync unavailable."))
            return
        }
        when (action) {
            ProfileSyncPostAction.TEST -> {
                val keyCopy = sessionSealKey.copyOf()
                try {
                    val json = handler.handleTest(body, keyCopy)
                    writeResponse(socket, output, LanTransferHttp.jsonResponse(json))
                } catch (error: IllegalArgumentException) {
                    recordProfileSyncValidationError(socket, output, error.message)
                } catch (_: Exception) {
                    writeResponse(socket, output, LanTransferHttp.jsonError(500, "Internal Server Error", "Could not test sync source."))
                } finally {
                    keyCopy.fill(0)
                }
            }
            ProfileSyncPostAction.NOW -> {
                try {
                    val json = handler.handleSyncNow(body)
                    writeResponse(socket, output, LanTransferHttp.jsonResponse(json))
                } catch (error: IllegalArgumentException) {
                    recordProfileSyncValidationError(socket, output, error.message)
                } catch (_: Exception) {
                    writeResponse(socket, output, LanTransferHttp.jsonError(500, "Internal Server Error", "Could not check sync source."))
                }
            }
            ProfileSyncPostAction.DISCONNECT -> {
                try {
                    val json = handler.handleDisconnect(body)
                    writeResponse(socket, output, LanTransferHttp.jsonResponse(json))
                } catch (error: IllegalArgumentException) {
                    recordProfileSyncValidationError(socket, output, error.message)
                } catch (_: Exception) {
                    writeResponse(socket, output, LanTransferHttp.jsonError(500, "Internal Server Error", "Could not disconnect Profile Sync."))
                }
            }
            ProfileSyncPostAction.SAVE -> {
                val keyCopy = sessionSealKey.copyOf()
                val pending = try {
                    handler.parseSave(body, keyCopy)
                } catch (error: IllegalArgumentException) {
                    recordProfileSyncValidationError(socket, output, error.message)
                    return
                } catch (_: Exception) {
                    writeResponse(socket, output, LanTransferHttp.jsonError(500, "Internal Server Error", "Could not read sync settings."))
                    return
                } finally {
                    keyCopy.fill(0)
                }

                if (!session.tryClaimHandoff(nowMs())) {
                    pending.wipe()
                    writeResponse(socket, output, LanTransferHttp.unavailableResponse(session.phase()))
                    return
                }

                closeServerSockets()
                try {
                    writeResponse(socket, output, LanTransferHttp.jsonOk("Sent to TV for approval."))
                } finally {
                    closed = true
                    workers.shutdown()
                    listener.onProfileSyncReceived(pending)
                }
            }
        }
    }

    private fun recordProfileSyncValidationError(
        socket: Socket,
        output: java.io.OutputStream,
        rawMessage: String?,
    ) {
        val reason = LanTransferHtml.sanitizeError(rawMessage)
        when (session.recordValidationError(nowMs())) {
            ValidationErrorResult.KEEP_OPEN -> {
                listener.onValidationError(reason)
                writeResponse(socket, output, LanTransferHttp.jsonError(400, "Bad Request", reason))
            }
            ValidationErrorResult.CLOSED_BY_LIMIT -> {
                closeServerSockets()
                listener.onValidationError(reason)
                try {
                    writeResponse(socket, output, LanTransferHttp.jsonError(400, "Bad Request", reason))
                } finally {
                    shutdownAfterTerminal(notifyLocked = false)
                }
            }
            ValidationErrorResult.EXPIRED -> {
                closeServerSockets()
                try {
                    writeResponse(socket, output, LanTransferHttp.unavailableResponse(TransferPhase.EXPIRED))
                } finally {
                    shutdownAfterTerminal(notifyLocked = false)
                }
            }
            ValidationErrorResult.UNAVAILABLE -> {
                writeResponse(socket, output, LanTransferHttp.unavailableResponse(session.phase()))
            }
        }
    }

    private fun handleProfileUpload(
        socket: Socket,
        output: java.io.OutputStream,
        body: ByteArray,
        fromEditor: Boolean,
    ) {
        val imported = try {
            parseProfile(body)
        } catch (error: Exception) {
            val reason = LanTransferHtml.sanitizeError(error.message)
            when (session.recordValidationError(nowMs())) {
                ValidationErrorResult.KEEP_OPEN -> {
                    listener.onValidationError(reason)
                    writeResponse(socket, output, LanTransferHttp.jsonError(400, "Bad Request", reason))
                }
                ValidationErrorResult.CLOSED_BY_LIMIT -> {
                    closeServerSockets()
                    listener.onValidationError(reason)
                    try {
                        writeResponse(socket, output, LanTransferHttp.jsonError(400, "Bad Request", reason))
                    } finally {
                        shutdownAfterTerminal(notifyLocked = false)
                    }
                }
                ValidationErrorResult.EXPIRED -> {
                    closeServerSockets()
                    try {
                        writeResponse(socket, output, LanTransferHttp.unavailableResponse(TransferPhase.EXPIRED))
                    } finally {
                        shutdownAfterTerminal(notifyLocked = false)
                    }
                }
                ValidationErrorResult.UNAVAILABLE -> {
                    writeResponse(socket, output, LanTransferHttp.unavailableResponse(session.phase()))
                }
            }
            return
        }

        if (!session.tryClaimHandoff(nowMs())) {
            writeResponse(socket, output, LanTransferHttp.unavailableResponse(session.phase()))
            return
        }

        // Close listening sockets before flushing 200 OK so immediate follow-up connects see ConnectionRefused.
        closeServerSockets()
        try {
            writeResponse(socket, output, LanTransferHttp.jsonOk("Sent to TV for review."))
        } finally {
            closed = true
            workers.shutdown()
            listener.onProfileReceived(imported, fromEditor)
        }
    }

    private fun writeResponse(socket: Socket, output: java.io.OutputStream, response: com.georgebuilds.tvhome.core.HttpResponse) {
        output.write(LanTransferHttp.serializeResponse(response))
        output.flush()
        try {
            socket.shutdownOutput()
            val rawIn = socket.getInputStream()
            val sink = ByteArray(1024)
            var drained = 0
            while (drained < DRAIN_CAP_BYTES && rawIn.available() > 0) {
                val n = rawIn.read(sink)
                if (n <= 0) break
                drained += n
            }
        } catch (_: IOException) {
        }
    }

    private fun closeServerSockets() {
        closeQuietly(primarySocket)
        debugLoopbackSocket?.let(::closeQuietly)
    }

    private fun shutdownAfterTerminal(notifyLocked: Boolean) {
        closed = true
        closeServerSockets()
        workers.shutdown()
        if (notifyLocked) {
            listener.onLocked()
        } else {
            notifyStoppedOnce()
        }
    }

    override fun close() {
        closed = true
        session.close()
        closeServerSockets()
        val clients = synchronized(activeClients) {
            activeClients.toList().also { activeClients.clear() }
        }
        clients.forEach(::closeQuietly)
        workers.shutdownNow()
        sessionSealKey.fill(0)
        notifyStoppedOnce()
    }

    private fun notifyStoppedOnce() {
        val shouldNotify = synchronized(this) {
            if (stoppedNotified) false else {
                stoppedNotified = true
                true
            }
        }
        if (shouldNotify) listener.onStopped()
    }

    private class DeadlineInputStream(
        private val delegate: InputStream,
        private val socket: Socket,
        private val deadlineNanos: Long,
    ) : InputStream() {
        private fun enforceDeadline() {
            val remainingNanos = deadlineNanos - System.nanoTime()
            if (remainingNanos <= 0L) throw SocketTimeoutException("Request deadline exceeded.")
            val remainingMs = ((remainingNanos + 999_999L) / 1_000_000L).toInt().coerceAtLeast(1)
            socket.soTimeout = minOf(SOCKET_IO_TIMEOUT_MS, remainingMs)
        }

        override fun read(): Int {
            enforceDeadline()
            return delegate.read()
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            enforceDeadline()
            return delegate.read(b, off, len)
        }
    }

    companion object {
        private const val BACKLOG = 8
        private const val ACCEPT_POLL_TIMEOUT_MS = 1_000
        private const val SOCKET_IO_TIMEOUT_MS = 5_000
        private const val REQUEST_DEADLINE_NANOS = 10_000_000_000L
        private const val WORKER_THREADS = 2
        private const val QUEUE_CAPACITY = 4
        private const val BRIDGE_PORT_RETRIES = 3
        private const val DRAIN_CAP_BYTES = 8 * 1024

        internal val IPV4_LOOPBACK: Inet4Address =
            InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)) as Inet4Address

        private fun openServerSocket(address: InetAddress, port: Int): ServerSocket =
            ServerSocket().apply {
                reuseAddress = true
                soTimeout = ACCEPT_POLL_TIMEOUT_MS
                bind(InetSocketAddress(address, port), BACKLOG)
            }

        internal fun bindSockets(
            ipv4: Inet4Address,
            isLoopback: Boolean,
            enableDebugLoopbackBridge: Boolean,
            openSocket: (InetAddress, Int) -> ServerSocket = ::openServerSocket,
        ): Pair<ServerSocket, ServerSocket?> {
            if (!enableDebugLoopbackBridge || isLoopback) {
                return openSocket(ipv4, 0) to null
            }
            var main: ServerSocket? = null
            try {
                repeat(BRIDGE_PORT_RETRIES) {
                    val candidate = openSocket(ipv4, 0)
                    val bridge = try {
                        openSocket(IPV4_LOOPBACK, candidate.localPort)
                    } catch (_: IOException) {
                        null
                    }
                    if (bridge != null) {
                        main?.let(::closeQuietly)
                        return candidate to bridge
                    }
                    main?.let(::closeQuietly)
                    main = candidate
                }
            } catch (e: IOException) {
                main?.let(::closeQuietly)
                throw e
            }
            return (main ?: openSocket(ipv4, 0)) to null
        }

        private fun closeQuietly(closeable: Closeable) {
            try {
                closeable.close()
            } catch (_: IOException) {
            }
        }
    }
}
