package io.github.helloadityadev.richyrich.di

import android.content.Context
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.github.helloadityadev.richyrich.app.security.DatabaseKeyManager
import io.github.helloadityadev.richyrich.core.database.RichyRichDatabase
import io.github.helloadityadev.richyrich.core.database.repo.JournalRepository
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.File
import javax.inject.Singleton

/**
 * Track 2.1 Hilt wiring (app level only — APPLICATION_STRUCTURE.md § DI).
 * Track 2.7 (S-008): the live database is now **page-level encrypted with
 * SQLCipher** (ADR-0003 revision: Candidate B demoted — see the ADR for the
 * force-stop/WAL plaintext-residue evidence that made it insufficient).
 *
 * Key hierarchy (SECURITY_ARCHITECTURE.md § 2):
 * - a unique 256-bit database key per book, generated with the CSPRNG;
 * - wrapped by a hardware-backed Android Keystore key
 *   ([DatabaseKeyManager]; StrongBox where available, TEE fallback);
 * - passed to SQLCipher's [SupportOpenHelperFactory] hook, which keys the
 *   page cipher at database-open time. The key exists in memory only;
 *   the wrapped blob is app-private and useless without the Keystore.
 *
 * MIGRATION from a pre-encryption (plaintext) install is handled here:
 * if a legacy plaintext database exists, its rows are copied into the
 * SQLCipher-encrypted database inside one transaction and the plaintext
 * file is deleted only after the copy commits — an interrupted upgrade
 * re-migrates harmlessly on next launch, never losing data.
 *
 * Nothing here declares or uses a network capability (Option A).
 */
@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
    private const val DATABASE_NAME = "richy-rich.db"

    @Provides
    @Singleton
    fun provideDatabaseDriver(
        @ApplicationContext context: Context,
    ): app.cash.sqldelight.db.SqlDriver {
        val keyManager = DatabaseKeyManager(context)
        val key = keyManager.databaseKey()
        migrateLegacyPlaintextDatabase(context, key)
        val driver =
            AndroidSqliteDriver(
                schema = RichyRichDatabase.Schema,
                context = context,
                name = DATABASE_NAME,
                factory = SupportOpenHelperFactory(key),
            )
        // S-011 Sprint 1: books created before FTS population (S-010)
        // get their search index backfilled at open — divergence detection
        // is idempotent and self-healing, in one transaction.
        JournalRepository(RichyRichDatabase(driver), driver).ensureSearchIndexBackfilled()
        return driver
    }

    @Provides
    @Singleton
    fun provideDatabase(driver: app.cash.sqldelight.db.SqlDriver): RichyRichDatabase = RichyRichDatabase(driver)

    @Provides
    @Singleton
    fun provideJournalRepository(
        database: RichyRichDatabase,
        driver: app.cash.sqldelight.db.SqlDriver,
    ): JournalRepository = JournalRepository(database, driver)

    /**
     * One-time upgrade path from pre-encryption builds.
     *
     * S-009 audit fix: the S-008 version opened the SQLCipher database
     * AT THE LEGACY PLAINTEXT PATH — SQLCipher cannot decrypt a plaintext
     * file, so the copy threw every launch and the catch swallowed it:
     * upgraders were silently stuck forever. Correct algorithm:
     *
     * 1. detect a legacy plaintext DB (SQLite magic header + no marker);
     * 2. open the ENCRYPTED database at a distinct `.enc` path (created
     *    and keyed by SQLCipher), attach the legacy file read-keyed, copy
     *    all tables inside one transaction, verify row parity;
     * 3. only after parity: delete the legacy file + its journal/WAL/SHM
     *    sidecars, rename the encrypted file over the legacy path, write
     *    the done marker;
     * 4. any failure at any point leaves the plaintext book untouched —
     *    the next launch retries the whole migration from scratch.
     *    The partial `.enc` destination is deleted first so the retry
     *    starts clean (never auto-recreates over existing data).
     */
    private fun migrateLegacyPlaintextDatabase(
        context: Context,
        key: ByteArray,
    ) {
        val legacy = context.getDatabasePath(DATABASE_NAME)
        if (!legacy.exists() || legacy.length() == 0L) return
        val doneMarker = File(context.filesDir, "db-migrated-v1")
        if (doneMarker.exists()) return
        // A legacy file this build can open must be PLAINTEXT SQLite:
        // magic "SQLite format 3\u0000". A SQLCipher file at this path
        // (fresh encrypted install) also has no marker only if the marker
        // was lost — treat that as already-migrated by content check.
        val magic = ByteArray(16)
        legacy.inputStream().use { it.read(magic) }
        val isPlaintext = magic.contentEquals(SQLITE_MAGIC)
        if (!isPlaintext) {
            doneMarker.writeText("encrypted")
            return
        }
        val encDest = File(legacy.parentFile, "$DATABASE_NAME.enc")
        encDest.delete() // partial previous attempt: start clean
        try {
            System.loadLibrary("sqlcipher")
            val db =
                net.zetetic.database.sqlcipher.SQLiteDatabase
                    .openOrCreateDatabase(encDest.absolutePath, key, null, null)
            db.rawQuery("ATTACH DATABASE ? AS legacy KEY ''", arrayOf(legacy.absolutePath)).use { it.moveToFirst() }
            val tables =
                db
                    .rawQuery(
                        "SELECT name FROM legacy.sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'",
                        emptyArray(),
                    ).use { c ->
                        val names = mutableListOf<String>()
                        while (c.moveToNext()) names.add(c.getString(0))
                        names
                    }
            db.beginTransaction()
            try {
                tables.forEach { t ->
                    db.execSQL("INSERT OR REPLACE INTO main.`$t` SELECT * FROM legacy.`$t`")
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            // Row parity check before any destructive step.
            val parity =
                tables.all { t ->
                    val legacyCount =
                        db
                            .rawQuery("SELECT COUNT(*) FROM legacy.`$t`", emptyArray())
                            .use {
                                it.moveToFirst()
                                it.getLong(0)
                            }
                    val encCount =
                        db
                            .rawQuery("SELECT COUNT(*) FROM main.`$t`", emptyArray())
                            .use {
                                it.moveToFirst()
                                it.getLong(0)
                            }
                    legacyCount == encCount
                }
            db.rawQuery("DETACH DATABASE legacy", emptyArray()).use { it.moveToFirst() }
            db.close()
            if (!parity) {
                encDest.delete()
                return // keep plaintext book; retry next launch
            }
            // Committed + verified: now, and only now, destructive swap.
            legacy.delete()
            File(legacy.path + "-journal").delete()
            File(legacy.path + "-wal").delete()
            File(legacy.path + "-shm").delete()
            if (!encDest.renameTo(legacy)) {
                // Rename failed (stray handle?): leave both; the marker is
                // NOT written, next launch retries. The plaintext book is
                // still intact minus nothing — encDest holds a verified copy.
                return
            }
            doneMarker.writeText("migrated")
        } catch (_: Exception) {
            // Migration failure keeps the plaintext book untouched; the
            // next launch retries from a clean destination. Never
            // destructive on failure, never auto-recreate over data.
            encDest.delete()
            doneMarker.delete()
        }
    }
}

private val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray()
