package com.georgebuilds.tvhome.core.profilesync

/**
 * A step machine that turns a source into HTTP requests and interprets the replies. Providers are pure:
 * the app's transport performs each [ProviderStep.Request] and hands the reply back to [next].
 */
interface SyncProvider<S : SyncSource> {
    val kind: SyncSourceKind

    fun start(source: S, attempt: SyncAttempt): ProviderStep

    fun next(source: S, previous: HttpCall, reply: HttpReply, attempt: SyncAttempt): ProviderStep
}

/** The registry: the only place a new [SyncSourceKind] is wired to its provider. */
object SyncProviders {
    fun start(source: SyncSource, attempt: SyncAttempt): ProviderStep = when (source) {
        is GitHubSource -> GitHubProvider.start(source, attempt)
        is GitLabSource -> GitLabProvider.start(source, attempt)
        is HttpSource -> HttpProvider.start(source, attempt)
    }

    fun next(source: SyncSource, previous: HttpCall, reply: HttpReply, attempt: SyncAttempt): ProviderStep =
        when (source) {
            is GitHubSource -> GitHubProvider.next(source, previous, reply, attempt)
            is GitLabSource -> GitLabProvider.next(source, previous, reply, attempt)
            is HttpSource -> HttpProvider.next(source, previous, reply, attempt)
        }
}

/** Runs one pull: at most [MAX_REQUESTS] requests, then a terminal step. */
object SyncEngine {
    const val MAX_REQUESTS = 3

    /**
     * @param transport performs one request and returns its reply, or throws [SyncTransportFailure] when there
     *   is no reply (offline, timeout, body over [SyncHttp.MAX_BYTES]).
     */
    fun run(
        source: SyncSource,
        validators: Validators,
        secret: SyncSecret?,
        transport: (HttpCall) -> HttpReply,
        nowMs: Long,
        userAgent: String = SyncHttp.userAgent("dev"),
        allowDebugLoopback: Boolean = false,
    ): ProviderStep {
        val attempt = SyncAttempt(validators, secret, nowMs, userAgent, allowDebugLoopback)
        return drive(SyncProviders.start(source, attempt), transport) { call, reply ->
            SyncProviders.next(source, call, reply, attempt)
        }
    }

    internal fun drive(
        first: ProviderStep,
        transport: (HttpCall) -> HttpReply,
        next: (HttpCall, HttpReply) -> ProviderStep,
    ): ProviderStep {
        var step = first
        var requests = 0
        while (step is ProviderStep.Request) {
            if (requests == MAX_REQUESTS) return ProviderStep.Failed(SyncError.Invalid("Too many requests."))
            requests++
            val reply = try {
                transport(step.call)
            } catch (failure: SyncTransportFailure) {
                return ProviderStep.Failed(failure.error)
            }
            step = next(step.call, reply)
        }
        return step
    }
}

/** Fails early when the source is invalid or the token cannot be sent; otherwise null. */
private fun precheck(source: SyncSource, secret: SyncSecret?, attempt: SyncAttempt): ProviderStep? {
    SyncSourceRules.check(source, secret != null, attempt.allowDebugLoopback)?.let {
        return ProviderStep.Failed(SyncError.Invalid(it))
    }
    if (secret != null && !secret.isHeaderSafe()) return ProviderStep.Failed(SyncError.NeedsCredential)
    return null
}

/** GitHub Contents API with the raw media type. */
object GitHubProvider : SyncProvider<GitHubSource> {
    const val API_VERSION = "2022-11-28"
    override val kind get() = SyncSourceKind.GITHUB

    fun url(source: GitHubSource) = "https://${GitHubSource.API_HOST}/repos/${source.owner}/${source.repo}/contents/" +
        "${SyncHttp.encodePath(source.path)}?ref=${SyncHttp.encodeComponent(source.ref)}"

    override fun start(source: GitHubSource, attempt: SyncAttempt): ProviderStep {
        precheck(source, attempt.secret, attempt)?.let { return it }
        val headers = SyncHttp.baseHeaders(attempt)
        headers += "Accept" to "application/vnd.github.raw+json"
        headers += "X-GitHub-Api-Version" to API_VERSION
        attempt.secret?.let { headers += "Authorization" to "Bearer ${it.reveal()}" }
        SyncHttp.ifNoneMatch(headers, attempt.validators)
        return ProviderStep.Request(HttpCall("GET", url(source), headers))
    }

    override fun next(source: GitHubSource, previous: HttpCall, reply: HttpReply, attempt: SyncAttempt) = when (reply.code) {
        200 -> SyncHttp.fetched(reply)
        304 -> SyncHttp.notModified(reply, attempt.validators)
        else -> SyncHttp.failed(reply, attempt.nowMs)
    }
}

/** GitLab Repository Files API: a cheap `HEAD` that compares `X-Gitlab-Blob-Id`, then a raw `GET` only on change. */
object GitLabProvider : SyncProvider<GitLabSource> {
    override val kind get() = SyncSourceKind.GITLAB

    fun fileUrl(source: GitLabSource, raw: Boolean): String {
        val suffix = if (raw) "/raw" else ""
        return "${source.baseUrl}/api/v4/projects/${SyncHttp.encodeComponent(source.project)}/repository/files/" +
            "${SyncHttp.encodeComponent(source.path)}$suffix?ref=${SyncHttp.encodeComponent(source.ref)}"
    }

    override fun start(source: GitLabSource, attempt: SyncAttempt): ProviderStep {
        precheck(source, attempt.secret, attempt)?.let { return it }
        val headers = headers(attempt)
        SyncHttp.ifNoneMatch(headers, attempt.validators)
        return ProviderStep.Request(HttpCall("HEAD", fileUrl(source, raw = false), headers))
    }

    override fun next(source: GitLabSource, previous: HttpCall, reply: HttpReply, attempt: SyncAttempt): ProviderStep {
        if (previous.method == "GET") {
            return if (reply.code == 200) SyncHttp.fetched(reply) else SyncHttp.failed(reply, attempt.nowMs)
        }
        return when (reply.code) {
            304 -> SyncHttp.notModified(reply, attempt.validators)
            200 -> {
                val blobId = reply.header("x-gitlab-blob-id")
                if (blobId != null && blobId == attempt.validators.blobId) {
                    SyncHttp.notModified(reply, attempt.validators)
                } else {
                    ProviderStep.Request(HttpCall("GET", fileUrl(source, raw = true), headers(attempt)))
                }
            }
            else -> SyncHttp.failed(reply, attempt.nowMs)
        }
    }

    private fun headers(attempt: SyncAttempt): MutableList<Pair<String, String>> {
        val headers = SyncHttp.baseHeaders(attempt)
        attempt.secret?.let { headers += "PRIVATE-TOKEN" to it.reveal() }
        return headers
    }
}

/** Any HTTPS URL, or plain `http://` to a private LAN address without credentials. */
object HttpProvider : SyncProvider<HttpSource> {
    override val kind get() = SyncSourceKind.HTTP

    override fun start(source: HttpSource, attempt: SyncAttempt): ProviderStep {
        val auth = source.auth
        val secret = if (auth == HttpAuth.None) null else attempt.secret ?: return ProviderStep.Failed(SyncError.NeedsCredential)
        precheck(source, secret, attempt)?.let { return it }
        val headers = SyncHttp.baseHeaders(attempt)
        if (secret != null) {
            headers += if (auth is HttpAuth.Header) auth.name to secret.reveal() else "Authorization" to "Bearer ${secret.reveal()}"
        }
        SyncHttp.ifNoneMatch(headers, attempt.validators)
        SyncHttp.validator(attempt.validators.lastModified)?.let { headers += "If-Modified-Since" to it }
        return ProviderStep.Request(HttpCall("GET", source.url, headers))
    }

    override fun next(source: HttpSource, previous: HttpCall, reply: HttpReply, attempt: SyncAttempt) = when (reply.code) {
        200 -> SyncHttp.fetched(reply)
        304 -> SyncHttp.notModified(reply, attempt.validators)
        else -> SyncHttp.failed(reply, attempt.nowMs)
    }
}
