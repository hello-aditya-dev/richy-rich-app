package io.github.helloadityadev.richyrich.app.book

import io.github.helloadityadev.richyrich.domain.model.TxnType
import java.time.LocalDate

/**
 * In-book recurring rules with persistence and confirm-before-post
 * (S-009 Slice 4). Rules are stored as book settings (JSON-free, the
 * existing settings table) under the `recurring.v1.*` prefix; posted
 * occurrences go through the journal with the per-occurrence
 * deterministic idempotency key, so repeated launches never duplicate.
 *
 * NO AUTO-POSTING: due occurrences surface in the UI; the user confirms
 * each (or the app posts on confirmation only, per the directive).
 */
class RecurringRuleBook(
    private val settings: (String) -> String?,
    private val writeSetting: (String, String) -> Unit,
    private val clearSetting: (String) -> Unit,
) {
    data class StoredRule(
        val name: String,
        val frequency: RecurringSchedule.Frequency,
        val interval: Int,
        val anchor: LocalDate,
        val endDate: LocalDate?,
        val txnType: TxnType,
        val amountMinor: Long,
        val currency: String,
        val primaryAccount: String,
        val secondaryAccount: String,
        val note: String?,
        val paused: Boolean = false,
    )

    fun rules(): List<StoredRule> {
        val index = settings(INDEX_KEY) ?: return emptyList()
        return index.split(SEP).filter { it.isNotBlank() }.mapNotNull { name -> load(name) }
    }

    fun upsert(rule: StoredRule) {
        val index = (settings(INDEX_KEY) ?: "").split(SEP).filter { it.isNotBlank() }.toMutableList()
        if (rule.name !in index) index.add(rule.name)
        writeSetting(INDEX_KEY, index.joinToString(SEP))
        writeSetting(key(rule.name), encode(rule))
    }

    /** Pause/resume: paused rules produce no due occurrences. */
    fun setPaused(
        name: String,
        paused: Boolean,
    ) {
        val r = load(name) ?: return
        writeSetting(key(name), encode(r.copy(paused = paused)))
    }

    /** Removes the rule. Posted history stays immutable in the journal. */
    fun archive(name: String) {
        val index = (settings(INDEX_KEY) ?: "").split(SEP).filter { it.isNotBlank() }.toMutableList()
        index.remove(name)
        writeSetting(INDEX_KEY, index.joinToString(SEP))
        clearSetting(key(name))
    }

    private fun load(name: String): StoredRule? {
        val raw = settings(key(name)) ?: return null
        return decode(raw, name)
    }

    companion object {
        private const val INDEX_KEY = "recurring.v1.index"
        private const val SEP = "\u0001F"

        private fun key(name: String) = "recurring.v1.rule.$name"

        internal fun encode(r: StoredRule): String =
            listOf(
                r.frequency.name,
                r.interval.toString(),
                r.anchor.toString(),
                r.endDate?.toString() ?: "",
                r.txnType.name,
                r.amountMinor.toString(),
                r.currency,
                r.primaryAccount,
                r.secondaryAccount,
                r.note ?: "",
                if (r.paused) "1" else "0",
            ).joinToString("|")

        internal fun decode(
            raw: String,
            name: String,
        ): StoredRule? {
            val parts = raw.split("|")
            if (parts.size != 11) return null
            return StoredRule(
                name = name,
                frequency = RecurringSchedule.Frequency.valueOf(parts[0]),
                interval = parts[1].toInt(),
                anchor = LocalDate.parse(parts[2]),
                endDate = parts[3].ifBlank { null }?.let(LocalDate::parse),
                txnType = TxnType.valueOf(parts[4]),
                amountMinor = parts[5].toLong(),
                currency = parts[6],
                primaryAccount = parts[7],
                secondaryAccount = parts[8],
                note = parts[9].ifBlank { null },
                paused = parts[10] == "1",
            )
        }
    }
}
