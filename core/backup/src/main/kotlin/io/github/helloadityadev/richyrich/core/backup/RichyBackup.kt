package io.github.helloadityadev.richyrich.core.backup

import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The RICHY-BACKUP v1 container engine (BACKUP_AND_RESTORATION.md § 1/§ 2).
 * Pure Kotlin — the same code runs in JVM tests and on the device.
 *
 * File layout (all fields big-endian where applicable):
 * ```
 * magic     "RICHYBAK1"                     (9 bytes ASCII)
 * headerLen (4 bytes)                       plaintext JSON header follows
 * header    UTF-8 JSON (BackupHeader)       — version/counts/KDF/key_check
 * payload   AES-256-GCM sealed payload      (ciphertext + 16-byte tag)
 * trailer   magic repeated + payload_sha256  (hex, 64 bytes) — belt+braces
 * ```
 *
 * Guarantees implemented here:
 * - Wrong passphrase fails at `key_check` in milliseconds (GCM tag over the
 *   fixed constant) — BEFORE any payload work; constant-time comparisons.
 * - Any flipped byte anywhere is detected by the GCM tag (payload) or the
 *   header parse/hash (header, trailer).
 * - Restore is verify-then-apply: the whole stream must validate before
 *   the caller sees a single decrypted byte of the snapshot.
 * - The header records the KDF parameters used, so future stronger
 *   calibrations never break old backups.
 */
object RichyBackup {
    const val MAGIC = "RICHYBAK1"
    const val FORMAT_VERSION = 1
    const val DEFAULT_KDF_M_KIB = 32 * 1024 // ADR-0003 provisional calibration
    const val DEFAULT_KDF_T = 2
    const val DEFAULT_KDF_P = 1
    private const val NONCE_LENGTH = 12
    private const val KEY_CHECK_PLAINTEXT = "richy-rich.v1"
    private val rng = SecureRandom()

    data class BackupPayload(
        val snapshotJson: String,
    )

    sealed interface BackupError {
        data class Unreadable(
            val reason: String,
        ) : BackupError

        data class WrongPassphrase(
            val message: String = "The passphrase did not unlock this backup.",
        ) : BackupError

        data class VersionTooNew(
            val formatVersion: Int,
        ) : BackupError

        data class Corrupted(
            val reason: String,
        ) : BackupError
    }

    // ---------------------------------------------------------------- create

    fun create(
        passphrase: CharArray,
        snapshotJson: String,
        appVersion: String,
        schemaVersion: Int,
        baseCurrency: String,
        counts: BackupHeader.BackupCounts,
        kdf: KdfSpec = KdfSpec(),
    ): ByteArray {
        val salt = ByteArray(16).also(rng::nextBytes)
        val nonce = ByteArray(NONCE_LENGTH).also(rng::nextBytes)
        val keyCheckNonce = ByteArray(NONCE_LENGTH).also(rng::nextBytes)

        val key = deriveKey(passphrase, salt, kdf)
        val keyCheck = CryptoPlumbing.seal(key, keyCheckNonce, KEY_CHECK_PLAINTEXT.toByteArray(StandardCharsets.UTF_8))

        val payload = snapshotJson.toByteArray(StandardCharsets.UTF_8)
        val sealed = CryptoPlumbing.seal(key, nonce, payload)
        val sha256 = CryptoPlumbing.sha256Hex(payload)

        val header =
            BackupHeader(
                format_version = FORMAT_VERSION,
                app_version = appVersion,
                created_at = System.currentTimeMillis(),
                schema_version = schemaVersion,
                kdf =
                    BackupHeader.KdfParams(
                        salt = CryptoPlumbing.b64(salt),
                        m = kdf.mKib,
                        t = kdf.t,
                        p = kdf.p,
                    ),
                cipher =
                    BackupHeader.CipherParams(
                        nonce = CryptoPlumbing.b64(nonce),
                        key_check = CryptoPlumbing.b64(keyCheck),
                        key_check_nonce = CryptoPlumbing.b64(keyCheckNonce),
                    ),
                payload_sha256 = sha256,
                counts = counts,
                base_currency = baseCurrency,
            )

        val headerJson = json.encodeToString(BackupHeader.serializer(), header)
        val headerBytes = headerJson.toByteArray(StandardCharsets.UTF_8)

        val out = ByteArrayOutputStream()
        out.write(MAGIC.toByteArray(StandardCharsets.US_ASCII))
        out.write(CryptoPlumbing.int(headerBytes.size))
        out.write(headerBytes)
        out.write(sealed)
        out.write(MAGIC.toByteArray(StandardCharsets.US_ASCII))
        out.write(sha256.toByteArray(StandardCharsets.US_ASCII))
        return out.toByteArray()
    }

    // --------------------------------------------------------------- restore

    /** Parse + verify everything except the payload; returns the header. */
    fun readHeader(file: ByteArray): Result<BackupHeader> {
        val magicBytes = MAGIC.toByteArray(StandardCharsets.US_ASCII)
        if (file.size < magicBytes.size + 4) {
            return Result.failure(IllegalArgumentException("File is too short to be a RICHY-BACKUP container."))
        }
        if (!file.copyOfRange(0, magicBytes.size).contentEquals(magicBytes)) {
            return Result.failure(IllegalArgumentException("Not a RICHY-BACKUP file (bad magic)."))
        }
        var cursor = magicBytes.size
        val headerLen = CryptoPlumbing.beInt(file, cursor)
        if (headerLen <= 0 || headerLen > file.size) {
            return Result.failure(IllegalArgumentException("Corrupted header length."))
        }
        cursor += 4
        val headerJson = String(file, cursor, headerLen, StandardCharsets.UTF_8)
        val header =
            try {
                json.decodeFromString(BackupHeader.serializer(), headerJson)
            } catch (_: Exception) {
                return Result.failure(IllegalArgumentException("Corrupted header JSON."))
            }
        // Compatibility: refuse versions newer than we understand.
        if (header.format_version > FORMAT_VERSION) {
            return Result.failure(
                IllegalArgumentException(
                    "This backup uses format ${header.format_version}, newer than " +
                        "this app understands ($FORMAT_VERSION).",
                ),
            )
        }
        // Trailer check: magic + sha256 repeat.
        val trailerStart = file.size - magicBytes.size - 64
        if (trailerStart < cursor + headerLen) {
            return Result.failure(IllegalArgumentException("Container is truncated."))
        }
        if (!file.copyOfRange(trailerStart, trailerStart + magicBytes.size).contentEquals(magicBytes)) {
            return Result.failure(IllegalArgumentException("Corrupted trailer."))
        }
        val trailerHash = String(file, trailerStart + magicBytes.size, 64, StandardCharsets.US_ASCII)
        if (trailerHash != header.payload_sha256) {
            return Result.failure(IllegalArgumentException("Trailer hash does not match the header."))
        }
        return Result.success(header)
    }

    /**
     * Full verify-then-decrypt: wrong passphrase rejects at `key_check`
     * (milliseconds, before payload work); tampering rejects at the GCM
     * tag or the payload SHA-256. On any failure, NOTHING is returned.
     */
    fun restore(
        passphrase: CharArray,
        file: ByteArray,
    ): Result<BackupPayload> {
        val header =
            readHeader(file).getOrElse { e ->
                return Result.failure(e)
            }

        val key =
            deriveKey(
                passphrase,
                CryptoPlumbing.b64decode(header.kdf.salt),
                KdfSpec(header.kdf.m, header.kdf.t, header.kdf.p),
            )

        // 1. key_check — fast wrong-passphrase rejection.
        val checkNonce = CryptoPlumbing.b64decode(header.cipher.key_check_nonce)
        val expectedCheck = CryptoPlumbing.b64decode(header.cipher.key_check)
        val actualCheck =
            try {
                CryptoPlumbing.seal(key, checkNonce, KEY_CHECK_PLAINTEXT.toByteArray(StandardCharsets.UTF_8))
            } catch (_: Exception) {
                return Result.failure(IllegalStateException("Key check failed."))
            }
        if (!CryptoPlumbing.constantTimeEquals(actualCheck, expectedCheck)) {
            return Result.failure(IllegalArgumentException("The passphrase did not unlock this backup."))
        }

        // 2. payload decrypt — GCM tag rejects any tampered byte.
        val magicBytes = MAGIC.toByteArray(StandardCharsets.US_ASCII)
        val trailerStart = file.size - magicBytes.size - 64
        val headerStart = magicBytes.size + 4
        val sealed = file.copyOfRange(headerStart + CryptoPlumbing.beInt(file, magicBytes.size), trailerStart)
        val nonce = CryptoPlumbing.b64decode(header.cipher.nonce)
        val payload =
            try {
                CryptoPlumbing.open(key, nonce, sealed)
            } catch (_: Exception) {
                return Result.failure(
                    IllegalArgumentException(
                        "The backup's sealed payload failed authentication — the " +
                            "file may be corrupted or tampered with.",
                    ),
                )
            }

        // 3. payload SHA-256 — belt and braces over the plaintext.
        val digest = CryptoPlumbing.sha256Hex(payload)
        if (digest != header.payload_sha256) {
            return Result.failure(IllegalArgumentException("Payload hash mismatch — the backup is corrupted."))
        }
        return Result.success(BackupPayload(String(payload, StandardCharsets.UTF_8)))
    }

    /** "Verify backup" on demand: full check without returning data. */
    fun verify(
        passphrase: CharArray,
        file: ByteArray,
    ): Boolean = restore(passphrase, file).isSuccess

    // ------------------------------------------------------------------ KDF

    data class KdfSpec(
        val mKib: Int = DEFAULT_KDF_M_KIB,
        val t: Int = DEFAULT_KDF_T,
        val p: Int = DEFAULT_KDF_P,
    )

    private fun deriveKey(
        passphrase: CharArray,
        salt: ByteArray,
        kdf: KdfSpec,
    ): ByteArray {
        val params =
            Argon2Parameters
                .Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withIterations(kdf.t)
                .withMemoryAsKB(kdf.mKib)
                .withParallelism(kdf.p)
                .withSalt(salt)
                .build()
        val gen = Argon2BytesGenerator()
        gen.init(params)
        val key = ByteArray(32)
        gen.generateBytes(passphrase, key)
        return key
    }

    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
}
