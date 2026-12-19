package com.georgebuilds.tvhome.core.profilesync

import kotlin.test.Test
import kotlin.test.assertEquals

class GitBlobTest {
    @Test
    fun matchesGitHashObject() {
        // `git hash-object --stdin < /dev/null` and `printf 'hello\n' | git hash-object --stdin`.
        assertEquals("e69de29bb2d1d6434b8b29ae775ad8c2e48c5391", GitBlob.sha1(ByteArray(0)))
        assertEquals("ce013625030ba8dba906f756967f9e9ca394464a", GitBlob.sha1("hello\n".toByteArray()))
        assertEquals("e69de29", GitBlob.short(GitBlob.sha1(ByteArray(0))))
        assertEquals("abc", GitBlob.short("abc"))
        assertEquals("00ff7f80", GitBlob.hex(byteArrayOf(0, -1, 127, -128)))
    }
}
