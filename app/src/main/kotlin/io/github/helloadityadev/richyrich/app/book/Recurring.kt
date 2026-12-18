package io.github.helloadityadev.richyrich.app.book

import java.time.LocalDate
import java.time.YearMonth

/**
 * Recurring rules (S-009 Slice 4): the SCHEDULING engine. Pure Kotlin,
 * deterministic local-date semantics, no clock access (the caller passes
 * "today") — fully unit-testable across month ends and leap years.
 *
 * Semantics (per the S-009 directive § Slice 4):
 * - frequency/interval, start date, optional end date;
 * - nextDue: the next occurrence strictly AFTER the reference date that
 *   has not been posted yet (occurrences ≤ start are skipped);
 * - month-end clamp: "the 31st" in a 30-day month posts on the 30th;
 *   February clamps to the last day. Anchor day is remembered so a
 *   31st-anchored rule does NOT decay to the 28th after a short month;
 * - leap years: 29 Feb anchors to 28 Feb in non-leap years and back;
 * - idempotency key per rule + occurrence date: repeated launches and
 *   retries never duplicate postings (the journal enforces it).
 */
object RecurringSchedule {
    enum class Frequency { DAILY, WEEKLY, MONTHLY, YEARLY }

    data class Rule(
        val frequency: Frequency,
        val interval: Int,
        val anchor: LocalDate,
        val endDate: LocalDate? = null,
    ) {
        init {
            require(interval >= 1) { "interval must be >= 1" }
        }
    }

    /** The day-of-month an occurrence lands on (clamped, anchor-preserving). */
    private fun clampedDayOfMonth(
        anchor: LocalDate,
        occurrenceMonth: YearMonth,
    ): LocalDate {
        val wanted = anchor.dayOfMonth
        val lastDay = occurrenceMonth.lengthOfMonth()
        return occurrenceMonth.atDay(minOf(wanted, lastDay))
    }

    /**
     * All occurrences on or after `from`, in order, up to `endDate`
     * (bounded). Callers take the first N they need.
     */
    fun occurrencesFrom(
        rule: Rule,
        from: LocalDate,
    ): Sequence<LocalDate> =
        sequence {
            var cursor = rule.anchor
            while (true) {
                if (rule.endDate != null && cursor.isAfter(rule.endDate)) return@sequence
                if (!cursor.isBefore(from)) yield(cursor)
                cursor = advance(rule, cursor) ?: return@sequence
            }
        }

    /** The next occurrence strictly at/after `from` (the "due" candidate). */
    fun nextDue(
        rule: Rule,
        from: LocalDate,
    ): LocalDate? = occurrencesFrom(rule, from).firstOrNull()

    /** Advances one period, preserving the anchor day across short months. */
    private fun advance(
        rule: Rule,
        current: LocalDate,
    ): LocalDate? =
        when (rule.frequency) {
            Frequency.DAILY -> {
                current.plusDays(rule.interval.toLong())
            }

            Frequency.WEEKLY -> {
                current.plusWeeks(rule.interval.toLong())
            }

            Frequency.MONTHLY -> {
                // Advance from the ANCHOR month, not the (possibly clamped)
                // current date, so the 31st does not decay to the 28th.
                val anchorMonth = YearMonth.from(rule.anchor)
                val currentMonth = YearMonth.from(current)
                val monthsSinceAnchor =
                    (currentMonth.year - anchorMonth.year) * 12 + (currentMonth.monthValue - anchorMonth.monthValue)
                val targetMonth = anchorMonth.plusMonths((monthsSinceAnchor + rule.interval).toLong())
                clampedDayOfMonth(rule.anchor, targetMonth)
            }

            Frequency.YEARLY -> {
                // Keep the anchor's month+day; Feb-29 anchors to Feb-28 in
                // non-leap years and BACK to Feb-29 in leap years.
                val year = current.year + rule.interval
                val wanted = rule.anchor.dayOfMonth
                val month = rule.anchor.month
                val lastDay = YearMonth.of(year, month).lengthOfMonth()
                LocalDate.of(year, month, minOf(wanted, lastDay))
            }
        }
}

/**
 * The recurring-rule book state (no auto-posting: the S-009 directive
 * requires confirm-before-post; the UI materialises the proposed entry
 * and asks for confirmation).
 */
object RecurringRules {
    data class Template(
        val frequency: RecurringSchedule.Frequency,
        val interval: Int,
        val anchor: LocalDate,
        val endDate: LocalDate?,
        val txnType: io.github.helloadityadev.richyrich.domain.model.TxnType,
        val amountMinor: Long,
        val currency: String,
        val primaryAccount: String,
        val secondaryAccount: String,
        val note: String?,
    ) {
        fun rule() = RecurringSchedule.Rule(frequency, interval, anchor, endDate)
    }

    /**
     * Deterministic idempotency: rule identity + occurrence date. A
     * repeated launch, notification or retry resolves to the SAME key,
     * so the journal's unique idempotency constraint refuses duplicates.
     */
    fun idemKey(
        template: Template,
        occurrence: LocalDate,
    ): String =
        "recurring:${template.frequency}:${template.interval}:" +
            "${template.anchor}:${template.txnType}:${template.amountMinor}:" +
            "${template.primaryAccount}>${template.secondaryAccount}:$occurrence"

    /** Materialises the proposed entry for an occurrence (NOT posted yet). */
    fun proposedEntry(
        template: Template,
        occurrence: LocalDate,
    ): BookService.EntryDraft =
        BookService.EntryDraft(
            type = template.txnType,
            amountMinor = template.amountMinor,
            currency = template.currency,
            primaryAccount = template.primaryAccount,
            secondaryAccount = template.secondaryAccount,
            date = occurrence,
            note = template.note,
        )
}
