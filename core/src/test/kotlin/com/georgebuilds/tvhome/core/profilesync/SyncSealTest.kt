package com.georgebuilds.tvhome.core.profilesync

import java.security.SecureRandom
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SyncSealTest {
    private class Vector(val name: String, val key: String, val nonce: ByteArray, val plaintext: ByteArray, val sealed: String)

    private val vectors: List<Vector> by lazy {
        val text = requireNotNull(javaClass.getResource("/profilesync/seal-vectors.tsv")).readText()
        text.lines().filter { it.isNotEmpty() && !it.startsWith("#") }.map { line ->
            val cols = line.split('\t')
            Vector(cols[0], cols[1], hex(cols[2]), hex(cols[3]), cols[4])
        }
    }

    private fun hex(value: String) = ByteArray(value.length / 2) { value.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private val key = ByteArray(16) { it.toByte() }
    private val nonce = ByteArray(16) { (0x10 + it).toByte() }

    @Test
    fun matchesTheSharedVectors() {
        assertEquals(6, vectors.size)
        for (v in vectors) {
            val key = assertNotNull(SyncSeal.decodeKey(v.key), v.name)
            assertEquals(v.key, SyncSeal.encodeKey(key))
            assertEquals(v.sealed, SyncSeal.sealText(key, v.nonce, v.plaintext), v.name)
            assertContentEquals(v.plaintext, SyncSeal.unsealText(key, v.sealed), v.name)
        }
        val utf8 = vectors.single { it.name == "utf8" }
        assertEquals("tök€n-✓", assertNotNull(SyncSeal.unsealSecret(assertNotNull(SyncSeal.decodeKey(utf8.key)), utf8.sealed)).reveal())
    }

    @Test
    fun keysAreTwentyTwoCanonicalBase64UrlCharacters() {
        val random = SecureRandom()
        val generated = SyncSeal.newKey(random)
        assertEquals(16, generated.size)
        assertEquals(16, SyncSeal.newKey().size)
        assertEquals(16, SyncSeal.newNonce(random).size)
        assertEquals(16, SyncSeal.newNonce().size)
        val text = SyncSeal.encodeKey(generated)
        assertEquals(22, text.length)
        assertContentEquals(generated, SyncSeal.decodeKey(text))
        assertEquals("AAECAwQFBgcICQoLDA0ODw", SyncSeal.encodeKey(key))
        assertFailsWith<IllegalArgumentException> { SyncSeal.encodeKey(ByteArray(15)) }
        for (bad in listOf("", "AAECAwQFBgcICQoLDA0OD", "AAECAwQFBgcICQoLDA0ODwA", "AAECAwQFBgcICQoLDA0OD=", "AAECAwQFBgcICQoLDA0OD+",
            "AAECAwQFBgcICQoLDA0OD/", "AAECAwQFBgcICQoLDA0ODx")) {
            assertNull(SyncSeal.decodeKey(bad), bad)
        }
    }

    @Test
    fun fragmentsCarryTheKey() {
        assertEquals("k=AAECAwQFBgcICQoLDA0ODw", SyncSeal.fragment(key))
        assertEquals("tab=sync&k=AAECAwQFBgcICQoLDA0ODw", SyncSeal.fragment(key, "sync"))
        assertContentEquals(key, SyncSeal.keyFromFragment("#k=AAECAwQFBgcICQoLDA0ODw"))
        assertContentEquals(key, SyncSeal.keyFromFragment("k=AAECAwQFBgcICQoLDA0ODw"))
        assertContentEquals(key, SyncSeal.keyFromFragment("#tab=sync&k=AAECAwQFBgcICQoLDA0ODw"))
        assertContentEquals(key, SyncSeal.keyFromFragment("#k=AAECAwQFBgcICQoLDA0ODw&tab=sync"))
        assertNull(SyncSeal.keyFromFragment("#tab=sync"))
        assertNull(SyncSeal.keyFromFragment("#k=short"))
        val url = "http://192.168.255.255:65535/t/" + "A".repeat(22) + "#" + SyncSeal.fragment(key, "sync")
        assertTrue(url.length <= 106, "QR byte budget: ${url.length}")
    }

    @Test
    fun rejectsTamperingTruncationAndWrongKeys() {
        val sealed = SyncSeal.seal(key, nonce, "ghp_example".toByteArray())
        assertEquals(16 + 11 + 32, sealed.size)
        assertContentEquals("ghp_example".toByteArray(), SyncSeal.unseal(key, sealed))
        for (i in sealed.indices) {
            val tampered = sealed.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            assertNull(SyncSeal.unseal(key, tampered), "byte $i")
        }
        assertNull(SyncSeal.unseal(ByteArray(16) { 9 }, sealed))
        assertNull(SyncSeal.unseal(key, sealed.copyOf(47)))
        assertNull(SyncSeal.unseal(key, ByteArray(16 + 32 + SyncSeal.MAX_PLAINTEXT_BYTES + 1)))
        assertNotNull(SyncSeal.unseal(key, SyncSeal.seal(key, nonce, ByteArray(SyncSeal.MAX_PLAINTEXT_BYTES))))
        assertFailsWith<IllegalArgumentException> { SyncSeal.unseal(ByteArray(15), sealed) }
        assertFailsWith<IllegalArgumentException> { SyncSeal.seal(key, ByteArray(15), ByteArray(0)) }
        assertFailsWith<IllegalArgumentException> { SyncSeal.seal(key, nonce, ByteArray(SyncSeal.MAX_PLAINTEXT_BYTES + 1)) }
    }

    @Test
    fun textFormRejectsForeignAlphabetsAndBadLengths() {
        val text = SyncSeal.sealText(key, nonce, "t".toByteArray())
        assertContentEquals("t".toByteArray(), SyncSeal.unsealText(key, text))
        assertNull(SyncSeal.unsealText(key, "$text="))
        assertNull(SyncSeal.unsealText(key, "+" + text.drop(1)))
        assertNull(SyncSeal.unsealText(key, "~" + text.drop(1)))
        assertNull(SyncSeal.unsealText(key, text.dropLast(1) + 'B'))
        assertNull(SyncSeal.unsealText(key, "A"))
        assertNull(SyncSeal.unsealText(key, ""))
    }

    @Test
    fun unsealSecretDecodesStrictUtf8() {
        val good = SyncSeal.sealText(key, nonce, "glpat-x".toByteArray())
        assertEquals("glpat-x", assertNotNull(SyncSeal.unsealSecret(key, good)).reveal())
        val tampered = (if (good[0] == 'A') "B" else "A") + good.drop(1)
        assertNull(SyncSeal.unsealSecret(key, tampered))
        val malformed = SyncSeal.sealText(key, nonce, byteArrayOf(0x61, 0xC3.toByte()))
        assertNull(SyncSeal.unsealSecret(key, malformed))
        val empty = SyncSeal.sealText(key, nonce, ByteArray(0))
        assertEquals("", assertNotNull(SyncSeal.unsealSecret(key, empty)).reveal())
    }

    @Test
    fun keystreamUsesTheDocumentedConstruction() {
        // Independent recomputation of block 0 with the JDK Mac: HMAC(key, "ctr" || nonce || 00000000).
        val mac = javax.crypto.Mac.getInstance("HmacSHA256").apply { init(javax.crypto.spec.SecretKeySpec(key, "HmacSHA256")) }
        val block = mac.doFinal("ctr".toByteArray() + nonce + byteArrayOf(0, 0, 0, 0))
        val plaintext = ByteArray(32)
        val sealed = SyncSeal.seal(key, nonce, plaintext)
        assertContentEquals(block, sealed.copyOfRange(16, 48))
        val tag = mac.doFinal("mac".toByteArray() + nonce + block)
        assertContentEquals(tag, sealed.copyOfRange(48, 80))
        assertEquals(Base64.getUrlEncoder().withoutPadding().encodeToString(sealed), SyncSeal.sealText(key, nonce, plaintext))
    }
}
