package com.reivex.browser.downloads

/**
 * Policy for transaction-backed terminal download notifications.
 *
 * A summary row (including its completion timestamp, bytes and transfer generation) is
 * not an event. Persist this slot in the same queue transaction that commits a trusted
 * terminal transition. Existing rows without a slot have no alert to replay. The pending
 * event must be consumed in a second transaction **before** calling Android. A crash after
 * consuming may lose an alert, but can never justify posting it again.
 *
 * A sampled queue snapshot does not establish a committed transition and cannot
 * safely backfill this record. Only the download store records terminal results.
 */
internal object DownloadTerminalReplayPolicy {
    enum class Outcome(internal val queueState: String) {
        SUCCESS("COMPLETE"),
        FAILURE("ERROR"),
    }

    /** Save only a bounded counter and one pending type per task, never filenames or sources. */
    data class Slot(val revision: Long = 0L, val pending: Outcome? = null)

    data class Event(val taskId: String, val revision: Long, val outcome: Outcome)

    data class Consumption(
        val slotToCommit: Slot,
        /** True is only permission to post after committing the slot, not before or on failure. */
        val alertAfterCommit: Boolean,
    )

    private val failureFrom = setOf("DOWNLOADING", "VERIFYING", "SAVING")

    /**
     * Called from authoritative queue writes, with both states in the same transaction,
     * not by observing snapshots. Only the engine's result commit may arm a new event;
     * ordinary control transitions must clear stale pending events but never arm them.
     */
    fun recordTransition(
        before: Slot, previousState: String, nextState: String, engineResultCommit: Boolean = false,
    ): Slot {
        if (previousState == nextState) return before
        val outcome = when {
            previousState == "SAVING" && nextState == Outcome.SUCCESS.queueState -> Outcome.SUCCESS
            previousState in failureFrom && nextState == Outcome.FAILURE.queueState -> Outcome.FAILURE
            else -> null
        }
        // Resume/cancel/restart invalidates an undelivered result but never reuses its revision.
        if (!engineResultCommit || outcome == null || before.revision !in 0L until Long.MAX_VALUE) return before.copy(pending = null)
        return Slot(before.revision + 1L, outcome)
    }

    /**
     * Read the current event for an actual queue row. Imported or restored historical data
     * must not acquire a pending event merely because it is terminal.
     */
    fun pendingEvent(taskId: String, currentState: String, slot: Slot?): Event? {
        val outcome = slot?.pending ?: return null
        if (slot.revision <= 0L || currentState != outcome.queueState || !validTaskId(taskId)) return null
        return Event(taskId, slot.revision, outcome)
    }

    /**
     * Run against the current SQLite row after acquiring the transaction. If non-null,
     * write slotToCommit while still inside that transaction. Only its successful commit
     * can authorize a post outside the transaction. A denied permission, disabled channel
     * or app setting can consume the event without requesting any new permission or posting.
     */
    fun planConsumption(
        expected: Event, currentTaskId: String, currentState: String, slot: Slot?, postingAllowed: Boolean,
    ): Consumption? {
        if (pendingEvent(currentTaskId, currentState, slot) != expected) return null
        return Consumption(Slot(expected.revision), alertAfterCommit = postingAllowed)
    }

    private fun validTaskId(taskId: String): Boolean =
        taskId.length == 36 && taskIdPattern.matches(taskId)

    private val taskIdPattern = Regex("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}")
}
