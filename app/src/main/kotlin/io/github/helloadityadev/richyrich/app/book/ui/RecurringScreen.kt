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
import androidx.compose.material3.AlertDialog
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
import io.github.helloadityadev.richyrich.app.book.BookViewModel
import io.github.helloadityadev.richyrich.app.book.RecurringRuleBook
import io.github.helloadityadev.richyrich.app.book.RecurringSchedule
import io.github.helloadityadev.richyrich.core.designsystem.component.RRCard
import io.github.helloadityadev.richyrich.core.designsystem.component.RRPrimaryButton
import io.github.helloadityadev.richyrich.core.designsystem.tokens.RRSpacing
import io.github.helloadityadev.richyrich.domain.model.Currencies
import io.github.helloadityadev.richyrich.domain.model.Money
import io.github.helloadityadev.richyrich.domain.model.TxnType
import java.time.LocalDate

/**
 * Recurring (S-009 Slice 4): DUE occurrences surface here for
 * CONFIRMATION — nothing posts automatically. Each due item shows the
 * materialised proposal (account, category, amount, date); confirm
 * posts it (idempotent per occurrence); skip leaves it due. Below:
 * rule management (pause/resume) with posted history immutable.
 */
@Composable
fun RecurringScreen(
    viewModel: BookViewModel,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsState()
    val currency = runCatching { Currencies.forCode(state.baseCurrency) }.getOrNull() ?: Currencies.INR
    val due = viewModel.dueOccurrences()
    val rules = viewModel.recurringRules()
    var confirming by rememberSaveable { mutableStateOf<String?>(null) } // "name|date"

    LazyColumn(
        modifier = modifier.fillMaxWidth().padding(horizontal = RRSpacing.Screen),
        verticalArrangement = Arrangement.spacedBy(RRSpacing.Sm),
    ) {
        item {
            Text(
                stringResource(R.string.recurring_title),
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(vertical = RRSpacing.Md),
            )
        }
        if (due.isEmpty() && rules.isEmpty()) {
            item {
                RRCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(RRSpacing.Xl),
                        verticalArrangement = Arrangement.spacedBy(RRSpacing.Md),
                    ) {
                        Text(
                            stringResource(R.string.recurring_empty_title),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            stringResource(R.string.recurring_empty_body),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        if (due.isNotEmpty()) {
            item {
                Text(
                    stringResource(R.string.recurring_due_heading),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = RRSpacing.Md),
                )
            }
            items(due, key = { "${it.first.name}-${it.second}" }) { (rule, date) ->
                RRCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(RRSpacing.Lg)
                                .semantics {
                                    val amt = Money(rule.amountMinor, currency).format()
                                    contentDescription = "Recurring ${'$'}{rule.name}, ${'$'}{amt}, due ${'$'}{date}"
                                },
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column {
                            Text(rule.name, style = MaterialTheme.typography.titleSmall)
                            Text(
                                "${'$'}{rule.secondaryAccount} · due ${'$'}{date}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            Money(rule.amountMinor, currency).format(),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(RRSpacing.Md)) {
                    TextButton(onClick = { confirming = "${'$'}{rule.name}|${'$'}{date}" }) {
                        Text(stringResource(R.string.recurring_confirm))
                    }
                }
            }
        }
        if (rules.isNotEmpty()) {
            item {
                Text(
                    stringResource(R.string.recurring_rules_heading),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = RRSpacing.Md),
                )
            }
            items(rules, key = { it.name }) { rule ->
                RRCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(RRSpacing.Lg),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column {
                            Text(rule.name, style = MaterialTheme.typography.titleSmall)
                            Text(
                                freqLabel(rule) +
                                    (if (rule.paused) " · " + stringResource(R.string.recurring_paused) else ""),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            Money(rule.amountMinor, currency).format(),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(RRSpacing.Md)) {
                    TextButton(onClick = { viewModel.pauseRecurring(rule.name, !rule.paused) }) {
                        Text(
                            if (rule.paused) {
                                stringResource(R.string.recurring_resume)
                            } else {
                                stringResource(R.string.recurring_pause)
                            },
                        )
                    }
                }
            }
        }
        item { Spacer(Modifier.height(RRSpacing.Lg)) }
    }

    confirming?.let { key ->
        val (name, dateStr) = key.split("|")
        val rule = rules.firstOrNull { it.name == name }
        val date = runCatching { LocalDate.parse(dateStr) }.getOrNull()
        if (rule != null && date != null) {
            AlertDialog(
                onDismissRequest = { confirming = null },
                title = { Text(stringResource(R.string.recurring_confirm_title)) },
                text = {
                    Text(
                        stringResource(
                            R.string.recurring_confirm_body,
                            Money(rule.amountMinor, currency).format(),
                            rule.secondaryAccount,
                            date.toString(),
                        ),
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        viewModel.confirmOccurrence(rule, date)
                        confirming = null
                    }) { Text(stringResource(R.string.recurring_confirm_yes)) }
                },
                dismissButton = {
                    TextButton(onClick = { confirming = null }) { Text(stringResource(R.string.recurring_confirm_no)) }
                },
            )
        }
    }
}

private fun freqLabel(rule: RecurringRuleBook.StoredRule): String =
    when (rule.frequency) {
        RecurringSchedule.Frequency.DAILY -> "Every ${'$'}{rule.interval} day(s)"
        RecurringSchedule.Frequency.WEEKLY -> "Every ${'$'}{rule.interval} week(s)"
        RecurringSchedule.Frequency.MONTHLY -> "Every ${'$'}{rule.interval} month(s)"
        RecurringSchedule.Frequency.YEARLY -> "Every ${'$'}{rule.interval} year(s)"
    }
