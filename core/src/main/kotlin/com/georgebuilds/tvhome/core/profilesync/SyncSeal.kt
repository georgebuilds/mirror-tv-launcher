package com.georgebuilds.tvhome.core.profilesync

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Seals a token on the phone for the TV over the plain-HTTP LAN editor, keyed by a 128-bit key the TV puts in
 * the QR URL fragment (`#k=<22-char base64url>`), which browsers never send over the network.
 *
 * Wire format (version 1), base64url without padding in text form:
 * `nonce (16) || ciphertext (n) || tag (32)` where
 * - keystream block `i` = `HMAC-SHA256(key, "ctr" || nonce || uint32be(i))`, `i` from 0,
 * - `ciphertext = plaintext XOR keystream`,
 * - `tag = HMAC-SHA256(key, "mac" || nonce || ciphertext)` (encrypt-then-MAC, verified in constant time).
 *
 * This defeats passive Wi-Fi or LAN sniffing. It does not defeat an attacker who can rewrite the HTTP page.
 */
object SyncSeal {
    const val KEY_BYTES = 16
    const val KEY_TEXT_LENGTH = 22
    const val NONCE_BYTES = 16
    const val TAG_BYTES = 32
    const val MAX_PLAINTEXT_BYTES = 4096
    const val FRAGMENT_PREFIX = "k="
    private const val ALGORITHM = "HmacSHA256"
    private val CTR = "ctr".toByteArray(Charsets.US_ASCII)
    private val MAC = "mac".toByteArray(Charsets.US_ASCII)
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()

    fun newKey(random: SecureRandom = SecureRandom()) = ByteArray(KEY_BYTES).also(random::nextBytes)

    fun newNonce(random: SecureRandom = SecureRandom()) = ByteArray(NONCE_BYTES).also(random::nextBytes)

    fun encodeKey(key: ByteArray): String {
        require(key.size == KEY_BYTES)
        return encoder.encodeToString(key)
    }

    /** Decodes exactly 22 canonical base64url characters into a 16-byte key, or returns null. */
    fun decodeKey(text: String): ByteArray? {
        if (text.length != KEY_TEXT_LENGTH || !text.all(::isBase64Url)) return null
        val key = decoder.decode(text)
        return if (encoder.encodeToString(key) == text) key else null
    }

    /** The URL fragment body, `k=<key>` or `tab=<initialTab>&k=<key>`, appended to the QR URL after `#`. */
    fun fragment(key: ByteArray, initialTab: String? = null): String =
        if (initialTab == null) FRAGMENT_PREFIX + encodeKey(key)
        else "tab=$initialTab&${FRAGMENT_PREFIX}${encodeKey(key)}"

    /** Reads a key from `#k=<key>`, `k=<key>`, or `#tab=sync&k=<key>`, or returns null. */
    fun keyFromFragment(fragment: String): ByteArray? {
        val body = fragment.removePrefix("#")
        for (part in body.split('&')) {
            if (part.startsWith(FRAGMENT_PREFIX)) {
                return decodeKey(part.substring(FRAGMENT_PREFIX.length))
            }
        }
        return null
    }

    fun seal(key: ByteArray, nonce: ByteArray, plaintext: ByteArray): ByteArray {
        require(nonce.size == NONCE_BYTES && plaintext.size <= MAX_PLAINTEXT_BYTES)
        val mac = mac(key)
        val ciphertext = xorKeystream(mac, nonce, plaintext)
        val tag = tag(mac, nonce, ciphertext)
        return nonce + ciphertext + tag
    }

    /** Returns the plaintext, or null when the length is wrong or the tag does not verify. */
    fun unseal(key: ByteArray, sealed: ByteArray): ByteArray? {
        val length = sealed.size - NONCE_BYTES - TAG_BYTES
        if (length !in 0..MAX_PLAINTEXT_BYTES) return null
        val mac = mac(key)
        val nonce = sealed.copyOfRange(0, NONCE_BYTES)
        val ciphertext = sealed.copyOfRange(NONCE_BYTES, NONCE_BYTES + length)
        val tag = sealed.copyOfRange(NONCE_BYTES + length, sealed.size)
        if (!MessageDigest.isEqual(tag, tag(mac, nonce, ciphertext))) return null
        return xorKeystream(mac, nonce, ciphertext)
    }

    fun sealText(key: ByteArray, nonce: ByteArray, plaintext: ByteArray): String =
        encoder.encodeToString(seal(key, nonce, plaintext))

    fun unsealText(key: ByteArray, text: String): ByteArray? {
        if (!text.all(::isBase64Url)) return null
        val sealed = try {
            decoder.decode(text)
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (encoder.encodeToString(sealed) != text) return null
        return unseal(key, sealed)
    }

    /** Unseals a UTF-8 token straight into a [SyncSecret], wiping the intermediate bytes. */
    fun unsealSecret(key: ByteArray, text: String): SyncSecret? {
        val bytes = unsealText(key, text) ?: return null
        val chars = CharArray(bytes.size)
        try {
            val out = CharBuffer.wrap(chars)
            val result = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes), out, true)
            if (result.isError) return null
            return SyncSecret(chars.copyOf(out.position()))
        } finally {
            bytes.fill(0)
            chars.fill('\u0000')
        }
    }

    private fun isBase64Url(ch: Char) = ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '-' || ch == '_'

    private fun mac(key: ByteArray): Mac {
        require(key.size == KEY_BYTES)
        return Mac.getInstance(ALGORITHM).apply { init(SecretKeySpec(key, ALGORITHM)) }
    }

    private fun tag(mac: Mac, nonce: ByteArray, ciphertext: ByteArray): ByteArray {
        mac.update(MAC)
        mac.update(nonce)
        return mac.doFinal(ciphertext)
    }

    private fun xorKeystream(mac: Mac, nonce: ByteArray, input: ByteArray): ByteArray {
        val output = ByteArray(input.size)
        var counter = 0
        var offset = 0
        while (offset < input.size) {
            mac.update(CTR)
            mac.update(nonce)
            val block = mac.doFinal(byteArrayOf((counter ushr 24).toByte(), (counter ushr 16).toByte(), (counter ushr 8).toByte(), counter.toByte()))
            val end = minOf(offset + block.size, input.size)
            for (i in offset until end) output[i] = (input[i].toInt() xor block[i - offset].toInt()).toByte()
            offset = end
            counter++
        }
        return output
    }
}
