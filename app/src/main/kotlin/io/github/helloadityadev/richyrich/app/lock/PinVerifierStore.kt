package io.github.helloadityadev.richyrich.app.lock

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * S-012: the minimal PIN-store surface the onboarding journey depends on
 * (interface seam so JVM tests can double it; the production
 * implementation below is unchanged).
 */
interface PinStore {
    fun setPin(pin: String)

    fun verifyPin(pin: String): Boolean

    fun isPinSet(): Boolean

    fun clear()
}

/**
 * PIN verification storage for Track 2.2 — design recorded as dev-repo
 * ADR-0002 (SECURITY_ARCHITECTURE.md § 2 "no plaintext secrets").
 *
 * What is stored (and what is NEVER stored):
 * - `wrapped_seed` — a random 32-byte seed, sealed AES-256-GCM under the
 *   Android Keystore key `rr-lock-pin` (StrongBox requested on P+). The
 *   seed is RANDOM, not derived from the PIN: a stolen preferences file
 *   carries zero PIN entropy and no offline brute-force accelerator.
 * - `pin_mac` — HMAC-SHA-256(seed, "richy-rich.pin.v1" + PIN).
 *   Verification = unwrap the seed via the Keystore, recompute, compare
 *   constant-time. The PIN itself is never written anywhere, never logged.
 * - Removing the lock deletes the Keystore key and the record together.
 *
 * Threat honesty (per the architecture's threat table): this boundary
 * stops the casual snooper; the data underneath is encrypted regardless,
 * and there is no escrow to attack here.
 */

class PinVerifierStore(
    context: Context,
    private val keystoreApi: KeystoreApi = RealKeystoreApi(),
) : PinStore {
    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Abstraction over the Android Keystore so tests can fake it. */
    interface KeystoreApi {
        fun generateKey(
            alias: String,
            strongBox: Boolean,
        )

        fun deleteKey(alias: String)

        fun keyExists(alias: String): Boolean
    }

    class RealKeystoreApi : KeystoreApi {
        override fun generateKey(
            alias: String,
            strongBox: Boolean,
        ) {
            val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            val specBuilder =
                KeyGenParameterSpec
                    .Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
            // StrongBox is an Android 9+ (API 28) capability; requested only
            // on devices that have it and guarded at the call site.
            if (strongBox && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                specBuilder.setIsStrongBoxBacked(true)
            }
            generator.init(specBuilder.build())
            generator.generateKey()
        }

        override fun deleteKey(alias: String) {
            val ks = keystore()
            if (ks.containsAlias(alias)) ks.deleteEntry(alias)
        }

        override fun keyExists(alias: String): Boolean = keystore().containsAlias(alias)

        private fun keystore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    }

    override fun isPinSet(): Boolean = prefs.contains(KEY_PIN_MAC) && keystoreApi.keyExists(KEY_ALIAS)

    /**
     * Sets (or replaces) the PIN: fresh random seed → sealed under the
     * Keystore key → store the HMAC. Both entries are written in one
     * commit so no half-set state can exist.
     */
    override fun setPin(pin: String) {
        require(pin.length in LockPolicy.MIN_PIN_LENGTH..LockPolicy.MAX_PIN_LENGTH) {
            "PIN length out of policy range"
        }
        val seed = newSeed()
        val sealed = seal(KEY_ALIAS, seed)
        val mac = macFor(seed, pin)
        prefs
            .edit()
            .putString(KEY_WRAPPED_SEED, toBase64(sealed))
            .putString(KEY_PIN_MAC, toBase64(mac))
            .apply()
    }

    /** Recompute + constant-time compare; false when anything is missing. */
    override fun verifyPin(pin: String): Boolean {
        val sealedText = prefs.getString(KEY_WRAPPED_SEED, null) ?: return false
        val storedMac = prefs.getString(KEY_PIN_MAC, null) ?: return false
        return try {
            val seed = open(KEY_ALIAS, fromBase64(sealedText))
            val candidate = macFor(seed, pin)
            constantTimeEquals(candidate, fromBase64(storedMac))
        } catch (_: Exception) {
            // GCM tag failure / key-missing → reject, never partial state
            false
        }
    }

    /** Destroys PIN material: Keystore key + record together. */
    override fun clear() {
        if (keystoreApi.keyExists(KEY_ALIAS)) keystoreApi.deleteKey(KEY_ALIAS)
        prefs.edit().clear().apply()
    }

    // --- crypto helpers (kept local; the class is the security boundary) ---

    private fun newSeed(): ByteArray = ByteArray(SEED_LENGTH).also { SecureRandom().nextBytes(it) }

    private fun macFor(
        seed: ByteArray,
        pin: String,
    ): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(seed, "HmacSHA256"))
        return mac.doFinal(LABEL.toByteArray(StandardCharsets.UTF_8) + pin.toByteArray(StandardCharsets.UTF_8))
    }

    private fun seal(
        alias: String,
        plaintext: ByteArray,
    ): ByteArray {
        ensureKey(alias)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey(alias))
        val iv = cipher.iv // GCM: fresh random 96-bit nonce per encryption
        return iv + cipher.doFinal(plaintext)
    }

    private fun open(
        alias: String,
        blob: ByteArray,
    ): ByteArray {
        val iv = blob.copyOfRange(0, NONCE_LENGTH)
        val sealed = blob.copyOfRange(NONCE_LENGTH, blob.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey(alias), GCMParameterSpec(TAG_BITS, iv))
        return cipher.doFinal(sealed)
    }

    private fun ensureKey(alias: String) {
        if (!keystoreApi.keyExists(alias)) {
            keystoreApi.generateKey(alias, Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
        }
    }

    private fun secretKey(alias: String): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val entry = ks.getEntry(alias, null) as KeyStore.SecretKeyEntry
        return entry.secretKey
    }

    private fun constantTimeEquals(
        a: ByteArray,
        b: ByteArray,
    ): Boolean {
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
        return diff == 0
    }

    private fun toBase64(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

    private fun fromBase64(text: String): ByteArray = Base64.decode(text, Base64.NO_WRAP)

    companion object {
        const val KEY_ALIAS = "rr-lock-pin"
        private const val PREFS_NAME = "rr_lock_prefs"
        private const val KEY_PIN_MAC = "pin_mac"
        private const val KEY_WRAPPED_SEED = "wrapped_seed"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val NONCE_LENGTH = 12
        private const val TAG_BITS = 128
        private const val SEED_LENGTH = 32
        private val LABEL = "richy-rich.pin.v1"

        /** Exposed for tests: a fully deterministic fake of the Keystore. */
        class FakeKeystoreApi : KeystoreApi {
            val aliases = mutableSetOf<String>()

            override fun generateKey(
                alias: String,
                strongBox: Boolean,
            ) {
                aliases += alias
            }

            override fun deleteKey(alias: String) {
                aliases -= alias
            }

            override fun keyExists(alias: String): Boolean = alias in aliases
        }
    }
}
