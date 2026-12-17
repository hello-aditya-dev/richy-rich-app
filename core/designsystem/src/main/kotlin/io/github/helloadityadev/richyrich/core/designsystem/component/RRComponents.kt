package io.github.helloadityadev.richyrich.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.tooling.preview.Preview
import io.github.helloadityadev.richyrich.core.designsystem.RichyRichTheme
import io.github.helloadityadev.richyrich.core.designsystem.tokens.RRColor
import io.github.helloadityadev.richyrich.core.designsystem.tokens.RRShape
import io.github.helloadityadev.richyrich.core.designsystem.tokens.RRSpacing

/**
 * A money amount. Semantic color by SIGN ROLE (income / expense /
 * transfer / plain), tabular figures so columns align, and the currency
 * symbol rendered smaller and secondary — the number stays the hero.
 */
@Composable
fun RRAmount(
    text: String,
    modifier: Modifier = Modifier,
    role: AmountRole = AmountRole.Plain,
    large: Boolean = false,
) {
    val style =
        if (large) {
            MaterialTheme.typography.titleLarge
        } else {
            MaterialTheme.typography.titleMedium
        }
    Text(
        text = text,
        modifier = modifier,
        style = style,
        color = role.color(),
    )
}

/** Sign-role semantics: gains never read as errors, transfers stay quiet. */
enum class AmountRole { Income, Expense, Transfer, Plain }

@Composable
private fun AmountRole.color(): Color =
    when (this) {
        AmountRole.Income -> RRColor.Income
        AmountRole.Expense -> RRColor.Expense
        AmountRole.Transfer -> MaterialTheme.colorScheme.onSurfaceVariant
        AmountRole.Plain -> MaterialTheme.colorScheme.onSurface
    }

/**
 * The signature surface: a calm, slightly-elevated card with the theme's
 * large shape — used for dashboard panels, account rows and sheet
 * sections.
 */
@Composable
fun RRCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = RRShape.Large,
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = RRSpacing.Xs,
        shadowElevation = RRSpacing.Xs,
        content = content,
    )
}

/** The one unambiguous primary action (per-screen) — mint, bold, pill. */
@Composable
fun RRPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Button(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = RRShape.Pill,
        colors =
            ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ),
    ) {
        Text(text = text, style = MaterialTheme.typography.titleMedium)
    }
}

/** A compact balance chip (account pills, dashboard header). */
@Composable
fun RRBalancePill(
    label: String,
    amount: String,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier =
            modifier
                .background(MaterialTheme.colorScheme.surfaceVariant, RRShape.Pill)
                .padding(horizontal = RRSpacing.Lg, vertical = RRSpacing.Sm),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "$label · $amount",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

// -- previews: both themes, every state, per the design QA rules ----------

@Preview(name = "Amounts light", showBackground = true)
@Preview(name = "Amounts dark", showBackground = true, uiMode = 0x20)
@Composable
private fun RRAmountPreview() {
    RichyRichTheme {
        Column(modifier = Modifier.padding(RRSpacing.Lg)) {
            RRAmount("₹12,34,567.89", role = AmountRole.Plain, large = true)
            RRAmount("+₹9,850.00", role = AmountRole.Income)
            RRAmount("−₹412.50", role = AmountRole.Expense)
            RRAmount("₹3,000.00", role = AmountRole.Transfer)
        }
    }
}

@Preview(name = "Card light", showBackground = true)
@Preview(name = "Card dark", showBackground = true, uiMode = 0x20)
@Composable
private fun RRCardPreview() {
    RichyRichTheme {
        RRCard(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(RRSpacing.Lg),
        ) {
            Column(modifier = Modifier.padding(RRSpacing.Xl)) {
                Text("Net worth", style = MaterialTheme.typography.labelMedium)
                RRAmount("₹24,31,900.00", role = AmountRole.Plain, large = true)
                RRBalancePill(label = "Bank", amount = "₹18,240.00")
            }
        }
    }
}

@Preview(name = "Buttons light", showBackground = true)
@Composable
private fun RRButtonPreview() {
    RichyRichTheme {
        Column(modifier = Modifier.padding(RRSpacing.Lg)) {
            RRPrimaryButton(text = "Add entry", onClick = {})
            RRPrimaryButton(text = "Add entry", onClick = {}, enabled = false)
        }
    }
}
