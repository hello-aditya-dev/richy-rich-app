package io.github.helloadityadev.richyrich.core.database.repo

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.helloadityadev.richyrich.core.database.RichyRichDatabase
import io.github.helloadityadev.richyrich.domain.model.Posting
import io.github.helloadityadev.richyrich.domain.model.Side
import io.github.helloadityadev.richyrich.domain.model.Txn
import io.github.helloadityadev.richyrich.domain.model.TxnType
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * S-015 P1-D — the name-safety boundary: control characters (including
 * U+001F, the CSV tags join separator) are REJECTED at the single central
 * validation seam for tags, categories and payees, on every create/rename
 * path. A hostile or accidental name can therefore never make an exported
 * `tags` field ambiguous, and existing names are never silently changed.
 *
 * Control characters are written as Kotlin escapes (\u001F etc.) so this
 * source file itself stays printable text.
 */
class TypeNameSafetyTest {
    private lateinit var dbFile: File
    private lateinit var driver: JdbcSqliteDriver
    private lateinit var repo: JournalRepository

    @BeforeTest
    fun setUp() {
        dbFile = File.createTempFile("rr-s015d", ".db")
        driver = JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}")
        RichyRichDatabase.Schema.create(driver)
        repo = JournalRepository(RichyRichDatabase(driver), driver, clock = { 42L })
        repo.seedCurrency("INR", 2, "₹", "Indian Rupee")
        repo.setSetting("book.base_currency", "INR")
        repo.addAccount("Assets:Bank", "asset", null, "INR")
        repo.addAccount("Expenses:Food", "expense", null, "INR")
    }

    @AfterTest
    fun tearDown() {
        driver.close()
        dbFile.delete()
    }

    private fun postWithMetadata(
        guid: String,
        payee: String?,
        tags: List<String>,
    ) {
        repo.post(
            Txn(
                guid = guid,
                date = "2026-01-01",
                txnType = TxnType.EXPENSE,
                status = "posted",
                seq = 1,
                postings =
                    listOf(
                        Posting(guid, "Expenses:Food", Side.DEBIT, 100, "INR", 100),
                        Posting(guid, "Assets:Bank", Side.CREDIT, 100, "INR", 100),
                    ),
            ),
            repo.accountIdsByName(),
            PostMetadata(payee, tags),
        )
    }

    @Test
    fun `tags with the unit separator or other control characters are rejected on post`() {
        // U+001F — the CSV join separator.
        assertFailsWith<CategoryRuleError> { postWithMetadata("e1", null, listOf("bad\u001Ftag")) }
        // NUL and a C1 control too.
        assertFailsWith<CategoryRuleError> { postWithMetadata("e2", null, listOf("bad\u0000tag")) }
        assertFailsWith<CategoryRuleError> { postWithMetadata("e3", null, listOf("bad\u009Ftag")) }
        // Nothing was written by the rejected posts.
        assertEquals(0, repo.countTxns())
        assertTrue(repo.tagNames().isEmpty())
    }

    @Test
    fun `payees with control characters are rejected`() {
        assertFailsWith<CategoryRuleError> { postWithMetadata("e4", "bad\u001Fpayee", emptyList()) }
        assertEquals(0, repo.countTxns())
        assertTrue(repo.payeeNames().isEmpty())
    }

    @Test
    fun `categories with control characters are rejected on create and rename`() {
        assertFailsWith<CategoryRuleError> { repo.createCategory("bad\u001Fcat", "expense", null, "INR") }
        val good = repo.createCategory("Good", "expense", null, "INR")
        assertFailsWith<CategoryRuleError> { repo.renameCategory(good, "bad\u001Fname") }
        // The rename was rejected: the account is still found by its old name.
        assertTrue(repo.accountIdOrNull("Good") != null)
    }

    @Test
    fun `tag rename with control characters is rejected`() {
        postWithMetadata("e5", null, listOf("fine"))
        val tagId = repo.allTags().first { it.name == "fine" }.id
        assertFailsWith<CategoryRuleError> { repo.renameTag(tagId, "bad\u001Frename") }
        assertEquals(listOf("fine"), repo.tagNames())
    }

    @Test
    fun `normal unicode names still pass - commas quotes semicolons are fine`() {
        // The boundary rejects CONTROLS only: commas, quotes, semicolons and
        // non-Latin scripts remain valid (the CSV layer quotes them safely).
        postWithMetadata("e6", "Café, Łódź", listOf("semi; colon", "tag, with comma", "मुंबई"))
        assertEquals(listOf("Café, Łódź"), repo.payeeNames())
        assertEquals(
            listOf("मुंबई", "semi; colon", "tag, with comma").sorted(),
            repo.tagNames().sorted(),
        )
    }
}
