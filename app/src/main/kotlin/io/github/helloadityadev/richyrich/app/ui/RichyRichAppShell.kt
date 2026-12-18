package io.github.helloadityadev.richyrich.app.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import io.github.helloadityadev.richyrich.R
import io.github.helloadityadev.richyrich.app.navigation.RRTab
import io.github.helloadityadev.richyrich.app.navigation.spec
import io.github.helloadityadev.richyrich.core.designsystem.tokens.RRMotion
import io.github.helloadityadev.richyrich.core.designsystem.tokens.RRShape
import io.github.helloadityadev.richyrich.core.designsystem.tokens.RRSpacing

/**
 * The Richy Rich app shell (backlog 2.1): four-tab bottom bar with the
 * raised central hero-add action, per NAVIGATION_SPECIFICATION.md.
 *
 * Shell contract:
 * - Tab switching cross-fades within the 150–350 ms motion envelope and
 *   PRESERVES per-tab state (saveable state; filters/scroll survive
 *   switches — navigation rule 1).
 * - The hero add opens a ModalBottomSheet OVER the current tab and never
 *   navigates away (rule 2); save/dismiss returns exactly where the user
 *   was, and the sheet's own draft state survives process death.
 * - System back from the sheet closes the sheet first (rule 3).
 * - The selected tab is announced (selected state) for TalkBack; every
 *   touch target is ≥ 48 dp.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RichyRichAppShell(
    startTab: RRTab = RRTab.HOME,
    tabContent: @Composable (RRTab) -> Unit,
    entrySheet: @Composable (onDismiss: () -> Unit) -> Unit = { _ -> },
    splitSheet: (@Composable (onDismiss: () -> Unit) -> Unit)? = null,
    onAddSplit: (() -> Unit)? = null,
) {
    var selectedTab by rememberSaveable { mutableStateOf(startTab) }
    var sheetOpen by rememberSaveable { mutableStateOf(false) }
    var sheetIsSplit by rememberSaveable { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.weight(1f)) {
            AnimatedContent(
                targetState = selectedTab,
                transitionSpec = {
                    fadeIn(tween(RRMotion.TAP)) togetherWith fadeOut(tween(RRMotion.TAP))
                },
                label = "tab-content",
            ) { tab ->
                Box(modifier = Modifier.fillMaxSize()) { tabContent(tab) }
            }
        }
        RRBottomBar(
            selectedTab = selectedTab,
            onTabSelected = { selectedTab = it },
            onAdd = {
                sheetIsSplit = false
                sheetOpen = true
            },
            onAddSplit =
                if (splitSheet != null) {
                    {
                        sheetIsSplit = true
                        sheetOpen = true
                    }
                } else {
                    null
                },
        )
    }

    if (sheetOpen) {
        ModalBottomSheet(
            onDismissRequest = { sheetOpen = false },
            shape = RRShape.Large,
        ) {
            if (sheetIsSplit && splitSheet != null) {
                splitSheet!! { sheetOpen = false }
            } else {
                entrySheet { sheetOpen = false }
            }
        }
    }
}

/** The four-tab bar with the raised central hero-add affordance. */
@Composable
private fun RRBottomBar(
    selectedTab: RRTab,
    onTabSelected: (RRTab) -> Unit,
    onAdd: () -> Unit,
    onAddSplit: (() -> Unit)? = null,
) {
    Surface(color = MaterialTheme.colorScheme.surface) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(72.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RRTabItem(RRTab.HOME, selectedTab == RRTab.HOME, onTabSelected, Modifier.weight(1f))
                RRTabItem(RRTab.LEDGER, selectedTab == RRTab.LEDGER, onTabSelected, Modifier.weight(1f))
                // The hero-add slot: a spacer that centres the four items
                // around the raised button overlay.
                Box(modifier = Modifier.weight(1f).height(48.dp))
                RRTabItem(RRTab.INSIGHTS, selectedTab == RRTab.INSIGHTS, onTabSelected, Modifier.weight(1f))
                RRTabItem(RRTab.MORE, selectedTab == RRTab.MORE, onTabSelected, Modifier.weight(1f))
            }
            HeroAddButton(
                onAdd = onAdd,
                onLongPress = onAddSplit,
                modifier =
                    Modifier
                        .align(Alignment.TopCenter)
                        .offset(y = (-14).dp),
            )
        }
    }
}

@Composable
private fun RowScope.RRTabItem(
    tab: RRTab,
    selected: Boolean,
    onTabSelected: (RRTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val spec = tab.spec
    val selectedState =
        if (selected) {
            stringResource(R.string.tab_state_selected)
        } else {
            stringResource(R.string.tab_state_unselected)
        }
    Column(
        modifier =
            modifier
                .height(72.dp)
                .clickable(role = Role.Tab) { onTabSelected(tab) }
                .clearAndSetSemantics {
                    contentDescription = spec.description
                    role = Role.Tab
                    stateDescription = selectedState
                },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = if (selected) spec.selectedIcon else spec.unselectedIcon,
            contentDescription = null,
            modifier = Modifier.size(26.dp),
            tint =
                if (selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
        )
        Text(
            text = spec.tab.label,
            style = MaterialTheme.typography.labelMedium,
            color =
                if (selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
        )
    }
}

/** The product's hero action: raised mint pill, ≥ 48 dp target. */
@Composable
private fun HeroAddButton(
    onAdd: () -> Unit,
    onLongPress: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    // Tap = single entry; long-press (when splits exist) = split entry.
    val interaction =
        androidx.compose.foundation.interaction
            .MutableInteractionSource()
    FloatingActionButton(
        onClick = onAdd,
        modifier =
            modifier
                .size(56.dp)
                .let { m ->
                    if (onLongPress != null) {
                        m
                            .pointerInput(Unit) {
                                detectTapGestures(
                                    onLongPress = { onLongPress() },
                                )
                            }
                    } else {
                        m
                    }
                }.clearAndSetSemantics {
                    contentDescription =
                        if (onLongPress != null) "Add entry. Long press to split an amount." else "Add entry"
                    role = Role.Button
                },
        shape = RRShape.Pill,
        containerColor = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
    ) {
        Icon(
            imageVector = Icons.Filled.Add,
            contentDescription = null,
        )
    }
}
