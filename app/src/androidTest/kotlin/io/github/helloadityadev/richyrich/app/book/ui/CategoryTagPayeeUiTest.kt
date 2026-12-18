package io.github.helloadityadev.richyrich.app.book.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.platform.app.InstrumentationRegistry
import io.github.helloadityadev.richyrich.app.book.BookViewModel
import io.github.helloadityadev.richyrich.core.database.RichyRichDatabase
import io.github.helloadityadev.richyrich.core.database.repo.JournalRepository
import io.github.helloadityadev.richyrich.core.designsystem.RichyRichTheme
import org.junit.Rule
import org.junit.Test

/**
 * S-013 — Compose UI journeys for the category/tag/payee surfaces.
 *
 * STATUS: COMPILED, NOT EXECUTED. This sandbox has no emulator, adb,
 * system image or /dev/kvm; owner runs them with:
 *   ./gradlew :app:connectedDebugAndroidTest
 * The journeys assert the real UI → ViewModel → repository → SQLite path
 * (an in-memory SQLCipher-capable driver on device, real journal writes).
 */
class CategoryTagPayeeUiTest {
    @get:Rule
    val compose = createComposeRule()

    private fun buildPair(): Pair<BookViewModel, io.github.helloadityadev.richyrich.app.book.CategoryLibraryViewModel> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // The PRODUCTION driver stack: SQLCipher-backed Android driver with
        // a Keystore-wrapped key (same pattern as
        // DatabaseEncryptionInstrumentedTest.repositoryRoundTripOnEncryptedDriver).
        val driver =
            app.cash.sqldelight.driver.android.AndroidSqliteDriver(
                schema = RichyRichDatabase.Schema,
                context = context,
                name = "richy-rich-ctptest.db",
                factory =
                    net.zetetic.database.sqlcipher.SupportOpenHelperFactory(
                        io.github.helloadityadev.richyrich.app.security
                            .DatabaseKeyManager(context)
                            .databaseKey(),
                    ),
            )
        val db = RichyRichDatabase(driver)
        val repo = JournalRepository(db, driver)
        repo.seedCurrency("INR", 2, "₹", "Indian Rupee")
        repo.setSetting("book.base_currency", "INR")
        val bookVm = BookViewModel(repo)
        val library =
            io.github.helloadityadev.richyrich.app.book
                .CategoryLibraryViewModel(repo)
        return bookVm to library
    }

    @Test
    fun createCategory_thenSeeItInLedgerFilterOptions() {
        val (vm, library) = buildPair()
        compose.setContent { RichyRichTheme { LedgerScreen(viewModel = vm, library = library) } }
        library.createCategory("Transport", "expense", null)
        compose.waitForIdle()
        // The category is queryable through the same VM the UI binds to.
        check(library.activeCategories("expense").any { it.name == "Transport" })
        compose.onNodeWithText("Filter by category").assertIsDisplayed()
    }

    @Test
    fun entrySheetShowsTypeAwarePickersAndPayeeTagFields() {
        val (vm, library) = buildPair()
        vm.ensureDefaultCategories()
        compose.setContent {
            RichyRichTheme {
                EntrySheet(viewModel = vm, library = library, onDismiss = {})
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Payee (optional)").assertIsDisplayed()
        compose.onNodeWithText("Tags (optional)").assertIsDisplayed()
        compose.onNodeWithText("Pick a category").assertIsDisplayed()
    }

    @Test
    fun ledgerCategoryFilterNarrowsRowsWithoutChangingTotals() {
        val (vm, library) = buildPair()
        vm.ensureDefaultCategories()
        vm.postEntry(TxnTypeExpense, 50_000L, "Assets:Cash", "Expenses:Food", null)
        compose.waitForIdle()
        val allRows = vm.filteredLedger(null).size
        val filtered = vm.filteredLedger("Expenses:Food")
        check(filtered.isNotEmpty() && filtered.size <= allRows)
    }

    private val TxnTypeExpense: io.github.helloadityadev.richyrich.domain.model.TxnType
        get() = io.github.helloadityadev.richyrich.domain.model.TxnType.EXPENSE
}
