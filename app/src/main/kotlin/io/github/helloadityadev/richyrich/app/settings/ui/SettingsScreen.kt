package io.github.helloadityadev.richyrich.app.settings.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.helloadityadev.richyrich.R
import io.github.helloadityadev.richyrich.app.settings.SettingsRepository
import io.github.helloadityadev.richyrich.app.settings.SettingsViewModel
import io.github.helloadityadev.richyrich.core.designsystem.component.RRCard
import io.github.helloadityadev.richyrich.core.designsystem.component.RRPrimaryButton
import io.github.helloadityadev.richyrich.core.designsystem.tokens.RRSpacing
import io.github.helloadityadev.richyrich.domain.model.Currencies
import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * The settings surface (Track 2.5, SETTINGS.md § structure): six groups —
 * ledger profile (base currency + live format previews), appearance,
 * security, data (backup/restore/integrity over the Track 2.4 container
 * via SAF), behaviour, about. Every row maps to the real persistence in
 * [SettingsRepository]; destructive actions confirm with their consequence
 * (restore replaces the current book).
 */
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    lockSummary: LockSummary,
    library: io.github.helloadityadev.richyrich.app.book.CategoryLibraryViewModel? = null,
    modifier: Modifier = Modifier,
) {
    val bookState by viewModel.bookState.collectAsStateWithDefault()
    val dataState by viewModel.dataState.collectAsStateWithDefault()
    var showCategories by
        androidx.compose.runtime.saveable.rememberSaveable {
            androidx.compose.runtime.mutableStateOf(false)
        }

    LazyColumn(
        modifier =
            modifier
                .fillMaxSize()
                .padding(horizontal = RRSpacing.Screen),
        verticalArrangement = Arrangement.spacedBy(RRSpacing.Md),
    ) {
        item { Text(stringResource(R.string.settings_title), style = MaterialTheme.typography.headlineMedium) }

        item { LedgerProfileSection(viewModel, bookState) }
        item { AppearanceSection(viewModel, bookState) }
        item { SecuritySection(viewModel, bookState, lockSummary) }
        if (library != null) {
            item {
                androidx.compose.material3.OutlinedButton(onClick = { showCategories = !showCategories }) {
                    Text(stringResource(R.string.settings_categories_entry))
                }
            }
            if (showCategories) {
                item { CategoryManageScreen(library) }
            }
        }
        item { DataSection(viewModel, dataState) }
        item { BehaviourSection() }
        item { AboutSection() }
        item { Spacer(Modifier.height(RRSpacing.Xl)) }
    }
}

/** The lock's live status, provided by the shell (wired to Track 2.2). */
data class LockSummary(
    val enabled: Boolean,
    val biometricAvailable: Boolean,
)

// ---------------------------------------------------------------- section A

@Composable
private fun LedgerProfileSection(
    viewModel: SettingsViewModel,
    book: SettingsRepository.BookState,
) {
    SettingsGroup(title = stringResource(R.string.settings_group_ledger)) {
        // Base currency — first-run choice, then immutable (the gate).
        if (book.isBaseCurrencyChosen) {
            SettingRow(
                title = stringResource(R.string.settings_base_currency),
                value = book.profile.baseCurrency ?: "",
            )
            if (viewModel.baseCurrencyLocked) {
                Text(
                    text = stringResource(R.string.settings_base_currency_locked_note),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = RRSpacing.Lg, bottom = RRSpacing.Md),
                )
            }
        } else {
            BaseCurrencyPicker(
                onChoose = { code -> viewModel.chooseBaseCurrency(code) },
            )
        }

        // Locale + date format with LIVE previews (SETTINGS.md rule).
        val localeTag = book.profile.localeTag
        SettingRow(
            title = stringResource(R.string.settings_locale),
            value = localeTag,
            preview = localePreview(localeTag),
        )
        LocalePickerRow(onPick = { viewModel.setLocaleTag(it) })

        val dateStyle = book.profile.dateFormat
        SettingRow(
            title = stringResource(R.string.settings_date_format),
            value = dateStyle,
            preview = datePreview(localeTag, dateStyle),
        )
        DateFormatPickerRow(onPick = { viewModel.setDateFormat(it) })

        SettingRow(
            title = stringResource(R.string.settings_first_day_of_week),
            value = dayName(book.profile.firstDayOfWeek),
        )
        FirstDayPickerRow(onPick = { viewModel.setFirstDayOfWeek(it) })
    }
}

/** First-run base currency choice with a live sample of each currency. */
@Composable
private fun BaseCurrencyPicker(onChoose: (String) -> Unit) {
    Column(modifier = Modifier.padding(horizontal = RRSpacing.Lg, vertical = RRSpacing.Md)) {
        Text(
            text = stringResource(R.string.settings_base_currency_setup),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(RRSpacing.Sm))
        Currencies.all.forEach { currency ->
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable(role = Role.Button) { onChoose(currency.code) }
                        .padding(vertical = RRSpacing.Sm)
                        .semantics {
                            contentDescription = "${currency.name} (${currency.code})"
                        },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${currency.symbol}  ${currency.code}",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.width(120.dp),
                )
                Text(
                    text = currency.name,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Text(
            text = stringResource(R.string.settings_base_currency_note),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun LocalePickerRow(onPick: (String) -> Unit) {
    ChoiceRow(
        options =
            listOf(
                "en-IN" to localePreview("en-IN"),
                "en-US" to localePreview("en-US"),
                "de-DE" to localePreview("de-DE"),
                "ja-JP" to localePreview("ja-JP"),
            ),
        onPick = onPick,
    )
}

@Composable
private fun DateFormatPickerRow(onPick: (String) -> Unit) {
    ChoiceRow(
        options =
            listOf(
                "short" to "17/12/26",
                "medium" to "17 Dec 2026",
                "long" to "17 December 2026",
            ),
        onPick = onPick,
    )
}

@Composable
private fun FirstDayPickerRow(onPick: (Int) -> Unit) {
    ChoiceRow(
        options =
            listOf(
                1 to "Mon–Sun (ISO)",
                7 to "Sun–Sat",
            ),
        onPick = onPick,
    )
}

@Composable
private fun <T> ChoiceRow(
    options: List<Pair<T, String>>,
    onPick: (T) -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = RRSpacing.Lg, vertical = RRSpacing.Xs)
                .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(RRSpacing.Md),
    ) {
        options.forEach { (value, label) ->
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                modifier =
                    Modifier
                        .weight(1f)
                        .clickable(role = Role.RadioButton) { onPick(value) }
                        .padding(vertical = RRSpacing.Sm)
                        .semantics { role = Role.RadioButton },
            )
        }
    }
}

// ---------------------------------------------------------------- section B

@Composable
private fun AppearanceSection(
    viewModel: SettingsViewModel,
    book: SettingsRepository.BookState,
) {
    SettingsGroup(title = stringResource(R.string.settings_group_appearance)) {
        ChoiceRow(
            options =
                listOf(
                    SettingsRepository.ThemeMode.SYSTEM to stringResource(R.string.theme_system),
                    SettingsRepository.ThemeMode.LIGHT to stringResource(R.string.theme_light),
                    SettingsRepository.ThemeMode.DARK to stringResource(R.string.theme_dark),
                ),
            onPick = { viewModel.setTheme(it) },
        )
        ChoiceRow(
            options =
                listOf(
                    SettingsRepository.Haptics.FULL to stringResource(R.string.haptics_full),
                    SettingsRepository.Haptics.MINIMAL to stringResource(R.string.haptics_minimal),
                    SettingsRepository.Haptics.OFF to stringResource(R.string.haptics_off),
                ),
            onPick = { viewModel.setHaptics(it) },
        )
    }
}

// ---------------------------------------------------------------- section C

@Composable
private fun SecuritySection(
    viewModel: SettingsViewModel,
    book: SettingsRepository.BookState,
    lockSummary: LockSummary,
) {
    SettingsGroup(title = stringResource(R.string.settings_group_security)) {
        // The live lock status card (SECURITY_AND_PRIVACY.md: trust made
        // visible). The enable/disable action itself lives in the lock
        // engine's surface; this card states and explains.
        Row(
            modifier = Modifier.fillMaxWidth().padding(RRSpacing.Lg),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (lockSummary.enabled) Icons.Filled.VerifiedUser else Icons.Filled.Archive,
                contentDescription = null,
                tint =
                    if (lockSummary.enabled) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
            )
            Spacer(Modifier.width(RRSpacing.Md))
            Column {
                Text(
                    text =
                        if (lockSummary.enabled) {
                            stringResource(R.string.security_lock_on)
                        } else {
                            stringResource(R.string.security_lock_off)
                        },
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text =
                        if (lockSummary.enabled) {
                            stringResource(R.string.security_lock_on_note)
                        } else {
                            stringResource(R.string.security_lock_off_note)
                        },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        SettingRow(
            title = stringResource(R.string.security_biometric),
            value =
                if (lockSummary.biometricAvailable) {
                    stringResource(R.string.security_biometric_available)
                } else {
                    stringResource(R.string.security_biometric_unavailable)
                },
        )
        SettingRow(
            title = stringResource(R.string.security_auto_lock),
            value = autoLockLabel(book.lockTimeoutMinutes),
        )
        ChoiceRow(
            options =
                listOf(
                    0 to stringResource(R.string.lock_timeout_immediate),
                    1 to stringResource(R.string.lock_timeout_1m),
                    5 to stringResource(R.string.lock_timeout_5m),
                    -1 to stringResource(R.string.lock_timeout_session),
                ),
            onPick = { viewModel.setLockTimeoutMinutes(it) },
        )
    }
}

// ---------------------------------------------------------------- section D

@Composable
private fun DataSection(
    viewModel: SettingsViewModel,
    data: SettingsViewModel.DataState,
) {
    val context = LocalContext.current
    var passphrase by rememberSaveable { mutableStateOf("") }
    var confirmRestore by rememberSaveable { mutableStateOf(false) }

    SettingsGroup(title = stringResource(R.string.settings_group_data)) {
        if (data.busy) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(RRSpacing.Lg),
                horizontalArrangement = Arrangement.spacedBy(RRSpacing.Md),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(modifier = Modifier.height(24.dp).width(24.dp))
                Text(stringResource(R.string.data_working), style = MaterialTheme.typography.bodyMedium)
            }
        }
        data.error?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = RRSpacing.Lg, vertical = RRSpacing.Xs),
            )
        }
        if (data.backupDone) {
            Text(
                text = stringResource(R.string.data_backup_done),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(horizontal = RRSpacing.Lg, vertical = RRSpacing.Xs),
            )
        }

        // Backup now → SAF "create document" picker, then passphrase.
        val backupLauncher =
            rememberLauncherForActivityResult(
                contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
            ) { uri ->
                if (uri != null) {
                    viewModel.backupNow(passphrase.toCharArray(), uri)
                    passphrase = ""
                }
            }

        OutlinedTextField(
            value = passphrase,
            onValueChange = { passphrase = it },
            label = { Text(stringResource(R.string.data_passphrase)) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = RRSpacing.Lg),
            singleLine = true,
        )
        RRPrimaryButton(
            text = stringResource(R.string.data_backup_now),
            onClick = { backupLauncher.launch("richy-backup.bin") },
            modifier = Modifier.fillMaxWidth().padding(horizontal = RRSpacing.Lg, vertical = RRSpacing.Xs),
            enabled = passphrase.length >= 6,
        )

        // Restore → SAF "open document" picker → preview → passphrase → confirm.
        val restoreLauncher =
            rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenDocument(),
            ) { uri ->
                if (uri != null) viewModel.readRestoreFile(uri)
            }
        RRPrimaryButton(
            text = stringResource(R.string.data_restore),
            onClick = { restoreLauncher.launch(arrayOf("application/octet-stream")) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = RRSpacing.Lg, vertical = RRSpacing.Xs),
        )

        // S-014: CSV export → SAF "create document" picker → completion
        // summary (row count + bytes). Cancellation is inert (no callback
        // with a null-less contract); a failed write surfaces as an error.
        CsvExportSection(
            viewModel = viewModel,
            busy = data.busy,
            summary = data.csvExportSummary,
        )

        data.restorePreview?.let { preview ->
            val header = preview.header
            RRCard(modifier = Modifier.fillMaxWidth().padding(RRSpacing.Lg)) {
                Column(
                    modifier = Modifier.padding(RRSpacing.Lg),
                    verticalArrangement = Arrangement.spacedBy(RRSpacing.Xs),
                ) {
                    Text(
                        text = stringResource(R.string.data_restore_preview_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text =
                            stringResource(
                                R.string.data_restore_preview_counts,
                                header.counts.accounts,
                                header.counts.txns,
                                header.counts.postings,
                            ),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        text =
                            stringResource(
                                R.string.data_restore_preview_meta,
                                header.base_currency,
                                header.app_version,
                            ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (preview.snapshotJson == null) {
                        OutlinedTextField(
                            value = passphrase,
                            onValueChange = { passphrase = it },
                            label = { Text(stringResource(R.string.data_passphrase)) },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                        )
                        RRPrimaryButton(
                            text = stringResource(R.string.data_restore_unlock),
                            onClick = { viewModel.verifyRestorePassphrase(passphrase.toCharArray()) },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = passphrase.isNotEmpty(),
                        )
                    } else {
                        Text(
                            text = stringResource(R.string.data_restore_ready),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        RRPrimaryButton(
                            text = stringResource(R.string.data_restore_apply),
                            onClick = { confirmRestore = true },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }

        if (confirmRestore) {
            AlertDialog(
                onDismissRequest = { confirmRestore = false },
                title = { Text(stringResource(R.string.data_restore_confirm_title)) },
                text = { Text(stringResource(R.string.data_restore_confirm_body)) },
                confirmButton = {
                    TextButton(onClick = {
                        confirmRestore = false
                        viewModel.applyRestore()
                    }) { Text(stringResource(R.string.data_restore_confirm_yes)) }
                },
                dismissButton = {
                    TextButton(onClick = { confirmRestore = false }) {
                        Text(stringResource(R.string.data_restore_confirm_no))
                    }
                },
            )
        }

        // Integrity self-check.
        RRPrimaryButton(
            text = stringResource(R.string.data_integrity_check),
            onClick = viewModel::runIntegrityCheck,
            modifier = Modifier.fillMaxWidth().padding(horizontal = RRSpacing.Lg, vertical = RRSpacing.Xs),
        )
        data.integrityResults?.let { results ->
            RRCard(modifier = Modifier.fillMaxWidth().padding(horizontal = RRSpacing.Lg)) {
                Column(modifier = Modifier.padding(RRSpacing.Lg)) {
                    val allPass = results.all { it.passed }
                    Text(
                        text =
                            if (allPass) {
                                stringResource(R.string.integrity_all_pass)
                            } else {
                                stringResource(R.string.integrity_failures)
                            },
                        style = MaterialTheme.typography.titleMedium,
                        color =
                            if (allPass) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.error
                            },
                    )
                    results.forEach { r ->
                        Text(
                            text = (if (r.passed) "✓ " else "✗ ") + r.check,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- section E

/** S-014: the CSV-export row (SAF create-document + completion summary). */
@Composable
private fun CsvExportSection(
    viewModel: SettingsViewModel,
    busy: Boolean,
    summary: SettingsViewModel.DataState.CsvExportSummary?,
) {
    val csvLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument("text/csv"),
        ) { uri ->
            if (uri != null) viewModel.exportCsv(uri)
        }
    RRPrimaryButton(
        text = stringResource(R.string.data_csv_export),
        onClick = { csvLauncher.launch("richy-rich-ledger.csv") },
        modifier = Modifier.fillMaxWidth().padding(horizontal = RRSpacing.Lg, vertical = RRSpacing.Xs),
        enabled = !busy,
    )
    summary?.let { s ->
        Text(
            text = stringResource(R.string.data_csv_export_done, s.rows, s.bytes),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = RRSpacing.Lg, vertical = RRSpacing.Xs),
        )
    }
}

@Composable
private fun BehaviourSection() {
    SettingsGroup(title = stringResource(R.string.settings_group_behaviour)) {
        Text(
            text = stringResource(R.string.behaviour_pending_note),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(RRSpacing.Lg),
        )
    }
}

// ---------------------------------------------------------------- section F

@Composable
private fun AboutSection() {
    val context = LocalContext.current
    val version =
        remember(context) {
            runCatching {
                context.packageManager.getPackageInfo(context.packageName, 0).versionName
            }.getOrNull() ?: "—"
        }
    SettingsGroup(title = stringResource(R.string.settings_group_about)) {
        SettingRow(title = stringResource(R.string.about_version), value = version)
        SettingRow(
            title = stringResource(R.string.about_licences),
            value = stringResource(R.string.about_licences_value),
        )
        SettingRow(
            title = stringResource(R.string.about_privacy),
            value = stringResource(R.string.about_privacy_value),
        )
    }
}

// ---------------------------------------------------------------- building blocks

@Composable
private fun SettingsGroup(
    title: String,
    content: @Composable () -> Unit,
) {
    Column {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = RRSpacing.Xs, top = RRSpacing.Sm, bottom = RRSpacing.Xs),
        )
        RRCard(modifier = Modifier.fillMaxWidth()) { Column { content() } }
    }
}

@Composable
private fun SettingRow(
    title: String,
    value: String,
    preview: String? = null,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = RRSpacing.Lg, vertical = RRSpacing.Md),
        verticalArrangement = Arrangement.spacedBy(RRSpacing.Xs),
    ) {
        Row(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        preview?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
}

// ---------------------------------------------------------------- previews

private fun localePreview(tag: String): String {
    val locale = Locale.forLanguageTag(tag)
    val nf = NumberFormat.getCurrencyInstance(locale)
    return nf.format(123456.78)
}

private fun datePreview(
    tag: String,
    style: String,
): String {
    val locale = Locale.forLanguageTag(tag)
    val formatter =
        when (style) {
            "short" -> DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT).withLocale(locale)
            "long" -> DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale)
            else -> DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
        }
    return LocalDate.of(2026, 12, 17).format(formatter)
}

private fun dayName(isoDay: Int): String =
    when (isoDay) {
        1 -> "Monday"
        7 -> "Sunday"
        else -> "Day $isoDay"
    }

private fun autoLockLabel(minutes: Int): String =
    when (minutes) {
        0 -> "Immediately"
        -1 -> "Only when the app restarts"
        else -> "After $minutes minutes"
    }

// Small helper so the screen works with plain collectAsState of StateFlows.
@Composable
private fun <T> kotlinx.coroutines.flow.StateFlow<T>.collectAsStateWithDefault(): androidx.compose.runtime.State<T> =
    collectAsState()
