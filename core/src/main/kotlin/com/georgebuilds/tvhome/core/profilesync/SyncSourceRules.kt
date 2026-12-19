package com.georgebuilds.tvhome.core.profilesync

import com.georgebuilds.tvhome.core.RemoteUrlPolicy
import java.net.URI
import java.net.URISyntaxException

/** Input rules for sync sources. Every check returns a short user-facing reason, or null when valid. */
object SyncSourceRules {
    const val MAX_REF_LENGTH = 255
    const val MAX_PATH_LENGTH = 512
    const val MAX_PROJECT_LENGTH = 255
    const val MAX_HEADER_NAME_LENGTH = 64
    private val ownerPattern = Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})")
    private val repoPattern = Regex("[A-Za-z0-9._-]{1,100}")
    private val projectIdPattern = Regex("[1-9][0-9]{0,18}")
    private val projectSegment = Regex("[A-Za-z0-9_](?:[A-Za-z0-9_.-]{0,254})")
    private const val REF_FORBIDDEN = "~^:?*[\\"
    private const val TOKEN_SYMBOLS = "!#$%&'*+-.^_`|~"
    private val deniedHeaders = setOf(
        "host", "cookie", "content-length", "transfer-encoding", "connection", "accept-encoding", "user-agent",
    )

    fun isOwner(value: String) = ownerPattern.matches(value)

    fun isRepo(value: String) = repoPattern.matches(value) && value != "." && value != ".."

    fun isRef(value: String) = value.length in 1..MAX_REF_LENGTH && !value.startsWith('-') && !value.contains("..") &&
        value.none { it.isWhitespace() || Character.isISOControl(it) || it in REF_FORBIDDEN }

    /** Relative `/`-separated segments without empty, `.` or `..` segments or control characters, ending in `.json`. */
    fun isPath(value: String) = value.length in 1..MAX_PATH_LENGTH && value.endsWith(".json") &&
        value.none { Character.isISOControl(it) || it == '\\' } &&
        value.split('/').none { it.isEmpty() || it == "." || it == ".." }

    /** A numeric project ID, or `group/subgroup/project` path segments. */
    fun isGitLabProject(value: String): Boolean {
        if (projectIdPattern.matches(value)) return true
        if (value.length > MAX_PROJECT_LENGTH) return false
        val segments = value.split('/')
        return segments.size >= 2 && segments.all { projectSegment.matches(it) && !it.contains("..") }
    }

    /** An RFC 7230 token that is not a header Mirror or the transport must own (`host`, `cookie`, `if-*`, ...). */
    fun isAllowedHeaderName(name: String): Boolean {
        if (name.length !in 1..MAX_HEADER_NAME_LENGTH) return false
        if (!name.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it in TOKEN_SYMBOLS }) return false
        val lower = name.lowercase()
        return lower !in deniedHeaders && !lower.startsWith("if-")
    }

    /**
     * Checks a whole source. [credentialed] means a token will be attached, which requires `https://`.
     * GitHub always uses `https://api.github.com`.
     */
    fun check(source: SyncSource, credentialed: Boolean, allowDebugLoopback: Boolean = false): String? = when (source) {
        is GitHubSource -> when {
            !isOwner(source.owner) -> "Check the GitHub owner."
            !isRepo(source.repo) -> "Check the repository name."
            else -> refAndPath(source.ref, source.path)
        }
        is GitLabSource -> when {
            source.baseUrl.endsWith('/') -> "Remove the trailing / from the GitLab address."
            else -> RemoteUrlPolicy.violation(source.baseUrl, false, credentialed, allowDebugLoopback)
                ?: if (!isGitLabProject(source.project)) "Check the GitLab project." else refAndPath(source.ref, source.path)
        }
        is HttpSource -> RemoteUrlPolicy.violation(
            source.url,
            allowQuery = true,
            credentialed = credentialed || source.auth != HttpAuth.None,
            allowDebugLoopback = allowDebugLoopback,
        )
    }

    private fun refAndPath(ref: String, path: String): String? = when {
        !isRef(ref) -> "Check the branch, tag or commit."
        !isPath(path) -> "Use a relative path to a .json file."
        else -> null
    }

    /**
     * Parses a pasted file URL into a source, or returns null:
     * `https://github.com/<owner>/<repo>/blob/<ref>/<path>` or `https://<host>/<group>/<project>/-/blob/<ref>/<path>`.
     * The ref is the first segment after `blob`, so a branch name containing `/` needs the form fields instead.
     */
    fun parseBlobUrl(url: String): SyncSource? {
        val uri = try {
            URI(url.trim())
        } catch (_: URISyntaxException) {
            return null
        }
        val host = uri.host
        if (uri.scheme != "https" || host == null || uri.rawUserInfo != null) return null
        val segments = uri.path.split('/').drop(1)
        val source = if (host.equals("github.com", true) || host.equals("www.github.com", true)) {
            if (segments.size < 5 || segments[2] != "blob") return null
            GitHubSource(segments[0], segments[1], segments[3], segments.drop(4).joinToString("/"))
        } else {
            val marker = segments.indexOf("-")
            if (marker < 2 || segments.size < marker + 4 || segments[marker + 1] != "blob") return null
            val base = if (uri.port == -1) "https://$host" else "https://$host:${uri.port}"
            GitLabSource(
                base,
                segments.subList(0, marker).joinToString("/"),
                segments[marker + 2],
                segments.drop(marker + 3).joinToString("/"),
            )
        }
        return source.takeIf { check(it, credentialed = false) == null }
    }
}
