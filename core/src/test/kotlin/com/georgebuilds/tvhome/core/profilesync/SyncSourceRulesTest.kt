package com.georgebuilds.tvhome.core.profilesync

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SyncSourceRulesTest {
    @Test
    fun githubOwnerAndRepoRules() {
        for (ok in listOf("a", "georgebuilds", "A-1", "a".repeat(39))) assertTrue(SyncSourceRules.isOwner(ok), ok)
        for (bad in listOf("", "-a", "a_b", "a.b", "a".repeat(40))) assertFalse(SyncSourceRules.isOwner(bad), bad)
        for (ok in listOf("r", "home-config", "a.b_c", ".github", "a".repeat(100))) assertTrue(SyncSourceRules.isRepo(ok), ok)
        for (bad in listOf("", ".", "..", "a/b", "a b", "a".repeat(101))) assertFalse(SyncSourceRules.isRepo(bad), bad)
    }

    @Test
    fun refRules() {
        for (ok in listOf("main", "feature/tv-sync", "v1.2.3", "3fa2c1d", "a".repeat(255))) assertTrue(SyncSourceRules.isRef(ok), ok)
        for (bad in listOf("", "a".repeat(256), "-main", "a..b", "a b", "a\tb", "a\u0001b", "a\u007fb",
            "a~1", "a^", "a:b", "a?", "a*", "a[b", "a\\b")) {
            assertFalse(SyncSourceRules.isRef(bad), bad)
        }
    }

    @Test
    fun pathRules() {
        for (ok in listOf("office.json", "tvs/office.json", "a/b/c/.d.json", "x".repeat(507) + ".json")) {
            assertTrue(SyncSourceRules.isPath(ok), ok)
        }
        for (bad in listOf("", "x".repeat(508) + ".json", "office.yaml", "/office.json", "tvs//office.json",
            "./office.json", "tvs/../office.json", "a\\b.json", "a\u0000.json")) {
            assertFalse(SyncSourceRules.isPath(bad), bad)
        }
    }

    @Test
    fun gitlabProjectRules() {
        for (ok in listOf("1", "123456", "group/project", "g/sub/p", "my_group/my.project-1", "a/" + "b".repeat(253))) {
            assertTrue(SyncSourceRules.isGitLabProject(ok), ok)
        }
        for (bad in listOf("", "0", "01", "project", "group/", "/project", "g//p", "g/-p", "g/p..q", "g/p q",
            "a/" + "b".repeat(254))) {
            assertFalse(SyncSourceRules.isGitLabProject(bad), bad)
        }
    }

    @Test
    fun headerNameRules() {
        for (ok in listOf("X-Api-Key", "Authorization", "PRIVATE-TOKEN", "x!#$%&'*+-.^_`|~1", "a".repeat(64))) {
            assertTrue(SyncSourceRules.isAllowedHeaderName(ok), ok)
        }
        for (bad in listOf("", "a".repeat(65), "X Api", "X:Api", "X-Ä", "Host", "COOKIE", "content-length",
            "Transfer-Encoding", "connection", "If-None-Match", "if-modified-since", "Accept-Encoding", "User-Agent")) {
            assertFalse(SyncSourceRules.isAllowedHeaderName(bad), bad)
        }
    }

    @Test
    fun checkWholeSources() {
        val github = GitHubSource("o", "r", "main", "tv.json")
        assertNull(SyncSourceRules.check(github, credentialed = true))
        assertEquals("Check the GitHub owner.", SyncSourceRules.check(github.copy(owner = "-o"), false))
        assertEquals("Check the repository name.", SyncSourceRules.check(github.copy(repo = ".."), false))
        assertEquals("Check the branch, tag or commit.", SyncSourceRules.check(github.copy(ref = "a b"), false))
        assertEquals("Use a relative path to a .json file.", SyncSourceRules.check(github.copy(path = "tv.yml"), false))

        val gitlab = GitLabSource(project = "g/p", ref = "main", path = "tv.json")
        assertNull(SyncSourceRules.check(gitlab, credentialed = true))
        assertEquals("Remove the trailing / from the GitLab address.",
            SyncSourceRules.check(gitlab.copy(baseUrl = "https://gitlab.com/"), false))
        assertEquals("Tokens are sent only over https://.",
            SyncSourceRules.check(gitlab.copy(baseUrl = "http://192.168.0.5"), true))
        assertNull(SyncSourceRules.check(gitlab.copy(baseUrl = "http://192.168.0.5"), false))
        assertNull(SyncSourceRules.check(gitlab.copy(baseUrl = "http://127.0.0.1:9000"), true, allowDebugLoopback = true))
        assertEquals("Check the GitLab project.", SyncSourceRules.check(gitlab.copy(project = "p"), false))
        assertEquals("Check the branch, tag or commit.", SyncSourceRules.check(gitlab.copy(ref = ""), false))

        val lan = HttpSource("http://192.168.0.201:8789/office.json?tv=office")
        assertNull(SyncSourceRules.check(lan, credentialed = false))
        assertEquals("Tokens are sent only over https://.", SyncSourceRules.check(lan, credentialed = true))
        assertEquals("Tokens are sent only over https://.", SyncSourceRules.check(lan.copy(auth = HttpAuth.Bearer), false))
        assertNull(SyncSourceRules.check(HttpSource("https://example.com/a.json?sig=1", HttpAuth.Bearer), false))
        assertNull(SyncSourceRules.check(HttpSource("http://127.0.0.1:8080/a.json", HttpAuth.Bearer), true, true))
        assertEquals("Loopback addresses are not allowed.", SyncSourceRules.check(HttpSource("http://127.0.0.1/a.json"), false))
    }

    @Test
    fun parsesPastedBlobUrls() {
        assertEquals(
            GitHubSource("georgebuilds", "home-config", "main", "tvs/office.json"),
            SyncSourceRules.parseBlobUrl("  https://github.com/georgebuilds/home-config/blob/main/tvs/office.json?plain=1#L3 "),
        )
        assertEquals(
            GitHubSource("o", "r", "v1.0", "a b.json"),
            SyncSourceRules.parseBlobUrl("https://www.GitHub.com/o/r/blob/v1.0/a%20b.json"),
        )
        assertEquals(
            GitLabSource(project = "fernandez/tv/home", ref = "main", path = "tvs/office.json"),
            SyncSourceRules.parseBlobUrl("https://gitlab.com/fernandez/tv/home/-/blob/main/tvs/office.json"),
        )
        assertEquals(
            GitLabSource("https://git.example.com:8443", "g/p", "dev", "tv.json"),
            SyncSourceRules.parseBlobUrl("https://git.example.com:8443/g/p/-/blob/dev/tv.json"),
        )
        for (bad in listOf(
            "https://github.com/o/r/blob/main/a b.json",
            "http://github.com/o/r/blob/main/tv.json",
            "https://u@github.com/o/r/blob/main/tv.json",
            "https://under_score/o/r/-/blob/main/tv.json",
            "file:///o/r/blob/main/tv.json",
            "https://github.com/o/r/tree/main/tv.json",
            "https://github.com/o/r/blob/main",
            "https://github.com/-o/r/blob/main/tv.json",
            "https://github.com/o/r/blob/main/tv.yml",
            "https://gitlab.com/p/-/blob/main/tv.json",
            "https://gitlab.com/g/p/-/raw/main/tv.json",
            "https://gitlab.com/g/p/-/blob/main",
            "https://gitlab.com/g/p/blob/main/tv.json",
            "https://127.0.0.1/g/p/-/blob/main/tv.json",
        )) {
            assertNull(SyncSourceRules.parseBlobUrl(bad), bad)
        }
    }
}
