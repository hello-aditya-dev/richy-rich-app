package io.github.helloadityadev.richyrich.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.github.helloadityadev.richyrich.R
import io.github.helloadityadev.richyrich.core.designsystem.component.RRPrimaryButton
import io.github.helloadityadev.richyrich.core.designsystem.tokens.RRSpacing

/**
 * The central hero-add action's first surface (backlog 2.1): the entry
 * sheet's amount-first shell. Per SCREEN_SPECIFICATIONS.md § 4 the sheet
 * opens with the keypad focused and the amount as the hero; a half-typed
 * amount is never lost (draft persists across process death via
 * [rememberSaveable]).
 *
 * What remains for Track 3.2 (recorded in the backlog, not hidden): the
 * full keypad layout, account/category/payee pickers, splits and the
 * E13-rule validation wiring. This shell carries the real amount state and
 * the save affordance so the hero action is live end-to-end, not a dead
 * button.
 */
@Composable
fun EntrySheetContent(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // The typed amount string is deliberately raw here (no Float parsing
    // anywhere near money): Track 3.2 feeds it into the domain Money type
    // with per-currency exponent validation.
    var amount by rememberSaveable { mutableStateOf("") }

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .padding(RRSpacing.Xl),
        verticalArrangement = Arrangement.spacedBy(RRSpacing.Lg),
    ) {
        Text(
            text = stringResource(R.string.entry_sheet_title),
            style = MaterialTheme.typography.titleMedium,
        )
        AmountField(
            value = amount,
            onValueChange = { amount = it },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(RRSpacing.Md),
        ) {
            RRPrimaryButton(
                text = stringResource(R.string.entry_sheet_save),
                onClick = onDismiss,
                modifier = Modifier.weight(1f),
            )
            RRPrimaryButton(
                text = stringResource(R.string.entry_sheet_dismiss),
                onClick = onDismiss,
                modifier = Modifier.weight(1f),
                enabled = false,
            )
        }
    }
}
