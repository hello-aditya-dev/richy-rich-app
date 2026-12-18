package io.github.helloadityadev.richyrich.core.database.spike

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.helloadityadev.richyrich.core.database.RichyRichDatabase
import io.github.helloadityadev.richyrich.core.database.repo.JournalRepository
import io.github.helloadityadev.richyrich.domain.model.Posting
import io.github.helloadityadev.richyrich.domain.model.Side.CREDIT
import io.github.helloadityadev.richyrich.domain.model.Side.DEBIT
import io.github.helloadityadev.richyrich.domain.model.Txn
import io.github.helloadityadev.richyrich.domain.model.TxnType.EXPENSE
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters
import java.io.File
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test

/**
 * Track 2.3 encryption spike (ADR-0003) — the MEASUREMENT harness, not a
 * pass/fail gate. What it measures on the machine that runs it:
 *
 *  1. whole-file AES-256-GCM encrypt+decrypt throughput over a 10k-entry
 *     seeded journal (Candidate B's open/close cost);
 *  2. Argon2id derivation at the architecture's initial calibration
 *     (m=64 MiB, t=3, p=1) and at the provisional recalibration
 *     (m=32 MiB, t=2, p=1) — the backup-passphrase KDF;
 *  3. SQLite steady-state query cost on the plain file (what Candidate B
 *     leaves untouched and Candidate A pays per page).
 *
 * Numbers print to stdout and are recorded in ADR-0003. On the sandbox
 * JVM they are BASELINES; the owner runs the same suite on the reference
 * low-end device for the binding numbers (methodology in the ADR).
 */
class EncryptionSpikeTest {
    @Test
    fun `measure whole-file AES-256-GCM and Argon2id baselines`() {
        // --- seed a 10k-entry journal on a real file-backed SQLite DB ---
        val dbFile = File.createTempFile("rr-spike", ".db")
        val driver = JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}")
        val db = RichyRichDatabase(driver)
        RichyRichDatabase.Schema.create(driver)
        val repo = JournalRepository(db, driver)
        repo.seedCurrency("INR", 2, "₹", "Indian Rupee")
        val accountIds =
            mapOf(
                "Assets:Cash" to repo.addAccount("Assets:Cash", "asset", "cash", "INR"),
                "Expenses:Food" to repo.addAccount("Expenses:Food", "expense", null, "INR"),
            )

        val t0 = now()
        repeat(10_000) { i ->
            val date = "2026-%02d-%02dT%02d:00:00".format(1 + (i % 12), 1 + (i % 28), i % 24)
            val amount = (i % 900 + 100).toLong()
            val txn =
                Txn(
                    guid = UUID.randomUUID().toString(),
                    date = date,
                    txnType = EXPENSE,
                    idempotencyKey = UUID.randomUUID().toString(),
                    note = "spike $i",
                    postings =
                        listOf(
                            Posting("g$i", "Expenses:Food", DEBIT, amount, "INR", amount),
                            Posting("g$i", "Assets:Cash", CREDIT, amount, "INR", amount),
                        ),
                )
            repo.post(txn, accountIds)
        }
        val seedMillis = now() - t0
        val dbBytes = dbFile.length()
        driver.close()

        // --- 1. whole-file AES-256-GCM round trip (Candidate B core cost) ---
        val key = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val plain = dbFile.readBytes()

        val tSeal = now()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        val sealed = cipher.doFinal(plain)
        val sealMillis = now() - tSeal

        val tOpen = now()
        val openCipher = Cipher.getInstance("AES/GCM/NoPadding")
        openCipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        val roundTripped = openCipher.doFinal(sealed)
        val openMillis = now() - tOpen
        check(roundTripped.contentEquals(plain))

        // --- 2. Argon2id at both calibrations ---
        fun argon2id(
            mKib: Int,
            t: Int,
            p: Int,
        ): Long {
            val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val params =
                Argon2Parameters
                    .Builder(Argon2Parameters.ARGON2_id)
                    .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                    .withIterations(t)
                    .withMemoryAsKB(mKib)
                    .withParallelism(p)
                    .withSalt(salt)
                    .build()
            val gen = Argon2BytesGenerator()
            gen.init(params)
            val out = ByteArray(32)
            val start = now()
            gen.generateBytes("correct horse battery staple".toCharArray(), out)
            return now() - start
        }

        val argon2Full = argon2id(mKib = 65_536, t = 3, p = 1)
        val argon2Calibrated = argon2id(mKib = 32_768, t = 2, p = 1)

        // --- 3. steady-state query cost on the plain file ---
        val driver2 = JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}")
        val db2 = RichyRichDatabase(driver2)
        val tQ = now()
        val count = db2.txnQueries.countTxns().executeAsOne()
        val queryMillis = now() - tQ
        driver2.close()
        dbFile.delete()

        println(
            """
            SPIKE-RESULTS (machine: JVM ${System.getProperty("os.arch")}):
              seeded journal        : 10_000 entries, $dbBytes bytes (seed took $seedMillis ms)
              AES-256-GCM seal      : $sealMillis ms for $dbBytes bytes (${"%.2f".format(
                dbBytes.toDouble() / 1024 / 1024,
            )} MB)
              AES-256-GCM open      : $openMillis ms
              round-trip integrity  : OK
              Argon2id m=64MiB t=3  : $argon2Full ms  (architecture's initial calibration)
              Argon2id m=32MiB t=2  : $argon2Calibrated ms  (proposed recalibration)
              countTxns on plain db : $queryMillis ms for $count rows
            """.trimIndent(),
        )
    }

    private fun now(): Long = System.currentTimeMillis()
}
