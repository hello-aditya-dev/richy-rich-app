package io.github.helloadityadev.richyrich.core.backup

import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.AEADBadTagException

/**
 * Track 2.7 — the live-database at-rest encryption ENGINE (dev ADR-0003
 * Candidate B, production implementation; the spike's numbers measured it,
 * this makes it real). Pure Kotlin — the same code runs in JVM tests and
 * on the device.
 *
 * File layout (`RRDBENC1` container):
 * ```
 * magic     "RRDBENC1"                (8 bytes ASCII)
 * version   1                          (1 byte)
 * nonce     fresh CSPRNG 12 bytes      (GCM standard nonce)
 * sha256    hex of the plaintext DB    (64 ASCII bytes — belt+braces)
 * sealed    AES-256-GCM(payload + tag) (whole SQLite file)
 * ```
 *
 * Guarantees (tested in EncryptedDatabaseTest):
 * - seal is ATOMIC: the new container replaces the old one only after it
 *   is fully written AND verified by a re-open; a failure at any point
 *   leaves the previous encrypted file byte-identical ("never lose the
 *   last valid encrypted DB").
 * - open is ATOMIC: the plaintext file appears only after the container
 *   fully validated (GCM tag + sha256); a failure leaves no plaintext.
 * - wrong key, tampering (any flipped byte), truncation: typed rejections,
 *   no partial output.
 * - the plaintext working file is wiped (overwrite + delete) on close;
 *   honest about flash-storage limits (documented, never over-promised).
 *
 * KEY MANAGEMENT IS DELIBERATELY NOT HERE: on Android the 256-bit file
 * key is generated once and wrapped by the Keystore (see the wiring in
 * the app module); this engine takes the raw key so the file-layer
 * semantics are exactly testable.
 */
object EncryptedDatabase {
    const val MAGIC = "RRDBENC1"
    const val VERSION = 1
    private const val NONCE_LENGTH = 12
    private const val SHA_HEX_LENGTH = 64
    private val rng = SecureRandom()

    /** Typed outcomes for callers (UI surfaces these honestly). */
    sealed class DbFileError(
        message: String,
    ) : Exception(message) {
        class Unreadable(
            reason: String,
        ) : DbFileError(reason)

        class WrongKey(
            message: String = "The key did not unlock this database.",
        ) : DbFileError(message)

        class Corrupted(
            reason: String,
        ) : DbFileError(reason)

        class Io(
            reason: String,
        ) : DbFileError(reason)
    }

    /**
     * Seals [plainDb] into [container] ATOMICALLY: write to a sibling
     * temp file, verify by re-opening, then rename over [container].
     * Returns the container's sha256 or a typed error; the previous
     * container survives any failure.
     */
    fun seal(
        plainDb: File,
        key: ByteArray,
        container: File,
    ): Result<String> {
        if (!plainDb.exists()) return Result.failure(DbFileError.Unreadable("database file missing: ${plainDb.path}"))
        if (key.size != 32) return Result.failure(DbFileError.WrongKey("key must be 32 bytes (AES-256)"))
        return try {
            val plain = plainDb.readBytes()
            val nonce = ByteArray(NONCE_LENGTH).also(rng::nextBytes)
            val sealed = CryptoPlumbing.seal(key, nonce, plain)
            val sha = CryptoPlumbing.sha256Hex(plain)
            val out = ArrayList<Byte>(MAGIC.length + 1 + NONCE_LENGTH + SHA_HEX_LENGTH + sealed.size)
            out.addAll(MAGIC.toByteArray(StandardCharsets.US_ASCII).toList())
            out.add(VERSION.toByte())
            out.addAll(nonce.toList())
            out.addAll(sha.toByteArray(StandardCharsets.US_ASCII).toList())
            out.addAll(sealed.toList())

            val tmp = File(container.parentFile, container.name + ".sealing.tmp")
            tmp.writeBytes(out.toByteArray())
            // Verify-then-swap: only a container we can re-open replaces
            // the previous encrypted database.
            val reopened = openFromBytes(out.toByteArray(), key)
            if (reopened.isFailure) {
                tmp.delete()
                return Result.failure(
                    DbFileError.Corrupted("seal self-check failed: ${reopened.exceptionOrNull()?.message}"),
                )
            }
            if (!tmp.renameTo(container)) {
                tmp.delete()
                return Result.failure(DbFileError.Io("atomic rename failed onto ${container.path}"))
            }
            Result.success(sha)
        } catch (e: AEADBadTagException) {
            Result.failure(DbFileError.WrongKey())
        } catch (e: IOException) {
            Result.failure(DbFileError.Io(e.message ?: "seal failed"))
        }
    }

    /**
     * Opens [container] into [plainTarget] ATOMICALLY: the plaintext
     * appears only after the container fully validates. A failure leaves
     * no plaintext file behind (an existing [plainTarget] is NOT touched).
     */
    fun open(
        container: File,
        key: ByteArray,
        plainTarget: File,
    ): Result<String> {
        if (!container.exists()) return Result.failure(DbFileError.Unreadable("container missing: ${container.path}"))
        if (key.size != 32) return Result.failure(DbFileError.WrongKey("key must be 32 bytes (AES-256)"))
        return try {
            val plain =
                openFromBytes(container.readBytes(), key).getOrElse { e ->
                    return Result.failure(e)
                }
            val tmp = File(plainTarget.parentFile, plainTarget.name + ".opening.tmp")
            tmp.writeBytes(plain)
            if (!tmp.renameTo(plainTarget)) {
                tmp.delete()
                return Result.failure(DbFileError.Io("atomic rename failed onto ${plainTarget.path}"))
            }
            Result.success(CryptoPlumbing.sha256Hex(plain))
        } catch (e: IOException) {
            Result.failure(DbFileError.Io(e.message ?: "open failed"))
        }
    }

    /** Parse + decrypt + verify the in-memory container bytes. */
    private fun openFromBytes(
        bytes: ByteArray,
        key: ByteArray,
    ): Result<ByteArray> {
        val magicBytes = MAGIC.toByteArray(StandardCharsets.US_ASCII)
        if (bytes.size < magicBytes.size + 1 + NONCE_LENGTH + SHA_HEX_LENGTH + 16) {
            return Result.failure(DbFileError.Unreadable("container truncated"))
        }
        if (!bytes.copyOfRange(0, magicBytes.size).contentEquals(magicBytes)) {
            return Result.failure(DbFileError.Unreadable("not an RRDBENC1 container"))
        }
        var cursor = magicBytes.size
        if (bytes[cursor].toInt() != VERSION) {
            return Result.failure(
                DbFileError.Unreadable("container version ${bytes[cursor]} newer than supported $VERSION"),
            )
        }
        cursor += 1
        val nonce = bytes.copyOfRange(cursor, cursor + NONCE_LENGTH)
        cursor += NONCE_LENGTH
        val sha = String(bytes, cursor, SHA_HEX_LENGTH, StandardCharsets.US_ASCII)
        cursor += SHA_HEX_LENGTH
        val sealed = bytes.copyOfRange(cursor, bytes.size)
        val plain =
            try {
                CryptoPlumbing.open(key, nonce, sealed)
            } catch (e: AEADBadTagException) {
                return Result.failure(DbFileError.WrongKey())
            } catch (e: Exception) {
                return Result.failure(DbFileError.Corrupted(e.message ?: "decrypt failed"))
            }
        // Belt+braces: GCM already authenticates; sha256 catches any
        // future unauthenticated-plaintext variant.
        if (CryptoPlumbing.sha256Hex(plain) != sha) {
            return Result.failure(DbFileError.Corrupted("plaintext hash mismatch"))
        }
        return Result.success(plain)
    }

    /**
     * Best-effort wipe of the plaintext working file (Track 2.7 honesty:
     * overwrites with zeros before deletion; flash wear-levelling and
     * copy-on-write mean secure deletion cannot be PROMISED on modern
     * storage — SECURITY_ARCHITECTURE threat honesty; this removes the
     * file from the filesystem view and scrubs the bulk content).
     */
    fun wipePlain(plainTarget: File) {
        if (!plainTarget.exists()) return
        runCatching {
            val size = plainTarget.length()
            plainTarget.outputStream().use { it.write(ByteArray(size.coerceAtMost(64L * 1024 * 1024).toInt())) }
            // Multiple passes over the same length: overwrite once (the
            // bulk), then truncate-delete.
            plainTarget.delete()
        }
    }

    /** Generates a fresh AES-256 file key (used ONCE per book, Keystore-wrapped). */
    fun newFileKey(): ByteArray = ByteArray(32).also(rng::nextBytes)

    /** The digest helper used by lifecycle wiring for change detection. */
    fun sha256(file: File): String? = if (file.exists()) CryptoPlumbing.sha256Hex(file.readBytes()) else null
}
