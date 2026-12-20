package com.georgebuilds.tvhome.core

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Locale

data class HttpRequestHead(
    val method: String,
    val target: String,
    val version: String,
    val headers: Map<String, String>,
)

class HttpResponse(
    val status: Int,
    val reason: String,
    val contentType: String,
    val body: ByteArray,
    val extraHeaders: Map<String, String> = emptyMap(),
    val referrerPolicy: String = "no-referrer",
)

enum class BodyFraming {
    CONTENT_LENGTH,
    CHUNKED,
}

sealed interface HeadParseResult {
    data class Ok(val head: HttpRequestHead) : HeadParseResult
    data class Error(val response: HttpResponse) : HeadParseResult
}

enum class ProfileSyncPostAction {
    TEST,
    SAVE,
    NOW,
    DISCONNECT,
}

sealed interface RouteAction {
    data class Respond(val response: HttpResponse, val shouldCloseServer: Boolean = false) : RouteAction
    data object ExportProfile : RouteAction
    data object SendEditorModel : RouteAction
    data object SendProfileSyncState : RouteAction
    data class ReadUnlockBody(val framing: BodyFraming, val contentLength: Int, val expectContinue: Boolean) : RouteAction
    /** [fromEditor] is true only for a token-route send that carries [LanTransferHttp.EDITOR_SEND_HEADER]. */
    data class ReadProfileBody(
        val framing: BodyFraming,
        val contentLength: Int,
        val expectContinue: Boolean,
        val fromEditor: Boolean = false,
    ) : RouteAction
    data class ReadProfileSyncBody(
        val action: ProfileSyncPostAction,
        val framing: BodyFraming,
        val contentLength: Int,
        val expectContinue: Boolean,
    ) : RouteAction
    data class ReadThumbnailBody(
        val framing: BodyFraming,
        val contentLength: Int,
        val expectContinue: Boolean,
    ) : RouteAction
    data class SendThumbnail(val id: String) : RouteAction
}

/** The editor model response. [devicesChanged] is true when another phone loaded the editor. */
class EditorLoad(val response: HttpResponse, val devicesChanged: Boolean)

sealed interface BodyReadResult {
    data class Ok(val bytes: ByteArray) : BodyReadResult
    data class Error(val response: HttpResponse) : BodyReadResult
}

object LanTransferHttp {
    const val MAX_REQUEST_LINE_BYTES = 512
    const val MAX_HEADER_BLOCK_BYTES = 8 * 1024
    const val MAX_HEADER_COUNT = 32
    const val MAX_UNLOCK_BODY_BYTES = 64
    const val MAX_PROFILE_BODY_BYTES = LanTransferSession.MAX_BODY_BYTES

    /**
     * Set by the phone editor's **Review & send**, so the TV can tell an edit of this TV from a
     * file or `curl` upload, which always replaces the profile.
     */
    const val EDITOR_SEND_HEADER = "X-Mirror-Editor"
    const val MAX_PROFILE_SYNC_BODY_BYTES = 8 * 1024
    const val MAX_THUMBNAIL_BODY_BYTES = ThumbnailRules.MAX_BYTES

    const val HTML_CSP =
        "default-src 'none'; img-src 'self' blob: data:; style-src 'unsafe-inline'; script-src 'unsafe-inline'; " +
            "connect-src 'self'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'"

    private val THUMBNAIL_MEDIA_TYPES = setOf("image/png", "image/webp", "image/jpeg")

    val CONTINUE_100_BYTES: ByteArray = "HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.US_ASCII)

    private val SINGLE_VALUE_HEADERS = setOf(
        "host",
        "content-length",
        "transfer-encoding",
        "origin",
        "sec-fetch-site",
        "content-type",
        "x-mirror-code",
    )

    private const val MAX_CHUNK_LINE_BYTES = 32

    private sealed interface LineResult {
        data class Line(val text: String, val rawBytes: Int) : LineResult
        data object TooLong : LineResult
        data object Malformed : LineResult
    }

    private fun readCrlfLine(input: InputStream, maxBytes: Int, allowTab: Boolean): LineResult {
        val out = StringBuilder()
        var count = 0
        while (true) {
            val b = input.read()
            if (b < 0) return LineResult.Malformed
            count++
            if (b == '\r'.code) {
                val next = input.read()
                if (next != '\n'.code) return LineResult.Malformed
                return LineResult.Line(out.toString(), count + 1)
            }
            if (count > maxBytes) return LineResult.TooLong
            if ((b < 0x20 && !(allowTab && b == '\t'.code)) || b >= 0x7F) {
                return LineResult.Malformed
            }
            out.append(b.toChar())
        }
    }

    private fun isTokenChar(ch: Char): Boolean =
        ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch in "!#$%&'*+-.^_`|~"

    fun readRequestHead(input: InputStream): HeadParseResult {
        val requestLine = when (val result = readCrlfLine(input, MAX_REQUEST_LINE_BYTES, allowTab = false)) {
            is LineResult.Line -> result.text
            LineResult.TooLong -> return HeadParseResult.Error(textResponse(414, "URI Too Long", "Request URI too long."))
            LineResult.Malformed -> return HeadParseResult.Error(textResponse(400, "Bad Request", "Malformed request line."))
        }
        val parts = requestLine.split(' ')
        if (parts.size != 3) {
            return HeadParseResult.Error(textResponse(400, "Bad Request", "Malformed request line."))
        }
        val method = parts[0]
        val target = parts[1]
        val version = parts[2]
        if (method.isEmpty() || !method.all { it in 'A'..'Z' } || !target.startsWith("/") ||
            (version != "HTTP/1.1" && version != "HTTP/1.0")
        ) {
            return HeadParseResult.Error(textResponse(400, "Bad Request", "Invalid request line."))
        }

        val headers = linkedMapOf<String, String>()
        var headerBytes = 0
        var headerCount = 0
        while (true) {
            val remaining = MAX_HEADER_BLOCK_BYTES - headerBytes
            val lineResult = readCrlfLine(input, remaining, allowTab = true)
            val (line, rawBytes) = when (lineResult) {
                is LineResult.Line -> lineResult.text to lineResult.rawBytes
                LineResult.TooLong -> return HeadParseResult.Error(
                    textResponse(431, "Request Header Fields Too Large", "Headers exceed limit."),
                )
                LineResult.Malformed -> return HeadParseResult.Error(
                    textResponse(400, "Bad Request", "Malformed header."),
                )
            }
            headerBytes += rawBytes
            if (headerBytes > MAX_HEADER_BLOCK_BYTES) {
                return HeadParseResult.Error(
                    textResponse(431, "Request Header Fields Too Large", "Headers exceed limit."),
                )
            }
            if (line.isEmpty()) break
            if (line[0] == ' ' || line[0] == '\t') {
                return HeadParseResult.Error(textResponse(400, "Bad Request", "Obsolete header folding rejected."))
            }
            headerCount++
            if (headerCount > MAX_HEADER_COUNT) {
                return HeadParseResult.Error(
                    textResponse(431, "Request Header Fields Too Large", "Too many headers."),
                )
            }
            val colon = line.indexOf(':')
            if (colon <= 0) {
                return HeadParseResult.Error(textResponse(400, "Bad Request", "Malformed header."))
            }
            val rawName = line.substring(0, colon)
            if (!rawName.all(::isTokenChar)) {
                return HeadParseResult.Error(textResponse(400, "Bad Request", "Invalid header name."))
            }
            val name = rawName.lowercase(Locale.US)
            if (name in SINGLE_VALUE_HEADERS && name in headers) {
                return HeadParseResult.Error(textResponse(400, "Bad Request", "Duplicate header: $name."))
            }
            headers[name] = line.substring(colon + 1).trim { it == ' ' || it == '\t' }
        }

        if ("content-length" in headers && "transfer-encoding" in headers) {
            return HeadParseResult.Error(
                textResponse(400, "Bad Request", "Conflicting Content-Length and Transfer-Encoding."),
            )
        }
        return HeadParseResult.Ok(HttpRequestHead(method, target, version, headers))
    }

    fun evaluateHead(
        head: HttpRequestHead,
        allowedHost: String,
        session: LanTransferSession,
        tokens: WebThemeTokens,
        nowMs: Long,
        assets: EditorAssets? = EditorAssets.bundled,
    ): RouteAction {
        if (head.headers["host"] != allowedHost) {
            return RouteAction.Respond(textResponse(403, "Forbidden", "Forbidden host."))
        }
        if (head.method == "POST") {
            val origin = head.headers["origin"]
            if (origin != null && origin != "http://$allowedHost") {
                return RouteAction.Respond(jsonError(403, "Forbidden", "Cross-origin request rejected."))
            }
            val fetchSite = head.headers["sec-fetch-site"]?.lowercase(Locale.US)
            if (fetchSite != null && fetchSite != "same-origin" && fetchSite != "none") {
                return RouteAction.Respond(jsonError(403, "Forbidden", "Cross-site request rejected."))
            }
        }

        return when {
            head.target == "/" -> evaluateRoot(head, allowedHost, session, tokens, nowMs)
            head.target == "/unlock" -> evaluateUnlock(head, allowedHost, session, tokens, nowMs)
            head.target == "/profile.json" -> evaluateCodeProfile(head, session, nowMs)
            head.target.startsWith("/t/") -> evaluateTokenRoute(head, allowedHost, session, tokens, nowMs, assets)
            else -> RouteAction.Respond(textResponse(404, "Not Found", "Not found."))
        }
    }

    private fun evaluateRoot(
        head: HttpRequestHead,
        allowedHost: String,
        session: LanTransferSession,
        tokens: WebThemeTokens,
        nowMs: Long,
    ): RouteAction {
        if (head.method != "GET") return methodNotAllowed("GET")
        session.checkExpiry(nowMs)
        if (session.phase() != TransferPhase.LISTENING) {
            return RouteAction.Respond(unavailablePage(session.phase(), allowedHost, tokens))
        }
        return RouteAction.Respond(codePageResponse(200, "OK", LanTransferHtml.unlockPage(allowedHost, tokens)))
    }

    private fun evaluateUnlock(
        head: HttpRequestHead,
        allowedHost: String,
        session: LanTransferSession,
        tokens: WebThemeTokens,
        nowMs: Long,
    ): RouteAction {
        if (head.method != "POST") return methodNotAllowed("POST")
        session.checkExpiry(nowMs)
        if (session.phase() != TransferPhase.LISTENING) {
            return RouteAction.Respond(unavailablePage(session.phase(), allowedHost, tokens))
        }
        val mediaType = mediaTypeOf(head.headers["content-type"])
        if (mediaType != "application/x-www-form-urlencoded" && mediaType != "text/plain") {
            return RouteAction.Respond(textResponse(415, "Unsupported Media Type", "Unsupported content type."))
        }
        return parseBodyFraming(head.headers, MAX_UNLOCK_BODY_BYTES) { framing, length, expect ->
            RouteAction.ReadUnlockBody(framing, length, expect)
        }
    }

    private fun evaluateCodeProfile(
        head: HttpRequestHead,
        session: LanTransferSession,
        nowMs: Long,
    ): RouteAction {
        if (head.method != "GET" && head.method != "POST") return methodNotAllowed("GET, POST")
        if (head.method == "POST" && mediaTypeOf(head.headers["content-type"]) != "application/json") {
            return RouteAction.Respond(jsonError(415, "Unsupported Media Type", "Expected application/json."))
        }
        val auth = session.verifyCode(head.headers["x-mirror-code"].orEmpty(), nowMs)
        if (auth != AuthResult.OK) return authFailureResponse(auth, session)
        if (head.method == "GET") return RouteAction.ExportProfile
        return parseBodyFraming(head.headers, MAX_PROFILE_BODY_BYTES) { framing, length, expect ->
            RouteAction.ReadProfileBody(framing, length, expect)
        }
    }

    private fun evaluateTokenRoute(
        head: HttpRequestHead,
        allowedHost: String,
        session: LanTransferSession,
        tokens: WebThemeTokens,
        nowMs: Long,
        assets: EditorAssets?,
    ): RouteAction {
        val rest = head.target.removePrefix("/t/")
        if ('?' in rest || '#' in rest) {
            return authFailureResponse(session.recordAuthFailure(nowMs), session)
        }
        val slash = rest.indexOf('/')
        if (slash < 0 && rest.isNotEmpty()) {
            return evaluateEditorPage(head, rest, allowedHost, session, tokens, nowMs, assets)
        }
        if (slash > 0) {
            val token = rest.substring(0, slash)
            when (rest.substring(slash + 1)) {
                "profile.json" -> return evaluateTokenProfile(head, token, session, nowMs)
                "editor.json" -> {
                    if (head.method != "GET") return methodNotAllowed("GET")
                    val auth = session.verifyToken(token, nowMs)
                    if (auth != AuthResult.OK) return authFailureResponse(auth, session)
                    return RouteAction.SendEditorModel
                }
                "keepalive" -> {
                    if (head.method != "POST") return methodNotAllowed("POST")
                    val auth = session.verifyTokenAndExtend(token, nowMs)
                    if (auth != AuthResult.OK) return authFailureResponse(auth, session)
                    return RouteAction.Respond(jsonResponse(EditorModelJson.sessionStatus(session, nowMs)))
                }
                "profile-sync.json" -> {
                    if (head.method != "GET") return methodNotAllowed("GET")
                    val auth = session.verifyTokenAndExtend(token, nowMs)
                    if (auth != AuthResult.OK) return authFailureResponse(auth, session)
                    return RouteAction.SendProfileSyncState
                }
                "profile-sync/test" -> return evaluateTokenProfileSyncPost(
                    head, token, ProfileSyncPostAction.TEST, session, nowMs,
                )
                "profile-sync/save" -> return evaluateTokenProfileSyncPost(
                    head, token, ProfileSyncPostAction.SAVE, session, nowMs,
                )
                "profile-sync/now" -> return evaluateTokenProfileSyncPost(
                    head, token, ProfileSyncPostAction.NOW, session, nowMs,
                )
                "profile-sync/disconnect" -> return evaluateTokenProfileSyncPost(
                    head, token, ProfileSyncPostAction.DISCONNECT, session, nowMs,
                )
                "thumbnail" -> return evaluateTokenThumbnailPost(head, token, session, nowMs)
                else -> {
                    val tail = rest.substring(slash + 1)
                    if (tail.startsWith("thumbnail/")) {
                        val id = tail.removePrefix("thumbnail/")
                        if (ThumbnailRules.isLocalAssetId(id)) {
                            return evaluateTokenThumbnailGet(head, token, id, session, nowMs)
                        }
                    }
                }
            }
        }
        return authFailureResponse(session.recordAuthFailure(nowMs), session)
    }

    private fun evaluateEditorPage(
        head: HttpRequestHead,
        token: String,
        allowedHost: String,
        session: LanTransferSession,
        tokens: WebThemeTokens,
        nowMs: Long,
        assets: EditorAssets?,
    ): RouteAction {
        if (head.method != "GET") return methodNotAllowed("GET")
        return when (val auth = session.verifyToken(token, nowMs)) {
            AuthResult.OK -> RouteAction.Respond(
                htmlResponse(
                    200,
                    "OK",
                    LanTransferHtml.editorPage(
                        hostLabel = allowedHost,
                        token = session.credentials.token,
                        formattedCode = session.credentials.formattedCode,
                        tokens = tokens,
                        assets = assets,
                    ),
                ),
            )
            AuthResult.REJECTED -> authFailureResponse(auth, session)
            AuthResult.LOCKED -> RouteAction.Respond(
                unavailablePage(TransferPhase.LOCKED, allowedHost, tokens),
                shouldCloseServer = true,
            )
            AuthResult.UNAVAILABLE -> RouteAction.Respond(unavailablePage(session.phase(), allowedHost, tokens))
        }
    }

    private fun evaluateTokenProfile(
        head: HttpRequestHead,
        token: String,
        session: LanTransferSession,
        nowMs: Long,
    ): RouteAction {
        if (head.method != "GET" && head.method != "POST") return methodNotAllowed("GET, POST")
        if (head.method == "POST" && mediaTypeOf(head.headers["content-type"]) != "application/json") {
            return RouteAction.Respond(jsonError(415, "Unsupported Media Type", "Expected application/json."))
        }
        val auth = session.verifyToken(token, nowMs)
        if (auth != AuthResult.OK) return authFailureResponse(auth, session)
        if (head.method == "GET") return RouteAction.ExportProfile
        val fromEditor = head.headers[EDITOR_SEND_HEADER.lowercase(Locale.US)] == "1"
        return parseBodyFraming(head.headers, MAX_PROFILE_BODY_BYTES) { framing, length, expect ->
            RouteAction.ReadProfileBody(framing, length, expect, fromEditor)
        }
    }

    private fun evaluateTokenProfileSyncPost(
        head: HttpRequestHead,
        token: String,
        action: ProfileSyncPostAction,
        session: LanTransferSession,
        nowMs: Long,
    ): RouteAction {
        if (head.method != "POST") return methodNotAllowed("POST")
        if (mediaTypeOf(head.headers["content-type"]) != "application/json") {
            return RouteAction.Respond(jsonError(415, "Unsupported Media Type", "Expected application/json."))
        }
        val auth = session.verifyTokenAndExtend(token, nowMs)
        if (auth != AuthResult.OK) return authFailureResponse(auth, session)
        return parseBodyFraming(head.headers, MAX_PROFILE_SYNC_BODY_BYTES) { framing, length, expect ->
            RouteAction.ReadProfileSyncBody(action, framing, length, expect)
        }
    }

    private fun evaluateTokenThumbnailPost(
        head: HttpRequestHead,
        token: String,
        session: LanTransferSession,
        nowMs: Long,
    ): RouteAction {
        if (head.method != "POST") return methodNotAllowed("POST")
        if (mediaTypeOf(head.headers["content-type"]) !in THUMBNAIL_MEDIA_TYPES) {
            return RouteAction.Respond(jsonError(415, "Unsupported Media Type", "Expected PNG, WebP, or JPEG image."))
        }
        val auth = session.verifyTokenAndExtend(token, nowMs)
        if (auth != AuthResult.OK) return authFailureResponse(auth, session)
        return parseBodyFraming(head.headers, MAX_THUMBNAIL_BODY_BYTES) { framing, length, expect ->
            RouteAction.ReadThumbnailBody(framing, length, expect)
        }
    }

    private fun evaluateTokenThumbnailGet(
        head: HttpRequestHead,
        token: String,
        id: String,
        session: LanTransferSession,
        nowMs: Long,
    ): RouteAction {
        if (head.method != "GET") return methodNotAllowed("GET")
        val auth = session.verifyTokenAndExtend(token, nowMs)
        if (auth != AuthResult.OK) return authFailureResponse(auth, session)
        return RouteAction.SendThumbnail(id)
    }

    /**
     * Answers an authorized editor.json request: restarts the idle window, counts [peer] as a
     * connected phone and encodes [model].
     */
    fun editorModelResponse(
        model: EditorModel,
        peer: String,
        session: LanTransferSession,
        nowMs: Long,
    ): EditorLoad {
        if (!session.extend(nowMs)) return EditorLoad(unavailableResponse(session.phase()), devicesChanged = false)
        val changed = session.recordEditor(peer)
        return EditorLoad(jsonResponse(EditorModelJson.encode(model, session, nowMs)), devicesChanged = changed)
    }

    private fun parseBodyFraming(
        headers: Map<String, String>,
        maxBytes: Int,
        build: (BodyFraming, Int, Boolean) -> RouteAction,
    ): RouteAction {
        val expectContinue = headers["expect"]?.equals("100-continue", ignoreCase = true) == true
        val contentLengthHeader = headers["content-length"]
        if (contentLengthHeader != null) {
            val length = contentLengthHeader.toLongOrNull()
            if (length == null || length < 0L) {
                return RouteAction.Respond(jsonError(400, "Bad Request", "Invalid Content-Length."))
            }
            if (length > maxBytes.toLong()) {
                return RouteAction.Respond(jsonError(413, "Payload Too Large", "Request body exceeds size limit."))
            }
            return build(BodyFraming.CONTENT_LENGTH, length.toInt(), expectContinue)
        }
        val transferEncoding = headers["transfer-encoding"]
        if (transferEncoding != null) {
            if (!transferEncoding.equals("chunked", ignoreCase = true)) {
                return RouteAction.Respond(jsonError(400, "Bad Request", "Unsupported Transfer-Encoding."))
            }
            return build(BodyFraming.CHUNKED, 0, expectContinue)
        }
        return RouteAction.Respond(jsonError(411, "Length Required", "Content-Length or chunked encoding required."))
    }

    fun readBody(
        input: InputStream,
        framing: BodyFraming,
        contentLength: Int,
        maxBytes: Int,
    ): BodyReadResult = when (framing) {
        BodyFraming.CONTENT_LENGTH -> readFixedBody(input, contentLength)
        BodyFraming.CHUNKED -> readChunkedBody(input, maxBytes)
    }

    private fun readFixedBody(input: InputStream, contentLength: Int): BodyReadResult {
        val data = ByteArray(contentLength)
        var offset = 0
        while (offset < contentLength) {
            val count = input.read(data, offset, contentLength - offset)
            if (count < 0) {
                return BodyReadResult.Error(jsonError(400, "Bad Request", "Incomplete request body."))
            }
            offset += count
        }
        return BodyReadResult.Ok(data)
    }

    private fun readChunkedBody(input: InputStream, maxBytes: Int): BodyReadResult {
        val out = ByteArrayOutputStream()
        while (true) {
            val line = when (val result = readCrlfLine(input, MAX_CHUNK_LINE_BYTES, allowTab = false)) {
                is LineResult.Line -> result.text
                LineResult.TooLong, LineResult.Malformed ->
                    return BodyReadResult.Error(jsonError(400, "Bad Request", "Malformed chunk header."))
            }
            if (line.isEmpty() || !line.all(::isHexDigit)) {
                return BodyReadResult.Error(jsonError(400, "Bad Request", "Invalid chunk size."))
            }
            val chunkSize = line.toLongOrNull(16)
                ?: return BodyReadResult.Error(jsonError(400, "Bad Request", "Chunk size overflow."))
            if (chunkSize == 0L) {
                val trailer = readCrlfLine(input, MAX_CHUNK_LINE_BYTES, allowTab = false)
                if (trailer !is LineResult.Line || trailer.text.isNotEmpty()) {
                    return BodyReadResult.Error(jsonError(400, "Bad Request", "Invalid chunk terminator."))
                }
                return BodyReadResult.Ok(out.toByteArray())
            }
            if (chunkSize > (maxBytes - out.size()).toLong()) {
                return BodyReadResult.Error(jsonError(413, "Payload Too Large", "Chunked body exceeds size limit."))
            }
            val chunk = ByteArray(chunkSize.toInt())
            var offset = 0
            while (offset < chunk.size) {
                val count = input.read(chunk, offset, chunk.size - offset)
                if (count < 0) {
                    return BodyReadResult.Error(jsonError(400, "Bad Request", "Incomplete chunk body."))
                }
                offset += count
            }
            out.write(chunk)
            if (input.read() != '\r'.code || input.read() != '\n'.code) {
                return BodyReadResult.Error(jsonError(400, "Bad Request", "Missing CRLF after chunk."))
            }
        }
    }

    fun handleUnlockBody(
        body: ByteArray,
        allowedHost: String,
        session: LanTransferSession,
        tokens: WebThemeTokens,
        nowMs: Long,
    ): RouteAction.Respond {
        val code = extractUnlockCode(body.toString(Charsets.UTF_8))
        return when (session.verifyCode(code, nowMs)) {
            AuthResult.OK -> RouteAction.Respond(redirectResponse("/t/${session.credentials.token}"))
            AuthResult.REJECTED -> RouteAction.Respond(
                codePageResponse(
                    403,
                    "Forbidden",
                    LanTransferHtml.unlockPage(allowedHost, tokens, wrongCodeMessage(session)),
                ),
            )
            AuthResult.LOCKED -> RouteAction.Respond(
                unavailablePage(TransferPhase.LOCKED, allowedHost, tokens),
                shouldCloseServer = true,
            )
            AuthResult.UNAVAILABLE -> RouteAction.Respond(unavailablePage(session.phase(), allowedHost, tokens))
        }
    }

    private fun wrongCodeMessage(session: LanTransferSession): String {
        val left = LanTransferSession.MAX_AUTH_FAILURES - session.authFailures()
        val tries = if (left == 1) "1 try" else "$left tries"
        return "That code doesn't match. $tries left before the TV closes this session."
    }

    /** The browser page for a session that cannot accept a page request. Statuses match the JSON routes. */
    private fun unavailablePage(phase: TransferPhase, hostLabel: String, tokens: WebThemeTokens): HttpResponse {
        val json = unavailableResponse(phase)
        val html = if (phase == TransferPhase.LOCKED) {
            LanTransferHtml.lockedPage(hostLabel, tokens)
        } else {
            LanTransferHtml.endedPage(hostLabel, tokens)
        }
        return htmlResponse(json.status, json.reason, html)
    }

    internal fun extractUnlockCode(raw: String): String {
        val trimmed = raw.trim()
        for (pair in trimmed.split('&')) {
            val eq = pair.indexOf('=')
            if (eq > 0 && pair.substring(0, eq) == "code") {
                return decodeFormValue(pair.substring(eq + 1))
            }
        }
        return trimmed
    }

    private fun decodeFormValue(value: String): String {
        val out = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            if (ch == '+') {
                out.append(' ')
                i++
            } else if (ch == '%' && i + 2 < value.length) {
                val hi = hexValue(value[i + 1])
                val lo = hexValue(value[i + 2])
                if (hi >= 0 && lo >= 0) {
                    out.append(((hi shl 4) or lo).toChar())
                    i += 3
                } else {
                    out.append(ch)
                    i++
                }
            } else {
                out.append(ch)
                i++
            }
        }
        return out.toString()
    }

    private fun hexValue(ch: Char): Int = when (ch) {
        in '0'..'9' -> ch - '0'
        in 'A'..'F' -> ch - 'A' + 10
        in 'a'..'f' -> ch - 'a' + 10
        else -> -1
    }

    private fun isHexDigit(ch: Char): Boolean = hexValue(ch) >= 0

    private fun mediaTypeOf(contentType: String?): String {
        if (contentType == null) return ""
        val semi = contentType.indexOf(';')
        val type = if (semi >= 0) contentType.substring(0, semi) else contentType
        return type.trim().lowercase(Locale.US)
    }

    private fun methodNotAllowed(allow: String): RouteAction.Respond =
        RouteAction.Respond(
            HttpResponse(
                status = 405,
                reason = "Method Not Allowed",
                contentType = "text/plain; charset=utf-8",
                body = "Method not allowed.".toByteArray(Charsets.UTF_8),
                extraHeaders = mapOf("Allow" to allow),
            ),
        )

    private fun authFailureResponse(auth: AuthResult, session: LanTransferSession): RouteAction.Respond = when (auth) {
        AuthResult.LOCKED -> RouteAction.Respond(
            jsonError(429, "Too Many Requests", "Too many invalid attempts. Session closed."),
            shouldCloseServer = true,
        )
        AuthResult.UNAVAILABLE -> RouteAction.Respond(unavailableResponse(session.phase()))
        else -> RouteAction.Respond(jsonError(403, "Forbidden", "Invalid session credentials."))
    }

    fun unavailableResponse(phase: TransferPhase): HttpResponse = when (phase) {
        TransferPhase.HANDOFF -> jsonError(409, "Conflict", "A profile has already been sent to the TV.")
        TransferPhase.LOCKED -> jsonError(429, "Too Many Requests", "Session locked after too many invalid attempts.")
        else -> jsonError(410, "Gone", "Transfer session is no longer active.")
    }

    fun htmlResponse(status: Int, reason: String, html: String): HttpResponse = HttpResponse(
        status = status,
        reason = reason,
        contentType = "text/html; charset=utf-8",
        body = html.toByteArray(Charsets.UTF_8),
        extraHeaders = mapOf("Content-Security-Policy" to HTML_CSP),
    )

    /**
     * The code page posts a form. Under `no-referrer` a browser sends `Origin: null` with it, which
     * the Origin check refuses, so this page names its own origin to its own server. Its address
     * holds no secret.
     */
    private fun codePageResponse(status: Int, reason: String, html: String): HttpResponse {
        val page = htmlResponse(status, reason, html)
        return HttpResponse(page.status, page.reason, page.contentType, page.body, page.extraHeaders, "same-origin")
    }

    fun profileDownloadResponse(jsonBytes: ByteArray): HttpResponse = HttpResponse(
        status = 200,
        reason = "OK",
        contentType = "application/json; charset=utf-8",
        body = jsonBytes,
        extraHeaders = mapOf("Content-Disposition" to "attachment; filename=\"mirror-layout.json\""),
    )

    fun thumbnailResponse(webpBytes: ByteArray): HttpResponse = HttpResponse(
        status = 200,
        reason = "OK",
        contentType = "image/webp",
        body = webpBytes,
    )

    fun redirectResponse(location: String): HttpResponse = HttpResponse(
        status = 303,
        reason = "See Other",
        contentType = "text/plain; charset=utf-8",
        body = ByteArray(0),
        extraHeaders = mapOf("Location" to location),
    )

    fun textResponse(status: Int, reason: String, message: String): HttpResponse = HttpResponse(
        status = status,
        reason = reason,
        contentType = "text/plain; charset=utf-8",
        body = message.toByteArray(Charsets.UTF_8),
    )

    fun jsonOk(message: String): HttpResponse =
        jsonResponse(JsonText.encode(mapOf("ok" to true, "message" to message)))

    fun jsonError(status: Int, reason: String, message: String): HttpResponse = jsonResponse(
        JsonText.encode(mapOf("ok" to false, "error" to LanTransferHtml.sanitizeError(message))),
        status,
        reason,
    )

    fun jsonResponse(json: String, status: Int = 200, reason: String = "OK"): HttpResponse = HttpResponse(
        status = status,
        reason = reason,
        contentType = "application/json; charset=utf-8",
        body = json.toByteArray(Charsets.UTF_8),
    )

    fun serializeResponse(response: HttpResponse): ByteArray {
        val header = StringBuilder(256)
        header.append("HTTP/1.1 ").append(response.status).append(' ').append(response.reason).append("\r\n")
        header.append("Content-Type: ").append(response.contentType).append("\r\n")
        header.append("Content-Length: ").append(response.body.size).append("\r\n")
        header.append("Cache-Control: no-store\r\n")
        header.append("Pragma: no-cache\r\n")
        header.append("X-Content-Type-Options: nosniff\r\n")
        header.append("X-Frame-Options: DENY\r\n")
        header.append("Referrer-Policy: ").append(response.referrerPolicy).append("\r\n")
        header.append("Connection: close\r\n")
        for ((name, value) in response.extraHeaders) {
            header.append(name).append(": ").append(value).append("\r\n")
        }
        header.append("\r\n")
        val headBytes = header.toString().toByteArray(Charsets.US_ASCII)
        val out = ByteArray(headBytes.size + response.body.size)
        System.arraycopy(headBytes, 0, out, 0, headBytes.size)
        System.arraycopy(response.body, 0, out, headBytes.size, response.body.size)
        return out
    }
}
