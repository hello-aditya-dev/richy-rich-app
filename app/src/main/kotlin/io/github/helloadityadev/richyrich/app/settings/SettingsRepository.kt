package io.github.helloadityadev.richyrich.app.settings

import io.github.helloadityadev.richyrich.core.database.repo.JournalRepository
import io.github.helloadityadev.richyrich.domain.model.Currencies
import io.github.helloadityadev.richyrich.domain.model.Currency
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * The ledger's bookkeeping preferences (Track 2.5, SETTINGS.md § "profile
 * of the ledger").
 *
 * PERSISTENCE LAYER — the database `settings` table, NOT SharedPreferences:
 * these values travel with the book, so a backup/restore carries them
 * (SETTINGS.md acceptance 1: "all settings persist across restart and
 * backup/restore"). The repository writes through [JournalRepository]
 * inside the same database the journal lives in.
 *
 * BASE CURRENCY is book-level state with an accounting meaning: it
 * defines the base unit every `amount_base_minor` posting is denominated
 * in. It is therefore set up-front (first run), and once ANY transaction
 * exists it can no longer change — re-basing would require re-interpreting
 * every historical base amount, which the product forbids ("never
 * reinterpret historical postings"). The gate below enforces exactly that.
 *
 * FORMAT preferences (locale tags, date style, first day of week) are
 * display-only: they never touch the journal, so they change freely.
 */
class SettingsRepository(
    private val repo: JournalRepository,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    /** Theme preference (SETTINGS.md § appearance). */
    enum class ThemeMode { SYSTEM, LIGHT, DARK }

    /** Haptic intensity (SETTINGS.md § appearance; reduce-motion respected by callers). */
    enum class Haptics { FULL, MINIMAL, OFF }

    /** Display formats previewed live in the settings rows. */
    data class LedgerProfile(
        val baseCurrency: String? = null,
        val localeTag: String = defaultLocaleTag(),
        val dateFormat: String = "medium",
        val firstDayOfWeek: Int = defaultFirstDayOfWeek(),
    ) {
        companion object {
            fun defaultLocaleTag(): String = Locale.getDefault().toLanguageTag().ifBlank { "en-IN" }

            /** java.util.Calendar.MONDAY=2 … SUNDAY=1; ISO 8217-style Mon=1..Sun=7. */
            fun defaultFirstDayOfWeek(): Int = 1
        }
    }

    data class BookState(
        val profile: LedgerProfile = LedgerProfile(),
        val theme: ThemeMode = ThemeMode.SYSTEM,
        val haptics: Haptics = Haptics.FULL,
        val lockTimeoutMinutes: Int = 0,
        val lastBackupAtMillis: Long? = null,
        val lastIntegrityCheckAtMillis: Long? = null,
    ) {
        val isBaseCurrencyChosen: Boolean get() = profile.baseCurrency != null
    }

    private val _state = MutableStateFlow(load())
    val state: StateFlow<BookState> = _state.asStateFlow()

    /** Reload from the database (e.g. after a restore swapped it in). */
    fun reload() {
        _state.value = load()
    }

    private fun load(): BookState {
        val profile =
            LedgerProfile(
                baseCurrency = setting(KEY_BASE_CURRENCY),
                localeTag = setting(KEY_LOCALE) ?: LedgerProfile.defaultLocaleTag(),
                dateFormat = setting(KEY_DATE_FORMAT) ?: "medium",
                firstDayOfWeek = setting(KEY_FIRST_DAY)?.toIntOrNull() ?: LedgerProfile.defaultFirstDayOfWeek(),
            )
        return BookState(
            profile = profile,
            theme = setting(KEY_THEME)?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: ThemeMode.SYSTEM,
            haptics = setting(KEY_HAPTICS)?.let { runCatching { Haptics.valueOf(it) }.getOrNull() } ?: Haptics.FULL,
            lockTimeoutMinutes = setting(KEY_LOCK_TIMEOUT)?.toIntOrNull() ?: 0,
            lastBackupAtMillis = setting(KEY_LAST_BACKUP)?.toLongOrNull(),
            lastIntegrityCheckAtMillis = setting(KEY_LAST_INTEGRITY)?.toLongOrNull(),
        )
    }

    private fun setting(key: String): String? = repo.setting(key)

    /** S-012: public read of a single settings value (onboarding cursor). */
    fun settingValue(key: String): String? = repo.setting(key)

    private fun put(
        key: String,
        value: String,
    ) {
        repo.setSetting(key, value)
        _state.value = load()
    }

    /**
     * One-time base-currency setup (first run / before the first account,
     * F-006). Fails once the book has any account: after that the base is
     * immutable for the life of the book. Returns false when refused.
     */
    fun chooseBaseCurrency(code: String): Boolean {
        if (repo.accountCount() > 0) return false
        val currency: Currency = runCatching { Currencies.forCode(code) }.getOrNull() ?: return false
        repo.seedCurrency(currency.code, currency.exponent, currency.symbol, currency.name)
        put(KEY_BASE_CURRENCY, currency.code)
        return true
    }

    val isBaseCurrencyLocked: Boolean get() = repo.accountCount() > 0

    fun setLocaleTag(tag: String) = put(KEY_LOCALE, tag)

    fun setDateFormat(style: String) = put(KEY_DATE_FORMAT, style)

    fun setFirstDayOfWeek(isoDay: Int) = put(KEY_FIRST_DAY, isoDay.toString())

    fun setTheme(mode: ThemeMode) = put(KEY_THEME, mode.name)

    fun setHaptics(level: Haptics) = put(KEY_HAPTICS, level.name)

    fun setLockTimeoutMinutes(minutes: Int) = put(KEY_LOCK_TIMEOUT, minutes.toString())

    /** S-012: the onboarding resume cursor (see OnboardingViewModel). */
    fun setOnboardingStep(stepKey: String) = put(KEY_ONBOARDING_STEP, stepKey)

    fun recordBackupCompleted() = put(KEY_LAST_BACKUP, clock().toString())

    fun recordIntegrityCheck() = put(KEY_LAST_INTEGRITY, clock().toString())

    companion object {
        const val KEY_BASE_CURRENCY = "book.base_currency"
        const val KEY_LOCALE = "book.locale_tag"
        const val KEY_DATE_FORMAT = "book.date_format"
        const val KEY_FIRST_DAY = "book.first_day_of_week"
        const val KEY_THEME = "app.theme"
        const val KEY_HAPTICS = "app.haptics"
        const val KEY_LOCK_TIMEOUT = "app.lock_timeout_minutes"
        const val KEY_ONBOARDING_STEP = "onboarding.step"
        const val KEY_LAST_BACKUP = "book.last_backup_at"
        const val KEY_LAST_INTEGRITY = "book.last_integrity_check_at"
    }
}
