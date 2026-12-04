package com.vrtime.app.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vrtime.app.data.DataExporter
import com.vrtime.app.data.DemoDataGenerator
import com.vrtime.app.data.ExportFormat
import com.vrtime.app.data.SettingsStore
import com.vrtime.app.data.VRPulseDatabase
import com.vrtime.app.data.toDomain
import com.vrtime.app.data.toEntity
import com.vrtime.app.model.AppSortMode
import com.vrtime.app.model.AppStat
import com.vrtime.app.model.DevicePlatform
import com.vrtime.app.model.FilterMode
import com.vrtime.app.model.HeatmapDay
import com.vrtime.app.model.OverviewSummary
import com.vrtime.app.model.PlaySession
import com.vrtime.app.model.SyncConfig
import com.vrtime.app.sync.CloudSyncClient
import com.vrtime.app.tracking.SessionAggregator
import com.vrtime.app.tracking.UsageStatsCollector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

enum class NavTab(val label: String) {
    OVERVIEW("总览热力图"),
    APPS("应用时长"),
    SYNC("数据与同步"),
    ABOUT("关于")
}

data class VRPulseUiState(
    val activeTab: NavTab = NavTab.OVERVIEW,
    val filterMode: FilterMode = FilterMode.ALL,
    val selectedDate: String = LocalDate.now().toString(),
    val searchQuery: String = "",
    val appSortMode: AppSortMode = AppSortMode.DURATION,
    val selectedAppPkg: String? = null,
    val hasUsagePermission: Boolean = false,
    val adbCommand: String = "",
    val config: SyncConfig = SyncConfig(),
    val unsyncedCount: Int = 0,
    val totalSessionCount: Int = 0,
    val summary: OverviewSummary = OverviewSummary(0, 0, 0, 0, 0, 0, 0, 0, 0),
    val heatmap: Map<String, HeatmapDay> = emptyMap(),
    val selectedDaySessions: List<PlaySession> = emptyList(),
    val allApps: List<AppStat> = emptyList(),
    val isSyncing: Boolean = false,
    val isCollecting: Boolean = false,
    val isExporting: Boolean = false,
    val lastExportPath: String? = null,
    val statusBanner: String? = null,
    val isErrorBanner: Boolean = false
)

class VRPulseViewModel(application: Application) : AndroidViewModel(application) {
    private val appContext = application.applicationContext
    private val db = VRPulseDatabase.getInstance(application)
    private val dao = db.sessionDao()
    private val settingsStore = SettingsStore(application)
    private val collector = UsageStatsCollector(application)
    private val syncClient = CloudSyncClient()

    private val _uiState = MutableStateFlow(
        VRPulseUiState(
            hasUsagePermission = collector.hasUsageStatsPermission(),
            adbCommand = collector.adbGrantCommand(),
            config = settingsStore.load()
        )
    )
    val uiState: StateFlow<VRPulseUiState> = _uiState.asStateFlow()

    private val filterFlow = MutableStateFlow(FilterMode.ALL)
    private val selectedDateFlow = MutableStateFlow(LocalDate.now().toString())
    private val configFlow = MutableStateFlow(_uiState.value.config)

    init {
        observeData()
        viewModelScope.launch {
            if (configFlow.value.demoMode) {
                ensureDemoSeeded()
            } else if (collector.hasUsageStatsPermission()) {
                collectUsageNow(silent = true)
            }
        }
    }

    private fun observeData() {
        viewModelScope.launch {
            combine(
                dao.observeAllSessions(),
                dao.observeUnsyncedCount(),
                filterFlow,
                selectedDateFlow,
                configFlow
            ) { entities, unsyncedCount, filter, selDate, cfg ->
                val rawSessions = entities.map { it.toDomain() }
                val activeSessions = if (cfg.demoMode) {
                    rawSessions
                } else {
                    rawSessions.filterNot { it.sessionId.startsWith("demo:") }
                }
                val filtered = SessionAggregator.filterSessions(activeSessions, filter)
                val today = LocalDate.now()
                val summary = SessionAggregator.computeSummary(filtered, today = today, windowDays = 182)
                val heatmap = SessionAggregator.computeHeatmapMap(filtered)
                val daySessions = filtered
                    .filter { it.localDate == selDate }
                    .sortedBy { it.startTimeMs }
                val apps = SessionAggregator.computeAppStats(filtered)

                _uiState.value.copy(
                    filterMode = filter,
                    selectedDate = selDate,
                    config = cfg,
                    unsyncedCount = unsyncedCount,
                    totalSessionCount = activeSessions.size,
                    summary = summary,
                    heatmap = heatmap,
                    selectedDaySessions = daySessions,
                    allApps = apps,
                    selectedAppPkg = _uiState.value.selectedAppPkg
                        ?.takeIf { pkg -> apps.any { it.packageName == pkg } }
                        ?: apps.firstOrNull()?.packageName
                )
            }.collect { next ->
                _uiState.value = next
            }
        }
    }

    private suspend fun ensureDemoSeeded() = withContext(Dispatchers.IO) {
        val existing = dao.getAllSessions()
        if (existing.none { it.sessionId.startsWith("demo:") }) {
            val demo = DemoDataGenerator.generate().map { it.toEntity(syncedOverride = true) }
            dao.upsertAll(demo)
        }
    }

    fun refreshPermissionState() {
        val granted = collector.hasUsageStatsPermission()
        _uiState.update { it.copy(hasUsagePermission = granted) }
        if (granted) {
            collectUsageNow(silent = true)
        }
    }

    fun selectTab(tab: NavTab) {
        _uiState.update { it.copy(activeTab = tab) }
    }

    fun selectFilter(mode: FilterMode) {
        filterFlow.value = mode
    }

    fun selectDate(isoDate: String) {
        selectedDateFlow.value = isoDate
    }

    fun updateSearch(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun selectSort(mode: AppSortMode) {
        _uiState.update { it.copy(appSortMode = mode) }
    }

    fun selectApp(pkg: String, switchToAppsTab: Boolean = false) {
        _uiState.update {
            it.copy(
                selectedAppPkg = pkg,
                activeTab = if (switchToAppsTab) NavTab.APPS else it.activeTab
            )
        }
    }

    fun openUsageAccessSettings() {
        val opened = collector.openUsageAccessSettings()
        if (!opened) {
            showBanner("当前头显隐藏了系统授权页，请复制下方 ADB 命令授权", isError = true)
        }
    }

    fun toggleDemoMode(enabled: Boolean) {
        val updated = configFlow.value.copy(demoMode = enabled)
        settingsStore.save(updated)
        configFlow.value = updated
        viewModelScope.launch {
            if (enabled) {
                ensureDemoSeeded()
                showBanner("已开启演示模式（展示 Quest 3 + PICO 4 Ultra + 串流示例数据）")
            } else {
                withContext(Dispatchers.IO) { dao.clearDemoSessions() }
                if (collector.hasUsageStatsPermission()) {
                    collectUsageNow(silent = false)
                } else {
                    showBanner("已关闭演示模式，请授予使用情况访问权限开始真实采集")
                }
            }
        }
    }

    fun updateSyncProfile(
        syncToken: String,
        deviceName: String,
        platform: DevicePlatform
    ) {
        val updated = configFlow.value.copy(
            syncToken = syncToken.trim(),
            deviceName = deviceName.trim().ifBlank { configFlow.value.deviceName },
            platform = platform
        )
        settingsStore.save(updated)
        configFlow.value = updated
        showBanner("同步设置已保存")
    }

    fun addCustomStreamingPackage(pkg: String) {
        val clean = pkg.trim()
        if (clean.isBlank()) return
        val updated = configFlow.value.copy(
            customStreamingPackages = configFlow.value.customStreamingPackages + clean
        )
        settingsStore.save(updated)
        configFlow.value = updated
        showBanner("已将 $clean 加入串流白名单")
    }

    fun removeCustomStreamingPackage(pkg: String) {
        val updated = configFlow.value.copy(
            customStreamingPackages = configFlow.value.customStreamingPackages - pkg
        )
        settingsStore.save(updated)
        configFlow.value = updated
    }

    fun collectUsageNow(silent: Boolean = false) {
        if (!collector.hasUsageStatsPermission()) {
            if (!silent) showBanner("尚未获得使用情况访问权限，请先授权或通过 ADB 授予", isError = true)
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isCollecting = true) }
            val sessions = withContext(Dispatchers.IO) {
                val collected = collector.collectRecentSessions(configFlow.value, lookbackDays = 7)
                if (collected.isNotEmpty()) {
                    dao.upsertAll(collected.map { it.toEntity(syncedOverride = false) })
                }
                collected
            }
            _uiState.update { it.copy(isCollecting = false) }
            if (!silent) {
                showBanner("采集完成，扫描到 ${sessions.size} 条近 7 天游玩会话")
            }
        }
    }

    private suspend fun getExportableSessions(): List<PlaySession> = withContext(Dispatchers.IO) {
        val all = dao.getAllSessions().map { it.toDomain() }
        if (configFlow.value.demoMode) all else all.filterNot { it.sessionId.startsWith("demo:") }
    }

    fun exportToDownloads(format: ExportFormat) {
        viewModelScope.launch {
            _uiState.update { it.copy(isExporting = true) }
            val sessions = getExportableSessions()
            if (sessions.isEmpty()) {
                _uiState.update { it.copy(isExporting = false) }
                showBanner("暂无可导出的游玩记录", isError = true)
                return@launch
            }
            val result = withContext(Dispatchers.IO) {
                DataExporter.exportToDownloads(appContext, sessions, format)
            }
            result.onSuccess { outcome ->
                _uiState.update { it.copy(lastExportPath = outcome.displayPath) }
                showBanner("导出成功（${outcome.count} 条记录）：已保存到 ${outcome.displayPath}")
            }.onFailure { err ->
                showBanner("导出失败：${err.message ?: "写入文件出错"}", isError = true)
            }
            _uiState.update { it.copy(isExporting = false) }
        }
    }

    fun exportToCustomUri(uri: Uri, format: ExportFormat) {
        viewModelScope.launch {
            _uiState.update { it.copy(isExporting = true) }
            val sessions = getExportableSessions()
            val result = withContext(Dispatchers.IO) {
                DataExporter.exportToUri(appContext, uri, sessions, format)
            }
            result.onSuccess { outcome ->
                _uiState.update { it.copy(lastExportPath = outcome.displayPath) }
                showBanner("已导出 ${outcome.count} 条记录到所选文件：${outcome.fileName}")
            }.onFailure { err ->
                showBanner("保存失败：${err.message ?: "无法写入所选路径"}", isError = true)
            }
            _uiState.update { it.copy(isExporting = false) }
        }
    }

    fun syncNow() {
        viewModelScope.launch {
            _uiState.update { it.copy(isSyncing = true) }
            if (collector.hasUsageStatsPermission()) {
                withContext(Dispatchers.IO) {
                    val fresh = collector.collectRecentSessions(configFlow.value, lookbackDays = 7)
                    if (fresh.isNotEmpty()) {
                        dao.upsertAll(fresh.map { it.toEntity(syncedOverride = false) })
                    }
                }
            }

            val cfg = configFlow.value
            val unsynced = withContext(Dispatchers.IO) {
                dao.getUnsyncedSessions().map { it.toDomain() }
            }
            val result = syncClient.syncBidirectional(cfg, unsynced)
            result.onSuccess { (syncResult, pulledSessions) ->
                withContext(Dispatchers.IO) {
                    val pushedIds = unsynced
                        .filterNot { it.sessionId.startsWith("demo:") }
                        .map { it.sessionId }
                    if (pushedIds.isNotEmpty()) {
                        dao.markSynced(pushedIds)
                    }
                    if (pulledSessions.isNotEmpty()) {
                        if (pulledSessions.any { it.sessionId.startsWith("demo:") }) {
                            dao.clearDemoSessions()
                        }
                        dao.upsertAll(pulledSessions.map { it.toEntity(syncedOverride = true) })
                    }
                }
                val nextCfg = cfg.copy(
                    lastSyncAtMs = System.currentTimeMillis(),
                    lastPullCursorMs = syncResult.serverTimeMs
                )
                settingsStore.save(nextCfg)
                configFlow.value = nextCfg
                showBanner("云端同步完成：上传 ${syncResult.pushed} 条，拉取 ${syncResult.pulled} 条")
            }.onFailure { err ->
                showBanner("同步失败：${err.message ?: "请检查网络或同步口令"}", isError = true)
            }
            _uiState.update { it.copy(isSyncing = false) }
        }
    }

    fun showBanner(message: String, isError: Boolean = false) {
        _uiState.update { it.copy(statusBanner = message, isErrorBanner = isError) }
    }

    fun dismissBanner() {
        _uiState.update { it.copy(statusBanner = null) }
    }
}
