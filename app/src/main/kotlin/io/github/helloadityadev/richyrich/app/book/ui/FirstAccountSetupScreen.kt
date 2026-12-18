package io.github.helloadityadev.richyrich.app.book.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import io.github.helloadityadev.richyrich.R
import io.github.helloadityadev.richyrich.app.book.AmountParser
import io.github.helloadityadev.richyrich.app.book.BookViewModel
import io.github.helloadityadev.richyrich.core.designsystem.component.RRCard
import io.github.helloadityadev.richyrich.core.designsystem.component.RRPrimaryButton
import io.github.helloadityadev.richyrich.core.designsystem.tokens.RRSpacing
import io.github.helloadityadev.richyrich.domain.model.AccountType
import io.github.helloadityadev.richyrich.domain.model.Currencies

/**
 * First-account setup (S-008 Sprint C): the second unskippable-feeling
 * step of first run (after base currency). Creates the first money place
 * with its opening balance - posted to the journal, so the books are
 * correct from the first row (Equity:Opening Balances credited).
 */
@Composable
fun FirstAccountSetupScreen(
    bookViewModel: BookViewModel,
    modifier: Modifier = Modifier,
) {
    val state by bookViewModel.state.collectAsState()
    var name by rememberSaveable { mutableStateOf("") }
    var type by rememberSaveable { mutableStateOf(AccountType.ASSET.name) }
    var openingRaw by rememberSaveable { mutableStateOf("") }
    val defaultName = stringResource(R.string.first_account_default_name)

    LaunchedEffect(Unit) { bookViewModel.ensureDefaultCategories() }

    val currency =
        runCatching { Currencies.forCode(state.baseCurrency) }.getOrNull() ?: Currencies.INR
    val opening = AmountParser.parse(openingRaw, currency)

    Surface(color = MaterialTheme.colorScheme.background, modifier = modifier.fillMaxSize()) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(RRSpacing.Xl),
            verticalArrangement = Arrangement.spacedBy(RRSpacing.Lg),
        ) {
            Text(
                stringResource(R.string.first_account_title),
                style = MaterialTheme.typography.headlineMedium,
            )
            Text(
                stringResource(R.string.first_account_lede),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            RRCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(RRSpacing.Lg),
                    verticalArrangement = Arrangement.spacedBy(RRSpacing.Md),
                ) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text(stringResource(R.string.first_account_name)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Text(
                        stringResource(R.string.first_account_type),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    listOf(
                        AccountType.ASSET to stringResource(R.string.first_account_type_asset),
                        AccountType.LIABILITY to stringResource(R.string.first_account_type_liability),
                    ).forEach { (t, label) ->
                        androidx.compose.foundation.layout.Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .let { m ->
                                        m.then(
                                            Modifier.semantics {
                                                contentDescription = label
                                            },
                                        )
                                    },
                            horizontalArrangement = Arrangement.spacedBy(RRSpacing.Md),
                        ) {
                            RadioButton(selected = type == t.name, onClick = { type = t.name })
                            Text(
                                label,
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.padding(top = RRSpacing.Md),
                            )
                        }
                    }

                    OutlinedTextField(
                        value = openingRaw,
                        onValueChange = { raw -> openingRaw = raw.filter { it.isDigit() || it == '.' || it == ',' } },
                        label = { Text(stringResource(R.string.first_account_opening)) },
                        supportingText = {
                            val ok = opening.getOrNull()
                            if (openingRaw.isNotBlank() && ok != null) {
                                Text(AmountParser.preview(ok.minor, currency))
                            } else {
                                Text(stringResource(R.string.entry_amount_hint))
                            }
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            RRPrimaryButton(
                text = stringResource(R.string.first_account_create),
                onClick = {
                    val amount = opening.getOrNull()?.minor ?: 0L
                    bookViewModel.addAccount(
                        name.ifBlank { defaultName },
                        AccountType.valueOf(type),
                        amount,
                    )
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = true,
            )

            state.lastError?.let {
                Text(it, color = MaterialTheme.colorScheme.error)
            }
        }
    }
}
