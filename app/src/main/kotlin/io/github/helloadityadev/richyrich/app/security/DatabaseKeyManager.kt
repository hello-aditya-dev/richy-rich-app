package io.github.helloadityadev.richyrich.app.security

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Track 2.7 production wiring: the database key hierarchy.
 *
 * Key relationship (SECURITY_ARCHITECTURE.md § 2, S-008 directive § 7):
 * - The DATABASE KEY is a random 256-bit AES key, unique per book,
 *   generated with the CSPRNG once on first database creation.
 * - It is wrapped (encrypted) by an Android-Keystore hardware-backed
 *   key (StrongBox where available, TEE-Keystore fallback documented),
 *   stored app-private in `EncryptedKeyFile`.
 * - The user-passphrase BACKUP KEY (RICHY-BACKUP, Argon2id) is a
 *   SEPARATE key with a separate purpose: backups are portable across
 *   devices; the database key is device-bound and never leaves.
 * - The Keystore wrap means key material never exists in plaintext
 *   preferences/files; a wrapped blob without the Keystore alias is
 *   useless on another device (honest device-restore story: users
 *   restore from their passphrase backup, which re-seeds a fresh
 *   database key on the new device).
 */
class DatabaseKeyManager(
    private val context: Context,
) {
    /** Keystore alias for the wrapping key. */
    private val keystoreAlias = "richy-rich-db-wrap"

    /** Wrapped key blob file, app-private. */
    private val keyFile get() = java.io.File(context.filesDir, "dbkey.bin")

    /** 12-byte GCM IV prefix + wrapped key, base64 lines avoided: raw bytes. */
    data class WrappedKey(
        val iv: ByteArray,
        val wrapped: ByteArray,
    )

    /**
     * Returns the (unwrapped) database key, creating and persisting the
     * wrapped pair on first use. Result stays in memory only; the caller
     * passes it to SQLCipher's open hook and never persists it raw.
     */
    @Synchronized
    fun databaseKey(): ByteArray =
        if (keyFile.exists()) {
            unwrap(readKeyFile())
        } else {
            val fresh = ByteArray(KEY_LENGTH_BYTES).also(SecureRandom()::nextBytes)
            writeKeyFile(wrap(fresh))
            fresh
        }

    /** True when the wrapped key blob exists and unwraps with the current Keystore key. */
    @Synchronized
    fun isKnown(): Boolean =
        keyFile.exists() &&
            runCatching { unwrap(readKeyFile()) }.isSuccess

    /** Deletes the wrapped blob (used only after a confirmed, deliberate reset). */
    @Synchronized
    fun destroy() {
        keyFile.delete()
    }

    // -- wrap/unwrap -----------------------------------------------------------

    private fun wrappingKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getKey(keystoreAlias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec =
            KeyGenParameterSpec
                .Builder(keystoreAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .apply {
                    if (Build.VERSION.SDK_INT >= 28) {
                        try {
                            setIsStrongBoxBacked(true)
                        } catch (_: java.security.ProviderException) {
                            // No StrongBox on this device: fall back to the
                            // TEE-backed Keystore (documented fallback).
                        }
                    }
                }.build()
        generator.init(spec)
        return generator.generateKey()
    }

    private fun wrap(plain: ByteArray): WrappedKey {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, wrappingKey())
        val wrapped = cipher.doFinal(plain)
        return WrappedKey(cipher.iv, wrapped)
    }

    private fun unwrap(wrapped: WrappedKey): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, wrappingKey(), GCMParameterSpec(128, wrapped.iv))
        return cipher.doFinal(wrapped.wrapped)
    }

    // -- persistence -------------------------------------------------------------

    private fun readKeyFile(): WrappedKey {
        val bytes = keyFile.readBytes()
        require(bytes.size > IV_LENGTH) { "wrapped key file corrupt" }
        return WrappedKey(bytes.copyOfRange(0, IV_LENGTH), bytes.copyOfRange(IV_LENGTH, bytes.size))
    }

    private fun writeKeyFile(wrapped: WrappedKey) {
        val out = wrapped.iv + wrapped.wrapped
        val tmp = java.io.File(keyFile.parentFile, keyFile.name + ".tmp")
        tmp.writeBytes(out)
        if (!tmp.renameTo(keyFile)) {
            tmp.delete()
            throw java.io.IOException("key file rename failed")
        }
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_LENGTH = 12
        private const val KEY_LENGTH_BYTES = 32 // 256-bit database key
    }
}
