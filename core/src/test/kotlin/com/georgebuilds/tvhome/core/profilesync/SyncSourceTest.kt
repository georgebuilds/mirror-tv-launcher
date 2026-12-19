package com.georgebuilds.tvhome.core.profilesync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SyncSourceTest {
    private val github = GitHubSource("GeorgeBuilds", "Home-Config", "main", "tvs/office.json")

    @Test
    fun kindsRoundTripTheirStoredValues() {
        for (kind in SyncSourceKind.entries) assertEquals(kind, SyncSourceKind.of(kind.value))
        assertNull(SyncSourceKind.of("dropbox"))
        assertEquals(listOf("github", "gitlab", "http"), SyncSourceKind.entries.map { it.value })
    }

    @Test
    fun githubLabelsAndIdentities() {
        assertEquals(SyncSourceKind.GITHUB, github.kind)
        assertEquals("GitHub · GeorgeBuilds/Home-Config@main · tvs/office.json", github.label())
        assertEquals("github|api.github.com|georgebuilds/home-config", github.credentialScope())
        assertEquals("github|api.github.com|georgebuilds/home-config|main|tvs/office.json", github.identity())
        assertEquals(github.identity(), github.copy(owner = "georgebuilds").identity())
        assertTrue(github.identity() != github.copy(ref = "dev").identity())
        assertEquals(github.credentialScope(), github.copy(ref = "dev", path = "b.json").credentialScope())
    }

    @Test
    fun gitlabLabelsAndIdentities() {
        val hosted = GitLabSource(project = "fernandez/home", ref = "main", path = "tvs/office.json")
        assertEquals(SyncSourceKind.GITLAB, hosted.kind)
        assertEquals("https://gitlab.com", hosted.baseUrl)
        assertEquals("GitLab · fernandez/home@main · tvs/office.json", hosted.label())
        assertEquals("gitlab|https://gitlab.com|fernandez/home", hosted.credentialScope())
        assertEquals("gitlab|https://gitlab.com|fernandez/home|main|tvs/office.json", hosted.identity())
        val self = hosted.copy(baseUrl = "https://git.example.com:8443/gitlab")
        assertEquals("GitLab (git.example.com:8443) · fernandez/home@main · tvs/office.json", self.label())
        assertEquals("gitlab|https://git.example.com:8443/gitlab|fernandez/home", self.credentialScope())
    }

    @Test
    fun httpLabelsAndIdentitiesNeverStoreQueryValues() {
        val plain = HttpSource("http://192.168.0.201:8789/office.json")
        assertEquals(SyncSourceKind.HTTP, plain.kind)
        assertEquals(HttpAuth.None, plain.auth)
        assertEquals("URL · http://192.168.0.201:8789/office.json", plain.label())
        assertEquals("http|http://192.168.0.201:8789/office.json", plain.identity())
        assertEquals("http|http://192.168.0.201:8789|none", plain.credentialScope())

        val signed = HttpSource("https://bucket.example.com/tv.json?X-Amz-Signature=abc123&X-Amz-Expires=60", HttpAuth.Bearer)
        assertEquals("URL · https://bucket.example.com/tv.json?X-Amz-Signature=***&X-Amz-Expires=***", signed.label())
        assertFalse(signed.identity().contains("abc123"))
        assertTrue(signed.identity().startsWith("http|https://bucket.example.com/tv.json?X-Amz-Signature=***&X-Amz-Expires=***|q="))
        assertTrue(signed.identity() != signed.copy(url = signed.url.replace("abc123", "def456")).identity())
        assertEquals("http|https://bucket.example.com|bearer", signed.credentialScope())
        assertEquals("http|https://h.example.com|header:x-api-key",
            HttpSource("https://h.example.com/a.json", HttpAuth.Header("X-Api-Key")).credentialScope())
    }

    @Test
    fun headerAuthValidatesItsName() {
        assertEquals("X-Api-Key", HttpAuth.Header("X-Api-Key").name)
        assertEquals("none", HttpAuth.None.scope)
        assertEquals("bearer", HttpAuth.Bearer.scope)
        val error = assertFailsWith<IllegalArgumentException> { HttpAuth.Header("Cookie") }
        assertEquals("Use a different header name.", error.message)
    }

    @Test
    fun secretRevealsWipesAndNeverPrints() {
        val chars = "ghp_abc".toCharArray()
        val secret = SyncSecret(chars)
        assertEquals("ghp_abc", secret.reveal())
        assertEquals("SyncSecret(***)", secret.toString())
        assertEquals("SyncSecret(***)", "$secret")
        assertTrue(secret.isHeaderSafe())
        assertTrue(secret.startsWith("ghp_"))
        assertFalse(secret.startsWith("ghp_abcd"))
        assertFalse(secret.startsWith("glpat-"))
        secret.wipe()
        assertTrue(chars.all { it == '\u0000' })
        assertFalse(secret.isHeaderSafe())
    }

    @Test
    fun headerSafetyRejectsEmptyLongAndNonVisibleTokens() {
        assertFalse(SyncSecret(CharArray(0)).isHeaderSafe())
        assertTrue(SyncSecret(CharArray(SyncSecret.MAX_LENGTH) { 'a' }).isHeaderSafe())
        assertFalse(SyncSecret(CharArray(SyncSecret.MAX_LENGTH + 1) { 'a' }).isHeaderSafe())
        for (bad in listOf("a b", "a\r\nX: y", "tök", "a\u007f")) assertFalse(SyncSecret(bad.toCharArray()).isHeaderSafe(), bad)
        assertTrue(SyncSecret("!~".toCharArray()).isHeaderSafe())
    }
}
