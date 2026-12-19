package io.github.helloadityadev.richyrich.app.settings

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.github.helloadityadev.richyrich.core.backup.BackupHeader
import io.github.helloadityadev.richyrich.core.backup.IntegritySelfCheck
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * The settings screen's state holder (Track 2.5). Owns the three real
 * engines — [SettingsRepository] (persistence), [BackupService] (the
 * Track 2.4 container over SAF) and [IntegritySelfCheck] — so every row
 * on the screen maps to real behaviour, never a decorative toggle.
 *
 * Base currency: first-run setup + the immutability gate (the book's base
 * cannot change once an account exists — enforced in [SettingsRepository],
 * surfaced here as `baseCurrencyLocked`).
 */
@HiltViewModel
class SettingsViewModel
    @Inject
    constructor(
        application: Application,
        private val settings: SettingsRepository,
        private val backup: BackupService,
        private val integrity: IntegritySelfCheck,
    ) : AndroidViewModel(application) {
        val bookState: StateFlow<SettingsRepository.BookState> = settings.state

        /** True once ANY account exists — the base currency is locked. */
        val baseCurrencyLocked: Boolean get() = settings.isBaseCurrencyLocked

        fun chooseBaseCurrency(code: String): Boolean = settings.chooseBaseCurrency(code)

        fun setTheme(mode: SettingsRepository.ThemeMode) = settings.setTheme(mode)

        fun setHaptics(level: SettingsRepository.Haptics) = settings.setHaptics(level)

        fun setLocaleTag(tag: String) = settings.setLocaleTag(tag)

        fun setDateFormat(style: String) = settings.setDateFormat(style)

        fun setFirstDayOfWeek(isoDay: Int) = settings.setFirstDayOfWeek(isoDay)

        fun setLockTimeoutMinutes(minutes: Int) = settings.setLockTimeoutMinutes(minutes)

        // -- data section ----------------------------------------------------------

        /** The backup flow's UI state (SETTINGS.md § D). */
        data class DataState(
            val busy: Boolean = false,
            val backupDone: Boolean = false,
            val restorePreview: RestorePreview? = null,
            val integrityResults: List<IntegritySelfCheck.Result>? = null,
            val error: String? = null,
            /** S-014: the CSV export completion summary (null = no export yet). */
            val csvExportSummary: CsvExportSummary? = null,
        ) {
            data class RestorePreview(
                val header: BackupHeader,
                val bytes: ByteArray,
                val snapshotJson: String? = null, // set after passphrase verification
            )

            /** Row count + byte size of a finished CSV export (never truncated silently). */
            data class CsvExportSummary(
                val rows: Int,
                val bytes: Int,
            )
        }

        private val _dataState = MutableStateFlow(DataState())
        val dataState: StateFlow<DataState> = _dataState.asStateFlow()

        /** CREATE mode: run backup to the user-picked SAF location. */
        fun backupNow(
            passphrase: CharArray,
            uri: Uri,
        ) {
            viewModelScope.launch {
                _dataState.value = _dataState.value.copy(busy = true, error = null, backupDone = false)
                val ok =
                    withContext(Dispatchers.IO) {
                        runCatching {
                            val bytes = backup.createBackup(passphrase)
                            backup.writeToUri(uri, bytes)
                        }.isSuccess
                    }
                if (ok) settings.recordBackupCompleted()
                _dataState.value =
                    _dataState.value.copy(busy = false, backupDone = ok, error = if (ok) null else "backup failed")
            }
        }

        /**
         * S-014/S-015: CSV export of the whole book to the user-picked SAF
         * location (schema v3 — docs/features/CSV_EXPORT_CONTRACT.md).
         * Success reports the exact LOGICAL row count and byte size
         * (S-015 P0-B: the count comes from the exporter's record count,
         * never from physical newlines — quoted fields may contain CR/LF).
         * A cancelled picker never reaches here, and a failed write
         * reports failure (never false success — a truncated file must
         * not be reported complete).
         */
        fun exportCsv(uri: Uri) {
            viewModelScope.launch {
                _dataState.value = _dataState.value.copy(busy = true, error = null, csvExportSummary = null)
                val result =
                    withContext(Dispatchers.IO) {
                        runCatching {
                            val export = backup.csvExport()
                            val bytes = export.csv.toByteArray(Charsets.UTF_8)
                            val written = backup.writeToUri(uri, bytes)
                            if (written) export.dataRowCount to bytes.size else null
                        }.getOrNull()
                    }
                _dataState.value =
                    if (result == null) {
                        _dataState.value.copy(busy = false, error = "CSV export failed — nothing was written.")
                    } else {
                        _dataState.value.copy(
                            busy = false,
                            csvExportSummary =
                                DataState.CsvExportSummary(rows = result.first, bytes = result.second),
                        )
                    }
            }
        }

        /** RESTORE mode step 1: read the picked file, show the header preview. */
        fun readRestoreFile(uri: Uri) {
            viewModelScope.launch {
                _dataState.value = _dataState.value.copy(busy = true, error = null, restorePreview = null)
                val result =
                    withContext(Dispatchers.IO) {
                        val bytes = backup.readFromUri(uri)
                        if (bytes == null) {
                            null to "Could not read the selected file."
                        } else {
                            val header = backup.readHeader(bytes)
                            when {
                                header.isSuccess -> DataState.RestorePreview(header.getOrThrow(), bytes) to null
                                else -> null to (header.exceptionOrNull()?.message ?: "Unreadable backup file.")
                            }
                        }
                    }
                val (preview, error) = result
                _dataState.value =
                    _dataState.value.copy(busy = false, restorePreview = preview, error = error)
            }
        }

        /** RESTORE mode step 2: verify passphrase (fast key_check), show counts for confirmation. */
        fun verifyRestorePassphrase(passphrase: CharArray) {
            val preview = _dataState.value.restorePreview ?: return
            viewModelScope.launch {
                _dataState.value = _dataState.value.copy(busy = true, error = null)
                val json =
                    withContext(Dispatchers.IO) {
                        backup.verifyAndDecrypt(passphrase, preview.bytes).getOrNull()
                    }
                _dataState.value =
                    if (json != null) {
                        _dataState.value.copy(
                            busy = false,
                            restorePreview = preview.copy(snapshotJson = json),
                        )
                    } else {
                        _dataState.value.copy(busy = false, error = "The passphrase did not unlock this backup.")
                    }
            }
        }

        /** RESTORE mode step 3 (explicit confirm): apply atomically. */
        fun applyRestore() {
            val json = _dataState.value.restorePreview?.snapshotJson ?: return
            viewModelScope.launch {
                _dataState.value = _dataState.value.copy(busy = true, error = null)
                val ok =
                    withContext(Dispatchers.IO) {
                        runCatching { backup.applyRestore(json) }.getOrDefault(false)
                    }
                if (ok) settings.reload()
                _dataState.value =
                    _dataState.value.copy(
                        busy = false,
                        restorePreview = null,
                        error = if (ok) null else "Restore failed — your current book is unchanged.",
                    )
            }
        }

        fun dismissDataMessage() {
            _dataState.value = _dataState.value.copy(error = null, backupDone = false)
        }

        /** Integrity self-check: the 8 SET-03 checks over the live DB. */
        fun runIntegrityCheck() {
            viewModelScope.launch {
                _dataState.value = _dataState.value.copy(busy = true)
                val results =
                    withContext(Dispatchers.IO) {
                        runCatching { integrity.runAll() }.getOrDefault(emptyList())
                    }
                settings.recordIntegrityCheck()
                _dataState.value = _dataState.value.copy(busy = false, integrityResults = results)
            }
        }
    }
