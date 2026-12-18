package io.github.helloadityadev.richyrich.app.book.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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

/**
 * Global search (S-009 Slice 6): searches notes and account/category
 * names across the whole journal. Live results as you type (debounced
 * by Compose recomposition), clear no-result and empty-query states,
 * and the query survives process death (rememberSaveable).
 */
@Composable
fun SearchScreen(
    viewModel: BookViewModel,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
    val currency: Currency =
        runCatching { Currencies.forCode(state.baseCurrency) }.getOrNull() ?: Currencies.INR
    var query by rememberSaveable { mutableStateOf("") }

    val results: List<LedgerRow> =
        if (query.length >= 2) viewModel.search(query) else emptyList()

    LazyColumn(
        modifier = modifier.fillMaxWidth().padding(horizontal = RRSpacing.Screen),
        verticalArrangement = Arrangement.spacedBy(RRSpacing.Xs),
    ) {
        item {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text(stringResource(R.string.search_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(vertical = RRSpacing.Md),
            )
        }
        when {
            query.length < 2 -> {
                item {
                    Text(
                        stringResource(R.string.search_prompt),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            results.isEmpty() -> {
                item {
                    Text(
                        stringResource(R.string.search_no_results, query),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            else -> {
                items(results, key = { "${it.txnGuid}-${it.accountId}" }) { row ->
                    RRCard(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(RRSpacing.Lg)) {
                            Text(
                                row.accountName,
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                "${row.dateLocal} · ${row.txnType.replaceFirstChar { it.uppercase() }} · " +
                                    Money(row.amountMinor, currency).format(),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}
