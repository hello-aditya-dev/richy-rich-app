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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import io.github.helloadityadev.richyrich.R
import io.github.helloadityadev.richyrich.app.book.BookService
import io.github.helloadityadev.richyrich.app.book.BookViewModel
import io.github.helloadityadev.richyrich.core.designsystem.component.RRCard
import io.github.helloadityadev.richyrich.core.designsystem.tokens.RRSpacing
import io.github.helloadityadev.richyrich.domain.model.Currencies
import io.github.helloadityadev.richyrich.domain.model.Currency
import io.github.helloadityadev.richyrich.domain.model.Money

/**
 * The accounts hub (S-008 Sprint C, P0): every money place with its
 * live journal-derived balance, type and currency - with a real empty
 * state (never a placeholder list).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AccountsScreen(
    viewModel: BookViewModel,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
    val money = state.accounts.filter { it.type == "asset" || it.type == "liability" }
    var selectedAccount by rememberSaveable { mutableStateOf<Long?>(null) }

    LazyColumn(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(horizontal = RRSpacing.Screen),
        verticalArrangement = Arrangement.spacedBy(RRSpacing.Sm),
    ) {
        item {
            Text(
                stringResource(R.string.accounts_title),
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(vertical = RRSpacing.Md),
            )
        }
        if (money.isEmpty()) {
            item {
                RRCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(RRSpacing.Xl),
                        verticalArrangement = Arrangement.spacedBy(RRSpacing.Md),
                    ) {
                        Text(
                            stringResource(R.string.accounts_empty_title),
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
        }
        items(money, key = { it.id }) { account ->
            AccountRow(
                account = account,
                onClick = { selectedAccount = account.id },
            )
        }
        item { Spacer(Modifier.height(RRSpacing.Lg)) }
    }

    selectedAccount?.let { id ->
        androidx.compose.material3.ModalBottomSheet(
            onDismissRequest = { selectedAccount = null },
        ) {
            AccountHistorySheet(
                viewModel = viewModel,
                accountId = id,
            )
        }
    }
}

@Composable
private fun AccountRow(
    account: BookService.AccountView,
    onClick: () -> Unit,
) {
    val currency: Currency = runCatching { Currencies.forCode(account.currencyCode) }.getOrNull() ?: Currencies.INR
    RRCard(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(RRSpacing.Lg)
                    .semantics {
                        val desc = "${'$'}{account.name}, ${'$'}{typeLabel(account.type)}"
                        contentDescription = "${'$'}desc, balance ${'$'}{formatBalance(account, currency)}"
                    },
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(RRSpacing.Xs)) {
                Text(account.name, style = MaterialTheme.typography.titleMedium)
                Text(
                    typeLabel(account.type),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = formatBalance(account, currency),
                style = MaterialTheme.typography.titleMedium,
                color =
                    when {
                        account.type == "liability" -> MaterialTheme.colorScheme.error
                        account.balanceMinor >= 0 -> MaterialTheme.colorScheme.primary
                        else -> MaterialTheme.colorScheme.error
                    },
            )
        }
    }
}

private fun typeLabel(type: String): String =
    when (type) {
        "asset" -> "Asset"
        "liability" -> "Liability"
        else -> type
    }

private fun formatBalance(
    account: BookService.AccountView,
    currency: Currency,
): String {
    // Liabilities display as the owed magnitude; assets signed as held.
    val shown =
        if (account.type == "liability") {
            if (account.balanceMinor >= 0) account.balanceMinor else -account.balanceMinor
        } else {
            account.balanceMinor
        }
    return Money(shown, currency).format()
}
