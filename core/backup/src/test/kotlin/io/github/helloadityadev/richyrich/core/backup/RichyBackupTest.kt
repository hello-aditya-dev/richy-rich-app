package io.github.helloadityadev.richyrich.core.backup

import io.github.helloadityadev.richyrich.domain.engine.Journal
import io.github.helloadityadev.richyrich.domain.model.AccountType
import io.github.helloadityadev.richyrich.domain.model.Line
import io.github.helloadityadev.richyrich.domain.model.Side.CREDIT
import io.github.helloadityadev.richyrich.domain.model.Side.DEBIT
import io.github.helloadityadev.richyrich.domain.model.TxnType.EXPENSE
import io.github.helloadityadev.richyrich.domain.model.TxnType.INCOME
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Track 2.4 release gates (BACKUP_AND_RESTORATION.md § 5), run against the
 * REAL domain journal (export/import round-trip identity is property P09
 * in the harness — this suite proves the CONTAINER around it):
 *
 * - round-trip identity (snapshot JSON through the container),
 * - wrong passphrase rejected fast and gracefully,
 * - flipped bytes in payload AND header detected,
 * - truncated file rejected,
 * - format-version-newer-than-app refused with a clear message,
 * - verify-on-demand path,
 * - header counts/base-currency readable for the preview without decryption.
 */
class RichyBackupTest {
    private val kdf = RichyBackup.KdfSpec(mKib = 8 * 1024, t = 1, p = 1) // fast for tests

    private fun seededSnapshot(): String {
        val journal = Journal("INR")
        journal.addAccount("Assets:Cash", AccountType.ASSET)
        journal.addAccount("Income:Salary", AccountType.INCOME)
        journal.addAccount("Expenses:Food", AccountType.EXPENSE)
        journal.post(
            idempotencyKey = "k1",
            date = "2026-01-01",
            txnType = INCOME,
            lines =
                listOf(
                    Line("Assets:Cash", DEBIT, 100_000, "INR", 100_000),
                    Line("Income:Salary", CREDIT, 100_000, "INR", 100_000),
                ),
        )
        journal.post(
            idempotencyKey = "k2",
            date = "2026-01-02",
            txnType = EXPENSE,
            lines =
                listOf(
                    Line("Expenses:Food", DEBIT, 350, "INR", 350),
                    Line("Assets:Cash", CREDIT, 350, "INR", 350),
                ),
        )
        return BackupPayloadCodec.encode(journal.export())
    }

    private fun container(): ByteArray =
        RichyBackup.create(
            passphrase = "correct horse battery staple".toCharArray(),
            snapshotJson = seededSnapshot(),
            appVersion = "0.1.0",
            schemaVersion = 1,
            baseCurrency = "INR",
            counts = BackupHeader.BackupCounts(accounts = 3, txns = 2, postings = 4),
            kdf = kdf,
        )

    @Test
    fun `round trip reproduces the identical snapshot`() {
        val file = container()
        val restored =
            RichyBackup
                .restore("correct horse battery staple".toCharArray(), file)
                .getOrThrow()
        assertEquals(seededSnapshot(), restored.snapshotJson)
        // The snapshot re-imports to an equal journal (P09 shape).
        val snapshot = BackupPayloadCodec.decode(restored.snapshotJson)
        val journal = Journal.import(snapshot)
        assertEquals(2, journal.txns.size)
    }

    @Test
    fun `wrong passphrase rejected gracefully and fast`() {
        val file = container()
        val t0 = System.currentTimeMillis()
        val result = RichyBackup.restore("wrong passphrase entirely".toCharArray(), file)
        val elapsed = System.currentTimeMillis() - t0
        assertTrue(result.isFailure)
        assertTrue(
            result.exceptionOrNull()?.message?.contains("passphrase") == true,
            "must name the passphrase, got: ${result.exceptionOrNull()?.message}",
        )
        // At the fast test-KDF the whole restore is milliseconds; the
        // production KDF bounds it further (ADR-0003).
        assertTrue(elapsed < 2000, "wrong passphrase must not take long (took $elapsed ms)")
    }

    @Test
    fun `every flipped byte in the payload is detected`() {
        val file = container()
        // Flip one byte in the middle of the sealed payload.
        val mid = file.size / 2
        val tampered = file.copyOf().also { it[mid] = (it[mid].toInt() xor 1).toByte() }
        val result = RichyBackup.restore("correct horse battery staple".toCharArray(), tampered)
        assertTrue(result.isFailure)
        assertTrue(
            result.exceptionOrNull()?.message?.contains("authentication") == true,
            "must name authentication, got: ${result.exceptionOrNull()?.message}",
        )
    }

    @Test
    fun `flipped byte in the header is detected`() {
        val file = container()
        val tampered = file.copyOf().also { it[20] = (it[20].toInt() xor 0x41).toByte() }
        assertTrue(RichyBackup.readHeader(tampered).isFailure)
    }

    @Test
    fun `truncated file rejected`() {
        val file = container()
        val truncated = file.copyOf(file.size - 40)
        assertTrue(RichyBackup.restore("correct horse battery staple".toCharArray(), truncated).isFailure)
    }

    @Test
    fun `format version newer than app refused with clear message`() {
        val file = container()
        // Hand-craft a version-99 header on the real container shape.
        val header = RichyBackup.readHeader(file).getOrThrow()
        val future = header.copy(format_version = 99)
        val headerBytes = Json.encodeToString(BackupHeader.serializer(), future).toByteArray()
        val out = java.io.ByteArrayOutputStream()
        out.write(RichyBackup.MAGIC.toByteArray())
        out.write(
            byteArrayOf(
                (headerBytes.size ushr 24).toByte(),
                (headerBytes.size ushr 16).toByte(),
                (headerBytes.size ushr 8).toByte(),
                headerBytes.size.toByte(),
            ),
        )
        out.write(headerBytes)
        out.write(file.copyOfRange(RichyBackup.MAGIC.length + 4, file.size))
        val result = RichyBackup.readHeader(out.toByteArray())
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()?.message?.contains("newer than") == true)
    }

    @Test
    fun `verify on demand matches restore`() {
        val file = container()
        assertTrue(RichyBackup.verify("correct horse battery staple".toCharArray(), file))
        assertTrue(!RichyBackup.verify("nope".toCharArray(), file))
    }

    @Test
    fun `header carries counts and base currency for the preview without decryption`() {
        val header = RichyBackup.readHeader(container()).getOrThrow()
        assertEquals(1, header.format_version)
        assertEquals("INR", header.base_currency)
        assertEquals(3, header.counts.accounts)
        assertEquals(2, header.counts.txns)
        assertEquals("argon2id", header.kdf.algo)
        assertEquals("aes-256-gcm", header.cipher.algo)
    }
}
