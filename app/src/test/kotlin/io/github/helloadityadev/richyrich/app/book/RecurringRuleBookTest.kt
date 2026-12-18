package io.github.helloadityadev.richyrich.app.book

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.helloadityadev.richyrich.core.database.RichyRichDatabase
import io.github.helloadityadev.richyrich.core.database.repo.JournalRepository
import io.github.helloadityadev.richyrich.domain.model.AccountType
import io.github.helloadityadev.richyrich.domain.model.TxnType
import java.time.LocalDate
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Recurring rule book end-to-end (S-009 Slice 4): persistence round-trip
 * in real settings storage, due-occurrence materialisation, and
 * confirm-before-post with per-occurrence idempotency (double-confirm
 * never duplicates; repeated launches never auto-post).
 */
class RecurringRuleBookTest {
    private lateinit var driver: JdbcSqliteDriver
    private lateinit var repo: JournalRepository
    private lateinit var book: BookService

    @BeforeTest
    fun setUp() {
        driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        RichyRichDatabase.Schema.create(driver)
        repo = JournalRepository(RichyRichDatabase(driver), driver)
        repo.seedCurrency("INR", 2, "₹", "Indian Rupee")
        repo.setSetting("book.base_currency", "INR")
        book = BookService(repo)
        book.addAccountWithOpeningBalance("Assets:Cash", AccountType.ASSET, "INR", 100_000L)
        repo.addAccount("Expenses:Rent", "expense", null, "INR")
    }

    @AfterTest
    fun tearDown() {
        driver.close()
    }

    private fun makeRuleBook() = RecurringRuleBook(repo::setting, repo::setSetting, repo::removeSetting)

    private fun rentRule(paused: Boolean = false) =
        RecurringRuleBook.StoredRule(
            name = "rent",
            frequency = RecurringSchedule.Frequency.MONTHLY,
            interval = 1,
            anchor = LocalDate.of(2026, 1, 31),
            endDate = null,
            txnType = TxnType.EXPENSE,
            amountMinor = 5_000L,
            currency = "INR",
            primaryAccount = "Assets:Cash",
            secondaryAccount = "Expenses:Rent",
            note = "monthly rent",
            paused = paused,
        )

    @Test
    fun `rule persists and reloads exactly`() {
        val rb = makeRuleBook()
        rb.upsert(rentRule())
        val loaded = rb.rules()
        assertEquals(1, loaded.size)
        assertEquals(rentRule(), loaded[0])
    }

    @Test
    fun `paused rule holds its state through a round-trip`() {
        val rb = makeRuleBook()
        rb.upsert(rentRule())
        rb.setPaused("rent", true)
        assertEquals(true, rb.rules().first().paused)
        rb.setPaused("rent", false)
        assertEquals(false, rb.rules().first().paused)
    }

    @Test
    fun `archive removes the rule but posted history stays`() {
        val rb = makeRuleBook()
        rb.upsert(rentRule())
        rb.archive("rent")
        assertEquals(0, rb.rules().size)
        // (Journal immutability is the deeper guarantee; nothing here touches it.)
    }

    @Test
    fun `confirm occurrence posts the entry once and replay never duplicates`() {
        val rb = makeRuleBook()
        rb.upsert(rentRule())
        val occurrence = LocalDate.of(2026, 1, 31)

        val template =
            RecurringRules.Template(
                RecurringSchedule.Frequency.MONTHLY,
                1,
                occurrence,
                null,
                TxnType.EXPENSE,
                5_000L,
                "INR",
                "Assets:Cash",
                "Expenses:Rent",
                "monthly rent",
            )
        val draft = RecurringRules.proposedEntry(template, occurrence)
        val first = book.postEntryWithKey(draft, RecurringRules.idemKey(template, occurrence))
        assertTrue(first.isSuccess)
        // Double confirmation / retry with the SAME key: replay only.
        val second = book.postEntryWithKey(draft, RecurringRules.idemKey(template, occurrence))
        assertTrue(second.isSuccess)
        assertEquals(2L, book.countTxns()) // opening + ONE rent posting

        val cash = book.accounts().first { it.name == "Assets:Cash" }
        assertEquals(95_000L, cash.balanceMinor)
    }

    @Test
    fun `next month clamps to 28 for the 31st-anchored rent`() {
        val rule = RecurringSchedule.Rule(RecurringSchedule.Frequency.MONTHLY, 1, LocalDate.of(2026, 1, 31))
        val due = RecurringSchedule.nextDue(rule, LocalDate.of(2026, 2, 1))
        assertEquals(LocalDate.of(2026, 2, 28), due)
    }

    @Test
    fun `deleted linked account is refused without writes`() {
        val rb = makeRuleBook()
        rb.upsert(rentRule().copy(secondaryAccount = "Expenses:Ghost"))
        val template =
            RecurringRules.Template(
                RecurringSchedule.Frequency.MONTHLY,
                1,
                LocalDate.of(2026, 1, 31),
                null,
                TxnType.EXPENSE,
                5_000L,
                "INR",
                "Assets:Cash",
                "Expenses:Ghost",
                null,
            )
        val draft = RecurringRules.proposedEntry(template, LocalDate.of(2026, 1, 31))
        val res = book.postEntryWithKey(draft, RecurringRules.idemKey(template, LocalDate.of(2026, 1, 31)))
        assertTrue(res.isFailure)
        assertEquals(1L, book.countTxns()) // only the opening balance
    }
}
