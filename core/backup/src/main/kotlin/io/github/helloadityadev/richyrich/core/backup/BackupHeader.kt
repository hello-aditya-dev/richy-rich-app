package io.github.helloadityadev.richyrich.core.backup

import kotlinx.serialization.Serializable

/**
 * RICHY-BACKUP v1 header — PLAINTEXT JSON, UTF-8 (BACKUP_AND_RESTORATION.md
 * § 1): readable before any expensive work. The key_check blob verifies
 * the passphrase in milliseconds without touching the payload.
 */
@Serializable
data class BackupHeader(
    val format_version: Int = 1,
    val app_version: String,
    val created_at: Long,
    val schema_version: Int,
    val kdf: KdfParams,
    val cipher: CipherParams,
    val payload_sha256: String,
    val counts: BackupCounts,
    /** base currency — powers the restore preview without decryption. */
    val base_currency: String,
) {
    @Serializable
    data class KdfParams(
        val algo: String = "argon2id",
        /** Base64 16-byte per-backup salt. */
        val salt: String,
        val m: Int,
        val t: Int,
        val p: Int,
    )

    @Serializable
    data class CipherParams(
        val algo: String = "aes-256-gcm",
        /** Base64 12-byte fresh nonce. */
        val nonce: String,
        /**
         * Base64 GCM tag over the FIXED plaintext constant "richy-rich.v1"
         * with a key_check nonce — a wrong passphrase fails here in
         * milliseconds instead of after a full payload decryption.
         */
        val key_check: String,
        /** Base64 nonce used for the key_check seal. */
        val key_check_nonce: String,
    )

    @Serializable
    data class BackupCounts(
        val accounts: Int,
        val txns: Int,
        val postings: Int,
    )

    companion object {
        const val FORMAT_VERSION = 1
    }
}
