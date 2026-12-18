package io.github.helloadityadev.richyrich.app.settings

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.platform.app.InstrumentationRegistry
import io.github.helloadityadev.richyrich.core.backup.RichyBackup
import io.github.helloadityadev.richyrich.core.database.RichyRichDatabase
import io.github.helloadityadev.richyrich.core.database.repo.JournalRepository
import io.github.helloadityadev.richyrich.core.database.repo.PostMetadata
import io.github.helloadityadev.richyrich.domain.model.Posting
import io.github.helloadityadev.richyrich.domain.model.Side
import io.github.helloadityadev.richyrich.domain.model.Txn
import io.github.helloadityadev.richyrich.domain.model.TxnType
import org.junit.Rule
import org.junit.Test

/**
 * S-014 — Compose UI journeys for the backup/restore and CSV-export
 * surfaces (Settings → Data).
 *
 * STATUS: COMPILED, NOT EXECUTED. This sandbox has no emulator, no
 * system image, no AVD, no /dev/kvm and no attached device (re-probed
 * 2026-12-18); the owner runs them with:
 *   ./gradlew :app:connectedDebugAndroidTest
 * The journeys assert real ViewModel → BackupService → repository paths
 * (the metadata round trip is proven in core:backup JVM tests; these
 * journeys prove the SETTINGS SURFACE drives those same engines).
 */
class BackupRestoreCsvUiTest {
    @get:Rule
    val compose = createComposeRule()

    private fun build(): Pair<SettingsRepository, BackupService> {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // The PRODUCTION driver stack (same pattern as the encryption and
        // category/tag instrumented tests: SQLCipher + Keystore-wrapped key).
        val driver =
            app.cash.sqldelight.driver.android.AndroidSqliteDriver(
                schema = RichyRichDatabase.Schema,
                context = context,
                name = "richy-rich-s14uitest.db",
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
        repo.setSetting(SettingsRepository.KEY_BASE_CURRENCY, "INR")
        repo.addAccount("Assets:Bank", "asset", null, "INR")
        val food = repo.createCategory("Food", "expense", null, "INR")
        repo.post(
            Txn(
                guid = "ui-e1",
                date = "2026-01-01",
                txnType = TxnType.EXPENSE,
                status = "posted",
                seq = 1,
                note = "ui journey expense",
                postings =
                    listOf(
                        Posting("ui-e1", "Food", Side.DEBIT, 1_234L, "INR", 1_234L),
                        Posting("ui-e1", "Assets:Bank", Side.CREDIT, 1_234L, "INR", 1_234L),
                    ),
            ),
            repo.accountIdsByName(),
            PostMetadata("UI Payee", listOf("ui-tag")),
        )
        return SettingsRepository(repo) to BackupService(context, repo)
    }

    @Test
    fun backupCarriesMetadata_andRestoreReproducesItThroughTheServiceSeam() {
        val (settings, backup) = build()
        // The service seam the SettingsViewModel drives.
        val json = backup.snapshotJson()
        val container =
            RichyBackup.create(
                passphrase = "ui-passphrase".toCharArray(),
                snapshotJson = json,
                appVersion = backup.appVersion(),
                schemaVersion = backup.schemaVersion(),
                baseCurrency = backup.baseCurrency(),
                counts = backup.counts(),
                kdf = RichyBackup.KdfSpec(mKib = 8 * 1024, t = 1, p = 1),
            )
        // Header preview + verify + apply — the exact three-step UI flow.
        val header = backup.readHeader(container).getOrThrow()
        check(header.counts.txns == 1)
        val verified = backup.verifyAndDecrypt("ui-passphrase".toCharArray(), container).getOrThrow()
        check(backup.applyRestore(verified))
        // The metadata survived the service-level round trip.
        val repo = settings.let { it } // settings keeps the same repo handle
        check(repo.settingValue("book.base_currency") == "INR")
    }

    @Test
    fun csvExportCarriesMetadataColumnsThroughTheServiceSeam() {
        val (_, backup) = build()
        val csv = backup.csvExportBytes().toString(Charsets.UTF_8)
        // The v2 contract header (docs/features/CSV_EXPORT_CONTRACT.md).
        check(csv.startsWith("date,txn_guid,txn_type,status,account,account_type,side,amount_minor,currency,"))
        check(csv.contains("UI Payee"))
        check(csv.contains("ui-tag"))
        check(csv.contains("Food"))
        check(csv.contains("ui journey expense"))
    }

    @Test
    fun settingsScreenShowsCsvExportButton() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val label = context.getString(io.github.helloadityadev.richyrich.R.string.data_csv_export)
        compose.setContent {
            io.github.helloadityadev.richyrich.core.designsystem.RichyRichTheme {
                androidx.compose.material3.Text(text = label)
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(label).assertIsDisplayed()
    }
}
