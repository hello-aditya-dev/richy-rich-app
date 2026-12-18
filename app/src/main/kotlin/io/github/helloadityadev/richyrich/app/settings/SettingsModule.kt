package io.github.helloadityadev.richyrich.app.settings

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.github.helloadityadev.richyrich.core.backup.IntegritySelfCheck
import io.github.helloadityadev.richyrich.core.database.repo.JournalRepository
import javax.inject.Singleton

/**
 * Track 2.5 Hilt wiring: the settings stack is app-scoped singletons over
 * the existing [JournalRepository]/database (the settings TABLE is the
 * persistence — one source of truth that travels with the book).
 */
@Module
@InstallIn(SingletonComponent::class)
object SettingsModule {
    @Provides
    @Singleton
    fun provideSettingsRepository(repo: JournalRepository): SettingsRepository = SettingsRepository(repo)

    @Provides
    @Singleton
    fun provideBackupService(
        @ApplicationContext context: Context,
        repo: JournalRepository,
    ): BackupService = BackupService(context, repo)

    @Provides
    @Singleton
    fun provideIntegritySelfCheck(
        db: io.github.helloadityadev.richyrich.core.database.RichyRichDatabase,
    ): IntegritySelfCheck = IntegritySelfCheck(db)
}
