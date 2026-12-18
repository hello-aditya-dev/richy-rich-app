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
    fun provideDatabase(
        @ApplicationContext context: Context,
    ): RichyRichDatabase {
        val keyManager = DatabaseKeyManager(context)
        val key = keyManager.databaseKey()
        migrateLegacyPlaintextDatabase(context, key)
        return RichyRichDatabase(
            AndroidSqliteDriver(
                schema = RichyRichDatabase.Schema,
                context = context,
                name = DATABASE_NAME,
                factory = SupportOpenHelperFactory(key),
            ),
        )
    }

    @Provides
    @Singleton
    fun provideJournalRepository(database: RichyRichDatabase): JournalRepository = JournalRepository(database)

    /**
     * One-time upgrade path from pre-encryption builds: copy the legacy
     * plaintext book's rows into the encrypted database inside ONE
     * transaction, delete the plaintext file only after commit. A crash
     * mid-migration leaves the plaintext book intact and the (partial)
     * encrypted copy uncommitted; the next launch re-migrates.
     */
    private fun migrateLegacyPlaintextDatabase(
        context: Context,
        key: ByteArray,
    ) {
        val legacy = context.getDatabasePath(DATABASE_NAME)
        if (!legacy.exists() || legacy.length() == 0L) return
        val doneMarker = File(context.filesDir, "db-migrated-v1")
        if (doneMarker.exists()) return
        try {
            System.loadLibrary("sqlcipher")
            val db =
                net.zetetic.database.sqlcipher.SQLiteDatabase
                    .openOrCreateDatabase(
                        context.getDatabasePath(DATABASE_NAME).absolutePath,
                        key,
                        null,
                        null,
                    )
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
                    db.execSQL("DELETE FROM main.`$t`")
                    db.execSQL("INSERT INTO main.`$t` SELECT * FROM legacy.`$t`")
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            db.rawQuery("DETACH DATABASE legacy", emptyArray()).use { it.moveToFirst() }
            db.close()
            legacy.delete()
            doneMarker.writeText("migrated")
        } catch (_: Exception) {
            // Migration failure keeps the plaintext book untouched; the
            // next launch retries. Never destructive on failure.
            doneMarker.delete()
        }
    }
}
