package io.github.helloadityadev.richyrich.app.book

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.helloadityadev.richyrich.core.database.RichyRichDatabase
import io.github.helloadityadev.richyrich.core.database.repo.JournalRepository
import io.github.helloadityadev.richyrich.core.database.repo.PostMetadata
import io.github.helloadityadev.richyrich.domain.model.Posting
import io.github.helloadityadev.richyrich.domain.model.Side
import io.github.helloadityadev.richyrich.domain.model.Txn
import io.github.helloadityadev.richyrich.domain.model.TxnType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * S-015 P0-C — the filtered-ledger CSV export: the ViewModel exports
 * EXACTLY the visible filtered row set through the production exporter,
 * reports the LOGICAL record count, never re-queries or re-filters, and
 * reports failure when the write fails. JVM-testable via the pure seam
 * (`exportVisibleCsv` takes the write as a function).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FilteredCsvExportTest {
    private lateinit var driver: JdbcSqliteDriver
    private lateinit var repo: JournalRepository
    private lateinit var vm: BookViewModel

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        RichyRichDatabase.Schema.create(driver)
        repo = JournalRepository(RichyRichDatabase(driver), driver)
        repo.seedCurrency("INR", 2, "₹", "Indian Rupee")
        repo.setSetting("book.base_currency", "INR")
        repo.addAccount("Assets:Bank", "asset", null, "INR")
        repo.addAccount("Food", "expense", null, "INR")
        repo.addAccount("Rent", "expense", null, "INR")
        vm = BookViewModel(repo)

        fun post(
            guid: String,
            category: String,
            amount: Long,
            note: String,
        ) {
            repo.post(
                Txn(
                    guid = guid,
                    date = "2026-01-0${guid.last()}",
                    txnType = TxnType.EXPENSE,
                    note = note,
                    status = "posted",
                    seq = guid.last().digitToInt(),
                    postings =
                        listOf(
                            Posting(guid, category, Side.DEBIT, amount, "INR", amount),
                            Posting(guid, "Assets:Bank", Side.CREDIT, amount, "INR", amount),
                        ),
                ),
                repo.accountIdsByName(),
                PostMetadata("Payee $guid", listOf("tag-$guid")),
            )
        }
        post("f1", "Food", 1_000, "food one")
        post("f2", "Food", 2_000, "food two")
        post("r1", "Rent", 9_000, "rent one")
        vm.refresh()
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
        driver.close()
    }

    @Test
    fun `category-filtered export writes exactly the visible rows with metadata`() =
        runTest {
            // The ledger's own filter (LedgerScreen uses filteredLedger(category)).
            val visible = vm.filteredLedger("Food")
            assertEquals(2, visible.size, "two Food posting rows are visible")

            var written: ByteArray? = null
            vm.exportVisibleCsv(visible) { bytes ->
                written = bytes
                true
            }
            advanceUntilIdle()

            val csv = written?.toString(Charsets.UTF_8) ?: error("no bytes were written")
            val lines = csv.split("\r\n").filter { it.isNotEmpty() }
            // Header + exactly the two visible rows.
            assertEquals(3, lines.size)
            assertTrue(csv.contains("food one") && csv.contains("food two"))
            assertTrue(csv.contains("Payee f1") && csv.contains("Payee f2"))
            assertFalse(csv.contains("rent one"), "filtered-out rows must not leak into the export")
            // The summary reports the LOGICAL count of the visible set.
            assertEquals(2, vm.csvExport.value.rows)
            assertEquals(written!!.size, vm.csvExport.value.bytes)
            assertTrue(vm.csvExport.value.done)
        }

    @Test
    fun `unfiltered view exports the whole ledger`() =
        runTest {
            val visible = vm.filteredLedger(null)
            assertEquals(6, visible.size, "six posting rows total")
            vm.exportVisibleCsv(visible) { true }
            advanceUntilIdle()
            assertEquals(6, vm.csvExport.value.rows)
        }

    @Test
    fun `empty filter result exports just the header and reports zero rows`() =
        runTest {
            val visible = vm.filteredLedger("Food").filter { it.accountName == "Nonexistent" }
            vm.exportVisibleCsv(visible) { true }
            advanceUntilIdle()
            assertEquals(0, vm.csvExport.value.rows)
            assertTrue(vm.csvExport.value.done)
        }

    @Test
    fun `failed write reports failure and never claims success`() =
        runTest {
            val visible = vm.filteredLedger("Food")
            vm.exportVisibleCsv(visible) { false } // SAF write failed
            advanceUntilIdle()
            assertFalse(vm.csvExport.value.done)
            assertTrue(vm.csvExport.value.error != null)
            assertEquals(0, vm.csvExport.value.rows)
        }

    @Test
    fun `dismiss clears the summary`() =
        runTest {
            vm.exportVisibleCsv(vm.filteredLedger("Food")) { true }
            advanceUntilIdle()
            assertTrue(vm.csvExport.value.done)
            vm.dismissCsvSummary()
            assertFalse(vm.csvExport.value.done)
            assertEquals(null, vm.csvExport.value.error)
        }

    private suspend fun advanceUntilIdle() {
        // viewModelScope runs on Main (the test dispatcher); the export body
        // switches to Dispatchers.Default, which runTest does not control.
        // Wait for the state machine to reach a terminal value (done or
        // error) — polling with real time bounds, since virtual time cannot
        // advance a foreign dispatcher.
        val deadline = System.currentTimeMillis() + 5_000
        while (!vm.csvExport.value.done && vm.csvExport.value.error == null &&
            System.currentTimeMillis() < deadline
        ) {
            kotlinx.coroutines.delay(10)
        }
    }
}
