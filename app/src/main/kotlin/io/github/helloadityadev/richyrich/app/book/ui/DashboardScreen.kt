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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.github.helloadityadev.richyrich.R
import io.github.helloadityadev.richyrich.app.book.BookViewModel
import io.github.helloadityadev.richyrich.core.database.repo.LedgerRow
import io.github.helloadityadev.richyrich.core.designsystem.component.RRCard
import io.github.helloadityadev.richyrich.core.designsystem.tokens.RRSpacing
import io.github.helloadityadev.richyrich.domain.model.Currencies
import io.github.helloadityadev.richyrich.domain.model.Money

/**
 * The real dashboard (S-008 Sprint C): net worth, assets, liabilities,
 * month income/expense — every figure journal-derived via
 * [BookViewModel.dashboard]. Empty state when no entries exist. Replaces
 * the Track 2.1 placeholder (which correctly rendered no fake numbers).
 */
@Composable
fun DashboardScreen(
    viewModel: BookViewModel,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
    val dash = state.dashboard
    val currency = runCatching { Currencies.forCode(state.baseCurrency) }.getOrNull() ?: Currencies.INR

    LazyColumn(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = RRSpacing.Screen),
        verticalArrangement = Arrangement.spacedBy(RRSpacing.Sm),
    ) {
        item {
            Text(
                stringResource(R.string.tab_home_title),
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(vertical = RRSpacing.Md),
            )
        }
        if (dash == null || state.accounts.none { it.type == "asset" || it.type == "liability" }) {
            item {
                RRCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(RRSpacing.Xl),
                        verticalArrangement = Arrangement.spacedBy(RRSpacing.Md),
                    ) {
                        Text(
                            stringResource(R.string.dashboard_awaits_first_account),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            stringResource(R.string.accounts_empty_body),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        } else {
            item {
                RRCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(RRSpacing.Xl),
                        verticalArrangement = Arrangement.spacedBy(RRSpacing.Md),
                    ) {
                        Text(
                            stringResource(R.string.dashboard_net_worth_label),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            Money(dash.netWorthMinor, currency).format(),
                            style = MaterialTheme.typography.headlineMedium,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(RRSpacing.Xl)) {
                            Column {
                                Text(
                                    stringResource(R.string.dashboard_assets_label),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    Money(dash.assetsMinor, currency).format(),
                                    style = MaterialTheme.typography.titleMedium,
                                )
                            }
                            Column {
                                Text(
                                    stringResource(R.string.dashboard_liabilities_label),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    Money(dash.liabilitiesMinor, currency).format(),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                }
            }
            item {
                RRCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(RRSpacing.Lg),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column {
                            Text(
                                stringResource(R.string.dashboard_income_label),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                Money(dash.incomeThisMonthMinor, currency).format(),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Column(horizontalAlignment = androidx.compose.ui.Alignment.End) {
                            Text(
                                stringResource(R.string.dashboard_expenses_label),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                Money(dash.expensesThisMonthMinor, currency).format(),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
            item {
                Text(
                    stringResource(R.string.dashboard_recent),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = RRSpacing.Md),
                )
            }
            val recent: List<LedgerRow> = state.ledger.takeLast(20).reversed()
            items(recent, key = { "${it.txnGuid}-${it.accountId}" }) { row: LedgerRow ->
                LedgerRowCard(row = row, currency = currency)
            }
        }
        item { Spacer(Modifier.height(RRSpacing.Lg)) }
    }
}
