package io.github.helloadityadev.richyrich.app.navigation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Track 2.1 shell-contract tests (backlog verification: "navigation smoke
 * test"): the tab model is exactly the documented four-tab + hero-add
 * structure, with distinct destinations and labels.
 */
class RRTabTest {
    @Test
    fun `shell exposes exactly the four documented tabs`() {
        assertEquals(4, RRTab.entries.size)
        assertEquals(
            listOf("Home", "Ledger", "Insights", "More"),
            RRTab.entries.map { it.label },
        )
    }

    @Test
    fun `tabs are distinct destinations`() {
        assertEquals(RRTab.entries.size, RRTab.entries.toSet().size)
    }

    @Test
    fun `every tab carries accessibility metadata`() {
        RRTab.entries.forEach { tab ->
            val spec = tab.spec
            assertTrue(spec.description.isNotBlank(), "missing description for ${tab.label}")
            assertEquals(tab, spec.tab)
        }
    }
}
