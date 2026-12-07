package borg.trikeshed.kanban.module

/**
 * The HTTP status for a miss of a [borg.trikeshed.parse.ValueBudget] (ledger row S21). A value that is too deep, too wide, too long or not plain
 * data is the client's to cut down, and 413 says so. `time_limit` is the server's own clock running out while it looked at the value: the payload
 * may be fine and a retry may pass, and 413 tells the client not to retry. That is a 503.
 */
internal fun valueBudgetStatus(violation: String): Int = if (violation == "time_limit") 503 else 413

/** The error code of a run whose source receipt missed the budget: the same split as [valueBudgetStatus]. */
internal fun sourceReceiptLimit(violation: String): String =
    if (violation == "time_limit") "source_receipt_time_limit" else "source_receipt_payload_limit"
