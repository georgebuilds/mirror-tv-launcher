package com.georgebuilds.tvhome.core.profilesync

import com.georgebuilds.tvhome.core.RemoteUrlPolicy
import com.georgebuilds.tvhome.core.ThumbnailRules
import com.georgebuilds.tvhome.core.ThumbnailSource
import java.net.URI

/**
 * Pure request builder for custom profile images.
 *
 * Repo-relative paths inherit the active [SyncSource] and its [SyncSecret] strictly on the same
 * repository or HTTP origin. RFC 1918 LAN thumbnail URLs never receive credentials.
 */
object SyncAssetResolver {
    /**
     * Resolves a validated repo-relative [assetPath] against the parent directory of [manifestPath].
     * Returns null when [assetPath] is not a valid repo asset or the resolved path exceeds limits.
     */
    fun resolveRepoPath(manifestPath: String, assetPath: String): String? {
        if (ThumbnailRules.parseSource(assetPath) !is ThumbnailSource.RepoAsset) return null
        val slash = manifestPath.lastIndexOf('/')
        val parent = if (slash >= 0) manifestPath.substring(0, slash + 1) else ""
        val combined = parent + assetPath
        if (combined.length > SyncSourceRules.MAX_PATH_LENGTH) return null
        if (combined.split('/').any { it.isEmpty() || it == "." || it == ".." }) return null
        return combined
    }

    /**
     * Resolves a repo-relative [assetPath] against the parent directory of an [HttpSource] manifest
     * URL while enforcing identical scheme, host, and port (no cross-origin escape).
     */
    fun resolveSameOriginUrl(manifestUrl: String, assetPath: String): String? {
        if (ThumbnailRules.parseSource(assetPath) !is ThumbnailSource.RepoAsset) return null
        val base = runCatching { URI(manifestUrl) }.getOrNull() ?: return null
        val scheme = base.scheme ?: return null
        val host = base.host ?: return null
        val basePath = base.rawPath
        val slash = basePath.lastIndexOf('/')
        val dirPath = if (slash >= 0) basePath.substring(0, slash + 1) else "/"
        val combinedPath = dirPath + SyncHttp.encodePath(assetPath)
        val authority = if (base.port == -1) host else "$host:${base.port}"
        val candidate = "$scheme://$authority$combinedPath"
        if (candidate.length > RemoteUrlPolicy.MAX_URL_LENGTH) return null
        return candidate
    }

    /** Starts a conditional fetch for a repo-relative thumbnail against the active [SyncSource]. */
    fun startRepoAsset(
        source: SyncSource,
        assetPath: String,
        attempt: SyncAttempt,
    ): ProviderStep {
        if (ThumbnailRules.parseSource(assetPath) !is ThumbnailSource.RepoAsset) {
            return ProviderStep.Failed(SyncError.Invalid("Invalid thumbnail asset path."))
        }
        return when (source) {
            is GitHubSource -> startGitHubAsset(source, assetPath, attempt)
            is GitLabSource -> startGitLabAsset(source, assetPath, attempt)
            is HttpSource -> startHttpAsset(source, assetPath, attempt)
        }
    }

    /** Advances a repo-relative thumbnail fetch (handles GitLab's `HEAD` -> raw `GET` step). */
    fun nextRepoAsset(
        source: SyncSource,
        assetPath: String,
        previous: HttpCall,
        reply: HttpReply,
        attempt: SyncAttempt,
        maxBytes: Int = SyncHttp.MAX_BYTES,
    ): ProviderStep = when (source) {
        is GitHubSource -> nextSimple(reply, attempt, maxBytes)
        is HttpSource -> nextSimple(reply, attempt, maxBytes)
        is GitLabSource -> nextGitLabAsset(source, assetPath, previous, reply, attempt, maxBytes)
    }

    /**
     * Starts an unauthenticated conditional `GET` for a private RFC 1918 LAN thumbnail URL.
     * Never attaches any [SyncSecret], `Authorization`, or custom credential headers.
     */
    fun startLanThumbnail(
        lanUrl: String,
        validators: Validators,
        userAgent: String,
        allowDebugLoopback: Boolean = false,
    ): ProviderStep {
        val allowed = ThumbnailRules.isLanThumbnailUrl(lanUrl) ||
            (allowDebugLoopback && isLoopbackThumbnailUrl(lanUrl))
        if (!allowed) {
            return ProviderStep.Failed(SyncError.Invalid("Thumbnail URL must use a private LAN address."))
        }
        val headers = mutableListOf("User-Agent" to userAgent)
        SyncHttp.ifNoneMatch(headers, validators)
        SyncHttp.validator(validators.lastModified)?.let { headers += "If-Modified-Since" to it }
        return ProviderStep.Request(HttpCall("GET", lanUrl, headers))
    }

    fun nextLanThumbnail(reply: HttpReply, validators: Validators, nowMs: Long): ProviderStep = when (reply.code) {
        200 -> SyncHttp.fetched(reply)
        304 -> SyncHttp.notModified(reply, validators)
        else -> SyncHttp.failed(reply, nowMs)
    }

    private fun startGitHubAsset(source: GitHubSource, assetPath: String, attempt: SyncAttempt): ProviderStep {
        val resolvedPath = resolveRepoPath(source.path, assetPath)
            ?: return ProviderStep.Failed(SyncError.Invalid("Invalid thumbnail asset path."))
        val secret = attempt.secret
        if (secret != null && !secret.isHeaderSafe()) return ProviderStep.Failed(SyncError.NeedsCredential)
        SyncSourceRules.check(source, secret != null, attempt.allowDebugLoopback)?.let {
            return ProviderStep.Failed(SyncError.Invalid(it))
        }
        val url = "https://${GitHubSource.API_HOST}/repos/${source.owner}/${source.repo}/contents/" +
            "${SyncHttp.encodePath(resolvedPath)}?ref=${SyncHttp.encodeComponent(source.ref)}"
        val headers = SyncHttp.baseHeaders(attempt)
        headers += "Accept" to "application/vnd.github.raw+json"
        headers += "X-GitHub-Api-Version" to GitHubProvider.API_VERSION
        secret?.let { headers += "Authorization" to "Bearer ${it.reveal()}" }
        SyncHttp.ifNoneMatch(headers, attempt.validators)
        return ProviderStep.Request(HttpCall("GET", url, headers))
    }

    private fun startGitLabAsset(source: GitLabSource, assetPath: String, attempt: SyncAttempt): ProviderStep {
        val resolvedPath = resolveRepoPath(source.path, assetPath)
            ?: return ProviderStep.Failed(SyncError.Invalid("Invalid thumbnail asset path."))
        val secret = attempt.secret
        if (secret != null && !secret.isHeaderSafe()) return ProviderStep.Failed(SyncError.NeedsCredential)
        SyncSourceRules.check(source, secret != null, attempt.allowDebugLoopback)?.let {
            return ProviderStep.Failed(SyncError.Invalid(it))
        }
        val headers = gitLabHeaders(attempt)
        SyncHttp.ifNoneMatch(headers, attempt.validators)
        return ProviderStep.Request(HttpCall("HEAD", gitLabAssetUrl(source, resolvedPath), headers))
    }

    private fun nextGitLabAsset(
        source: GitLabSource,
        assetPath: String,
        previous: HttpCall,
        reply: HttpReply,
        attempt: SyncAttempt,
        maxBytes: Int,
    ): ProviderStep {
        if (previous.method == "GET") {
            return if (reply.code == 200) SyncHttp.fetched(reply, maxBytes) else SyncHttp.failed(reply, attempt.nowMs)
        }
        return when (reply.code) {
            304 -> SyncHttp.notModified(reply, attempt.validators)
            200 -> {
                val blobId = reply.header("x-gitlab-blob-id")
                if (blobId != null && blobId == attempt.validators.blobId) {
                    SyncHttp.notModified(reply, attempt.validators)
                } else {
                    val q = previous.url.indexOf('?')
                    val rawUrl = previous.url.substring(0, q) + "/raw" + previous.url.substring(q)
                    ProviderStep.Request(HttpCall("GET", rawUrl, gitLabHeaders(attempt)))
                }
            }
            else -> SyncHttp.failed(reply, attempt.nowMs)
        }
    }

    private fun gitLabAssetUrl(source: GitLabSource, resolvedPath: String): String =
        "${source.baseUrl}/api/v4/projects/${SyncHttp.encodeComponent(source.project)}/repository/files/" +
            "${SyncHttp.encodeComponent(resolvedPath)}?ref=${SyncHttp.encodeComponent(source.ref)}"

    private fun gitLabHeaders(attempt: SyncAttempt): MutableList<Pair<String, String>> {
        val headers = SyncHttp.baseHeaders(attempt)
        attempt.secret?.let { headers += "PRIVATE-TOKEN" to it.reveal() }
        return headers
    }

    private fun startHttpAsset(source: HttpSource, assetPath: String, attempt: SyncAttempt): ProviderStep {
        val assetUrl = resolveSameOriginUrl(source.url, assetPath)
            ?: return ProviderStep.Failed(SyncError.Invalid("Invalid thumbnail asset URL."))
        val auth = source.auth
        val secret = if (auth == HttpAuth.None) null else attempt.secret
            ?: return ProviderStep.Failed(SyncError.NeedsCredential)
        if (secret != null && !secret.isHeaderSafe()) return ProviderStep.Failed(SyncError.NeedsCredential)
        RemoteUrlPolicy.violation(
            url = assetUrl,
            allowQuery = false,
            credentialed = secret != null,
            allowDebugLoopback = attempt.allowDebugLoopback,
        )?.let { return ProviderStep.Failed(SyncError.Invalid(it)) }
        val headers = SyncHttp.baseHeaders(attempt)
        if (secret != null) {
            headers += if (auth is HttpAuth.Header) {
                auth.name to secret.reveal()
            } else {
                "Authorization" to "Bearer ${secret.reveal()}"
            }
        }
        SyncHttp.ifNoneMatch(headers, attempt.validators)
        SyncHttp.validator(attempt.validators.lastModified)?.let { headers += "If-Modified-Since" to it }
        return ProviderStep.Request(HttpCall("GET", assetUrl, headers))
    }

    private fun nextSimple(reply: HttpReply, attempt: SyncAttempt, maxBytes: Int): ProviderStep = when (reply.code) {
        200 -> SyncHttp.fetched(reply, maxBytes)
        304 -> SyncHttp.notModified(reply, attempt.validators)
        else -> SyncHttp.failed(reply, attempt.nowMs)
    }

    private fun isLoopbackThumbnailUrl(url: String): Boolean {
        val violation = RemoteUrlPolicy.violation(
            url = url,
            allowQuery = false,
            credentialed = false,
            allowDebugLoopback = true,
        )
        if (violation != null) return false
        val uri = URI(url)
        val lowerPath = uri.rawPath.lowercase()
        val isImage = lowerPath.endsWith(".png") || lowerPath.endsWith(".webp") ||
            lowerPath.endsWith(".jpg") || lowerPath.endsWith(".jpeg")
        val host = uri.host.lowercase()
        return isImage && (host == "127.0.0.1" || host == "localhost")
    }
}
