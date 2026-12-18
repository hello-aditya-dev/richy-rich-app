package io.github.helloadityadev.richyrich.app.book.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.ui.text.input.KeyboardType
import io.github.helloadityadev.richyrich.R
import io.github.helloadityadev.richyrich.app.book.AmountParser
import io.github.helloadityadev.richyrich.app.book.BookViewModel
import io.github.helloadityadev.richyrich.core.designsystem.component.RRPrimaryButton
import io.github.helloadityadev.richyrich.core.designsystem.tokens.RRSpacing
import io.github.helloadityadev.richyrich.domain.model.Currencies
import io.github.helloadityadev.richyrich.domain.model.TxnType

/**
 * The REAL entry flow (S-008 Sprint C): income/expense/transfer modes,
 * amount-first with live preview through [AmountParser] (exact minor
 * units, never Float), account/category pickers, note, immediate
 * validation feedback and save. Replaces the Track 2.1 prototype
 * sheet. Draft state is rememberSaveable: process death never eats a
 * half-typed entry.
 */
@Composable
fun EntrySheet(
    viewModel: BookViewModel,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
    var mode by rememberSaveable { mutableStateOf(TxnType.EXPENSE.name) }
    var amountRaw by rememberSaveable { mutableStateOf("") }
    var note by rememberSaveable { mutableStateOf("") }
    var primary by rememberSaveable { mutableStateOf<String?>(null) }
    var secondary by rememberSaveable { mutableStateOf<String?>(null) }

    val base = state.baseCurrency
    val currency = runCatching { Currencies.forCode(base) }.getOrNull() ?: Currencies.INR
    val parsed = AmountParser.parse(amountRaw, currency)
    val moneyAccounts = viewModel.moneyAccounts()
    val categoryAccounts = viewModel.categoryAccounts()
    val txnType = TxnType.valueOf(mode)

    // Default selections once accounts exist.
    LaunchedEffect(moneyAccounts.size) {
        if (primary == null && moneyAccounts.isNotEmpty()) primary = moneyAccounts[0].name
    }

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(RRSpacing.Xl),
        verticalArrangement = Arrangement.spacedBy(RRSpacing.Md),
    ) {
        Text(stringResource(R.string.entry_new_title), style = MaterialTheme.typography.titleLarge)

        // Mode selector: three segments, semantic differentiation.
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            TxnType.entries
                .filter { it in listOf(TxnType.EXPENSE, TxnType.INCOME, TxnType.TRANSFER) }
                .forEachIndexed { index, t ->
                    SegmentedButton(
                        selected = txnType == t,
                        onClick = { mode = t.name },
                        shape = SegmentedButtonDefaults.itemShape(index = index, count = 3),
                    ) {
                        Text(modeLabel(t))
                    }
                }
        }

        // Amount-first hero field with live exact preview.
        OutlinedTextField(
            value = amountRaw,
            onValueChange = { raw -> amountRaw = raw.filter { it.isDigit() || it == '.' || it == ',' } },
            label = { Text(stringResource(R.string.entry_amount_label)) },
            supportingText = {
                val ok = parsed.getOrNull()
                if (amountRaw.isNotBlank() && ok != null) {
                    Text(AmountParser.preview(ok.minor, currency))
                } else if (amountRaw.isNotBlank()) {
                    Text(
                        parsed.exceptionOrNull()?.message ?: stringResource(R.string.entry_amount_hint),
                        color = MaterialTheme.colorScheme.error,
                    )
                } else {
                    Text(stringResource(R.string.entry_amount_hint))
                }
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            singleLine = true,
            textStyle = MaterialTheme.typography.headlineMedium,
        )

        // Pickers as simple dropdown rows (comp/UX hardening follows).
        DropdownRow(
            label = stringForPrimary(txnType),
            options = moneyAccounts.map { it.name },
            selected = primary,
            onSelect = { primary = it },
        )
        DropdownRow(
            label = stringForSecondary(txnType),
            options =
                when (txnType) {
                    TxnType.TRANSFER -> moneyAccounts.map { it.name }
                    else -> categoryAccounts.map { it.name }
                },
            selected = secondary,
            onSelect = { secondary = it },
        )

        OutlinedTextField(
            value = note,
            onValueChange = { note = it },
            label = { Text(stringResource(R.string.entry_note_label)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        state.lastError?.let { Text(it, color = MaterialTheme.colorScheme.error) }

        val canSave =
            parsed.getOrNull() != null && primary != null && secondary != null &&
                (txnType != TxnType.TRANSFER || primary != secondary)

        RRPrimaryButton(
            text = stringResource(R.string.entry_save),
            onClick = {
                val p = parsed.getOrNull()
                if (p != null && primary != null && secondary != null) {
                    viewModel.postEntry(txnType, p.minor, primary!!, secondary!!, note.ifBlank { null })
                    viewModel.clearMessages()
                    onDismiss()
                }
            },
            modifier = Modifier.fillMaxWidth(),
            enabled = canSave,
        )
        Spacer(Modifier.height(RRSpacing.Sm))
    }
}

@Composable
private fun DropdownRow(
    label: String,
    options: List<String>,
    selected: String?,
    onSelect: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(RRSpacing.Xs)) {
        Text(label, style = MaterialTheme.typography.labelMedium)
        if (options.isEmpty()) {
            Text(
                stringResource(R.string.entry_no_accounts_yet),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            options.forEach { option ->
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn()
                            .let { m ->
                                m
                            },
                    horizontalArrangement = Arrangement.spacedBy(RRSpacing.Md),
                ) {
                    androidx.compose.material3.RadioButton(
                        selected = option == selected,
                        onClick = { onSelect(option) },
                    )
                    Text(
                        option,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(top = RRSpacing.Md),
                    )
                }
            }
        }
    }
}

private fun Modifier.heightIn(): Modifier = this

private fun modeLabel(t: TxnType): String =
    when (t) {
        TxnType.EXPENSE -> "Expense"
        TxnType.INCOME -> "Income"
        TxnType.TRANSFER -> "Transfer"
        else -> t.name
    }

private fun stringForPrimary(t: TxnType): String =
    when (t) {
        TxnType.TRANSFER -> "From account"
        else -> "Account"
    }

private fun stringForSecondary(t: TxnType): String =
    when (t) {
        TxnType.TRANSFER -> "To account"
        TxnType.EXPENSE -> "Category"
        else -> "Income category"
    }
