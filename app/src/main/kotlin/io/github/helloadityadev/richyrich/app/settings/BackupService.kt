package io.github.helloadityadev.richyrich.app.settings

import android.content.Context
import android.net.Uri
import io.github.helloadityadev.richyrich.core.backup.BackupHeader
import io.github.helloadityadev.richyrich.core.backup.RichyBackup
import io.github.helloadityadev.richyrich.core.database.repo.JournalRepository
import io.github.helloadityadev.richyrich.domain.engine.Journal
import io.github.helloadityadev.richyrich.domain.model.AccountType
import io.github.helloadityadev.richyrich.domain.model.Side
import io.github.helloadityadev.richyrich.domain.model.Txn
import io.github.helloadityadev.richyrich.domain.model.TxnType
import java.io.File

/**
 * The app-facing backup service (Track 2.5 § D "Data"): wires the Track
 * 2.4 RICHY-BACKUP container engine to the REAL database and Android's
 * Storage Access Framework (document picker + content URIs — no broad
 * storage permissions; the app holds none).
 *
 * Backup = export the live journal → seal into the container → stream to
 * the user-picked SAF document.
 * Restore = read the SAF document → verify the whole container → preview
 * metadata (counts, base currency, date range from the header — no
 * decryption needed) → on explicit confirmation ATOMICALLY rebuild the
 * database beside the current one and swap it in. A failed restore leaves
 * the current book byte-identical (BACKUP_AND_RESTORATION.md § 2 step 4).
 */
class BackupService(
    private val context: Context,
    private val repo: JournalRepository,
) {
    /** Export the live journal through the pure domain engine's snapshot form. */
    fun snapshotJson(): String {
        val journal = Journal(baseCurrency())
        repo.accountRows().forEach { row ->
            journal.addAccount(row.name, AccountType.valueOf(row.type.uppercase()), row.currencyCode)
        }
        val byTxn = repo.postingsByTxn()
        repo.postedTxnRows().forEach { t ->
            val txn =
                Txn(
                    guid = t.guid,
                    date = t.dateLocal,
                    txnType = TxnType.valueOf(t.txnType.uppercase()),
                    idempotencyKey = t.idempotencyKey,
                    status = t.status,
                    seq = t.seq,
                    note = t.note,
                    voidReason = t.voidReason,
                    reverses = t.reversesGuid,
                    refunds = t.refundsGuid,
                    supersedes = t.supersedesGuid,
                    postings =
                        byTxn[t.id].orEmpty().map { p ->
                            io.github.helloadityadev.richyrich.domain.model.Posting(
                                txn = t.guid,
                                account = p.accountName,
                                side = if (p.side == "debit") Side.DEBIT else Side.CREDIT,
                                amountNative = p.amountMinor,
                                currency = p.currencyCode,
                                amountBase = p.amountBaseMinor,
                            )
                        },
                )
            journal.txns.add(txn)
            journal.byGuid[t.guid] = txn
            val key = t.idempotencyKey
            if (key != null) journal.byKey[key] = txn
        }
        return io.github.helloadityadev.richyrich.core.backup.BackupPayloadCodec
            .encode(journal.export())
    }

    fun baseCurrency(): String = repo.setting(SettingsRepository.KEY_BASE_CURRENCY) ?: "INR"

    fun counts(): BackupHeader.BackupCounts =
        BackupHeader.BackupCounts(
            accounts = repo.accountCount().toInt(),
            txns = repo.countTxns().toInt(),
            postings = repo.countPostings().toInt(),
        )

    fun schemaVersion(): Int = 1 // SQLDelight schema v0.2 == version 1 baseline

    fun appVersion(): String = context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0"

    /** Create the container bytes for the current book. */
    fun createBackup(
        passphrase: CharArray,
        kdf: RichyBackup.KdfSpec = RichyBackup.KdfSpec(),
    ): ByteArray =
        RichyBackup.create(
            passphrase = passphrase,
            snapshotJson = snapshotJson(),
            appVersion = appVersion(),
            schemaVersion = schemaVersion(),
            baseCurrency = baseCurrency(),
            counts = counts(),
            kdf = kdf,
        )

    /** Read (and verify structure, versions, hashes of) a picked backup's header — no passphrase needed. */
    fun readHeader(bytes: ByteArray): Result<BackupHeader> = RichyBackup.readHeader(bytes)

    /** Fully verify + decrypt; returns the snapshot JSON for the restore preview/apply. */
    fun verifyAndDecrypt(
        passphrase: CharArray,
        bytes: ByteArray,
    ): Result<String> = RichyBackup.restore(passphrase, bytes).map { it.snapshotJson }

    /**
     * Apply a verified snapshot to the LIVE database ATOMICALLY: the new
     * book is rebuilt beside the current one in a scratch database, then
     * swapped in a single rename. Any failure leaves the current book
     * untouched.
     */
    fun applyRestore(snapshotJson: String): Boolean {
        val snapshot =
            io.github.helloadityadev.richyrich.core.backup.BackupPayloadCodec
                .decode(snapshotJson)
        val journal = Journal.import(snapshot)
        return repo.rebuildFromJournal(journal)
    }

    // -- SAF streaming -----------------------------------------------------------

    fun writeToUri(
        uri: Uri,
        bytes: ByteArray,
    ): Boolean = context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } != null

    fun readFromUri(uri: Uri): ByteArray? = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }

    /** List of account row names used by the export above (name/type/currency only). */
    data class AccountRow(
        val name: String,
        val type: String,
        val currencyCode: String,
    )

    companion object {
        /** The app's private database file (for the atomic swap path). */
        const val DATABASE_NAME = "richy-rich.db"
    }
}
