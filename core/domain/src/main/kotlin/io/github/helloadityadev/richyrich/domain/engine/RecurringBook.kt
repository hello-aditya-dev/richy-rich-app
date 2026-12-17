package io.github.helloadityadev.richyrich.domain.engine

import io.github.helloadityadev.richyrich.domain.model.Line
import io.github.helloadityadev.richyrich.domain.model.Txn
import io.github.helloadityadev.richyrich.domain.model.TxnType
import java.time.LocalDate

/**
 * The payload a recurring rule materialises into. `key` is mutable because
 * the run-book assigns the idempotency key per confirmed instance
 * (`rule:scheduled-date`), exactly as the reference model's dict payload
 * does — the same object is shared across materialisations.
 */
class RecurringPayload(
    var key: String?,
    val type: TxnType,
    val lines: List<Line>,
)

/**
 * One materialised occurrence of a recurring rule, mirroring the
 * `recurring_instance` table: state pending → confirmed/skipped, at most
 * one instance per (rule, scheduled date), crash-safe under retries.
 */
class RecurringInstance(
    val ruleId: String,
    val date: String,
    var state: String,
    val payload: RecurringPayload,
    var txn: String? = null,
)

/**
 * Idempotent materialisation of recurring rules. Mirrors the
 * `recurring_instance` table: UNIQUE(rule_id, scheduled_date) makes a
 * retried or interrupted materialisation impossible to double-post.
 */
class RecurringBook {
    val instances = LinkedHashMap<Pair<String, String>, RecurringInstance>()

    fun materialise(
        ruleId: String,
        scheduledDate: String,
        payload: RecurringPayload,
    ): RecurringInstance {
        val key = ruleId to scheduledDate
        instances[key]?.let { return it } // idempotent: existing instance
        val instance = RecurringInstance(ruleId, scheduledDate, "pending", payload)
        instances[key] = instance
        return instance
    }

    fun confirm(
        ruleId: String,
        scheduledDate: String,
        journal: Journal,
    ): Txn {
        val instance = instances.getValue(ruleId to scheduledDate)
        if (instance.state == "confirmed") {
            return journal.byGuid.getValue(requireNotNull(instance.txn)) // idempotent
        }
        val payload = instance.payload
        val txn = journal.post(payload.key, scheduledDate, payload.type, payload.lines)
        instance.state = "confirmed"
        instance.txn = txn.guid
        return txn
    }

    fun skip(
        ruleId: String,
        scheduledDate: String,
    ): RecurringInstance {
        val instance = instances.getValue(ruleId to scheduledDate)
        if (instance.state == "confirmed") {
            throw ConsistencyError("cannot skip an already-confirmed instance")
        }
        instance.state = "skipped"
        return instance
    }
}

/** Materialisation date for a monthly rule: 31st clamps to month length. */
fun monthEndClamp(
    dayOfMonth: Int,
    year: Int,
    month: Int,
): String {
    val last = LocalDate.of(year, month, 1).lengthOfMonth()
    return "%04d-%02d-%02d".format(year, month, minOf(dayOfMonth, last))
}
