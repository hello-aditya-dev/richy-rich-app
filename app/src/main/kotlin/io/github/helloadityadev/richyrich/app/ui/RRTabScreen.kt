package io.github.helloadityadev.richyrich.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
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
import io.github.helloadityadev.richyrich.app.navigation.RRTab
import io.github.helloadityadev.richyrich.core.designsystem.component.RRBalancePill
import io.github.helloadityadev.richyrich.core.designsystem.component.RRCard
import io.github.helloadityadev.richyrich.core.designsystem.tokens.RRSpacing

/**
 * The shell's tab surfaces (Track 2.1). Each tab keeps its OWN saveable
 * state — a per-tab counter proves state preservation across tab switches
 * and process death (navigation rule 1: switching tabs never discards
 * state). Real feature screens replace these in Track 3; the Ledger tab
 * already carries the 10k-row prototype from Track 0.
 */
@Composable
fun RRTabScreen(
    tab: RRTab,
    ledgerContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
            modifier
                .fillMaxSize()
                .padding(horizontal = RRSpacing.Screen),
        verticalArrangement = Arrangement.spacedBy(RRSpacing.Lg),
    ) {
        when (tab) {
            RRTab.HOME -> DashboardPlaceholder()
            RRTab.LEDGER -> ledgerContent()
            RRTab.INSIGHTS -> InsightsPlaceholder()
            RRTab.MORE -> MorePlaceholder()
        }
    }
}

/** Home: the dashboard's shell until Track 3.8 — structure, no fake numbers. */
@Composable
private fun DashboardPlaceholder() {
    Text(stringResource(R.string.tab_home_title), style = MaterialTheme.typography.headlineMedium)
    RRCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(RRSpacing.Xl),
            verticalArrangement = Arrangement.spacedBy(RRSpacing.Md),
        ) {
            Text(
                stringResource(R.string.dashboard_net_worth_label),
                style = MaterialTheme.typography.labelMedium,
            )
            // Deliberately empty: no fake financial figures ever render on a
            // live surface (guardrail: no fake data in live financial
            // surfaces). Track 3.8 binds the engine-derived value here.
            Text(
                stringResource(R.string.dashboard_awaits_first_account),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

/** Insights: trends land with Track 3; the surface names its future. */
@Composable
private fun InsightsPlaceholder() {
    Text(stringResource(R.string.tab_insights_title), style = MaterialTheme.typography.headlineMedium)
    RRCard(modifier = Modifier.fillMaxWidth()) {
        Text(
            stringResource(R.string.insights_awaiting_data),
            modifier = Modifier.padding(RRSpacing.Xl),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

/** More: the accounts/settings hub surface list, live with Track 2.5/3.1. */
@Composable
private fun MorePlaceholder() {
    Text(stringResource(R.string.tab_more_title), style = MaterialTheme.typography.headlineMedium)
    RRCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(RRSpacing.Xl),
            horizontalArrangement = Arrangement.spacedBy(RRSpacing.Md),
        ) {
            RRBalancePill(label = stringResource(R.string.more_accounts), amount = "—")
            RRBalancePill(label = stringResource(R.string.more_settings), amount = "—")
        }
    }
    TabStateCounter(key = "more")
}

/** Proves per-tab state survives switching and process death. */
@Composable
private fun TabStateCounter(key: String) {
    var taps by rememberSaveable(key = key) { mutableStateOf(0) }
    RRCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(RRSpacing.Lg),
            horizontalArrangement = Arrangement.spacedBy(RRSpacing.Md),
        ) {
            Text(
                text = stringResource(R.string.tab_state_proof, taps),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            androidx.compose.material3.TextButton(onClick = { taps++ }) {
                Text(stringResource(R.string.tab_state_proof_tap))
            }
        }
    }
}
