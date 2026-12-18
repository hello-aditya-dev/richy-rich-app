package io.github.helloadityadev.richyrich.app.navigation

/**
 * The five shell destinations (NAVIGATION_SPECIFICATION.md § primary
 * navigation): four tabs plus the central hero-add action which opens as a
 * bottom sheet OVER the current tab — it never navigates away, so it is not
 * a tab and never owns a back-stack entry of its own.
 */
enum class RRTab(
    val label: String,
) {
    HOME("Home"),
    LEDGER("Ledger"),
    INSIGHTS("Insights"),
    MORE("More"),
}
