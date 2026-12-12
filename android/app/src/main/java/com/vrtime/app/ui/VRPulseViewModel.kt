package com.vrtime.app.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vrtime.app.data.DataExporter
import com.vrtime.app.data.ExportFormat
import com.vrtime.app.data.SettingsStore
import com.vrtime.app.data.VRPulseDatabase
import com.vrtime.app.data.toDomain
import com.vrtime.app.sync.SyncRepository
import com.vrtime.app.sync.ChooseHeadset
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import com.vrtime.app.model.AccountProfile
import com.vrtime.app.model.AppCategory
import com.vrtime.app.model.AppSortMode
import com.vrtime.app.model.AppStat
import com.vrtime.app.model.DailyAppGroup
import com.vrtime.app.model.DevicePlatform
import com.vrtime.app.model.FilterMode
import com.vrtime.app.model.GameAlias
import com.vrtime.app.model.HeatmapDay
import com.vrtime.app.model.LegacyBaseline
import com.vrtime.app.model.LegacySource
import com.vrtime.app.model.OverviewSummary
import com.vrtime.app.model.PlaySession
import com.vrtime.app.model.SyncConfig
import com.vrtime.app.sync.AutoSyncScheduler
import com.vrtime.app.sync.CloudSyncClient
import com.vrtime.app.tracking.SessionAggregator
import com.vrtime.app.tracking.UsageStatsCollector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.Locale

enum class NavTab(val label: String) {
    OVERVIEW("总览热力图"),
    APPS("应用时长"),
    SYNC("账号与同步"),
    ABOUT("关于")
}

data class VRPulseUiState(
    val activeTab: NavTab = NavTab.OVERVIEW,
    val filterMode: FilterMode = FilterMode.ALL,
    val selectedDate: String = LocalDate.now().toString(),
    val searchQuery: String = "",
    val appSortMode: AppSortMode = AppSortMode.DURATION,
    val selectedAppId: String? = null,
    val hasUsagePermission: Boolean = false,
    val adbCommand: String = "",
    val config: SyncConfig = SyncConfig(),
    val unsyncedCount: Int = 0,
    val totalSessionCount: Int = 0,
    val baselines: List<LegacyBaseline> = emptyList(),
    val summary: OverviewSummary = OverviewSummary(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
    val heatmap: Map<String, HeatmapDay> = emptyMap(),
    val selectedDaySessions: List<PlaySession> = emptyList(),
    val selectedDayApps: List<DailyAppGroup> = emptyList(),
    val allApps: List<AppStat> = emptyList(),
    val isAuthenticating: Boolean = false,
    val isSyncing: Boolean = false,
    val previousHeadsets: Map<String, String> = emptyMap(),
    val isCollecting: Boolean = false,
    val isScanningHistory: Boolean = false,
    val isExporting: Boolean = false,
    val lastExportPath: String? = null,
    val statusBanner: String? = null,
    val isErrorBanner: Boolean = false
)

class VRPulseViewModel(application: Application) : AndroidViewModel(application) {
    private val appContext = application.applicationContext
    private val repository = SyncRepository(application)
    private var foregroundSync: Job? = null
    private val settingsStore = SettingsStore(application)
    private val collector = UsageStatsCollector(application)
    private val syncClient = CloudSyncClient()

    private var liveAutoSyncJob: Job? = null
    private var lastObservedDate: String = LocalDate.now().toString()
    private var lastCollectAtMs: Long = 0L
    private var lastAutoSyncAtMs: Long = 0L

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
        updateBackgroundSyncSchedule(configFlow.value)
        startForegroundAutoSyncLoop()
        refreshData(force = true)
    }

    private fun refreshData(force: Boolean = false) {
        val cfg = configFlow.value
        val now = System.currentTimeMillis()
        if (cfg.isAccountLoggedIn && (force || now - lastAutoSyncAtMs >= 45_000L)) {
            maybeAutoSyncInBackground(force)
        } else if (cfg.collectFromMs != Long.MAX_VALUE && collector.hasUsageStatsPermission() &&
            now - lastCollectAtMs >= 5_000L && !_uiState.value.isSyncing) {
            collectUsageNow(silent = true)
        }
    }

    private fun updateBackgroundSyncSchedule(cfg: SyncConfig) {
        AutoSyncScheduler.updateSchedule(
            context = appContext,
            enabled = cfg.isAccountLoggedIn
        )
    }

    private fun startForegroundAutoSyncLoop() {
        liveAutoSyncJob?.cancel()
        liveAutoSyncJob = viewModelScope.launch {
            while (isActive) {
                delay(60_000L)
                if (configFlow.value.isAccountLoggedIn) {
                    maybeAutoSyncInBackground(force = false)
                }
            }
        }
    }

    private fun maybeAutoSyncInBackground(force: Boolean = false) {
        val cfg = configFlow.value
        if (!cfg.isAccountLoggedIn) return
        if (_uiState.value.isSyncing) return
        val now = System.currentTimeMillis()
        if (!force && now - lastAutoSyncAtMs < 45_000L) return
        lastAutoSyncAtMs = now
        syncNow(silent = true)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun observeData() {
        viewModelScope.launch {
            configFlow.map { it.profileId }.distinctUntilChanged().flatMapLatest { profile ->
                val db = VRPulseDatabase.getInstance(appContext, profile)
                val sessions = db.sessionDao()
                val baselines = db.legacyBaselineDao()
                val unsynced = combine(
                    sessions.observeUnsyncedCount(), baselines.observeUnsyncedCount()
                ) { s, b -> s + b }
                val data = combine(
                    sessions.observeAllSessions(), baselines.observeAllBaselines(), unsynced
                ) { s, b, count -> Triple(s, b, count) }
                val profileConfig = combine(
                    configFlow, db.syncDao().observeState(), db.syncDao().observeAliases()
                ) { config, sync, aliases ->
                    val cfg = config.copy(
                        profileId = profile,
                        lastPullRevision = sync?.revision ?: 0,
                        lastSyncAtMs = sync?.lastSyncAtMs ?: 0,
                        customGameAliases = aliases.filterNot { it.deleted }.associate { it.packageName to it.toDomain() }
                    )
                    cfg to aliases.count { !it.synced }
                }
                combine(data, filterFlow, selectedDateFlow, profileConfig) { rows, filter, selDate, account ->
                    val (sessionEntities, baselineEntities, unsyncedCount) = rows
                    val (cfg, dirtyAliases) = account
                    val activeSessions = sessionEntities.map { it.toDomain() }
                    val activeBaselines = baselineEntities.map { it.toDomain() }

                    // Deduplicate / suppress streaming-transport connectors (e.g. PICO 互联) against
                    // the FULL account dataset FIRST before applying platform filters (`PICO`/`Quest`/etc.)
                    // so switching to the `PICO` tab never resurrects superseded streaming-connector time.
                    val effectiveAllSessions = SessionAggregator.effectiveSessionsForTotals(activeSessions)
                    val effectiveAllBaselines = SessionAggregator.effectiveBaselinesForTotals(
                        sessions = effectiveAllSessions,
                        baselines = activeBaselines
                    )
                    val filteredSessions = SessionAggregator.filterSessions(effectiveAllSessions, filter)
                    val filteredBaselines = SessionAggregator.filterBaselines(effectiveAllBaselines, filter)
                    val today = LocalDate.now()
                    val summary = SessionAggregator.computeSummary(
                        sessions = filteredSessions,
                        baselines = filteredBaselines,
                        today = today,
                        windowDays = 182,
                        preprocessed = true
                    )
                    val heatmap = SessionAggregator.computeHeatmapMap(filteredSessions)
                    val daySessions = filteredSessions
                        .filter { it.localDate == selDate }
                        .sortedBy { it.startTimeMs }
                    val dayApps = SessionAggregator.groupDaySessions(
                        sessions = daySessions,
                        customAliases = cfg.customGameAliases
                    )
                    val apps = SessionAggregator.computeAppStats(
                        sessions = filteredSessions,
                        baselines = filteredBaselines,
                        preprocessed = true,
                        customAliases = cfg.customGameAliases
                    )

                    _uiState.value.copy(
                        filterMode = filter,
                        selectedDate = selDate,
                        config = cfg,
                        unsyncedCount = unsyncedCount + dirtyAliases,
                        totalSessionCount = effectiveAllSessions.size,
                        baselines = effectiveAllBaselines,
                        summary = summary,
                        heatmap = heatmap,
                        selectedDaySessions = daySessions,
                        selectedDayApps = dayApps,
                        allApps = apps,
                        selectedAppId = _uiState.value.selectedAppId
                            ?.takeIf { id -> apps.any { it.canonicalId == id } }
                            ?: apps.firstOrNull()?.canonicalId
                    )
                }
            }.flowOn(Dispatchers.Default).collect { next ->
                val active = configFlow.value
                if (next.config.profileId == active.profileId && next.config.syncToken == active.syncToken &&
                    next.config.deviceId == active.deviceId) {
                    _uiState.update { current ->
                        current.copy(
                            config = next.config, filterMode = next.filterMode, selectedDate = next.selectedDate,
                            unsyncedCount = next.unsyncedCount, totalSessionCount = next.totalSessionCount,
                            baselines = next.baselines, summary = next.summary, heatmap = next.heatmap,
                            selectedDaySessions = next.selectedDaySessions, selectedDayApps = next.selectedDayApps,
                            allApps = next.allApps,
                            selectedAppId = current.selectedAppId?.takeIf { id -> next.allApps.any { it.canonicalId == id } }
                                ?: next.selectedAppId
                        )
                    }
                }
            }
        }
    }

    private fun syncTodayDateIfRolledOver() {
        val today = LocalDate.now().toString()
        if (today != lastObservedDate) {
            if (selectedDateFlow.value == lastObservedDate) {
                selectedDateFlow.value = today
            }
            lastObservedDate = today
        }
    }

    fun refreshPermissionState() {
        syncTodayDateIfRolledOver()
        val granted = collector.hasUsageStatsPermission()
        _uiState.update { it.copy(hasUsagePermission = granted) }
        refreshData()
    }

    fun onWindowFocusGained() {
        syncTodayDateIfRolledOver()
        val granted = collector.hasUsageStatsPermission()
        if (granted != _uiState.value.hasUsagePermission) {
            _uiState.update { it.copy(hasUsagePermission = granted) }
        }
        refreshData()
    }

    fun selectTab(tab: NavTab) {
        syncTodayDateIfRolledOver()
        _uiState.update { it.copy(activeTab = tab) }
        if (tab == NavTab.OVERVIEW || tab == NavTab.APPS) refreshData()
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

    fun selectApp(canonicalId: String, switchToAppsTab: Boolean = false) {
        _uiState.update {
            it.copy(
                selectedAppId = canonicalId,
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

    fun updateDeviceProfile(deviceName: String, platform: DevicePlatform) {
        val updated = configFlow.value.copy(
            deviceName = deviceName.trim().ifBlank { configFlow.value.deviceName },
            platform = platform
        )
        settingsStore.saveDevice(updated)
        configFlow.value = updated
        showBanner("设备信息已保存")
    }

    // ------------------------------------------------------------------
    // Account Auth (Direct Password Login & Registration)
    // ------------------------------------------------------------------
    fun loginWithPassword(account: String, password: String) {
        if (_uiState.value.isAuthenticating) return
        if (account.isBlank() || password.isBlank()) {
            showBanner("请输入用户名/邮箱与密码", isError = true)
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isAuthenticating = true) }
            val cfg = configFlow.value
            val result = syncClient.login(
                serverUrl = cfg.serverUrl,
                account = account,
                password = password,
                deviceId = cfg.deviceId,
                deviceName = cfg.deviceName
            )
            _uiState.update { it.copy(isAuthenticating = false) }
            result.onSuccess { auth ->
                completeAccountBinding(auth.token, auth.user)
            }.onFailure { err ->
                showBanner("登录失败：${err.message ?: "账号或密码错误"}", isError = true)
            }
        }
    }

    fun registerAccount(username: String, password: String, email: String, displayName: String) {
        if (_uiState.value.isAuthenticating) return
        if (username.isBlank() || password.length < 6) {
            showBanner("请输入用户名与至少 6 位密码", isError = true)
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isAuthenticating = true) }
            val cfg = configFlow.value
            val result = syncClient.register(
                serverUrl = cfg.serverUrl,
                username = username,
                password = password,
                email = email,
                displayName = displayName,
                deviceId = cfg.deviceId,
                deviceName = cfg.deviceName
            )
            _uiState.update { it.copy(isAuthenticating = false) }
            result.onSuccess { auth ->
                completeAccountBinding(auth.token, auth.user)
            }.onFailure { err ->
                showBanner("注册失败：${err.message ?: "请检查输入内容"}", isError = true)
            }
        }
    }

    private fun changeProfile(config: SyncConfig) {
        foregroundSync?.cancel()
        _uiState.update {
            VRPulseUiState(
                activeTab = it.activeTab,
                hasUsagePermission = it.hasUsagePermission,
                adbCommand = it.adbCommand,
                config = config
            )
        }
        configFlow.value = config
        updateBackgroundSyncSchedule(config)
    }

    private fun completeAccountBinding(token: String, user: AccountProfile) {
        changeProfile(settingsStore.bind(user, token))
        showBanner("已登录 ${user.username}，自动同步已开启")
        syncNow()
    }

    fun logoutAccount() {
        val previous = configFlow.value
        if (!previous.isAccountLoggedIn || _uiState.value.isAuthenticating) return
        foregroundSync?.cancel()
        viewModelScope.launch {
            _uiState.update { it.copy(isAuthenticating = true) }
            try {
                // Save the last events before closing the account's recording interval.
                repository.collect(previous)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // Logging out must also work when UsageStats is unavailable.
            } finally {
                _uiState.update { it.copy(isAuthenticating = false) }
            }
            if (configFlow.value.syncToken != previous.syncToken) return@launch
            changeProfile(settingsStore.logout())
            showBanner("已退出当前账号，游玩数据保留在原账号下")
            syncClient.logout(previous.serverUrl, previous.syncToken)
        }
    }

    fun mergeGames(source: AppStat, target: AppStat) {
        if (source.canonicalId == target.canonicalId) return
        val cfg = configFlow.value
        val changes = source.packages.map { pkg ->
            GameAlias(pkg.trim().lowercase(), target.canonicalId, target.appName)
        }
        viewModelScope.launch {
            repository.updateAliases(cfg, changes)
            _uiState.update { it.copy(selectedAppId = target.canonicalId) }
            showBanner("已将「${source.appName}」合并到「${target.appName}」")
        }
    }

    fun unmergePackage(packageName: String) {
        val cfg = configFlow.value
        val alias = _uiState.value.config.customGameAliases[packageName.trim().lowercase()] ?: return
        viewModelScope.launch {
            repository.updateAliases(cfg, listOf(alias.copy(deleted = true)))
            showBanner("已解除 $packageName 的自定义合并")
        }
    }

    fun addCustomStreamingPackage(pkg: String) {
        val clean = pkg.trim()
        if (clean.isBlank()) return
        val updated = configFlow.value.copy(
            customStreamingPackages = configFlow.value.customStreamingPackages + clean
        )
        settingsStore.saveDevice(updated)
        configFlow.value = updated
        showBanner("已将 $clean 加入串流白名单")
    }

    fun removeCustomStreamingPackage(pkg: String) {
        val updated = configFlow.value.copy(
            customStreamingPackages = configFlow.value.customStreamingPackages - pkg
        )
        settingsStore.saveDevice(updated)
        configFlow.value = updated
    }

    fun collectUsageNow(silent: Boolean = false) = collectUsage(history = false, silent = silent)

    fun scanHeadsetHistoryNow() = collectUsage(history = true, silent = false)

    private fun collectUsage(history: Boolean, silent: Boolean) {
        syncTodayDateIfRolledOver()
        val cfg = configFlow.value
        if (cfg.collectFromMs == Long.MAX_VALUE) {
            if (!silent) showBanner("请登录账号后继续采集头显数据")
            return
        }
        if (!collector.hasUsageStatsPermission()) {
            if (!silent) showBanner("请先授予使用情况访问权限", isError = true)
            return
        }
        if (_uiState.value.isCollecting || _uiState.value.isScanningHistory) return
        lastCollectAtMs = System.currentTimeMillis()
        viewModelScope.launch {
            _uiState.update { it.copy(isCollecting = !history, isScanningHistory = history) }
            try {
                val scan = repository.collect(cfg, history)
                if (cfg.profileId != configFlow.value.profileId || silent) return@launch
                when {
                    history && !scan.scanCompleted -> showBanner("未读取到可用历史记录，已保留原数据")
                    history -> showBanner(
                        "已扫描 ${scan.recentSessions.size} 条近期记录、${scan.dailyFallbackSessions.size} 条日汇总和 ${scan.legacyBaselines.size} 项存量"
                    )
                    else -> showBanner("已刷新，采集到 ${scan.recentSessions.size} 条近期记录")
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                if (!silent) showBanner("采集失败：${error.message}", isError = true)
            } finally {
                if (cfg.profileId == configFlow.value.profileId) {
                    _uiState.update { it.copy(isCollecting = false, isScanningHistory = false) }
                }
            }
        }
    }

    fun addManualBaseline(
        appName: String,
        hoursText: String,
        platform: DevicePlatform,
        isStreaming: Boolean
    ) {
        val cleanName = appName.trim()
        val hours = hoursText.trim().toDoubleOrNull()
        if (cleanName.isBlank() || hours == null || !hours.isFinite() || hours * 3_600_000.0 < 1.0 || hours * 3_600_000.0 >= 253_402_214_400_000.0) {
            showBanner("请输入有效的应用名称与历史小时数（如 120.5）", isError = true)
            return
        }
        val slug = cleanName.lowercase(Locale.US)
            .replace(Regex("[^a-z0-9\\u4e00-\\u9fa5]+"), "_")
            .trim('_')
            .ifBlank { "custom" }
        val pkg = "manual.$slug"
        val baseline = LegacyBaseline(
            baselineId = "manual:${platform.apiValue}:$pkg",
            platform = platform,
            packageName = pkg,
            appName = cleanName,
            category = if (isStreaming) AppCategory.STREAMING else AppCategory.STANDALONE,
            durationMs = (hours * 3_600_000.0).toLong(),
            source = LegacySource.MANUAL,
            note = "用户手动补录历史存量",
            updatedAtMs = System.currentTimeMillis(),
            synced = false
        )
        viewModelScope.launch {
            repository.saveBaseline(configFlow.value, baseline)
            showBanner("已添加历史存量：$cleanName（${String.format(Locale.US, "%.1fh", hours)}）")
        }
    }

    fun deleteBaseline(baselineId: String) {
        viewModelScope.launch {
            repository.deleteBaseline(configFlow.value, baselineId)
            showBanner("已移除该条历史存量记录")
        }
    }

    private suspend fun getExportableData(): Pair<List<PlaySession>, List<LegacyBaseline>> {
        val db = VRPulseDatabase.getInstance(appContext, configFlow.value.profileId)
        return db.withTransaction {
            val sessions = db.sessionDao().getAllSessions().map { it.toDomain() }
            val baselines = db.legacyBaselineDao().allIncludingDeleted()
                .filterNot { it.deleted }
                .map { it.toDomain() }
            sessions to baselines
        }
    }

    fun exportToDownloads(format: ExportFormat) {
        viewModelScope.launch {
            _uiState.update { it.copy(isExporting = true) }
            val (sessions, baselines) = getExportableData()
            if (sessions.isEmpty() && baselines.isEmpty()) {
                _uiState.update { it.copy(isExporting = false) }
                showBanner("暂无可导出的游玩记录", isError = true)
                return@launch
            }
            val result = withContext(Dispatchers.IO) {
                DataExporter.exportToDownloads(appContext, sessions, baselines, format)
            }
            result.onSuccess { outcome ->
                _uiState.update { it.copy(lastExportPath = outcome.displayPath) }
                showBanner(
                    "导出成功（${outcome.sessionCount} 条会话 + ${outcome.baselineCount} 条存量）：${outcome.displayPath}"
                )
            }.onFailure { err ->
                showBanner("导出失败：${err.message ?: "写入文件出错"}", isError = true)
            }
            _uiState.update { it.copy(isExporting = false) }
        }
    }

    fun exportToCustomUri(uri: Uri, format: ExportFormat) {
        viewModelScope.launch {
            _uiState.update { it.copy(isExporting = true) }
            val (sessions, baselines) = getExportableData()
            val result = withContext(Dispatchers.IO) {
                DataExporter.exportToUri(appContext, uri, sessions, baselines, format)
            }
            result.onSuccess { outcome ->
                _uiState.update { it.copy(lastExportPath = outcome.displayPath) }
                showBanner(
                    "已导出 ${outcome.sessionCount} 条会话 + ${outcome.baselineCount} 条存量到 ${outcome.fileName}"
                )
            }.onFailure { err ->
                showBanner("保存失败：${err.message ?: "无法写入所选路径"}", isError = true)
            }
            _uiState.update { it.copy(isExporting = false) }
        }
    }

    fun importBackupUri(uri: Uri) {
        val cfg = configFlow.value
        viewModelScope.launch {
            _uiState.update { it.copy(isExporting = true) }
            try {
                val bundle = withContext(Dispatchers.IO) { DataExporter.importFromUri(appContext, uri).getOrThrow() }
                repository.importBackup(cfg, bundle)
                showBanner("已处理 ${bundle.sessions.size} 条会话，${bundle.baselines.size} 条历史存量")
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                showBanner("导入失败：${error.message}", isError = true)
            } finally {
                _uiState.update { it.copy(isExporting = false) }
            }
        }
    }

    fun selectHeadset(deviceId: String) {
        val config = configFlow.value
        if (_uiState.value.previousHeadsets.isEmpty() || _uiState.value.isAuthenticating) return
        if (deviceId != config.deviceId && deviceId !in _uiState.value.previousHeadsets) return
        viewModelScope.launch {
            try {
                _uiState.update { it.copy(isAuthenticating = true) }
                val selected = repository.selectDevice(config, deviceId)
                if (configFlow.value.syncToken != selected.syncToken) return@launch
                configFlow.value = selected
                _uiState.update { it.copy(previousHeadsets = emptyMap(), isAuthenticating = false) }
                syncNow()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                showBanner("无法绑定设备：${error.message}", true)
            } finally {
                if (configFlow.value.syncToken == config.syncToken) _uiState.update { it.copy(isAuthenticating = false) }
            }
        }
    }

    fun syncNow(silent: Boolean = false) {
        val cfg = configFlow.value
        if (!cfg.isAccountLoggedIn) {
            if (!silent) showBanner("请先登录账号后再同步", isError = true)
            return
        }
        if (foregroundSync?.isActive == true || _uiState.value.isAuthenticating || _uiState.value.previousHeadsets.isNotEmpty()) return
        lastAutoSyncAtMs = System.currentTimeMillis()
        lastCollectAtMs = lastAutoSyncAtMs
        foregroundSync = viewModelScope.launch {
            _uiState.update { it.copy(isSyncing = true) }
            try {
                val r = repository.sync(cfg)
                if (!silent && cfg.profileId == configFlow.value.profileId) {
                    val conflicts = if (r.conflicts > 0) "，${r.conflicts} 项冲突已重新核对云端记录" else ""
                    showBanner("同步完成：会话上传 ${r.pushed}、拉取 ${r.pulled}，存量上传 ${r.pushedBaselines}、拉取 ${r.pulledBaselines}$conflicts")
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (choice: ChooseHeadset) {
                _uiState.update { it.copy(previousHeadsets = choice.devices) }
            } catch (error: Exception) {
                if (!silent || error.message?.contains("升级 VRTime") == true) showBanner("同步失败：${error.message}", isError = true)
            } finally {
                if (cfg.profileId == configFlow.value.profileId) _uiState.update { it.copy(isSyncing = false) }
            }
        }
    }

    fun showBanner(message: String, isError: Boolean = false) {
        _uiState.update { it.copy(statusBanner = message, isErrorBanner = isError) }
    }

    fun dismissBanner() {
        _uiState.update { it.copy(statusBanner = null, isErrorBanner = false) }
    }

    override fun onCleared() {
        super.onCleared()
        liveAutoSyncJob?.cancel()
    }
}
