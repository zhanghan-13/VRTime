package com.vrtime.app.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.vrtime.app.BuildConfig
import com.vrtime.app.data.DataExporter
import com.vrtime.app.data.DemoDataGenerator
import com.vrtime.app.data.ExportFormat
import com.vrtime.app.data.SettingsStore
import com.vrtime.app.data.VRPulseDatabase
import com.vrtime.app.data.toDomain
import com.vrtime.app.data.toEntity
import com.vrtime.app.model.AccountProfile
import com.vrtime.app.model.AppCategory
import com.vrtime.app.model.AppSortMode
import com.vrtime.app.model.AppStat
import com.vrtime.app.model.DevicePlatform
import com.vrtime.app.model.FilterMode
import com.vrtime.app.model.GameAlias
import com.vrtime.app.model.HeatmapDay
import com.vrtime.app.model.LegacyBaseline
import com.vrtime.app.model.LegacySource
import com.vrtime.app.model.OverviewSummary
import com.vrtime.app.model.PairingTicket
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
    val allApps: List<AppStat> = emptyList(),
    val pairingTicket: PairingTicket? = null,
    val isStartingPair: Boolean = false,
    val isAuthenticating: Boolean = false,
    val isSyncing: Boolean = false,
    val isCollecting: Boolean = false,
    val isScanningHistory: Boolean = false,
    val isExporting: Boolean = false,
    val lastExportPath: String? = null,
    val statusBanner: String? = null,
    val isErrorBanner: Boolean = false
)

class VRPulseViewModel(application: Application) : AndroidViewModel(application) {
    private val appContext = application.applicationContext
    private val db = VRPulseDatabase.getInstance(application)
    private val dao = db.sessionDao()
    private val baselineDao = db.legacyBaselineDao()
    private val settingsStore = SettingsStore(application)
    private val collector = UsageStatsCollector(application)
    private val syncClient = CloudSyncClient()

    private var pairingPollJob: Job? = null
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
        viewModelScope.launch {
            if (configFlow.value.demoMode) {
                ensureDemoSeeded()
            } else if (collector.hasUsageStatsPermission()) {
                val hasBaselines = withContext(Dispatchers.IO) {
                    baselineDao.getAllBaselines().any { !it.baselineId.startsWith("demo:") }
                }
                if (!hasBaselines) {
                    scanHeadsetHistoryNow()
                } else {
                    collectUsageNow(silent = true)
                }
                maybeAutoSyncInBackground(force = true)
            } else {
                maybeAutoSyncInBackground(force = true)
            }
        }
    }

    private fun updateBackgroundSyncSchedule(cfg: SyncConfig) {
        AutoSyncScheduler.updateSchedule(
            context = appContext,
            enabled = cfg.autoSyncEnabled && cfg.isAccountLoggedIn && !cfg.demoMode
        )
    }

    private fun startForegroundAutoSyncLoop() {
        liveAutoSyncJob?.cancel()
        liveAutoSyncJob = viewModelScope.launch {
            while (isActive) {
                delay(60_000L)
                val cfg = configFlow.value
                if (!cfg.demoMode && cfg.autoSyncEnabled && cfg.isAccountLoggedIn) {
                    maybeAutoSyncInBackground(force = false)
                }
            }
        }
    }

    private fun rememberDiscoveredLanUrl(lanUrl: String) {
        val clean = lanUrl.trim().trimEnd('/')
        if (clean.isBlank() || clean == configFlow.value.discoveredLanUrl) return
        val next = configFlow.value.copy(discoveredLanUrl = clean)
        settingsStore.save(next)
        configFlow.value = next
    }

    private fun maybeAutoSyncInBackground(force: Boolean = false) {
        val cfg = configFlow.value
        if (!cfg.autoSyncEnabled || !cfg.isAccountLoggedIn || cfg.demoMode) return
        if (_uiState.value.isSyncing) return
        val now = System.currentTimeMillis()
        if (!force && now - lastAutoSyncAtMs < 45_000L) return
        lastAutoSyncAtMs = now
        syncNow(silent = true)
    }

    fun toggleAutoSync(enabled: Boolean) {
        val updated = configFlow.value.copy(autoSyncEnabled = enabled)
        settingsStore.save(updated)
        configFlow.value = updated
        updateBackgroundSyncSchedule(updated)
        showBanner(
            if (enabled) "已开启无感自动同步（切回头显、串流中和后台每 15 分钟自动收发）"
            else "已暂停自动同步（仍可随时手动点击同步）"
        )
        if (enabled) {
            maybeAutoSyncInBackground(force = true)
        }
    }

    private fun observeData() {
        val unsyncedTotalFlow = combine(
            dao.observeUnsyncedCount(),
            baselineDao.observeUnsyncedCount()
        ) { sCount, bCount -> sCount + bCount }

        val dataFlow = combine(
            dao.observeAllSessions(),
            baselineDao.observeAllBaselines(),
            unsyncedTotalFlow
        ) { sessions, baselines, unsynced -> Triple(sessions, baselines, unsynced) }

        viewModelScope.launch {
            combine(
                dataFlow,
                filterFlow,
                selectedDateFlow,
                configFlow
            ) { (sessionEntities, baselineEntities, unsyncedCount), filter, selDate, cfg ->
                val rawSessions = sessionEntities.map { it.toDomain() }
                val rawBaselines = baselineEntities.map { it.toDomain() }

                val activeSessions = if (cfg.demoMode) {
                    rawSessions
                } else {
                    rawSessions.filterNot { it.sessionId.startsWith("demo:") }
                }
                val activeBaselines = if (cfg.demoMode) {
                    rawBaselines
                } else {
                    rawBaselines.filterNot { it.baselineId.startsWith("demo:") }
                }

                val filteredSessions = SessionAggregator.filterSessions(activeSessions, filter)
                val filteredBaselines = SessionAggregator.filterBaselines(activeBaselines, filter)
                val today = LocalDate.now()
                val summary = SessionAggregator.computeSummary(
                    sessions = filteredSessions,
                    baselines = filteredBaselines,
                    today = today,
                    windowDays = 182
                )
                val heatmap = SessionAggregator.computeHeatmapMap(filteredSessions)
                val daySessions = SessionAggregator.effectiveSessionsForTotals(
                    filteredSessions.filter { it.localDate == selDate }
                ).sortedBy { it.startTimeMs }
                val apps = SessionAggregator.computeAppStats(
                    sessions = SessionAggregator.effectiveSessionsForTotals(filteredSessions),
                    baselines = filteredBaselines,
                    customAliases = cfg.customGameAliases
                )

                _uiState.value.copy(
                    filterMode = filter,
                    selectedDate = selDate,
                    config = cfg,
                    unsyncedCount = unsyncedCount,
                    totalSessionCount = activeSessions.size,
                    baselines = activeBaselines,
                    summary = summary,
                    heatmap = heatmap,
                    selectedDaySessions = daySessions,
                    allApps = apps,
                    selectedAppId = _uiState.value.selectedAppId
                        ?.takeIf { id -> apps.any { it.canonicalId == id } }
                        ?: apps.firstOrNull()?.canonicalId
                )
            }.collect { next ->
                _uiState.value = next
            }
        }
    }

    private suspend fun ensureDemoSeeded() = withContext(Dispatchers.IO) {
        val existingSessions = dao.getAllSessions()
        if (existingSessions.none { it.sessionId.startsWith("demo:") }) {
            val demo = DemoDataGenerator.generate().map { it.toEntity(syncedOverride = true) }
            dao.upsertAll(demo)
        }
        val existingBaselines = baselineDao.getAllBaselines()
        if (existingBaselines.none { it.baselineId.startsWith("demo:") }) {
            val demoBaselines = DemoDataGenerator.generateBaselines().map { it.toEntity(syncedOverride = true) }
            baselineDao.upsertAll(demoBaselines)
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
        if (granted) {
            if (!configFlow.value.demoMode) {
                viewModelScope.launch {
                    val hasBaselines = withContext(Dispatchers.IO) {
                        baselineDao.getAllBaselines().any { !it.baselineId.startsWith("demo:") }
                    }
                    if (!hasBaselines) {
                        scanHeadsetHistoryNow()
                    } else {
                        collectUsageNow(silent = true)
                    }
                    maybeAutoSyncInBackground(force = false)
                }
            } else {
                collectUsageNow(silent = true)
            }
        } else {
            maybeAutoSyncInBackground(force = false)
        }
    }

    fun onWindowFocusGained() {
        syncTodayDateIfRolledOver()
        val granted = collector.hasUsageStatsPermission()
        if (granted != _uiState.value.hasUsagePermission) {
            _uiState.update { it.copy(hasUsagePermission = granted) }
        }
        val now = System.currentTimeMillis()
        if (granted && !configFlow.value.demoMode && !_uiState.value.isCollecting && now - lastCollectAtMs >= 5_000L) {
            collectUsageNow(silent = true)
        }
        maybeAutoSyncInBackground(force = false)
    }

    fun selectTab(tab: NavTab) {
        syncTodayDateIfRolledOver()
        _uiState.update { it.copy(activeTab = tab) }
        val now = System.currentTimeMillis()
        if ((tab == NavTab.OVERVIEW || tab == NavTab.APPS) &&
            collector.hasUsageStatsPermission() &&
            !configFlow.value.demoMode &&
            !_uiState.value.isCollecting &&
            now - lastCollectAtMs >= 15_000L
        ) {
            collectUsageNow(silent = true)
        }
        if (tab == NavTab.OVERVIEW || tab == NavTab.APPS) {
            maybeAutoSyncInBackground(force = false)
        }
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

    fun toggleDemoMode(enabled: Boolean) {
        val updated = configFlow.value.copy(demoMode = enabled)
        settingsStore.save(updated)
        configFlow.value = updated
        viewModelScope.launch {
            if (enabled) {
                ensureDemoSeeded()
                showBanner("已开启演示模式（含跨三端 VRChat、Quest 3 + PICO 4 Ultra 示例数据）")
            } else {
                withContext(Dispatchers.IO) {
                    dao.clearDemoSessions()
                    baselineDao.clearDemoBaselines()
                }
                if (collector.hasUsageStatsPermission()) {
                    collectUsageNow(silent = false)
                } else {
                    showBanner("已关闭演示模式，请授予使用情况访问权限开始真实采集")
                }
            }
        }
    }

    fun updateDeviceProfile(deviceName: String, platform: DevicePlatform) {
        val updated = configFlow.value.copy(
            deviceName = deviceName.trim().ifBlank { configFlow.value.deviceName },
            platform = platform
        )
        settingsStore.save(updated)
        configFlow.value = updated
        showBanner("设备信息已保存")
    }

    // ------------------------------------------------------------------
    // Account Auth & 6-Digit VR Headset Pairing (Scheme A)
    // ------------------------------------------------------------------
    fun startHeadsetPairing() {
        pairingPollJob?.cancel()
        viewModelScope.launch {
            _uiState.update { it.copy(isStartingPair = true, pairingTicket = null) }
            val cfg = configFlow.value
            val result = syncClient.startPairing(
                serverUrl = cfg.serverUrl,
                deviceId = cfg.deviceId,
                deviceName = cfg.deviceName,
                platform = cfg.platform,
                cachedLanUrl = cfg.discoveredLanUrl,
                onLanServerDiscovered = ::rememberDiscoveredLanUrl
            )
            _uiState.update { it.copy(isStartingPair = false) }
            result.onSuccess { ticket ->
                _uiState.update { it.copy(pairingTicket = ticket) }
                showBanner("已生成 6 位配对码 ${ticket.formattedCode}，请在电脑/手机网页端确认绑定")
                startPairingPolling(ticket)
            }.onFailure { err ->
                showBanner("获取配对码失败：${err.message ?: "请检查网络连接"}", isError = true)
            }
        }
    }

    fun cancelHeadsetPairing() {
        pairingPollJob?.cancel()
        pairingPollJob = null
        _uiState.update { it.copy(pairingTicket = null) }
    }

    private fun startPairingPolling(ticket: PairingTicket) {
        pairingPollJob?.cancel()
        pairingPollJob = viewModelScope.launch {
            val serverUrl = configFlow.value.serverUrl
            while (isActive) {
                delay(2_500L)
                if (System.currentTimeMillis() > ticket.expiresAtMs) {
                    _uiState.update { it.copy(pairingTicket = null) }
                    showBanner("配对码已过期，请重新获取", isError = true)
                    break
                }
                val cfg = configFlow.value
                val poll = syncClient.pollPairing(
                    serverUrl = cfg.serverUrl,
                    pollSecret = ticket.pollSecret,
                    cachedLanUrl = cfg.discoveredLanUrl,
                    onLanServerDiscovered = ::rememberDiscoveredLanUrl
                ).getOrNull() ?: continue
                when (poll.status) {
                    "approved" -> {
                        val token = poll.token
                        val user = poll.user
                        if (!token.isNullOrBlank() && user != null) {
                            completeAccountBinding(token, user)
                        }
                        break
                    }
                    "expired", "consumed" -> {
                        _uiState.update { it.copy(pairingTicket = null) }
                        showBanner("配对码已失效，请重新获取", isError = true)
                        break
                    }
                }
            }
        }
    }

    fun loginWithPassword(account: String, password: String) {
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
                deviceName = cfg.deviceName,
                cachedLanUrl = cfg.discoveredLanUrl,
                onLanServerDiscovered = ::rememberDiscoveredLanUrl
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
                deviceName = cfg.deviceName,
                cachedLanUrl = cfg.discoveredLanUrl,
                onLanServerDiscovered = ::rememberDiscoveredLanUrl
            )
            _uiState.update { it.copy(isAuthenticating = false) }
            result.onSuccess { auth ->
                completeAccountBinding(auth.token, auth.user)
            }.onFailure { err ->
                showBanner("注册失败：${err.message ?: "请检查输入内容"}", isError = true)
            }
        }
    }

    private suspend fun completeAccountBinding(token: String, user: AccountProfile) {
        pairingPollJob?.cancel()
        pairingPollJob = null
        withContext(Dispatchers.IO) {
            dao.markAllRealUnsynced()
            baselineDao.markAllRealUnsynced()
        }
        val nextCfg = configFlow.value.copy(
            syncToken = token,
            accountUserId = user.userId,
            accountUsername = user.username,
            accountDisplayName = user.displayName.ifBlank { user.username },
            lastPullCursorMs = 0L
        )
        settingsStore.save(nextCfg)
        configFlow.value = nextCfg
        updateBackgroundSyncSchedule(nextCfg)
        _uiState.update { it.copy(pairingTicket = null) }
        showBanner("已绑定账号：${nextCfg.accountDisplayName} (@${nextCfg.accountUsername})，已开启无感自动同步")
        syncNow(silent = false)
    }

    fun logoutAccount() {
        pairingPollJob?.cancel()
        pairingPollJob = null
        val oldToken = configFlow.value.syncToken
        val serverUrl = configFlow.value.serverUrl
        val cachedLan = configFlow.value.discoveredLanUrl
        viewModelScope.launch {
            if (oldToken.startsWith("vrt_")) {
                syncClient.logout(serverUrl, oldToken, cachedLan)
            }
            val fallbackToken = if (configFlow.value.demoMode || BuildConfig.DEBUG) "vrtime-demo-key" else ""
            val cleared = configFlow.value.copy(
                syncToken = fallbackToken,
                accountUserId = "",
                accountUsername = "",
                accountDisplayName = "",
                lastPullCursorMs = 0L
            )
            settingsStore.save(cleared)
            configFlow.value = cleared
            updateBackgroundSyncSchedule(cleared)
            _uiState.update { it.copy(pairingTicket = null) }
            showBanner("已退出当前账号")
        }
    }

    // ------------------------------------------------------------------
    // Cross-Platform Custom Game Merge
    // ------------------------------------------------------------------
    fun mergeGames(source: AppStat, target: AppStat) {
        if (source.canonicalId == target.canonicalId) return
        val nextAliases = configFlow.value.customGameAliases.toMutableMap()
        for (pkg in source.packages) {
            val key = pkg.trim().lowercase()
            if (key.isNotEmpty()) {
                nextAliases[key] = GameAlias(key, target.canonicalId, target.appName)
            }
        }
        val updated = configFlow.value.copy(customGameAliases = nextAliases)
        settingsStore.save(updated)
        configFlow.value = updated
        _uiState.update { it.copy(selectedAppId = target.canonicalId) }
        showBanner("已将「${source.appName}」合并到「${target.appName}」（下次同步将自动同步到云端）")
    }

    fun unmergePackage(packageName: String) {
        val key = packageName.trim().lowercase()
        if (!configFlow.value.customGameAliases.containsKey(key)) return
        val nextAliases = configFlow.value.customGameAliases - key
        val updated = configFlow.value.copy(customGameAliases = nextAliases)
        settingsStore.save(updated)
        configFlow.value = updated
        showBanner("已解除 $packageName 的自定义合并")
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
        syncTodayDateIfRolledOver()
        if (!collector.hasUsageStatsPermission()) {
            if (!silent) showBanner("尚未获得使用情况访问权限，请先授权或通过 ADB 授予", isError = true)
            return
        }
        lastCollectAtMs = System.currentTimeMillis()
        viewModelScope.launch {
            _uiState.update { it.copy(isCollecting = true) }
            val sessions = withContext(Dispatchers.IO) {
                val existing = dao.getAllSessions().map { it.toDomain() }
                val collected = collector.collectRecentSessions(configFlow.value, lookbackDays = 10)
                val (toUpsert, toDelete) = SessionAggregator.reconcileWithExisting(existing, collected)
                if (toDelete.isNotEmpty()) {
                    dao.deleteByIds(toDelete)
                }
                if (toUpsert.isNotEmpty()) {
                    dao.upsertAll(toUpsert.map { it.toEntity(syncedOverride = false) })
                }
                collected
            }
            lastCollectAtMs = System.currentTimeMillis()
            _uiState.update { it.copy(isCollecting = false) }
            if (!silent) {
                showBanner("已刷新，采集到 ${sessions.size} 条近 10 天精确游玩会话")
            }
        }
    }

    fun scanHeadsetHistoryNow() {
        syncTodayDateIfRolledOver()
        if (!collector.hasUsageStatsPermission()) {
            showBanner("尚未获得使用情况访问权限，请先授权后再扫描头显存量", isError = true)
            return
        }
        lastCollectAtMs = System.currentTimeMillis()
        viewModelScope.launch {
            _uiState.update { it.copy(isScanningHistory = true) }
            val scan = withContext(Dispatchers.IO) {
                val existing = dao.getAllSessions().map { it.toDomain() }
                val res = collector.scanHeadsetHistory(configFlow.value, existing)
                val incoming = res.recentSessions + res.dailyFallbackSessions
                val (toUpsert, toDelete) = SessionAggregator.reconcileWithExisting(existing, incoming)
                if (toDelete.isNotEmpty()) {
                    dao.deleteByIds(toDelete)
                }
                if (toUpsert.isNotEmpty()) {
                    dao.upsertAll(toUpsert.map { it.toEntity(syncedOverride = false) })
                }
                if (res.legacyBaselines.isNotEmpty()) {
                    baselineDao.upsertAll(res.legacyBaselines.map { it.toEntity(syncedOverride = false) })
                }
                res
            }
            _uiState.update { it.copy(isScanningHistory = false) }
            val totalBaselineHrs = scan.legacyBaselines.sumOf { it.durationMs } / 3_600_000.0
            showBanner(
                String.format(
                    Locale.US,
                    "存量扫描完成：近期精确 %d 条，历史日汇总 %d 条，近 2 年存量基线 %d 项 (%.1fh)",
                    scan.recentSessions.size,
                    scan.dailyFallbackSessions.size,
                    scan.legacyBaselines.size,
                    totalBaselineHrs
                )
            )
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
        if (cleanName.isBlank() || hours == null || hours <= 0.0) {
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
            withContext(Dispatchers.IO) {
                baselineDao.upsertAll(listOf(baseline.toEntity(syncedOverride = false)))
            }
            showBanner("已添加历史存量：$cleanName（${String.format(Locale.US, "%.1fh", hours)}）")
        }
    }

    fun deleteBaseline(baselineId: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                baselineDao.deleteById(baselineId)
            }
            showBanner("已移除该条历史存量记录")
        }
    }

    private suspend fun getExportableData(): Pair<List<PlaySession>, List<LegacyBaseline>> =
        withContext(Dispatchers.IO) {
            val allSessions = dao.getAllSessions().map { it.toDomain() }
            val allBaselines = baselineDao.getAllBaselines().map { it.toDomain() }
            if (configFlow.value.demoMode) {
                allSessions to allBaselines
            } else {
                allSessions.filterNot { it.sessionId.startsWith("demo:") } to
                    allBaselines.filterNot { it.baselineId.startsWith("demo:") }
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
        viewModelScope.launch {
            _uiState.update { it.copy(isExporting = true) }
            val result = withContext(Dispatchers.IO) {
                DataExporter.importFromUri(appContext, uri)
            }
            result.onSuccess { bundle ->
                withContext(Dispatchers.IO) {
                    if (bundle.sessions.isNotEmpty()) {
                        dao.upsertAll(bundle.sessions.map { it.toEntity(syncedOverride = false) })
                    }
                    if (bundle.baselines.isNotEmpty()) {
                        baselineDao.upsertAll(bundle.baselines.map { it.toEntity(syncedOverride = false) })
                    }
                }
                showBanner(
                    "导入成功：${bundle.sessions.size} 条精确会话，${bundle.baselines.size} 条历史存量"
                )
            }.onFailure { err ->
                showBanner("导入失败：${err.message ?: "JSON 格式不受支持"}", isError = true)
            }
            _uiState.update { it.copy(isExporting = false) }
        }
    }

    fun syncNow(silent: Boolean = false) {
        val currentCfg = configFlow.value
        if (currentCfg.syncToken.isBlank()) {
            if (!silent) {
                selectTab(NavTab.SYNC)
                showBanner("请先绑定账号（推荐使用 6 位配对码免打字绑定）后再同步", isError = true)
            }
            return
        }
        if (_uiState.value.isSyncing) return
        lastAutoSyncAtMs = System.currentTimeMillis()
        viewModelScope.launch {
            _uiState.update { it.copy(isSyncing = true) }
            if (collector.hasUsageStatsPermission()) {
                syncTodayDateIfRolledOver()
                withContext(Dispatchers.IO) {
                    val existing = dao.getAllSessions().map { it.toDomain() }
                    val fresh = collector.collectRecentSessions(configFlow.value, lookbackDays = 10)
                    val (toUpsert, toDelete) = SessionAggregator.reconcileWithExisting(existing, fresh)
                    if (toDelete.isNotEmpty()) {
                        dao.deleteByIds(toDelete)
                    }
                    if (toUpsert.isNotEmpty()) {
                        dao.upsertAll(toUpsert.map { it.toEntity(syncedOverride = false) })
                    }
                }
                lastCollectAtMs = System.currentTimeMillis()
            }

            val cfg = configFlow.value
            val unsyncedSessions = withContext(Dispatchers.IO) {
                dao.getUnsyncedSessions().map { it.toDomain() }
            }
            val unsyncedBaselines = withContext(Dispatchers.IO) {
                baselineDao.getUnsyncedBaselines().map { it.toDomain() }
            }

            var discoveredLan = cfg.discoveredLanUrl
            val result = syncClient.syncBidirectional(
                config = cfg,
                unsyncedSessions = unsyncedSessions,
                unsyncedBaselines = unsyncedBaselines,
                onLanServerDiscovered = { lanUrl ->
                    discoveredLan = lanUrl
                }
            )
            result.onSuccess { bundle ->
                withContext(Dispatchers.IO) {
                    val pushedSessionIds = unsyncedSessions
                        .filterNot { it.sessionId.startsWith("demo:") }
                        .map { it.sessionId }
                    if (pushedSessionIds.isNotEmpty()) {
                        dao.markSynced(pushedSessionIds)
                    }
                    val pushedBaselineIds = unsyncedBaselines
                        .filterNot { it.baselineId.startsWith("demo:") }
                        .map { it.baselineId }
                    if (pushedBaselineIds.isNotEmpty()) {
                        baselineDao.markSynced(pushedBaselineIds)
                    }
                    if (bundle.pulledSessions.isNotEmpty()) {
                        if (bundle.pulledSessions.any { it.sessionId.startsWith("demo:") }) {
                            dao.clearDemoSessions()
                        }
                        dao.upsertAll(bundle.pulledSessions.map { it.toEntity(syncedOverride = true) })
                    }
                    if (bundle.pulledBaselines.isNotEmpty()) {
                        if (bundle.pulledBaselines.any { it.baselineId.startsWith("demo:") }) {
                            baselineDao.clearDemoBaselines()
                        }
                        baselineDao.upsertAll(bundle.pulledBaselines.map { it.toEntity(syncedOverride = true) })
                    }
                }
                val mergedAliases = cfg.customGameAliases.toMutableMap()
                for (a in bundle.pulledAliases) {
                    mergedAliases[a.packageName.lowercase()] = a
                }
                val nextCfg = cfg.copy(
                    discoveredLanUrl = discoveredLan,
                    lastSyncAtMs = System.currentTimeMillis(),
                    lastPullCursorMs = bundle.result.serverTimeMs,
                    customGameAliases = mergedAliases
                )
                settingsStore.save(nextCfg)
                configFlow.value = nextCfg
                val r = bundle.result
                if (!silent) {
                    showBanner(
                        "云端同步完成：会话 上传${r.pushed}/拉取${r.pulled}，历史存量 上传${r.pushedBaselines}/拉取${r.pulledBaselines}"
                    )
                }
            }.onFailure { err ->
                if (!silent) {
                    showBanner("同步失败：${err.message ?: "请检查网络或重新绑定账号"}", isError = true)
                }
            }
            _uiState.update { it.copy(isSyncing = false) }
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
        pairingPollJob?.cancel()
        liveAutoSyncJob?.cancel()
    }
}
