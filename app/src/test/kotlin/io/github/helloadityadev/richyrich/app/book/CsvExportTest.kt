package io.github.helloadityadev.richyrich.app.book

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.helloadityadev.richyrich.core.database.RichyRichDatabase
import io.github.helloadityadev.richyrich.core.database.repo.JournalRepository
import io.github.helloadityadev.richyrich.core.database.repo.PostMetadata
import io.github.helloadityadev.richyrich.domain.model.AccountType
import io.github.helloadityadev.richyrich.domain.model.Posting
import io.github.helloadityadev.richyrich.domain.model.Side
import io.github.helloadityadev.richyrich.domain.model.Txn
import io.github.helloadityadev.richyrich.domain.model.TxnType
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * S-014 workstream B — the CSV export contract regression suite
 * (docs/features/CSV_EXPORT_CONTRACT.md, schema v2). Asserts the header
 * EXACTLY, the posting-grain row semantics for splits/transfers/
 * reversals, metadata columns (category incl. merged-fold history,
 * payee, tags), RFC-4180 escaping for hostile field content, filtered
 * export == filtered view, journal-derived value fidelity, and the 10k
 * performance bound (JVM timing; the device number is a separate gate).
 *
 * The pre-v2 behaviour (S-008's 9-column header, posting grain, RFC-4180
 * quoting, empty-book header-only) is captured as the v1→v2 migration
 * baseline in the contract doc; these tests pin v2.
 */
class CsvExportTest {
    private lateinit var driver: JdbcSqliteDriver
    private lateinit var repo: JournalRepository
    private lateinit var book: BookService

    private val header =
        "date,txn_guid,txn_type,status,account,account_type,side,amount_minor,currency," +
            "amount_base_minor,category,payee,tags,note,reverses,running_balance_minor"

    @BeforeTest
    fun setUp() {
        driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        RichyRichDatabase.Schema.create(driver)
        repo = JournalRepository(RichyRichDatabase(driver), driver)
        repo.seedCurrency("INR", 2, "₹", "Indian Rupee")
        repo.setSetting("book.base_currency", "INR")
        book = BookService(repo)
    }

    @AfterTest
    fun tearDown() {
        driver.close()
    }

    /** The fixture's entry shape (bundled to keep the post() seam short). */
    private data class Entry(
        val guid: String,
        val date: String,
        val type: TxnType,
        val debit: String,
        val credit: String,
        val amount: Long,
        val note: String? = null,
        val payee: String? = null,
        val tags: List<String> = emptyList(),
        val extraDebits: List<Pair<String, Long>> = emptyList(),
    )

    private fun post(e: Entry) {
        repo.post(
            Txn(
                guid = e.guid,
                date = e.date,
                txnType = e.type,
                note = e.note,
                status = "posted",
                seq = e.guid.substring(1).toIntOrNull() ?: 1,
                postings =
                    buildList {
                        add(Posting(e.guid, e.debit, Side.DEBIT, e.amount, "INR", e.amount))
                        e.extraDebits.forEach { (account, amt) ->
                            add(Posting(e.guid, account, Side.DEBIT, amt, "INR", amt))
                        }
                        val total = e.amount + e.extraDebits.sumOf { it.second }
                        add(Posting(e.guid, e.credit, Side.CREDIT, total, "INR", total))
                    },
            ),
            repo.accountIdsByName(),
            PostMetadata(e.payee, e.tags),
        )
    }

    /** Parse the CSV the way a strict RFC-4180 consumer would (test-local parser). */
    private fun parse(csv: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var field = StringBuilder()
        var row = mutableListOf<String>()
        var i = 0
        var inQuotes = false
        while (i < csv.length) {
            val c = csv[i]
            when {
                inQuotes && c == '"' && i + 1 < csv.length && csv[i + 1] == '"' -> {
                    field.append('"')
                    i += 2
                }

                inQuotes && c == '"' -> {
                    inQuotes = false
                    i++
                }

                !inQuotes && c == '"' -> {
                    inQuotes = true
                    i++
                }

                !inQuotes && c == ',' -> {
                    row.add(field.toString())
                    field = StringBuilder()
                    i++
                }

                !inQuotes && c == '\r' && i + 1 < csv.length && csv[i + 1] == '\n' -> {
                    row.add(field.toString())
                    rows.add(row)
                    row = mutableListOf()
                    field = StringBuilder()
                    i += 2
                }

                else -> {
                    field.append(c)
                    i++
                }
            }
        }
        return rows
    }

    @Test
    fun `empty book exports exactly the v2 header and nothing else`() {
        val csv = CsvExport.exportBook(repo)
        assertEquals("$header\r\n", csv)
    }

    @Test
    fun `header is exact - names order and count`() {
        val csv = CsvExport.exportBook(repo)
        assertEquals(header, csv.trim().lines().first())
        assertEquals(16, header.split(",").size)
    }

    @Test
    fun `income entry exports two posting rows with metadata attached`() {
        book.addAccountWithOpeningBalance("Assets:Cash", AccountType.ASSET, "INR", 0L)
        repo.addAccount("Income:Salary", "income", null, "INR")
        post(
            Entry(
                guid = "t1",
                date = "2026-01-01",
                type = TxnType.INCOME,
                debit = "Assets:Cash",
                credit = "Income:Salary",
                amount = 100_000,
                note = "January salary",
                payee = "Acme Corp",
                tags = listOf("salary", "monthly"),
            ),
        )
        val rows = parse(CsvExport.exportBook(repo))
        assertEquals(3, rows.size) // header + 2 postings
        val salaryRow = rows.first { it[4] == "Income:Salary" }
        assertEquals("Income:Salary", salaryRow[10]) // category column
        assertEquals("Acme Corp", salaryRow[11]) // payee
        assertEquals("monthly; salary", salaryRow[12]) // tags alphabetical, `; `-joined
        assertEquals("January salary", salaryRow[13]) // note
        assertEquals("", salaryRow[14]) // reverses empty
        assertEquals("income", salaryRow[5]) // account_type
        assertEquals("posted", salaryRow[3])
    }

    @Test
    fun `split entry exports one row per posting with exact amounts`() {
        book.addAccountWithOpeningBalance("Assets:Bank", AccountType.ASSET, "INR", 0L)
        repo.addAccount("Groceries", "expense", null, "INR")
        repo.addAccount("Coffee", "expense", null, "INR")
        post(
            Entry(
                guid = "t2",
                date = "2026-01-02",
                type = TxnType.EXPENSE,
                debit = "Groceries",
                credit = "Assets:Bank",
                amount = 41_100,
                extraDebits = listOf("Coffee" to 10_000),
            ),
        )
        val rows = parse(CsvExport.exportBook(repo))
        assertEquals(4, rows.size) // header + 3 postings
        val dataRows = rows.drop(1)
        // Two category rows share the txn_guid; the credit row nets the total.
        assertEquals(2, dataRows.count { it[5] == "expense" })
        assertEquals(1, dataRows.count { it[5] == "asset" })
        val credit = dataRows.first { it[6] == "credit" }
        assertEquals("51100", credit[7]) // 41100 + 10000 — the split sums exactly
        assertEquals("Groceries", dataRows.first { it[4] == "Groceries" }[10])
        // The split's rows group by guid.
        assertEquals(1, dataRows.map { it[1] }.distinct().size)
    }

    @Test
    fun `transfer exports both legs with empty category and payee`() {
        repo.addAccount("Assets:Bank", "asset", null, "INR")
        repo.addAccount("Assets:Cash", "asset", null, "INR")
        post(
            Entry(
                guid = "t3",
                date = "2026-01-03",
                type = TxnType.TRANSFER,
                debit = "Assets:Bank",
                credit = "Assets:Cash",
                amount = 50_000,
                note = "ATM",
            ),
        )
        val rows = parse(CsvExport.exportBook(repo)).drop(1)
        assertEquals(2, rows.size)
        assertTrue(rows.all { it[10].isEmpty() }, "no category on a transfer")
        assertTrue(rows.all { it[11].isEmpty() }, "no payee on a transfer")
        assertEquals("transfer", rows[0][2])
    }

    @Test
    fun `reversal carries the reverses guid link`() {
        repo.addAccount("Assets:Bank", "asset", null, "INR")
        repo.addAccount("Expenses:Food", "expense", null, "INR")
        post(
            Entry(
                guid = "t4",
                date = "2026-01-04",
                type = TxnType.EXPENSE,
                debit = "Expenses:Food",
                credit = "Assets:Bank",
                amount = 2_500,
            ),
        )
        repo.post(
            Txn(
                guid = "t4-void",
                date = "2026-01-05",
                txnType = TxnType.REVERSAL,
                reverses = "t4",
                voidReason = "wrong amount",
                status = "posted",
                seq = 5,
                postings =
                    listOf(
                        Posting("t4-void", "Assets:Bank", Side.DEBIT, 2_500, "INR", 2_500),
                        Posting("t4-void", "Expenses:Food", Side.CREDIT, 2_500, "INR", 2_500),
                    ),
            ),
            repo.accountIdsByName(),
        )
        val rows = parse(CsvExport.exportBook(repo)).drop(1)
        val reversalRows = rows.filter { it[2] == "reversal" }
        assertEquals(2, reversalRows.size)
        assertTrue(reversalRows.all { it[14] == "t4" }, "reverses column carries the voided entry's guid")
        assertTrue(rows.filter { it[1] == "t4" }.all { it[14].isEmpty() })
    }

    @Test
    fun `merged category keeps its historical name in the export`() {
        repo.addAccount("Assets:Bank", "asset", null, "INR")
        val dining = repo.createCategory("Dining", "expense", null, "INR")
        val coffee = repo.createCategory("Coffee", "expense", null, "INR")
        post(
            Entry(
                guid = "t5",
                date = "2026-01-06",
                type = TxnType.EXPENSE,
                debit = "Dining",
                credit = "Assets:Bank",
                amount = 8_500,
                note = "dinner",
            ),
        )
        repo.mergeCategory(dining, coffee)
        val rows = parse(CsvExport.exportBook(repo)).drop(1)
        // ADR-0004: the journal is never rewritten — history keeps 'Dining'.
        val diningRow = rows.first { it[4] == "Dining" }
        assertEquals("Dining", diningRow[10])
        assertEquals("expense", diningRow[5])
    }

    @Test
    fun `rfc4180 escaping for commas quotes cr lf and unicode in every text field`() {
        book.addAccountWithOpeningBalance("Assets:Cash, \"main\"", AccountType.ASSET, "INR", 0L)
        repo.addAccount("Income:Salary", "income", null, "INR")
        post(
            Entry(
                guid = "t6",
                date = "2026-01-07",
                type = TxnType.INCOME,
                debit = "Assets:Cash, \"main\"",
                credit = "Income:Salary",
                amount = 100,
                note = "note, with \"quotes\"\nand newline",
                payee = "Café, Łódź",
                tags = listOf("café, latte"),
            ),
        )
        val csv = CsvExport.exportBook(repo)
        val rows = parse(csv)
        assertEquals(3, rows.size) // the embedded CR/LF in the note must NOT split the row
        val payeeRow = rows.drop(1).first { it[11].isNotEmpty() }
        assertEquals("Café, Łódź", payeeRow[11])
        assertEquals("café, latte", payeeRow[12])
        assertEquals("note, with \"quotes\"\nand newline", payeeRow[13])
        assertEquals("Assets:Cash, \"main\"", payeeRow[4])
        // The raw file really contains RFC-4180 quoting.
        assertTrue(csv.contains("\"Café, Łódź\""))
        assertTrue(csv.contains("\"\"quotes\"\""))
    }

    @Test
    fun `long text and amount extremes stay exact`() {
        repo.addAccount("Assets:Bank", "asset", null, "INR")
        repo.addAccount("Expenses:Food", "expense", null, "INR")
        val longNote = "x".repeat(10_000)
        post(
            Entry(
                guid = "t7",
                date = "2026-01-08",
                type = TxnType.EXPENSE,
                debit = "Expenses:Food",
                credit = "Assets:Bank",
                amount = 9_000_000_000_000L,
                note = longNote,
            ),
        )
        val rows = parse(CsvExport.exportBook(repo)).drop(1)
        assertEquals(longNote, rows[0][13])
        assertEquals("9000000000000", rows.first { it[6] == "debit" }[7])
    }

    @Test
    fun `filtered export equals the filtered ledger view`() {
        repo.addAccount("Assets:Bank", "asset", null, "INR")
        repo.createCategory("Food", "expense", null, "INR")
        repo.createCategory("Rent", "expense", null, "INR")
        post(
            Entry(
                guid = "t8",
                date = "2026-01-09",
                type = TxnType.EXPENSE,
                debit = "Food",
                credit = "Assets:Bank",
                amount = 1_000,
                payee = "A",
                tags = listOf("t"),
            ),
        )
        post(
            Entry(
                guid = "t9",
                date = "2026-01-10",
                type = TxnType.EXPENSE,
                debit = "Rent",
                credit = "Assets:Bank",
                amount = 2_000,
                payee = "B",
            ),
        )
        // The ledger's category filter (fold-aware display) picks Food's rows.
        val ledgerRows = repo.ledger().filter { it.accountName == "Food" }
        val csv = CsvExport.exportRows(repo, ledgerRows)
        val rows = parse(csv).drop(1)
        assertEquals(ledgerRows.size, rows.size, "row count matches the filtered view")
        // The ledger's category filter matches the category's POSTING rows
        // (the same semantics as LedgerScreen's fold-aware filter).
        assertEquals(listOf("Food"), rows.map { it[4] })
        assertEquals("A", rows.first { it[4] == "Food" }[11], "metadata present for matched rows")
        assertEquals("t", rows.first { it[4] == "Food" }[12])
        // And nothing else leaked in.
        assertTrue(rows.none { it[4] == "Rent" })
    }

    @Test
    fun `export values equal journal-derived values`() {
        repo.addAccount("Assets:Bank", "asset", null, "INR")
        repo.addAccount("Expenses:Food", "expense", null, "INR")
        post(
            Entry(
                guid = "t10",
                date = "2026-01-11",
                type = TxnType.EXPENSE,
                debit = "Expenses:Food",
                credit = "Assets:Bank",
                amount = 3_333,
            ),
        )
        val rows = parse(CsvExport.exportBook(repo)).drop(1)
        // Sum of exported debit rows for the expense account == categoryTotals.
        val exportedFoodDebits = rows.filter { it[4] == "Expenses:Food" && it[6] == "debit" }.sumOf { it[7].toLong() }
        val engineTotal = repo.categoryTotals("expense").values.sum()
        assertEquals(engineTotal, -exportedFoodDebits, "exported amounts match the journal-derived category total")
        // Running balance column == the ledger's runningSigned for the same row.
        val ledger = repo.ledger()
        assertEquals(ledger[0].runningSigned.toString(), rows[0][15])
        assertEquals(ledger[1].runningSigned.toString(), rows[1][15])
    }

    @Test
    fun `10k entry export within the 5 second bound`() {
        repo.addAccount("Assets:Bank", "asset", null, "INR")
        repo.addAccount("Expenses:Food", "expense", null, "INR")
        val ids = repo.accountIdsByName()
        val txns =
            (1..10_000).map { i ->
                Txn(
                    guid = "perf-$i",
                    date = "2026-01-%02d".format((i % 28) + 1),
                    txnType = TxnType.EXPENSE,
                    note = "note $i",
                    status = "posted",
                    seq = i,
                    postings =
                        listOf(
                            Posting("perf-$i", "Expenses:Food", Side.DEBIT, i.toLong(), "INR", i.toLong()),
                            Posting("perf-$i", "Assets:Bank", Side.CREDIT, i.toLong(), "INR", i.toLong()),
                        ),
                )
            }
        txns.forEachIndexed { i, t ->
            val metadata = if (i % 10 == 0) PostMetadata("Payee $i", listOf("tag$i")) else null
            repo.post(t, ids, metadata)
        }
        val posted = System.nanoTime()
        val csv = CsvExport.exportBook(repo)
        val exported = System.nanoTime()
        val rows = csv.trim().lines().size
        // 10k entries × 2 postings + header.
        assertEquals(20_001, rows)
        val exportMs = (exported - posted) / 1_000_000
        println("10k-entry export: $exportMs ms (JVM; device bound is a separate gate)")
        assertTrue(exportMs < 5_000, "10k export took ${exportMs}ms — over the 5s bound")
    }
}
