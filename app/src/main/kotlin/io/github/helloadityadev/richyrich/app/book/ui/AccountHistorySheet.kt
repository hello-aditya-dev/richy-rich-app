package io.github.helloadityadev.richyrich.app.book.ui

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
import androidx.compose.runtime.LaunchedEffect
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

/**
 * Per-account history (S-009 Slice 5): chronological postings of ONE
 * account with the journal-derived RUNNING balance on every row (the
 * same projection the ledger uses — database parity, not UI recomputes).
 * Shows the account header (type, currency, live balance) and a real
 * empty state.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountHistorySheet(
    viewModel: BookViewModel,
    accountId: Long,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
    val currency: Currency =
        runCatching { Currencies.forCode(state.baseCurrency) }.getOrNull() ?: Currencies.INR
    var rows by rememberSaveable { mutableStateOf(listOf<LedgerRow>()) }
    var accountName by rememberSaveable { mutableStateOf("") }
    var balanceMinor by rememberSaveable { mutableStateOf(0L) }

    LaunchedEffect(accountId) {
        rows = viewModel.accountHistory(accountId)
        state.accounts.firstOrNull { it.id == accountId }?.let {
            accountName = it.name
            balanceMinor = it.balanceMinor
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxWidth().padding(horizontal = RRSpacing.Xl),
        verticalArrangement = Arrangement.spacedBy(RRSpacing.Xs),
    ) {
        item {
            Text(accountName, style = MaterialTheme.typography.titleLarge)
            Text(
                stringResource(
                    R.string.account_history_balance,
                    Money(balanceMinor, currency).format(),
                ),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(vertical = RRSpacing.Sm),
            )
        }
        if (rows.isEmpty()) {
            item {
                RRCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(RRSpacing.Xl),
                        verticalArrangement = Arrangement.spacedBy(RRSpacing.Md),
                    ) {
                        Text(
                            stringResource(R.string.account_history_empty),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }
            }
        } else {
            items(rows, key = { "${it.txnGuid}-${it.accountId}" }) { row ->
                RRCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(RRSpacing.Lg),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column {
                            Text(row.dateLocal, style = MaterialTheme.typography.labelMedium)
                            Text(
                                row.txnType.replaceFirstChar { it.uppercase() },
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        Column(horizontalAlignment = androidx.compose.ui.Alignment.End) {
                            Text(
                                Money(row.amountMinor, currency).format(),
                                style = MaterialTheme.typography.titleSmall,
                                color =
                                    if (row.side == "debit") {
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
        }
        item { Spacer(Modifier.height(RRSpacing.Sm)) }
    }
}
