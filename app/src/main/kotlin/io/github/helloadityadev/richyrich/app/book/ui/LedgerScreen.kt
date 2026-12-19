package io.github.helloadityadev.richyrich.app.book.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.github.helloadityadev.richyrich.R
import io.github.helloadityadev.richyrich.app.book.BookViewModel
import io.github.helloadityadev.richyrich.core.database.repo.LedgerRow
import io.github.helloadityadev.richyrich.core.designsystem.component.RRCard
import io.github.helloadityadev.richyrich.core.designsystem.tokens.RRSpacing
import io.github.helloadityadev.richyrich.domain.model.Currencies
import io.github.helloadityadev.richyrich.domain.model.Currency
import io.github.helloadityadev.richyrich.domain.model.Money
import kotlinx.coroutines.launch

/**
 * The real ledger (S-008 Sprint C): chronological posting rows with
 * running balance — the books, journal-derived, replacing the Track 0
 * 10k-row prototype (the prototype served its performance purpose).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LedgerScreen(
    viewModel: BookViewModel,
    library: io.github.helloadityadev.richyrich.app.book.CategoryLibraryViewModel,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
    val csvState by viewModel.csvExport.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current
    val currency: Currency =
        runCatching { Currencies.forCode(state.baseCurrency) }.getOrNull() ?: Currencies.INR
    var selectedGuid by rememberSaveable { mutableStateOf<String?>(null) }
    // S-013: fold-aware category filter — the rows still come from the
    // journal; the filter only narrows the display.
    var categoryFilter by rememberSaveable { mutableStateOf<String?>(null) }
    val ledgerRows = viewModel.filteredLedger(categoryFilter)
    val filterOptions = library.categoryAccountsForEntry(null).map { it.name }

    // S-015 P0-C: filtered-view CSV export. The picker hands back a SAF
    // document; the VM exports EXACTLY `ledgerRows` (the visible, filtered
    // set — never a re-query), and the write itself runs in the composable's
    // content resolver on Dispatchers.IO.
    val csvScope = androidx.compose.runtime.rememberCoroutineScope()
    val csvLauncher =
        androidx.activity.compose.rememberLauncherForActivityResult(
            contract =
                androidx.activity.result.contract.ActivityResultContracts
                    .CreateDocument("text/csv"),
        ) { uri ->
            if (uri != null) {
                csvScope.launch {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        viewModel.exportVisibleCsv(ledgerRows) { bytes ->
                            context.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                                out.write(bytes)
                                out.flush()
                            } != null
                        }
                    }
                }
            }
        }

    androidx.compose.foundation.layout.Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = RRSpacing.Screen),
    ) {
        androidx.compose.foundation.layout.Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement =
                androidx.compose.foundation.layout.Arrangement
                    .spacedBy(RRSpacing.Sm),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            androidx.compose.material3.FilterChip(
                selected = categoryFilter != null,
                onClick = { categoryFilter = if (categoryFilter == null) filterOptions.firstOrNull() else null },
                label = {
                    Text(
                        categoryFilter
                            ?: stringResource(io.github.helloadityadev.richyrich.R.string.ledger_filter_category),
                    )
                },
            )
            // S-015 P0-C: export the currently visible (filtered) rows.
            androidx.compose.material3.AssistChip(
                onClick = { csvLauncher.launch("richy-rich-ledger-filtered.csv") },
                enabled = !csvState.busy,
                label = {
                    Text(
                        if (csvState.busy) {
                            stringResource(io.github.helloadityadev.richyrich.R.string.ledger_csv_working)
                        } else {
                            stringResource(io.github.helloadityadev.richyrich.R.string.ledger_csv_export_visible)
                        },
                    )
                },
            )
        }
        // Completion/error feedback (dismiss on tap; auto-stays until read).
        if (csvState.done || csvState.error != null) {
            Text(
                text =
                    csvState.error
                        ?: stringResource(
                            io.github.helloadityadev.richyrich.R.string.ledger_csv_done,
                            csvState.rows,
                            csvState.bytes,
                        ),
                style = MaterialTheme.typography.bodySmall,
                color =
                    if (csvState.error != null) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = RRSpacing.Xs)
                        .clickable { viewModel.dismissCsvSummary() },
            )
        }
        if (categoryFilter != null) {
            androidx.compose.foundation.layout.Row(
                horizontalArrangement =
                    androidx.compose.foundation.layout.Arrangement
                        .spacedBy(RRSpacing.Sm),
                modifier = Modifier.fillMaxWidth(),
            ) {
                filterOptions.take(6).forEach { name ->
                    androidx.compose.material3.FilterChip(
                        selected = categoryFilter == name,
                        onClick = { categoryFilter = name },
                        label = { Text(name) },
                    )
                }
            }
        }
        LazyColumn(
            modifier =
                Modifier
                    .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(RRSpacing.Xs),
        ) {
            item {
                Text(
                    stringResource(R.string.ledger_title),
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.padding(vertical = RRSpacing.Md),
                )
            }
            if (ledgerRows.isEmpty()) {
                item {
                    RRCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(RRSpacing.Xl),
                            verticalArrangement = Arrangement.spacedBy(RRSpacing.Md),
                        ) {
                            Text(
                                stringResource(R.string.ledger_empty_title),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                stringResource(R.string.ledger_empty_body),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            } else {
                items(ledgerRows, key = { "${it.txnGuid}-${it.accountId}" }) { row ->
                    LedgerRowCard(
                        row = row,
                        currency = currency,
                        onClick = { selectedGuid = row.txnGuid },
                    )
                }
            }
            item { Spacer(Modifier.height(RRSpacing.Lg)) }
        }
    }

    selectedGuid?.let { guid ->
        androidx.compose.material3.ModalBottomSheet(
            onDismissRequest = { selectedGuid = null },
        ) {
            TxnDetailSheet(
                viewModel = viewModel,
                guid = guid,
                onDismiss = { selectedGuid = null },
            )
        }
    }
}

/** One posting row: date, account, side indicator, amount, running balance. */
@Composable
internal fun LedgerRowCard(
    row: LedgerRow,
    currency: Currency,
    onClick: (() -> Unit)? = null,
) {
    RRCard(
        modifier =
            Modifier
                .fillMaxWidth()
                .let { m -> if (onClick != null) m.then(Modifier.clickable(onClick = onClick)) else m },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(RRSpacing.Lg),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(RRSpacing.Xs)) {
                Text(row.dateLocal, style = MaterialTheme.typography.labelMedium)
                Text(
                    "${row.txnType.replaceFirstChar { it.uppercase() }} · ${row.accountName}",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Column(
                horizontalAlignment = androidx.compose.ui.Alignment.End,
                verticalArrangement = Arrangement.spacedBy(RRSpacing.Xs),
            ) {
                val amount = Money(row.amountMinor, currency)
                Text(
                    amount.format(),
                    style = MaterialTheme.typography.titleMedium,
                    color =
                        if (row.side ==
                            "debit"
                        ) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                )
                Text(
                    Money(row.runningSigned, currency).format(),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
