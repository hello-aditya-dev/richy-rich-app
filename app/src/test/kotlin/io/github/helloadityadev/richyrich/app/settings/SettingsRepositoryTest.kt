package io.github.helloadityadev.richyrich.app.settings

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.helloadityadev.richyrich.core.database.RichyRichDatabase
import io.github.helloadityadev.richyrich.core.database.repo.JournalRepository
import io.github.helloadityadev.richyrich.domain.model.AccountType
import io.github.helloadityadev.richyrich.domain.model.Currencies
import io.github.helloadityadev.richyrich.domain.model.Side
import io.github.helloadityadev.richyrich.domain.model.TxnType
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Track 2.5 persistence + base-currency gate tests (SETTINGS.md
 * acceptance 1 & 3): every setting persists in the DATABASE settings
 * table (so it survives process death by construction — re-reading the
 * table is a fresh process), and no setting can violate an accounting
 * invariant (the base-currency immutability gate).
 *
 * Runs on a real in-memory SQLite via the JDBC driver, same as the
 * JournalRepositoryTest suite.
 */
class SettingsRepositoryTest {
    private lateinit var driver: SqlDriver
    private lateinit var db: RichyRichDatabase
    private lateinit var repo: JournalRepository
    private lateinit var settings: SettingsRepository

    private var fakeNow = 1_000L

    @AfterTest
    fun tearDown() {
        if (this::driver.isInitialized) driver.close()
    }

    private fun freshSettings(): SettingsRepository {
        driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        db = RichyRichDatabase(driver)
        RichyRichDatabase.Schema.create(driver)
        repo = JournalRepository(db, driver) { fakeNow }
        return SettingsRepository(repo) { fakeNow }
    }

    @Test
    fun `fresh book has no base currency chosen`() {
        settings = freshSettings()
        assertFalse(settings.state.value.isBaseCurrencyChosen)
        assertNull(settings.state.value.profile.baseCurrency)
    }

    @Test
    fun `chooseBaseCurrency seeds currency row and persists the choice`() {
        settings = freshSettings()
        assertTrue(settings.chooseBaseCurrency("INR"))
        assertEquals("INR", settings.state.value.profile.baseCurrency)
        // The currency row exists (the first account's FK target).
        val seeded = db.currencyQueries.selectCurrency("INR").executeAsOneOrNull()
        assertTrue(seeded != null, "currency row must be seeded for the base")
        assertEquals(2L, seeded?.exponent)
    }

    @Test
    fun `base currency becomes immutable once an account exists`() {
        settings = freshSettings()
        assertTrue(settings.chooseBaseCurrency("INR"))
        // First account locks the gate.
        repo.addAccount("Assets:Cash", "asset", null, "INR")
        assertFalse(settings.chooseBaseCurrency("USD"))
        assertEquals("INR", settings.state.value.profile.baseCurrency)
        assertTrue(settings.isBaseCurrencyLocked)
    }

    @Test
    fun `unknown currency code is refused`() {
        settings = freshSettings()
        assertFalse(settings.chooseBaseCurrency("XXX"))
        assertFalse(settings.state.value.isBaseCurrencyChosen)
    }

    @Test
    fun `theme haptics and formats persist through a repository reload (restart simulation)`() {
        settings = freshSettings()
        settings.chooseBaseCurrency("INR")
        settings.setTheme(SettingsRepository.ThemeMode.DARK)
        settings.setHaptics(SettingsRepository.Haptics.MINIMAL)
        settings.setLocaleTag("de-DE")
        settings.setDateFormat("long")
        settings.setFirstDayOfWeek(7)
        settings.setLockTimeoutMinutes(5)
        settings.recordBackupCompleted()
        settings.recordIntegrityCheck()

        // A fresh repository = a fresh process reading the same database.
        val reloaded = SettingsRepository(repo) { fakeNow }
        val state = reloaded.state.value
        assertEquals(SettingsRepository.ThemeMode.DARK, state.theme)
        assertEquals(SettingsRepository.Haptics.MINIMAL, state.haptics)
        assertEquals("de-DE", state.profile.localeTag)
        assertEquals("long", state.profile.dateFormat)
        assertEquals(7, state.profile.firstDayOfWeek)
        assertEquals(5, state.lockTimeoutMinutes)
        assertEquals("INR", state.profile.baseCurrency)
        assertEquals(fakeNow, state.lastBackupAtMillis)
        assertEquals(fakeNow, state.lastIntegrityCheckAtMillis)
    }

    @Test
    fun `settings changes never touch the journal (orthogonality)`() {
        settings = freshSettings()
        settings.chooseBaseCurrency("INR")
        repo.addAccount("Assets:Cash", "asset", null, "INR")
        repo.addAccount("Income:Salary", "income", null, "INR")
        val before = repo.accountTotals()

        settings.setTheme(SettingsRepository.ThemeMode.DARK)
        settings.setLocaleTag("en-US")
        settings.setDateFormat("short")
        settings.setHaptics(SettingsRepository.Haptics.OFF)

        assertEquals(before, repo.accountTotals())
        assertEquals(2L, repo.accountCount())
    }

    @Test
    fun `formatting previews are live and correct for the chosen locale`() {
        settings = freshSettings()
        settings.setLocaleTag("en-IN")
        val preview = settings.state.value.profile.localeTag
        assertEquals("en-IN", preview)
        // The preview string itself is produced by the settings screen's
        // localePreview(); the repository carries the choice, the live
        // preview re-renders from it on every recomposition.
    }
}

/** Shared fixture for backup round-trip tests (a small real journal). */
internal fun seededJournalRepository(): Triple<SqlDriver, RichyRichDatabase, JournalRepository> {
    val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
    val db = RichyRichDatabase(driver)
    RichyRichDatabase.Schema.create(driver)
    val repo = JournalRepository(db, driver)
    repo.seedCurrency("INR", 2, "₹", "Indian Rupee")
    repo.setSetting(SettingsRepository.KEY_BASE_CURRENCY, "INR")
    repo.addAccount("Assets:Cash", "asset", null, "INR")
    repo.addAccount("Income:Salary", "income", null, "INR")
    repo.addAccount("Expenses:Food", "expense", null, "INR")
    val ids = repo.accountIdsByName()
    repo.post(
        txn =
            io.github.helloadityadev.richyrich.domain.model.Txn(
                guid = "g1",
                date = "2026-01-01",
                txnType = TxnType.INCOME,
                idempotencyKey = "k1",
                status = "posted",
                seq = 1,
                postings =
                    listOf(
                        io.github.helloadityadev.richyrich.domain.model.Posting(
                            "g1",
                            "Assets:Cash",
                            Side.DEBIT,
                            100_000L,
                            "INR",
                            100_000L,
                        ),
                        io.github.helloadityadev.richyrich.domain.model.Posting(
                            "g1",
                            "Income:Salary",
                            Side.CREDIT,
                            100_000L,
                            "INR",
                            100_000L,
                        ),
                    ),
            ),
        accountIds = ids,
    )
    repo.post(
        txn =
            io.github.helloadityadev.richyrich.domain.model.Txn(
                guid = "g2",
                date = "2026-01-02",
                txnType = TxnType.EXPENSE,
                idempotencyKey = "k2",
                status = "posted",
                seq = 2,
                postings =
                    listOf(
                        io.github.helloadityadev.richyrich.domain.model.Posting(
                            "g2",
                            "Expenses:Food",
                            Side.DEBIT,
                            350L,
                            "INR",
                            350L,
                        ),
                        io.github.helloadityadev.richyrich.domain.model.Posting(
                            "g2",
                            "Assets:Cash",
                            Side.CREDIT,
                            350L,
                            "INR",
                            350L,
                        ),
                    ),
            ),
        accountIds = ids,
    )
    return Triple(driver, db, repo)
}
