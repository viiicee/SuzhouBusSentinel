package com.suzhou.bussentinel.domain.logic

import com.suzhou.bussentinel.data.local.RuntimeSnapshotEntity

/** Recovery refers to one existing commute. Only an explicit start can create a new one. */
internal object MonitorContinuity {
    // Normal polls finish every 15–30 s. The scheduler renews one pending
    // recovery job as needed. Leaving the UI requests an earlier check.
    private const val POLL_TIMEOUT_MS = 60_000L
    private const val TASK_CHECK_MS = 20_000L

    fun checkAt(row: RuntimeSnapshotEntity?, now: Long, leaving: Boolean = false): Long? {
        if (row?.activeAt(now) != true || (row.subscriptionId ?: 0) <= 0 || row.sessionStartEpochMs <= 0) return null
        // A one-minute scheduled session has less than a minute left at its first query.
        val delay = if (leaving || row.monitorEndEpochMs - now <= POLL_TIMEOUT_MS)
            TASK_CHECK_MS else POLL_TIMEOUT_MS
        return (now + delay).takeIf { it < row.monitorEndEpochMs }
    }

    fun matches(row: RuntimeSnapshotEntity?, id: Long, token: Long, now: Long): Boolean =
        id > 0 && token > 0 && row?.activeAt(now) == true &&
            row.subscriptionId == id && row.sessionStartEpochMs == token

    fun canResume(
        row: RuntimeSnapshotEntity?, id: Long, token: Long, now: Long,
        enabled: Boolean, runningToken: Long?,
    ): Boolean = enabled && runningToken == null && matches(row, id, token, now)
}
