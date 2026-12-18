package io.github.helloadityadev.richyrich.app.ui

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import io.github.helloadityadev.richyrich.R

/**
 * The entry sheet's amount field — amount-first per SCREEN_SPECIFICATIONS.md
 * § 4: the sheet opens with this focused, and the value is preserved
 * (rememberSaveable) across configuration changes and process death.
 * Digits-only input; the currency exponent rule is applied by the domain
 * layer in Track 3.2, never by parsing to a float here.
 */
@Composable
fun AmountField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { raw ->
            val filtered = raw.filter { it.isDigit() || it == '.' }
            onValueChange(filtered)
        },
        modifier = modifier,
        label = { Text(stringResource(R.string.entry_amount_label)) },
        placeholder = { Text(stringResource(R.string.entry_amount_placeholder)) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        singleLine = true,
        textStyle = MaterialTheme.typography.titleLarge,
    )
}
