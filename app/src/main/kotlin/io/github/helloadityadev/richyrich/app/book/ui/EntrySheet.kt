package io.github.helloadityadev.richyrich.app.book.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import io.github.helloadityadev.richyrich.R
import io.github.helloadityadev.richyrich.app.book.AmountParser
import io.github.helloadityadev.richyrich.app.book.BookService
import io.github.helloadityadev.richyrich.app.book.BookViewModel
import io.github.helloadityadev.richyrich.core.designsystem.component.RRPrimaryButton
import io.github.helloadityadev.richyrich.core.designsystem.tokens.RRSpacing
import io.github.helloadityadev.richyrich.domain.model.Currencies
import io.github.helloadityadev.richyrich.domain.model.TxnType
import kotlin.math.pow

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
    library: io.github.helloadityadev.richyrich.app.book.CategoryLibraryViewModel,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    /** S-016: optional "void & repost" prefill (3.3 edit journey). */
    prefill: BookService.RepostDraft? = null,
) {
    val state by viewModel.state.collectAsState()
    var mode by rememberSaveable { mutableStateOf(prefill?.txnType?.name ?: TxnType.EXPENSE.name) }
    var amountRaw by rememberSaveable {
        mutableStateOf(prefill?.amountMinor?.let { formatMinorForEdit(it, state.baseCurrency) } ?: "")
    }
    var note by rememberSaveable { mutableStateOf(prefill?.note ?: "") }
    var primary by rememberSaveable { mutableStateOf<String?>(prefill?.primaryAccount) }
    var secondary by rememberSaveable { mutableStateOf<String?>(prefill?.secondaryAccount) }
    var payee by rememberSaveable { mutableStateOf(prefill?.payeeName ?: "") }
    var tagsRaw by rememberSaveable { mutableStateOf(prefill?.tags?.joinToString(",") ?: "") }

    val base = state.baseCurrency
    val currency = runCatching { Currencies.forCode(base) }.getOrNull() ?: Currencies.INR
    val parsed = AmountParser.parse(amountRaw, currency)
    val txnType = TxnType.valueOf(mode)
    val moneyAccounts = viewModel.moneyAccounts()
    val categoryAccounts = library.categoryAccountsForEntry(txnType)
    val recentCategories = library.recentCategoryNames(if (txnType == TxnType.INCOME) "income" else "expense")
    val payeeSuggestions = library.allPayees()
    val knownTags = library.allTags()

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
        if (txnType == TxnType.TRANSFER) {
            DropdownRow(
                label = stringForSecondary(txnType),
                options = moneyAccounts.map { it.name },
                selected = secondary,
                onSelect = { secondary = it },
            )
        } else {
            // S-013: searchable category picker — income categories for
            // income, expense categories for expense, recent-first,
            // at most two levels deep. The repository validates again.
            CategoryPickerField(
                label = stringForSecondary(txnType),
                selected = secondary,
                categories = categoryAccounts,
                recentNames = recentCategories,
                onSelect = { secondary = it },
            )
        }

        // S-013: minimum payee capture with local autocomplete (P0; the
        // directory/management surface stays P1). Plain local data only.
        PayeeField(
            suggestions = payeeSuggestions,
            onCommit = { payee = it },
        )

        // S-013: tag lenses — autocomplete from the user's own vocabulary;
        // tags never affect balances (ADR-0004).
        TagsField(
            knownTags = knownTags,
            onCommit = { tagsRaw = it },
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
                    viewModel.postEntry(
                        txnType,
                        p.minor,
                        primary!!,
                        secondary!!,
                        note.ifBlank { null },
                        BookService.EntryMetadata(
                            payeeName = payee.takeIf { it.isNotBlank() },
                            tags = tagsRaw.split(','),
                        ),
                    )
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

/**
 * S-013 — searchable, type-aware category picker. Recent-first, grouped
 * two-level hierarchy (root → indented child), empty and no-match states.
 * The repository re-validates the choice at save time (BadCategory).
 */
@androidx.compose.runtime.Composable
internal fun CategoryPickerField(
    label: String,
    selected: String?,
    categories: List<io.github.helloadityadev.richyrich.app.book.CategoryLibraryViewModel.CategoryView>,
    recentNames: List<String>,
    onSelect: (String) -> Unit,
) {
    var open by androidx.compose.runtime.saveable
        .rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    var query by androidx.compose.runtime.saveable
        .rememberSaveable { androidx.compose.runtime.mutableStateOf("") }

    Column(verticalArrangement = Arrangement.spacedBy(RRSpacing.Xs)) {
        Text(label, style = MaterialTheme.typography.labelMedium)
        androidx.compose.material3.OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
            Text(selected ?: stringResource(io.github.helloadityadev.richyrich.R.string.entry_pick_category))
        }

        if (open) {
            androidx.compose.material3.AlertDialog(
                onDismissRequest = { open = false },
                confirmButton = {},
                title = { Text(label) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(RRSpacing.Sm)) {
                        androidx.compose.material3.OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            label = {
                                Text(
                                    stringResource(io.github.helloadityadev.richyrich.R.string.entry_search_categories),
                                )
                            },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        val q = query.trim()
                        val roots =
                            categories
                                .filter { it.parentId == null }
                                .filter { q.isEmpty() || it.name.contains(q, ignoreCase = true) }
                        if (roots.isEmpty()) {
                            Text(
                                stringResource(io.github.helloadityadev.richyrich.R.string.entry_no_category_match),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        roots.take(12).forEach { root ->
                            val recent = root.name in recentNames.take(3)
                            Row(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            onSelect(root.name)
                                            open = false
                                        }.padding(vertical = RRSpacing.Xs),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    root.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = if (root.name == selected) FontWeight.Bold else FontWeight.Normal,
                                )
                                if (recent) {
                                    Spacer(Modifier.width(RRSpacing.Sm))
                                    Text(
                                        stringResource(io.github.helloadityadev.richyrich.R.string.entry_recent),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                            categories
                                .filter { it.parentId == root.id }
                                .filter { q.isEmpty() || it.name.contains(q, ignoreCase = true) }
                                .forEach { child ->
                                    Row(
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .clickable {
                                                    onSelect(child.name)
                                                    open = false
                                                }.padding(
                                                    start = RRSpacing.Lg,
                                                    top = RRSpacing.Xs,
                                                    bottom = RRSpacing.Xs,
                                                ),
                                    ) {
                                        Text(
                                            "↳ ${child.name}",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight =
                                                if (child.name ==
                                                    selected
                                                ) {
                                                    FontWeight.Bold
                                                } else {
                                                    FontWeight.Normal
                                                },
                                        )
                                    }
                                }
                        }
                    }
                },
            )
        }
    }
}

/**
 * S-013 — minimum payee capture: free text with local autocomplete from
 * previously entered payees. Commits on focus loss / save; the repository
 * normalizes and reuses rows atomically with the posting.
 */
@androidx.compose.runtime.Composable
internal fun PayeeField(
    suggestions: List<String>,
    onCommit: (String) -> Unit,
) {
    var text by androidx.compose.runtime.saveable
        .rememberSaveable { androidx.compose.runtime.mutableStateOf("") }
    val matches =
        if (text.isBlank()) {
            emptyList()
        } else {
            suggestions
                .filter {
                    it.contains(text.trim(), ignoreCase = true) &&
                        !it.equals(text.trim(), ignoreCase = true)
                }.take(4)
        }
    Column(verticalArrangement = Arrangement.spacedBy(RRSpacing.Xs)) {
        androidx.compose.material3.OutlinedTextField(
            value = text,
            onValueChange = {
                text = it
                onCommit(it)
            },
            label = { Text(stringResource(io.github.helloadityadev.richyrich.R.string.entry_payee_label)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        matches.forEach { s ->
            Text(
                s,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            text = s
                            onCommit(s)
                        }.padding(vertical = RRSpacing.Xs),
            )
        }
    }
}

/**
 * S-013 — tag lenses: comma-separated entry with autocomplete chips from
 * the user's own vocabulary. Tags never affect balances (ADR-0004).
 */
@androidx.compose.runtime.Composable
internal fun TagsField(
    knownTags: List<String>,
    onCommit: (String) -> Unit,
) {
    var text by androidx.compose.runtime.saveable
        .rememberSaveable { androidx.compose.runtime.mutableStateOf("") }
    val current = text.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    val pending = current.lastOrNull() ?: ""
    val suggestions =
        if (pending.isEmpty()) {
            emptyList()
        } else {
            knownTags
                .filter {
                    it.contains(
                        pending,
                        ignoreCase = true,
                    ) && !it.equals(pending, ignoreCase = true)
                }.take(4)
        }
    Column(verticalArrangement = Arrangement.spacedBy(RRSpacing.Xs)) {
        androidx.compose.material3.OutlinedTextField(
            value = text,
            onValueChange = {
                text = it
                onCommit(it)
            },
            label = { Text(stringResource(io.github.helloadityadev.richyrich.R.string.entry_tags_label)) },
            supportingText = {
                Text(
                    stringResource(io.github.helloadityadev.richyrich.R.string.entry_tags_hint),
                    style = MaterialTheme.typography.labelSmall,
                )
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        if (current.dropLast(1).isNotEmpty() || pending.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(RRSpacing.Xs)) {
                current.dropLast(1).forEach { tag ->
                    androidx.compose.material3.AssistChip(onClick = {}, label = { Text(tag) })
                }
            }
        }
        suggestions.forEach { s ->
            Text(
                s,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            text =
                                current.dropLast(1).joinToString(", ") + (if (current.size > 1) ", " else "") + s + ", "
                            onCommit(text)
                        }.padding(vertical = RRSpacing.Xs),
            )
        }
    }
}

/**
 * S-016: renders minor units as a plain editable decimal string for the
 * "void & repost" prefill (e.g. 41100 -> "411.00" for INR exponent 2).
 * AmountParser parses it straight back; no locale formatting is applied.
 */
internal fun formatMinorForEdit(
    minor: Long,
    currencyCode: String,
): String {
    val currency =
        runCatching {
            io.github.helloadityadev.richyrich.domain.model.Currencies
                .forCode(currencyCode)
        }.getOrNull() ?: io.github.helloadityadev.richyrich.domain.model.Currencies.INR
    val exp = currency.exponent
    if (exp <= 0) return minor.toString()
    val divisor = 10.0.pow(exp).toLong()
    val whole = minor / divisor
    val frac = (minor % divisor).toString().padStart(exp, '0')
    return "$whole.$frac"
}
