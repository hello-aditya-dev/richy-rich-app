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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import io.github.helloadityadev.richyrich.app.book.AmountParser
import io.github.helloadityadev.richyrich.app.book.BookViewModel
import io.github.helloadityadev.richyrich.app.book.SplitEntry
import io.github.helloadityadev.richyrich.core.designsystem.component.RRCard
import io.github.helloadityadev.richyrich.core.designsystem.component.RRPrimaryButton
import io.github.helloadityadev.richyrich.core.designsystem.tokens.RRSpacing
import io.github.helloadityadev.richyrich.domain.model.Currencies
import io.github.helloadityadev.richyrich.domain.model.Money
import io.github.helloadityadev.richyrich.domain.model.TxnType
import java.time.LocalDate

/**
 * Split entry (S-009 Slice 1): one amount across several categories —
 * grocery runs, a shopping bill across departments. The DOMAIN layer
 * enforces the exact sum (SplitEntry.validate); this UI shows the
 * live remaining amount, per-line pickers and amounts, and saves only
 * a complete split. Draft state is rememberSaveable: process death
 * never eats a half-typed split.
 */
@Composable
fun SplitEntrySheet(
    viewModel: BookViewModel,
    library: io.github.helloadityadev.richyrich.app.book.CategoryLibraryViewModel,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
    val currency = runCatching { Currencies.forCode(state.baseCurrency) }.getOrNull() ?: Currencies.INR
    val moneyAccounts = viewModel.moneyAccounts()
    val categoryAccounts = library.categoryAccountsForEntry(null)

    var totalRaw by rememberSaveable { mutableStateOf("") }
    var isIncome by rememberSaveable { mutableStateOf(false) }
    // A split line: raw amount string + selected account. Keyed by position.
    var lineCount by rememberSaveable { mutableStateOf(2) }
    var rawAmounts by rememberSaveable { mutableStateOf(listOf("", "")) }
    var chosenAccounts by rememberSaveable { mutableStateOf(listOf<String?>(null, null)) }
    var note by rememberSaveable { mutableStateOf("") }

    val totalParsed = AmountParser.parse(totalRaw, currency).getOrNull()
    val lineMinors =
        rawAmounts.map { raw ->
            AmountParser.parse(raw, currency).getOrNull()?.minor
        }
    val allocated =
        lineMinors.sumOf { it ?: 0L }
    val remaining =
        (totalParsed?.minor ?: 0L) - allocated

    LazyColumn(
        modifier = modifier.fillMaxWidth().padding(horizontal = RRSpacing.Xl),
        verticalArrangement = Arrangement.spacedBy(RRSpacing.Md),
    ) {
        item {
            Text(stringResource(R.string.split_title), style = MaterialTheme.typography.titleLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(RRSpacing.Lg)) {
                TypeChoice(label = stringResource(R.string.split_expense), selected = !isIncome) { isIncome = false }
                TypeChoice(label = stringResource(R.string.split_income), selected = isIncome) { isIncome = true }
            }
        }
        item {
            OutlinedTextField(
                value = totalRaw,
                onValueChange = { raw -> totalRaw = raw.filter { it.isDigit() || it == '.' || it == ',' } },
                label = { Text(stringResource(R.string.split_total_label)) },
                supportingText = {
                    if (totalParsed != null) {
                        Text(AmountParser.preview(totalParsed.minor, currency))
                    } else {
                        Text(stringResource(R.string.entry_amount_hint))
                    }
                },
                singleLine = true,
                textStyle = MaterialTheme.typography.headlineSmall,
            )
        }
        item {
            Text(
                stringResource(R.string.split_lines_label),
                style = MaterialTheme.typography.titleMedium,
            )
        }
        items((0 until lineCount).toList()) { idx ->
            RRCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(RRSpacing.Lg),
                    verticalArrangement = Arrangement.spacedBy(RRSpacing.Sm),
                ) {
                    val defaultAccount = chosenAccounts.getOrNull(idx)
                    val picked: String? = defaultAccount ?: categoryAccounts.firstOrNull()?.name
                    OutlinedTextField(
                        value = rawAmounts.getOrElse(idx) { "" },
                        onValueChange = { raw ->
                            rawAmounts =
                                rawAmounts.toMutableList().also {
                                    while (it.size <= idx) it.add("")
                                    it[idx] = raw.filter { c -> c.isDigit() || c == '.' || c == ',' }
                                }
                        },
                        label = { Text(stringResource(R.string.split_line_amount)) },
                        singleLine = true,
                    )
                    // Account picker for this line (compact radio set).
                    categoryAccounts.forEach { acc ->
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .semantics { contentDescription = acc.name },
                            horizontalArrangement = Arrangement.spacedBy(RRSpacing.Md),
                        ) {
                            RadioButton(
                                selected = picked == acc.name,
                                onClick = {
                                    chosenAccounts =
                                        chosenAccounts.toMutableList().also {
                                            while (it.size <= idx) it.add(null)
                                            it[idx] = acc.name
                                        }
                                },
                            )
                            Text(
                                acc.name,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(top = RRSpacing.Md),
                            )
                        }
                    }
                }
            }
        }
        item {
            TextButton(onClick = {
                lineCount += 1
                rawAmounts = rawAmounts + ""
                chosenAccounts = chosenAccounts + null
            }) { Text(stringResource(R.string.split_add_line)) }
        }
        item {
            OutlinedTextField(
                value = note,
                onValueChange = { note = it },
                label = { Text(stringResource(R.string.entry_note_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        item {
            // Live remaining amount: the split-sum state at a glance.
            val remText =
                if (totalParsed == null) "" else Money(remaining, currency).format()
            Text(
                text =
                    if (remaining == 0L && totalParsed != null) {
                        stringResource(R.string.split_fully_allocated)
                    } else {
                        stringResource(R.string.split_remaining, remText)
                    },
                style = MaterialTheme.typography.titleSmall,
                color =
                    if (remaining == 0L && totalParsed != null) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.error
                    },
            )
        }
        item {
            val linesComplete =
                (0 until lineCount).all { idx ->
                    lineMinors.getOrNull(idx) != null && chosenAccounts.getOrNull(idx) != null
                }
            val canSave =
                totalParsed != null && totalParsed.minor > 0 &&
                    linesComplete && remaining == 0L
            RRPrimaryButton(
                text = stringResource(R.string.split_save),
                onClick = {
                    val total = totalParsed?.minor ?: return@RRPrimaryButton
                    val lines =
                        (0 until lineCount).mapNotNull { idx ->
                            val amt = lineMinors.getOrNull(idx) ?: return@mapNotNull null
                            val acc = chosenAccounts.getOrNull(idx) ?: return@mapNotNull null
                            SplitEntry.Line(acc, amt)
                        }
                    val primary = moneyAccounts.firstOrNull()?.name ?: return@RRPrimaryButton
                    viewModel.postSplit(
                        type = if (isIncome) TxnType.INCOME else TxnType.EXPENSE,
                        totalMinor = total,
                        primaryAccount = primary,
                        lines = lines,
                        note = note.ifBlank { null },
                        date = LocalDate.now(),
                    )
                    onDismiss()
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = canSave,
            )
            Spacer(Modifier.height(RRSpacing.Sm))
        }
    }
}

@Composable
private fun TypeChoice(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(RRSpacing.Xs)) {
        RadioButton(selected = selected, onClick = onClick)
        Text(
            label,
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(top = RRSpacing.Md),
        )
    }
}
