package com.georgebuilds.tvhome.pilot

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.KeyInfo
import android.system.ErrnoException
import android.system.Os
import android.util.AtomicFile
import com.georgebuilds.tvhome.core.profilesync.SyncSecret
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

/**
 * Device-local encrypted credential storage backed by AndroidKeyStore AES-256 GCM.
 *
 * Ciphertext is bound to a canonical source identity via GCM AAD and written atomically to
 * `noBackupFilesDir/sync/credential.bin` (0600). There is intentionally no plaintext fallback:
 * key generation failures store nothing, and decryption failures delete both blob and key alias
 * and report [ReadResult.NeedsReentry].
 */
internal class SecretBox internal constructor(
    private val dir: File,
    private val alias: String = DEFAULT_ALIAS,
) {
    constructor(context: Context) : this(
        dir = File(context.applicationContext.noBackupFilesDir, SYNC_DIR),
        alias = DEFAULT_ALIAS,
    )

    enum class ProtectionLevel(val value: String) {
        HARDWARE("hardware"),
        SOFTWARE("software"),
        UNKNOWN("unknown"),
    }

    sealed interface SaveResult {
        data class Saved(val protection: ProtectionLevel) : SaveResult
        data object KeyUnavailable : SaveResult
        data object WriteFailed : SaveResult
    }

    sealed interface ReadResult {
        data class Found(val secret: SyncSecret) : ReadResult
        data object Absent : ReadResult
        data object NeedsReentry : ReadResult
    }

    private val blobFile = File(dir, CREDENTIAL_FILE)
    private val atomicFile = AtomicFile(blobFile)

    fun hasBlob(): Boolean = synchronized(lock) { blobFile.isFile }

    fun save(sourceIdentity: String, secret: SyncSecret): SaveResult = synchronized(lock) {
        if (sourceIdentity.isEmpty()) return@synchronized SaveResult.KeyUnavailable
        val plaintext = secret.reveal().toByteArray(Charsets.UTF_8)
        if (plaintext.isEmpty()) return@synchronized SaveResult.KeyUnavailable

        var iv: ByteArray? = null
        var ciphertext: ByteArray? = null
        try {
            val cipher = try {
                initEncryptCipher(getOrCreateKey(), sourceIdentity)
            } catch (_: GeneralSecurityException) {
                deleteAliasQuietly()
                initEncryptCipher(generateKey(), sourceIdentity)
            } catch (_: ProviderException) {
                deleteAliasQuietly()
                initEncryptCipher(generateKey(), sourceIdentity)
            }
            iv = cipher.iv
            if (iv == null || iv.size != IV_BYTES) {
                return@synchronized SaveResult.KeyUnavailable
            }
            ciphertext = cipher.doFinal(plaintext)
            if (ciphertext == null || ciphertext.size < TAG_BYTES) {
                return@synchronized SaveResult.KeyUnavailable
            }
            val payload = ByteArray(1 + IV_BYTES + ciphertext.size)
            try {
                payload[0] = FORMAT_VERSION
                System.arraycopy(iv, 0, payload, 1, IV_BYTES)
                System.arraycopy(ciphertext, 0, payload, 1 + IV_BYTES, ciphertext.size)
                if (!writeBlobAtomically(payload)) {
                    return@synchronized SaveResult.WriteFailed
                }
            } finally {
                payload.fill(0)
            }
            SaveResult.Saved(protectionLevelLocked())
        } catch (_: GeneralSecurityException) {
            SaveResult.KeyUnavailable
        } catch (_: ProviderException) {
            SaveResult.KeyUnavailable
        } catch (_: IOException) {
            SaveResult.WriteFailed
        } finally {
            plaintext.fill(0)
            iv?.fill(0)
            ciphertext?.fill(0)
        }
    }

    fun read(sourceIdentity: String): ReadResult = synchronized(lock) {
        if (!blobFile.isFile) return@synchronized ReadResult.Absent
        if (sourceIdentity.isEmpty()) {
            clearLocked()
            return@synchronized ReadResult.NeedsReentry
        }

        val payload = try {
            if (blobFile.length() > MAX_BLOB_BYTES) {
                clearLocked()
                return@synchronized ReadResult.NeedsReentry
            }
            atomicFile.readFully()
        } catch (_: IOException) {
            clearLocked()
            return@synchronized ReadResult.NeedsReentry
        }

        if (payload.size < MIN_BLOB_BYTES || payload.size > MAX_BLOB_BYTES || payload[0] != FORMAT_VERSION) {
            payload.fill(0)
            clearLocked()
            return@synchronized ReadResult.NeedsReentry
        }

        val iv = payload.copyOfRange(1, 1 + IV_BYTES)
        val ciphertext = payload.copyOfRange(1 + IV_BYTES, payload.size)
        var plaintext: ByteArray? = null
        try {
            val key = loadExistingKey() ?: run {
                clearLocked()
                return@synchronized ReadResult.NeedsReentry
            }
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            cipher.updateAAD(aadBytes(sourceIdentity))
            plaintext = cipher.doFinal(ciphertext)
            if (plaintext == null || plaintext.isEmpty()) {
                clearLocked()
                return@synchronized ReadResult.NeedsReentry
            }
            ReadResult.Found(decodeUtf8Secret(plaintext))
        } catch (_: GeneralSecurityException) {
            clearLocked()
            ReadResult.NeedsReentry
        } catch (_: ProviderException) {
            clearLocked()
            ReadResult.NeedsReentry
        } catch (_: CharacterCodingException) {
            clearLocked()
            ReadResult.NeedsReentry
        } catch (_: IOException) {
            clearLocked()
            ReadResult.NeedsReentry
        } finally {
            payload.fill(0)
            iv.fill(0)
            ciphertext.fill(0)
            plaintext?.fill(0)
        }
    }

    fun protectionLevel(): ProtectionLevel = synchronized(lock) { protectionLevelLocked() }

    fun clear() = synchronized(lock) { clearLocked() }

    fun clearForDisconnect(): Boolean = synchronized(lock) {
        runCatching {
            atomicFile.delete()
            val keyStore = openKeyStore()
            if (keyStore.containsAlias(alias)) keyStore.deleteEntry(alias)
            !blobFile.exists() && !File(blobFile.path + ".bak").exists() && !File(blobFile.path + ".new").exists()
        }.getOrDefault(false)
    }

    private fun clearLocked() {
        runCatching { atomicFile.delete() }
        deleteAliasQuietly()
    }

    private fun protectionLevelLocked(): ProtectionLevel = try {
        val key = loadExistingKey() ?: return ProtectionLevel.UNKNOWN
        val factory = SecretKeyFactory.getInstance(key.algorithm, ANDROID_KEYSTORE)
        val info = factory.getKeySpec(key, KeyInfo::class.java) as? KeyInfo ?: return ProtectionLevel.UNKNOWN
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            when (info.securityLevel) {
                KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT,
                KeyProperties.SECURITY_LEVEL_STRONGBOX,
                -> ProtectionLevel.HARDWARE
                KeyProperties.SECURITY_LEVEL_SOFTWARE -> ProtectionLevel.SOFTWARE
                else -> ProtectionLevel.UNKNOWN
            }
        } else {
            legacyProtectionLevel(info)
        }
    } catch (_: GeneralSecurityException) {
        ProtectionLevel.UNKNOWN
    } catch (_: ProviderException) {
        ProtectionLevel.UNKNOWN
    } catch (_: IOException) {
        ProtectionLevel.UNKNOWN
    }

    @Suppress("DEPRECATION")
    private fun legacyProtectionLevel(info: KeyInfo): ProtectionLevel =
        if (info.isInsideSecureHardware) ProtectionLevel.HARDWARE else ProtectionLevel.SOFTWARE

    private fun openKeyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private fun loadExistingKey(): SecretKey? {
        val keyStore = openKeyStore()
        if (!keyStore.containsAlias(alias)) return null
        return keyStore.getKey(alias, null) as? SecretKey
    }

    private fun getOrCreateKey(): SecretKey = loadExistingKey() ?: generateKey()

    private fun generateKey(): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(KEY_BITS)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private fun initEncryptCipher(key: SecretKey, sourceIdentity: String): Cipher =
        Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.ENCRYPT_MODE, key)
            updateAAD(aadBytes(sourceIdentity))
        }

    private fun deleteAliasQuietly() {
        runCatching {
            val keyStore = openKeyStore()
            if (keyStore.containsAlias(alias)) {
                keyStore.deleteEntry(alias)
            }
        }
    }

    private fun writeBlobAtomically(payload: ByteArray): Boolean {
        if (!dir.exists() && !dir.mkdirs()) return false
        chmodQuietly(dir, DIR_MODE)
        var stream: FileOutputStream? = null
        return try {
            stream = atomicFile.startWrite()
            fchmodQuietly(stream, FILE_MODE)
            stream.write(payload)
            stream.flush()
            atomicFile.finishWrite(stream)
            stream = null
            chmodQuietly(blobFile, FILE_MODE)
            true
        } catch (_: IOException) {
            stream?.let { runCatching { atomicFile.failWrite(it) } }
            false
        }
    }

    private fun chmodQuietly(file: File, mode: Int) {
        try {
            Os.chmod(file.path, mode)
        } catch (_: ErrnoException) {
        }
    }

    private fun fchmodQuietly(stream: FileOutputStream, mode: Int) {
        try {
            Os.fchmod(stream.fd, mode)
        } catch (_: ErrnoException) {
        } catch (_: IOException) {
        }
    }

    private fun aadBytes(sourceIdentity: String): ByteArray =
        (AAD_PREFIX + sourceIdentity).toByteArray(Charsets.UTF_8)

    private fun decodeUtf8Secret(bytes: ByteArray): SyncSecret {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val decoded: CharBuffer = decoder.decode(ByteBuffer.wrap(bytes))
        val chars = CharArray(decoded.remaining())
        decoded.get(chars)
        if (decoded.hasArray()) {
            decoded.array().fill('\u0000')
        }
        return SyncSecret(chars)
    }

    internal companion object {
        const val DEFAULT_ALIAS = "mirror.sync.credential.v1"
        const val SYNC_DIR = "sync"
        const val CREDENTIAL_FILE = "credential.bin"
        const val FORMAT_VERSION: Byte = 0x01
        const val AAD_PREFIX = "mirror-sync-v1|"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_BITS = 256
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
        private const val TAG_BYTES = TAG_BITS / 8
        private const val MIN_BLOB_BYTES = 1 + IV_BYTES + TAG_BYTES
        private const val MAX_BLOB_BYTES = 8 * 1024
        private const val DIR_MODE = 0b111_000_000 // 0700
        private const val FILE_MODE = 0b110_000_000 // 0600
        private val lock = Any()
    }
}
