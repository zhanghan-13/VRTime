package com.vrtime.app.sync

import android.content.Context
import androidx.room.withTransaction
import com.vrtime.app.data.ImportedBundle
import com.vrtime.app.data.SettingsStore
import com.vrtime.app.data.SyncState
import com.vrtime.app.data.UploadAttempt
import com.vrtime.app.data.VRPulseDatabase
import com.vrtime.app.data.toDomain
import com.vrtime.app.data.toEntity
import com.vrtime.app.model.GameAlias
import com.vrtime.app.model.LegacyBaseline
import com.vrtime.app.model.PlaySession
import com.vrtime.app.model.SyncConfig
import com.vrtime.app.model.SyncResult
import com.vrtime.app.tracking.HistoricalScanResult
import com.vrtime.app.tracking.SessionAggregator
import com.vrtime.app.tracking.UsageStatsCollector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Shared by the UI and JobService. Never hold a SQLite transaction over the network. */
class SyncRepository(context: Context) {
    private val app = context.applicationContext
    private val settings = SettingsStore(app)
    private val collector = UsageStatsCollector(app)
    private val client = CloudSyncClient()

    private companion object {
        val syncLock = Mutex()
        val writeLock = Mutex()
    }

    private fun checkProfile(config: SyncConfig) {
        val current = settings.load()
        if (current.profileId != config.profileId || current.syncToken != config.syncToken ||
            current.deviceId != config.deviceId || current.collectFromMs != config.collectFromMs
        ) throw CancellationException("账号已切换，本次操作已取消")
    }

    private suspend fun <T> write(config: SyncConfig, block: suspend (VRPulseDatabase) -> T): T =
        withContext(Dispatchers.IO) {
            writeLock.withLock {
                checkProfile(config)
                val db = VRPulseDatabase.getInstance(app, config.profileId)
                if (db.syncDao().state() == null) db.withTransaction {
                    db.sessionDao().clearDemoSessions()
                    db.legacyBaselineDao().clearDemoBaselines()
                    if (config.profileId == "local") {
                        db.syncDao().upsertAliases(settings.legacyAliases().map {
                            it.toEntity(synced = config.isAccountLoggedIn)
                        })
                    }
                    db.syncDao().saveState(SyncState())
                }
                block(db)
            }
        }

    suspend fun collect(config: SyncConfig, history: Boolean = false): HistoricalScanResult = write(config) { db ->
        if (!collector.hasUsageStatsPermission() || config.collectFromMs == Long.MAX_VALUE) {
            return@write HistoricalScanResult()
        }
        val state = db.syncDao().state() ?: SyncState()
        val full = history || !state.historyScanned
        val sessions = db.sessionDao().allIncludingDeleted().map { it.toDomain() }
        val baselines = db.legacyBaselineDao().allIncludingDeleted().map { it.toDomain() }
        val active = sessions.filterNot { it.deleted }
        val balances = baselines
        val result = if (full) {
            collector.scanHeadsetHistory(config, active, existingDeviceBaselines = balances)
        } else {
            SessionAggregator.reconcileHeadsetHistory(
                config, active, balances, collector.collectRecentSessions(config)
            )
        }
        val oldSessions = sessions.associateBy { it.sessionId }
        val oldBaselines = baselines.associateBy { it.baselineId }
        checkProfile(config)
        db.withTransaction {
            result.obsoleteSessionIds.chunked(500).forEach { db.sessionDao().markDeleted(it) }
            result.obsoleteBaselineIds.chunked(500).forEach { db.legacyBaselineDao().retireBalances(it) }
            db.sessionDao().upsertAll(result.sessionsToUpsert.map { row ->
                row.copy(revision = oldSessions[row.sessionId]?.revision ?: 0).toEntity(false)
            })
            db.legacyBaselineDao().upsertAll(result.baselinesToUpsert.map { row ->
                row.copy(revision = oldBaselines[row.baselineId]?.revision ?: 0).toEntity(false)
            })
            if (full && result.scanCompleted && !state.historyScanned) {
                db.syncDao().saveState(state.copy(historyScanned = true))
            }
        }
        result
    }

    suspend fun saveBaseline(config: SyncConfig, item: LegacyBaseline) = write(config) { db ->
        val dao = db.legacyBaselineDao()
        val old = dao.allIncludingDeleted().firstOrNull { it.baselineId == item.baselineId }
        dao.upsertAll(listOf(item.copy(revision = old?.revision ?: 0).toEntity(false)))
    }

    suspend fun deleteBaseline(config: SyncConfig, id: String) = write(config) { db ->
        db.legacyBaselineDao().markDeleted(listOf(id))
    }

    suspend fun updateAliases(config: SyncConfig, changes: List<GameAlias>) = write(config) { db ->
        val dao = db.syncDao()
        val old = dao.aliases().associateBy { it.packageName }
        dao.upsertAliases(changes.map { row ->
            row.copy(revision = old[row.packageName]?.revision ?: 0).toEntity(false)
        })
    }

    suspend fun importBackup(config: SyncConfig, bundle: ImportedBundle) = write(config) { db ->
        db.withTransaction {
            val sessions = db.sessionDao()
            val baselines = db.legacyBaselineDao()
            val known = sessions.allIncludingDeleted().associateBy { it.sessionId }
            val old = baselines.allIncludingDeleted().associateBy { it.baselineId }
            val accepted = bundle.sessions.distinctBy { it.sessionId }.mapNotNull { row ->
                val previous = known[row.sessionId]
                if (previous != null && (previous.deleted || previous.durationMs >= row.durationMs)) null
                else row.copy(revision = previous?.revision ?: 0)
            }
            val (local, other) = accepted.partition { it.deviceId == config.deviceId }
            val (changes, removed) = SessionAggregator.reconcileWithExisting(
                known.values.map { it.toDomain() }, local
            )
            removed.chunked(500).forEach { sessions.markDeleted(it) }
            sessions.upsertAll((changes + other).map { it.toEntity(false) })
            val merged = old.mapValues { it.value.toDomain() }.toMutableMap()
            for (row in bundle.baselines) {
                val previous = merged[row.baselineId]
                if (previous != null && (previous.deleted || previous.coveredUntilMs > row.coveredUntilMs ||
                        (previous.coveredUntilMs == row.coveredUntilMs && previous.updatedAtMs >= row.updatedAtMs))) continue
                merged[row.baselineId] = row.copy(revision = previous?.revision ?: 0)
            }
            val allSessions = sessions.getAllSessions().map { it.toDomain() }
            val adjusted = SessionAggregator.reconcileSteamBaselines(allSessions, merged.values.toList())
            baselines.upsertAll(adjusted.filter { old[it.baselineId]?.toDomain() != it }.map { it.toEntity(false) })
            val plan = SessionAggregator.reconcileHeadsetHistory(
                config, allSessions, adjusted, emptyList(), recheckBaselines = true
            )
            plan.obsoleteBaselineIds.chunked(500).forEach { baselines.retireBalances(it) }
            baselines.upsertAll(plan.baselinesToUpsert.map { it.toEntity(false) })
        }
    }

    suspend fun selectDevice(config: SyncConfig, deviceId: String): SyncConfig = write(config) { db ->
        if (deviceId != config.deviceId) db.withTransaction {
            // Only re-key this install's unsent headset rows. Keep all imported and server IDs intact.
            val sessions = db.sessionDao()
            val baselines = db.legacyBaselineDao()
            val local = sessions.getUnsyncedSessions().filter {
                it.revision == 0L && it.deviceId == config.deviceId &&
                    (it.sessionId.startsWith("${config.deviceId}:") || it.sessionId.startsWith("daily-agg:${config.deviceId}:"))
            }
            val balances = baselines.getUnsyncedBaselines().filter {
                it.revision == 0L && it.baselineId.startsWith("headset:${config.deviceId}:")
            }
            val knownSessions = sessions.allIncludingDeleted().mapTo(mutableSetOf()) { it.sessionId }
            val knownBalances = baselines.allIncludingDeleted().mapTo(mutableSetOf()) { it.baselineId }
            sessions.upsertAll(local.map { row ->
                row.copy(deviceId = deviceId, sessionId = row.sessionId.replaceFirst(config.deviceId, deviceId))
            }.filterNot { it.sessionId in knownSessions })
            baselines.upsertAll(balances.map { row ->
                row.copy(baselineId = row.baselineId.replaceFirst(config.deviceId, deviceId))
            }.filterNot { it.baselineId in knownBalances })
            local.map { it.sessionId }.chunked(500).forEach { sessions.removeUnpublished(it) }
            balances.map { it.baselineId }.chunked(500).forEach { baselines.removeUnpublished(it) }
        }
        checkProfile(config)
        settings.selectDevice(config.accountUserId, deviceId)
    }

    suspend fun sync(config: SyncConfig): SyncResult = withContext(Dispatchers.IO) {
        syncLock.withLock {
            check(config.isAccountLoggedIn) { "请先登录" }
            // On upgrade, learn the server revisions before reconciling old fragments or
            // replacing the single legacy balance with dated buckets. A failed pull must
            // not prevent offline collection.
            var firstPull: SyncResult? = null
            val (stateBefore, interrupted) = write(config) { db ->
                val dao = db.syncDao()
                (dao.state() ?: SyncState()) to dao.attempts().associate { it.rowKey to it.fingerprint }
            }
            val initial = !stateBefore.initialized
            if (initial || interrupted.isNotEmpty()) {
                try {
                    // A request may have committed only some batches. Read their revisions
                    // before retrying, even after the process or device has restarted.
                    val empty = Pending(if (initial) 0 else stateBefore.revision, emptyList(), emptyList(), emptyList())
                    val first = client.syncBidirectional(
                        config.copy(lastPullRevision = empty.revision), empty.sessions, empty.baselines, empty.aliases, pullOnly = true
                    ).getOrThrow()
                    if (initial && !settings.hasChosenDevice(config.accountUserId)) {
                        val candidates = previousHeadsets(config, first.pulledSessions, first.pulledBaselines)
                        if (candidates.isNotEmpty()) throw ChooseHeadset(candidates)
                    }
                    write(config) { db ->
                        db.withTransaction {
                            applyResponse(db, empty, first, initial, interrupted)
                            db.syncDao().clearAttempts()
                            val state = db.syncDao().state() ?: SyncState()
                            db.syncDao().saveState(state.copy(
                                revision = first.result.revision, historyScanned = !initial && state.historyScanned, initialized = true
                            ))
                        }
                    }
                    firstPull = first.result
                } finally {
                    collect(config)
                }
            } else {
                collect(config)
            }
            val snapshot = write(config) { db ->
                val cursor = db.syncDao().state()?.revision ?: 0
                val pending = Pending(
                    cursor,
                    db.sessionDao().getUnsyncedSessions().map { it.toDomain() },
                    db.legacyBaselineDao().getUnsyncedBaselines().map { it.toDomain() },
                    db.syncDao().aliases().filterNot { it.synced }.map { it.toDomain() }
                )
                val attempts = buildList {
                    for (row in pending.sessions) add(UploadAttempt("s:" + row.sessionId, client.fingerprint(row)))
                    for (row in pending.baselines) add(UploadAttempt("b:" + row.baselineId, client.fingerprint(row)))
                    for (row in pending.aliases) add(UploadAttempt("a:" + row.packageName, client.fingerprint(row)))
                }
                if (attempts.isNotEmpty()) db.syncDao().recordAttempts(attempts)
                pending
            }
            val response = client.syncBidirectional(
                config.copy(lastPullRevision = snapshot.revision),
                snapshot.sessions, snapshot.baselines, snapshot.aliases
            ).getOrThrow()
            write(config) { db ->
                db.withTransaction {
                    applyResponse(db, snapshot, response)
                    db.syncDao().clearAttempts()
                    val state = db.syncDao().state() ?: SyncState()
                    db.syncDao().saveState(state.copy(
                        revision = response.result.revision,
                        lastSyncAtMs = System.currentTimeMillis()
                    ))
                }
            }
            response.result.let { delta ->
                delta.copy(
                    pulled = delta.pulled + (firstPull?.pulled ?: 0),
                    pulledBaselines = delta.pulledBaselines + (firstPull?.pulledBaselines ?: 0),
                    latencyMs = delta.latencyMs + (firstPull?.latencyMs ?: 0)
                )
            }
        }
    }

    private data class Pending(
        val revision: Long,
        val sessions: List<PlaySession>,
        val baselines: List<LegacyBaseline>,
        val aliases: List<GameAlias>
    )

    private suspend fun applyResponse(
        db: VRPulseDatabase, sent: Pending, remote: SyncPayloadBundle, initial: Boolean = false,
        interrupted: Map<String, String> = emptyMap()
    ) {
        val sessions = db.sessionDao()
        val baselines = db.legacyBaselineDao()
        val aliases = db.syncDao()
        val pendingSessions = sessions.getUnsyncedSessions().associateBy { it.sessionId }
        val pendingBaselines = baselines.getUnsyncedBaselines().associateBy { it.baselineId }
        val pendingAliases = aliases.aliases().filterNot { it.synced }.associateBy { it.packageName }
        val uploadedSessions = sent.sessions.associateBy { it.sessionId }
        val uploadedBaselines = sent.baselines.associateBy { it.baselineId }
        val uploadedAliases = sent.aliases.associateBy { it.packageName }

        // Rebase edits made in flight or after a lost acknowledgement. A different cloud
        // value is a concurrent edit, not our own echo. Do not undo another device's deletion.
        fun <T> edited(key: String, local: T, sentRow: T?, received: T, deleted: Boolean, fingerprint: (T) -> String): Boolean {
            if (local == sentRow) return false
            val previous = interrupted[key] ?: sentRow?.let(fingerprint) ?: return !deleted
            return previous == fingerprint(received) && previous != fingerprint(local)
        }
        sessions.upsertAll(remote.pulledSessions.map { row ->
            val local = pendingSessions[row.sessionId]
            val retain = local != null && edited(
                "s:" + row.sessionId, local.toDomain(), uploadedSessions[row.sessionId], row, row.deleted, client::fingerprint
            ) && (!initial || local.toDomain().keepOnFirstPull(row))
            if (retain) local.copy(revision = row.revision) else row.toEntity(true)
        })
        baselines.upsertAll(remote.pulledBaselines.map { row ->
            val local = pendingBaselines[row.baselineId]
            val retain = local != null && edited(
                "b:" + row.baselineId, local.toDomain(), uploadedBaselines[row.baselineId], row, row.deleted, client::fingerprint
            ) && (!initial || local.toDomain().keepOnFirstPull(row))
            if (retain) local.copy(revision = row.revision) else row.toEntity(true)
        })
        if (initial) {
            val known = remote.pulledAliases.mapTo(hashSetOf()) { it.packageName }
            val missing = aliases.aliases().filter { it.synced && it.revision == 0L && it.packageName !in known }
            aliases.upsertAliases(missing.map { it.copy(synced = false) })
        }
        aliases.upsertAliases(remote.pulledAliases.map { row ->
            val local = pendingAliases[row.packageName]
            val retain = local != null && edited(
                "a:" + row.packageName, local.toDomain(), uploadedAliases[row.packageName], row, row.deleted, client::fingerprint
            )
            if (retain) local.copy(revision = row.revision) else row.toEntity(true)
        })
    }
}
