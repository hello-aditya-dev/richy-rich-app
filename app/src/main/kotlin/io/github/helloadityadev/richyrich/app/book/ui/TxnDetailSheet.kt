package io.github.helloadityadev.richyrich.app.book.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import io.github.helloadityadev.richyrich.app.book.BookViewModel
import io.github.helloadityadev.richyrich.app.book.TxnDetail
import io.github.helloadityadev.richyrich.core.designsystem.component.RRCard
import io.github.helloadityadev.richyrich.core.designsystem.component.RRPrimaryButton
import io.github.helloadityadev.richyrich.core.designsystem.tokens.RRSpacing
import io.github.helloadityadev.richyrich.domain.model.Currencies
import io.github.helloadityadev.richyrich.domain.model.Currency
import io.github.helloadityadev.richyrich.domain.model.Money

/**
 * Transaction detail (S-009 Slice 2): plain-language journal view of one
 * transaction — date, type, note, every posting line with side and
 * amount, links (reversal/refund/supersede) — plus a VOID action that
 * requires a meaningful reason and explicit confirmation. The void
 * posts a linked REVERSAL through the journal; posted rows are never
 * mutated or deleted, and the audit trail stays complete.
 */
@Composable
fun TxnDetailSheet(
    viewModel: BookViewModel,
    guid: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    /**
     * S-016 (3.3 edit journey): "Void & repost". Called AFTER the void
     * reversal posts successfully; the host opens a prefilled EntrySheet
     * from the draft it receives (null = the entry is a multi-leg split,
     * which the simple sheet cannot prefill — the host then just
     * dismisses, leaving the user to re-enter via the split sheet).
     */
    onVoidAndRepost: (() -> Unit)? = null,
) {
    val state by viewModel.state.collectAsState()
    val currency: Currency =
        runCatching { Currencies.forCode(state.baseCurrency) }.getOrNull() ?: Currencies.INR
    val detail = rememberDetail(viewModel = viewModel, guid = guid)
    var showVoidDialog by rememberSaveable { mutableStateOf(false) }
    var voidedNotice by rememberSaveable { mutableStateOf<String?>(null) }
    // S-016: whether the confirmed void is the first half of "void & repost".
    var voidForRepost by rememberSaveable { mutableStateOf(false) }

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(RRSpacing.Xl),
        verticalArrangement = Arrangement.spacedBy(RRSpacing.Md),
    ) {
        if (detail == null) {
            Text(stringResource(R.string.txn_not_found), style = MaterialTheme.typography.bodyLarge)
            return@Column
        }
        val d = detail!!

        Text(
            stringResource(R.string.txn_detail_title),
            style = MaterialTheme.typography.titleLarge,
        )
        RRCard(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(RRSpacing.Lg),
                verticalArrangement = Arrangement.spacedBy(RRSpacing.Sm),
            ) {
                LabeledValue(label = stringResource(R.string.txn_detail_date), value = d.dateLocal)
                LabeledValue(
                    label = stringResource(R.string.txn_detail_type),
                    value = d.txnType.replaceFirstChar { it.uppercase() },
                )
                d.note?.let { LabeledValue(label = stringResource(R.string.txn_detail_note), value = it) }
                if (d.isVoided) {
                    LabeledValue(
                        label = stringResource(R.string.txn_detail_status),
                        value = stringResource(R.string.txn_status_voided),
                    )
                    d.voidReason?.let {
                        LabeledValue(label = stringResource(R.string.txn_detail_void_reason), value = it)
                    }
                }
            }
        }

        Text(
            stringResource(R.string.txn_detail_lines),
            style = MaterialTheme.typography.titleMedium,
        )
        d.postings.forEach { p ->
            RRCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(RRSpacing.Lg)
                            .semantics {
                                val line = "$${'$'}{p.accountName}, $${'$'}{p.side}"
                                contentDescription = "$${'$'}line, $${'$'}{Money(p.amountMinor, currency).format()}"
                            },
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column {
                        Text(p.accountName, style = MaterialTheme.typography.titleSmall)
                        Text(
                            if (p.side == "debit") {
                                stringResource(R.string.txn_side_debit)
                            } else {
                                stringResource(R.string.txn_side_credit)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        Money(p.amountMinor, currency).format(),
                        style = MaterialTheme.typography.titleMedium,
                        color =
                            if (p.side == "debit") {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.error
                            },
                    )
                }
            }
        }

        d.reversesGuid?.let {
            LabeledValue(label = stringResource(R.string.txn_detail_reverses), value = it.take(12))
        }
        d.reversedBy.forEach { r ->
            LabeledValue(label = stringResource(R.string.txn_detail_reversed_by), value = r.take(12))
        }
        d.refundedOfGuid?.let {
            LabeledValue(label = stringResource(R.string.txn_detail_refund_of), value = it.take(12))
        }

        voidedNotice?.let { Text(it, color = MaterialTheme.colorScheme.primary) }

        if (!d.isVoided) {
            androidx.compose.foundation.layout.Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(RRSpacing.Sm),
            ) {
                androidx.compose.material3.OutlinedButton(
                    onClick = { showVoidDialog = true },
                    modifier = Modifier.weight(1f),
                ) { Text(stringResource(R.string.txn_void)) }
                if (onVoidAndRepost != null) {
                    RRPrimaryButton(
                        text = stringResource(R.string.txn_void_and_repost),
                        onClick = {
                            showVoidDialog = true
                            voidForRepost = true
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        } else {
            Text(
                stringResource(R.string.txn_already_voided),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(RRSpacing.Sm))
    }

    if (showVoidDialog) {
        VoidConfirmDialog(
            title =
                if (voidForRepost) {
                    stringResource(R.string.txn_void_repost_confirm_title)
                } else {
                    stringResource(R.string.txn_void_confirm_title)
                },
            onConfirm = { reason ->
                showVoidDialog = false
                viewModel.voidEntry(guid, reason)
                if (voidForRepost && onVoidAndRepost != null) {
                    voidForRepost = false
                    onVoidAndRepost()
                } else {
                    voidedNotice = "Reversal posted."
                }
            },
            onDismiss = {
                showVoidDialog = false
                voidForRepost = false
            },
        )
    }
}

/** Loads the detail once per guid (refresh when the ledger changes). */
@Composable
private fun rememberDetail(
    viewModel: BookViewModel,
    guid: String,
): TxnDetail? {
    val state by viewModel.state.collectAsState()
    var detail by rememberSaveable { mutableStateOf<TxnDetail?>(null) }
    LaunchedEffect(guid, state.ledger.size) {
        detail = viewModel.txnDetail(guid)
    }
    return detail
}

@Composable
private fun VoidConfirmDialog(
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    title: String,
) {
    var reason by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(RRSpacing.Md)) {
                Text(stringResource(R.string.txn_void_confirm_body))
                OutlinedTextField(
                    value = reason,
                    onValueChange = { reason = it },
                    label = { Text(stringResource(R.string.txn_void_reason_hint)) },
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(reason.trim()) },
                enabled = reason.isNotBlank(),
            ) { Text(stringResource(R.string.txn_void_confirm_yes)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.txn_void_confirm_no)) }
        },
    )
}

@Composable
private fun LabeledValue(
    label: String,
    value: String,
) {
    Row(horizontalArrangement = Arrangement.spacedBy(RRSpacing.Md)) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}
