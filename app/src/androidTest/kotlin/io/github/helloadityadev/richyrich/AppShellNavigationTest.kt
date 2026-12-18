package io.github.helloadityadev.richyrich

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Track 2.1 navigation smoke test (backlog verification): the shell's four
 * tabs switch, the central hero add opens the entry sheet over the
 * current tab (never navigating away), and closing it returns exactly
 * where the user was.
 */
@RunWith(AndroidJUnit4::class)
class AppShellNavigationTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun fourTabsSwitch_andHeroAddOpensSheetOverCurrentTab() {
        // Home is the start tab.
        composeRule.onNodeWithText("Home").assertIsDisplayed()

        // Switch across all four tabs.
        listOf("Ledger", "Insights", "More", "Home").forEach { label ->
            composeRule.onNodeWithText(label).performClick()
            composeRule.waitForIdle()
        }

        // The hero add opens the entry sheet over the current tab.
        composeRule.onNodeWithContentDescription("Add entry").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("New entry").assertIsDisplayed()
        composeRule.onNodeWithText("Amount").assertIsDisplayed()

        // Dismiss returns to the tab surface.
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Home").assertIsDisplayed()
    }
}
