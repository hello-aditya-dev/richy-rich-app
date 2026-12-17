package io.github.helloadityadev.richyrich.prototype

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import io.github.helloadityadev.richyrich.R

/**
 * The Track 0.2 spike screen: a ledger list scrolling 10,000 rows.
 *
 * Performance-relevant shape (what the frame-budget measurement exercises):
 * - rows are immutable [LedgerRow]s with precomputed running balances —
 *   zero arithmetic inside composition;
 * - `items(key = id, contentType = "ledger-row")` for stable identity and
 *   layout recycling;
 * - the dataset is generated once and remembered; scrolling never
 *   invalidates it.
 *
 * Visual polish is deliberately minimal: the design system (tokens,
 * typography, motion) is Track 2/3 work per the blueprint — this screen
 * exists to measure scroll performance, not to look final.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LedgerPrototypeScreen(rows: List<LedgerRow> = remember { LedgerPrototypeData.generate() }) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.ledger_title), fontWeight = FontWeight.Bold)
                        Text(
                            stringResource(R.string.ledger_prototype_subtitle),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(padding),
            contentPadding = PaddingValues(vertical = 4.dp),
        ) {
            items(items = rows, key = { it.id }, contentType = { "ledger-row" }) { row ->
                LedgerRowItem(row)
            }
        }
    }
}

@Composable
private fun LedgerRowItem(row: LedgerRow) {
    val amountColor =
        when {
            row.isIncome -> MaterialTheme.colorScheme.tertiary
            row.isTransfer -> MaterialTheme.colorScheme.outline
            else -> MaterialTheme.colorScheme.onSurface
        }
    val amountDescription = stringResource(R.string.ledger_row_amount_description)
    val balanceDescription = stringResource(R.string.ledger_row_balance_description)
    ListItem(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 72.dp),
        leadingContent = {
            Text(
                text = row.date,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        overlineContent = {
            Text(
                text = row.category,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        headlineContent = {
            Text(text = row.payee, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
        },
        trailingContent = {
            Column(
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = formatMinor(row.amountMinor),
                    style = MaterialTheme.typography.titleMedium,
                    color = amountColor,
                    modifier =
                        Modifier.semantics {
                            contentDescription = amountDescription
                        },
                )
                Text(
                    text = formatMinor(row.runningBalanceMinor),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier =
                        Modifier.semantics {
                            contentDescription = balanceDescription
                        },
                )
            }
        },
    )
}

/** ₹ minor units with Indian digit grouping (₹1,23,456.78). */
internal fun formatMinor(minor: Long): String {
    val negative = minor < 0
    val abs = kotlin.math.abs(minor)
    val whole = abs / 100
    val part = abs % 100
    val grouped = groupIndian(whole)
    return "${if (negative) "−" else ""}₹$grouped.${"%02d".format(part)}"
}

private fun groupIndian(whole: Long): String {
    if (whole < 1000) return whole.toString()
    val digits = whole.toString()
    val last3 = digits.substring(digits.length - 3)
    val rest = digits.substring(0, digits.length - 3)
    val restGrouped =
        rest
            .reversed()
            .chunked(2)
            .map { it.reversed() }
            .reversed()
            .joinToString(",")
    return "$restGrouped,$last3"
}

@Preview(showBackground = true)
@Composable
private fun LedgerPrototypePreview() {
    LedgerPrototypeScreen(rows = LedgerPrototypeData.generate(count = 50))
}
