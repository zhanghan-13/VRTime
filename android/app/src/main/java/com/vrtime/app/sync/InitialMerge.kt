package com.vrtime.app.sync

import com.vrtime.app.model.LegacyBaseline
import com.vrtime.app.model.LegacySource
import com.vrtime.app.model.PlaySession

// Called only for pending rows. Older clients could mark a previously downloaded copy
// as dirty, so do not re-publish stale cached durations or undo a server deletion.
internal fun PlaySession.keepOnFirstPull(remote: PlaySession): Boolean = when {
    remote.deleted -> false
    deleted -> true
    sessionId.startsWith("daily-agg:") -> false // Rebuilt from the OS after the first pull.
    else -> durationMs > remote.durationMs
}

internal fun LegacyBaseline.keepOnFirstPull(remote: LegacyBaseline): Boolean = when {
    remote.deleted -> false
    deleted -> true
    source == LegacySource.MANUAL -> updatedAtMs >= remote.updatedAtMs
    source == LegacySource.STEAM_IMPORT -> coveredUntilMs > remote.coveredUntilMs ||
        (coveredUntilMs == remote.coveredUntilMs && cumulativeMs > remote.cumulativeMs)
    else -> coveredUntilMs > remote.coveredUntilMs
}
