package io.github.helloadityadev.richyrich.app.settings.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import io.github.helloadityadev.richyrich.R
import io.github.helloadityadev.richyrich.app.settings.SettingsViewModel
import io.github.helloadityadev.richyrich.core.designsystem.component.RRCard
import io.github.helloadityadev.richyrich.core.designsystem.tokens.RRSpacing
import io.github.helloadityadev.richyrich.domain.model.Currencies
import io.github.helloadityadev.richyrich.domain.model.Money

/**
 * First-run base-currency setup (Track 2.5; SCREEN_SPECIFICATIONS.md § 15
 * onboarding step 1 — the only unskippable step). The book's base unit
 * must exist before the first account (finding F-006); this screen makes
 * that one decision a calm, confident product moment — the first screen
 * of the owner's financial book.
 */
@Composable
fun FirstRunBaseCurrencyScreen(
    settingsViewModel: SettingsViewModel,
    modifier: Modifier = Modifier,
) {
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
                text = stringResource(R.string.welcome_title),
                style = MaterialTheme.typography.displayLarge,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = stringResource(R.string.welcome_base_currency_lede),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            RRCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(RRSpacing.Lg),
                    verticalArrangement = Arrangement.spacedBy(RRSpacing.Xs),
                ) {
                    Currencies.all.forEach { currency ->
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .clickable(role = Role.RadioButton) {
                                        settingsViewModel.chooseBaseCurrency(currency.code)
                                    }.padding(vertical = RRSpacing.Md)
                                    .semantics {
                                        contentDescription =
                                            "${currency.name}, ${currency.code}, sample ${Money.of(
                                                123456,
                                                78,
                                                currency,
                                            ).format()}"
                                    },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = false, onClick = null)
                            Spacer(Modifier.width(RRSpacing.Md))
                            Column {
                                Text(
                                    text = "${currency.symbol} ${currency.code}",
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(
                                    text = currency.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.weight(1f))
                            Text(
                                text = Money.of(123456, 78, currency).format(),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }

            Text(
                text = stringResource(R.string.welcome_base_currency_note),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(RRSpacing.Xl))
        }
    }
}
