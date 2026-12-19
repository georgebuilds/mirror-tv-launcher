package com.georgebuilds.tvhome.core.profilesync

/** The kinds of remote a TV can pull its profile from. The registry in [SyncProviders] wires each one. */
enum class SyncSourceKind(val value: String) {
    GITHUB("github"),
    GITLAB("gitlab"),
    HTTP("http"),
    ;

    companion object {
        fun of(value: String): SyncSourceKind? = entries.firstOrNull { it.value == value }
    }
}

/**
 * Where a TV pulls its profile from. A source never holds a credential: the token travels separately as
 * a [SyncSecret], so a source can be logged, stored in plain preferences and shown on screen.
 */
sealed interface SyncSource {
    val kind: SyncSourceKind

    /** Short, credential-free label for the TV and phone, for example `GitHub · owner/repo@main · tvs/office.json`. */
    fun label(): String

    /** Canonical identity of the fetched document (kind, host, repository, ref and path) for ledger scoping. */
    fun identity(): String

    /** Canonical identity of the place a token is valid for (kind, host and repository), used as Keystore AAD. */
    fun credentialScope(): String
}

data class GitHubSource(val owner: String, val repo: String, val ref: String, val path: String) : SyncSource {
    override val kind get() = SyncSourceKind.GITHUB
    override fun label() = "GitHub · $owner/$repo@$ref · $path"
    override fun identity() = "${credentialScope()}|$ref|$path"
    override fun credentialScope() = "github|$API_HOST|${owner.lowercase()}/${repo.lowercase()}"

    companion object {
        const val API_HOST = "api.github.com"
    }
}

data class GitLabSource(
    val baseUrl: String = DEFAULT_BASE_URL,
    val project: String,
    val ref: String,
    val path: String,
) : SyncSource {
    override val kind get() = SyncSourceKind.GITLAB
    override fun label(): String {
        val host = if (baseUrl == DEFAULT_BASE_URL) "" else " (${SyncRedaction.origin(baseUrl).substringAfter("://")})"
        return "GitLab$host · $project@$ref · $path"
    }
    override fun identity() = "${credentialScope()}|$ref|$path"
    override fun credentialScope() = "gitlab|${SyncRedaction.url(baseUrl)}|$project"

    companion object {
        const val DEFAULT_BASE_URL = "https://gitlab.com"
    }
}

data class HttpSource(val url: String, val auth: HttpAuth = HttpAuth.None) : SyncSource {
    override val kind get() = SyncSourceKind.HTTP
    override fun label() = "URL · ${SyncRedaction.url(url)}"

    /** The query is part of the identity only as a digest, so a signed URL's signature is never stored. */
    override fun identity(): String {
        val query = url.substringBefore('#').substringAfter('?', "")
        val digest = if (query.isEmpty()) "" else "|q=" + SyncRedaction.digest(query)
        return "http|${SyncRedaction.url(url)}$digest"
    }

    override fun credentialScope() = "http|${SyncRedaction.origin(url)}|${auth.scope}"
}

/** How a [HttpSource] attaches its [SyncSecret]. */
sealed interface HttpAuth {
    val scope: String

    data object None : HttpAuth {
        override val scope get() = "none"
    }

    /** `Authorization: Bearer <secret>`. */
    data object Bearer : HttpAuth {
        override val scope get() = "bearer"
    }

    /** `<name>: <secret>`, where [name] is an RFC 7230 token outside [SyncSourceRules.isAllowedHeaderName]'s denylist. */
    data class Header(val name: String) : HttpAuth {
        init {
            require(SyncSourceRules.isAllowedHeaderName(name)) { "Use a different header name." }
        }

        override val scope get() = "header:${name.lowercase()}"
    }
}

/**
 * A token held only long enough to build one request. It is never part of a [SyncSource], it never prints,
 * and its characters can be wiped once the request is built.
 */
class SyncSecret(private val chars: CharArray) {
    fun reveal(): String = String(chars)

    fun wipe() = chars.fill('\u0000')

    /** True when the token can be sent as an HTTP header value: 1 to [MAX_LENGTH] visible ASCII characters. */
    fun isHeaderSafe(): Boolean = chars.size in 1..MAX_LENGTH && chars.all { it in '!'..'~' }

    internal fun startsWith(prefix: String): Boolean =
        chars.size >= prefix.length && prefix.indices.all { chars[it] == prefix[it] }

    override fun toString() = "SyncSecret(***)"

    companion object {
        const val MAX_LENGTH = 1024
    }
}
