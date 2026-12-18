package io.github.helloadityadev.richyrich.di

import android.content.Context
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.github.helloadityadev.richyrich.core.database.RichyRichDatabase
import io.github.helloadityadev.richyrich.core.database.repo.JournalRepository
import javax.inject.Singleton

/**
 * Track 2.1 Hilt wiring (app level only — APPLICATION_STRUCTURE.md § DI).
 *
 * One file-backed SQLite database, one [JournalRepository] over it. The
 * driver is SQLDelight's AndroidX `SupportSQLiteOpenHelper` driver: no
 * vendored native library, framework SQLite per API level, and the
 * generated schema object drives create + forward migrations (the same
 * `.sqm` chain CI verifies with `verifyMigrations`).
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
    ): RichyRichDatabase =
        RichyRichDatabase(
            AndroidSqliteDriver(
                schema = RichyRichDatabase.Schema,
                context = context,
                name = DATABASE_NAME,
            ),
        )

    @Provides
    @Singleton
    fun provideJournalRepository(database: RichyRichDatabase): JournalRepository = JournalRepository(database)
}
