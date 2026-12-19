package com.georgebuilds.tvhome.core.profilesync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SyncRedactionTest {
    @Test
    fun urlRedactsQueryValuesUserinfoAndFragments() {
        val cases = mapOf(
            "https://example.com/a.json" to "https://example.com/a.json",
            "https://example.com" to "https://example.com",
            "https://example.com/a.json?sig=abc&exp=1" to "https://example.com/a.json?sig=***&exp=***",
            "https://example.com/a.json?token" to "https://example.com/a.json?token=***",
            "https://example.com/a.json?=x&&b=" to "https://example.com/a.json?***&***&b=***",
            "https://example.com/a.json?" to "https://example.com/a.json?***",
            "https://user:pass@example.com/a.json" to "https://***@example.com/a.json",
            "https://a@b@example.com?x=1" to "https://***@example.com?x=***",
            "https://example.com/p@th" to "https://example.com/p@th",
            "https://example.com/a.json#k=secret" to "https://example.com/a.json",
            "not a url?x=1" to "not a url?x=***",
            "://@" to "://***@",
        )
        for ((input, expected) in cases) assertEquals(expected, SyncRedaction.url(input), input)
    }

    @Test
    fun originKeepsSchemeAndAuthorityOnly() {
        assertEquals("https://example.com:8443", SyncRedaction.origin("https://example.com:8443/a/b.json?x=1"))
        assertEquals("https://example.com", SyncRedaction.origin("https://example.com?x=1"))
        assertEquals("https://example.com", SyncRedaction.origin("https://example.com"))
        assertEquals("https://***@example.com", SyncRedaction.origin("https://u:p@example.com/a"))
        assertEquals("example.com", SyncRedaction.origin("example.com/a"))
        assertEquals("example.com", SyncRedaction.origin("example.com?a=1"))
    }

    @Test
    fun digestIsAStableShortSha256() {
        assertEquals("e3b0c44298fc1c14", SyncRedaction.digest(""))
        assertEquals("ba7816bf8f01cfea", SyncRedaction.digest("abc"))
        assertEquals(16, SyncRedaction.digest("X-Amz-Signature=abc").length)
    }

    @Test
    fun credentialKindComesFromThePrefixOnly() {
        fun kind(token: String) = SyncRedaction.credentialKind(SyncSecret(token.toCharArray()))
        assertEquals(CredentialKind.GITHUB_FINE_GRAINED, kind("github_pat_x"))
        assertEquals(CredentialKind.GITHUB_CLASSIC, kind("ghp_x"))
        assertEquals(CredentialKind.GITLAB_PERSONAL, kind("glpat-x"))
        assertEquals(CredentialKind.OTHER, kind("gho_x"))
        assertEquals(CredentialKind.OTHER, kind(""))
        assertEquals(
            listOf("github_fine_grained", "github_classic", "gitlab_personal", "other"),
            CredentialKind.entries.map { it.value },
        )
        assertTrue(CredentialKind.entries.all { it.toString().isNotEmpty() })
        assertFalse(kind("ghp_secret").toString().contains("secret"))
    }
}
