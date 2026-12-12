package com.vrtime.app

import android.app.Activity
import android.app.Instrumentation
import android.graphics.Bitmap
import android.os.Bundle
import com.vrtime.app.data.DataExporter
import com.vrtime.app.data.ImportedBundle
import com.vrtime.app.data.SettingsStore
import com.vrtime.app.data.VRPulseDatabase
import com.vrtime.app.model.AppCategory
import com.vrtime.app.model.DevicePlatform
import com.vrtime.app.model.GameAlias
import com.vrtime.app.model.LegacyBaseline
import com.vrtime.app.model.PlaySession
import com.vrtime.app.sync.CloudSyncClient
import com.vrtime.app.sync.SyncRepository
import com.vrtime.app.tracking.UsageStatsCollector
import com.vrtime.app.ui.components.renderShareCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import java.io.File

/** Runs only in the temporary .synctest app against tools/verify_sync.py. */
class SyncInstrumentation : Instrumentation() {
    private val report = Bundle()
    private var step = "isolation"
    private lateinit var password: String
    private lateinit var phase: String

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        password = arguments?.getString("password").orEmpty()
        phase = arguments?.getString("phase").orEmpty()
        start()
    }

    override fun onStart() {
        val result = runCatching { runBlocking(Dispatchers.IO) { exerciseSync() } }
        report.putString("sync", if (result.isSuccess) "PASS" else "FAIL")
        result.exceptionOrNull()?.let { error ->
            report.putString("failedStep", step)
            report.putString("errorType", error.javaClass.simpleName)
            report.putInt("line", error.stackTrace.firstOrNull { it.fileName == "SyncInstrumentation.kt" }?.lineNumber ?: 0)
        }
        finish(if (result.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, report)
    }

    private suspend fun exerciseSync() {
        val ctx = targetContext
        val url = BuildConfig.CLOUD_API_BASE_URL
        check(ctx.packageName == "com.vrtime.app.synctest" && url == "http://127.0.0.1:18965")
        check(phase in setOf("upload", "retry") && password.isNotBlank() && !UsageStatsCollector(ctx).hasUsageStatsPermission())
        ctx.getSharedPreferences("vrtime_settings", 0).edit()
            .putString("device_id", "test-headset").putString("device_name", "Test headset")
            .putString("platform", "pico").apply()
        val settings = SettingsStore(ctx)
        val client = CloudSyncClient()
        val repository = SyncRepository(ctx)
        suspend fun login() = client.login(url, "sync_a", password, "test-headset", "Test headset")
            .getOrThrow().let { settings.bind(it.user, it.token) }

        step = "pcImport"
        val a = if (phase == "upload") login() else settings.load()
        val db = VRPulseDatabase.getInstance(ctx, a.profileId)
        val sessions = db.sessionDao()
        val balances = db.legacyBaselineDao()

        val rows = List(301) { i ->
            val start = 1_735_689_600_000L + i * 120_000L
            PlaySession(
                "test-headset:$i", a.deviceId, a.deviceName, DevicePlatform.PICO,
                "test.standalone", "本机联调", AppCategory.STANDALONE, start,
                start + 60_000, 60_000, "2025-01-01"
            )
        }
        val manual = LegacyBaseline(
            "manual:test", DevicePlatform.PICO, "manual.test", "手动补录",
            AppCategory.STANDALONE, 120_000L
        )
        val alias = GameAlias("test.standalone", "test:merged", "联调合并")
        if (phase == "upload") {
            val initial = repository.sync(a)
            check(initial.pulled == 1 && initial.pulledBaselines == 1)
            check(sessions.getAllSessions().single().durationMs == 3_600_000L)
            check(balances.getAllBaselines().single().durationMs == 3_600_000L)
            check(repository.sync(a).pulled == 0)
            report.putString(step, "PASS")
            step = "lostAck"
            repository.importBackup(a, DataExporter.parseBackupJson(DataExporter.toJson(rows, listOf(manual))))
            repository.updateAliases(a, listOf(alias))
            val cursor = db.syncDao().state()!!.revision
            check(runCatching { repository.sync(a) }.isFailure)
            check(sessions.getUnsyncedSessions().size == 301 && db.syncDao().state()!!.revision == cursor)
            report.putString(step, "PASS")
            return
        }

        step = "retryAfterEdit"
        check(db.syncDao().attempts().size == 303)
        val first = rows.first()
        val extended = first.copy(endTimeMs = first.startTimeMs + 90_000, durationMs = 90_000)
        repository.importBackup(a, ImportedBundle(listOf(extended), emptyList()))
        check(sessions.getUnsyncedSessions().first().durationMs == 90_000L)
        repository.sync(a)
        check(sessions.getAllSessions().single { it.sessionId == first.sessionId }.durationMs == 90_000L)
        check(sessions.getAllSessions().size == 302)
        check(db.syncDao().attempts().isEmpty())
        check(db.syncDao().aliases().single().synced)
        report.putString(step, "PASS")

        step = "concurrentSync"
        coroutineScope { List(2) { async { SyncRepository(ctx).sync(a) } }.forEach { it.await() } }
        check(sessions.getUnsyncedSessions().isEmpty() && balances.getUnsyncedBaselines().isEmpty())
        val snapshot = client.syncBidirectional(a, emptyList(), emptyList(), emptyList(), pullOnly = true).getOrThrow()
        check(snapshot.pulledSessions.size == 302)
        check(snapshot.pulledSessions.single { it.sessionId == first.sessionId }.durationMs == 90_000L)
        check(snapshot.pulledBaselines.single { it.baselineId == manual.baselineId }.durationMs == manual.durationMs)
        report.putString(step, "PASS")

        step = "lostEditAck"
        val peer = a.copy(deviceId = "peer", deviceName = "Peer")
        val otherAlias = alias.copy(packageName = "test.other")
        repository.saveBaseline(a, manual.copy(durationMs = 140_000))
        repository.updateAliases(a, listOf(alias.copy(displayName = "临时名称"), otherAlias))
        check(runCatching { repository.sync(a) }.isFailure)
        repository.saveBaseline(a, manual.copy(durationMs = 160_000))
        repository.updateAliases(a, listOf(alias, otherAlias.copy(displayName = "离线修改")))
        suspend fun readPeer() = client.syncBidirectional(
            peer, emptyList(), emptyList(), emptyList(), pullOnly = true
        ).getOrThrow()
        val otherRemote = readPeer().pulledAliases.single { it.packageName == otherAlias.packageName }
        client.syncBidirectional(peer, emptyList(), emptyList(), listOf(otherRemote.copy(deleted = true))).getOrThrow()
        repository.sync(a)
        val retried = readPeer()
        val remote = retried.pulledBaselines.single { it.baselineId == manual.baselineId }
        check(remote.durationMs == 160_000L)
        check(retried.pulledAliases.single { !it.deleted }.displayName == alias.displayName)
        check(retried.pulledAliases.single { it.packageName == otherAlias.packageName }.deleted)
        report.putString(step, "PASS")

        step = "remoteEdit"
        client.syncBidirectional(peer, emptyList(), listOf(remote.copy(durationMs = 180_000)), emptyList()).getOrThrow()
        val changes = repository.sync(a)
        check(changes.pulled == 0 && changes.pulledBaselines == 1)
        check(balances.getAllBaselines().single { it.baselineId == manual.baselineId }.durationMs == 180_000L)
        report.putString(step, "PASS")

        step = "delete"
        repository.deleteBaseline(a, manual.baselineId)
        repository.updateAliases(a, listOf(alias.copy(deleted = true)))
        sessions.markDeleted(listOf(rows.last().sessionId))
        repository.sync(a)
        val stale = client.syncBidirectional(peer, emptyList(), listOf(remote), emptyList()).getOrThrow()
        check(stale.result.conflicts == 1 && stale.pulledBaselines.single { it.baselineId == manual.baselineId }.deleted)
        check(stale.pulledSessions.single { it.sessionId == rows.last().sessionId }.deleted)
        check(stale.pulledAliases.size == 2 && stale.pulledAliases.all { it.deleted })
        val quiet = repository.sync(a)
        check(quiet.pulled == 0 && quiet.pulledBaselines == 0 && quiet.pushed == 0 && quiet.pushedBaselines == 0)
        report.putString(step, "PASS")

        step = "accounts"
        settings.logout()
        client.logout(url, a.syncToken).getOrThrow()
        check(client.syncBidirectional(a, emptyList(), emptyList(), emptyList(), pullOnly = true).isFailure)
        val second = client.register(url, "sync_b", password, "", "B", a.deviceId, a.deviceName).getOrThrow()
        val b = settings.bind(second.user, second.token)
        check(b.profileId != a.profileId && b.collectFromMs > 0)
        val other = VRPulseDatabase.getInstance(ctx, b.profileId)
        repository.sync(b)
        check(other.sessionDao().allIncludingDeleted().isEmpty())
        check(other.legacyBaselineDao().allIncludingDeleted().isEmpty() && other.syncDao().aliases().isEmpty())
        check(runCatching { repository.saveBaseline(a, manual) }.isFailure)
        settings.logout()
        client.logout(url, b.syncToken).getOrThrow()
        val again = login()
        check(a.profileId == again.profileId)
        repository.sync(again)
        check(sessions.getAllSessions().size == 301 && balances.getAllBaselines().size == 1)
        check(db.syncDao().aliases().all { it.deleted })
        report.putString(step, "PASS")

        step = "shareCard"
        val unpublished = client.getShare(again).getOrThrow()
        check(!unpublished.enabled && !unpublished.showTimes)
        val draft = client.getShareCard(again, unpublished).getOrThrow()
        check(draft.qr == null && draft.topApps.size == 2 && draft.totalMs == 25_230_000L)
        val shared = client.publishShare(again, "联调玩家", false).getOrThrow()
        check(shared.enabled && shared.link(url) == "${shared.origin(url)}/p/${shared.token}" &&
            shared.token != again.syncToken)
        val card = client.getShareCard(again, shared).getOrThrow()
        check(card.qr != null && card.totalMs == draft.totalMs)
        val bitmap = renderShareCard(card, shared.name)
        check(bitmap.width == 1080 && bitmap.height == 1350)
        val png = File(ctx.filesDir, "share-card.png")
        png.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        check(png.length() > 1000)
        val updated = client.publishShare(again, "新昵称", true).getOrThrow()
        check(updated.showTimes && updated.name == "新昵称" && updated.token == shared.token)
        val rotated = client.publishShare(again, updated.name, true, rotate = true).getOrThrow()
        check(rotated.token != shared.token && client.getShareCard(again, shared).isFailure)
        client.revokeShare(again).getOrThrow()
        check(!client.getShare(again).getOrThrow().enabled && client.getShareCard(again, rotated).isFailure)
        File(ctx.filesDir, "share-url.txt").writeText(shared.link(url))
        report.putString(step, "PASS")
    }
}
