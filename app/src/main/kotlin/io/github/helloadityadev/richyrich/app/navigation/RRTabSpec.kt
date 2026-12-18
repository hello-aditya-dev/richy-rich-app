package io.github.helloadityadev.richyrich.app.navigation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.AutoGraph
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.AutoGraph
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * Tab metadata for the shell: destination, label, selected/unselected
 * icons. Kept beside [RRTab] so the bar stays data-driven and testable.
 */
data class RRTabSpec(
    val tab: RRTab,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    /** Content description for the tab's TalkBack semantics. */
    val description: String,
)

val RRTab.spec: RRTabSpec
    get() =
        when (this) {
            RRTab.HOME -> {
                RRTabSpec(
                    tab = RRTab.HOME,
                    selectedIcon = Icons.Filled.AccountBalanceWallet,
                    unselectedIcon = Icons.Outlined.AccountBalanceWallet,
                    description = "Home — dashboard",
                )
            }

            RRTab.LEDGER -> {
                RRTabSpec(
                    tab = RRTab.LEDGER,
                    selectedIcon = Icons.Filled.MenuBook,
                    unselectedIcon = Icons.Outlined.MenuBook,
                    description = "Ledger — all accounts",
                )
            }

            RRTab.INSIGHTS -> {
                RRTabSpec(
                    tab = RRTab.INSIGHTS,
                    selectedIcon = Icons.Filled.AutoGraph,
                    unselectedIcon = Icons.Outlined.AutoGraph,
                    description = "Insights — trends",
                )
            }

            RRTab.MORE -> {
                RRTabSpec(
                    tab = RRTab.MORE,
                    selectedIcon = Icons.Filled.MoreHoriz,
                    unselectedIcon = Icons.Outlined.MoreHoriz,
                    description = "More — accounts and settings",
                )
            }
        }

fun RRTab.allSpecs(): List<RRTabSpec> = RRTab.entries.map { it.spec }
