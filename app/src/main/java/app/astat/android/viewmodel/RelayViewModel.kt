package app.astat.android.viewmodel

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.github.kr328.clash.core.CitrusEngine
import app.astat.android.BuildConfig
import app.astat.android.AstatApp
import app.astat.android.core.CitrusConfigBuilder
import app.astat.android.core.DevicePerfDetector
import app.astat.android.core.ExitIpChecker
import app.astat.android.core.HealthHelper
import app.astat.android.core.HealthProbePool
import app.astat.android.core.KillSwitchStatusHelper
import app.astat.android.core.LanProxyHelper
import app.astat.android.core.PulseEngine
import app.astat.android.core.PulseStage
import app.astat.android.core.PulseState
import app.astat.android.core.SubscriptionParser
import app.astat.android.data.AppSettings
import app.astat.android.data.AutoGoal
import app.astat.android.data.BackdropPreset
import app.astat.android.data.BackupCrypto
import app.astat.android.data.ConnectionItem
import app.astat.android.data.ConnectionState
import app.astat.android.data.ExitIpInfo
import app.astat.android.data.GeoDatabaseStatus
import app.astat.android.data.GraphicsQuality
import app.astat.android.data.InstalledAppInfo
import app.astat.android.data.KillSwitchStatus
import app.astat.android.data.LeakAuditResult
import app.astat.android.data.MinigameRecords
import app.astat.android.data.NodeHealth
import app.astat.android.data.PerfProfile
import app.astat.android.data.BackdropShape
import app.astat.android.data.ServerHealthFilter
import app.astat.android.data.ServerSortMode
import app.astat.android.data.RelayRepository
import app.astat.android.data.RoutingMode
import app.astat.android.data.ServerNode
import app.astat.android.data.SplitTunnelMode
import app.astat.android.data.StoredRelayState
import app.astat.android.data.Subscription
import app.astat.android.data.TunStackMode
import app.astat.android.vpn.GeoDatabaseManager
import app.astat.android.vpn.RelayRuntimeState
import app.astat.android.vpn.RelayVpnService
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class RelayViewModel(application: Application) : AndroidViewModel(application) {
    private val repo = RelayRepository(application)
    private val persistMutex = Mutex()
    private var debouncedSaveJob: Job? = null

    private val _storedState = MutableStateFlow(StoredRelayState())
    val storedState: StateFlow<StoredRelayState> = _storedState.asStateFlow()

    private val _stateLoaded = MutableStateFlow(false)
    val stateLoaded: StateFlow<Boolean> = _stateLoaded.asStateFlow()

    private val _bootStage = MutableStateFlow("Загрузка профилей…")
    val bootStage: StateFlow<String> = _bootStage.asStateFlow()

    val runtimeState: StateFlow<RelayRuntimeState> = RelayVpnService.runtimeState
    val connectionState: StateFlow<ConnectionState> = RelayVpnService.runtimeState
        .map { it.connectionState }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, RelayVpnService.runtimeState.value.connectionState)
    val activeNodeId: StateFlow<String?> = RelayVpnService.runtimeState
        .map { it.activeNodeId }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, RelayVpnService.runtimeState.value.activeNodeId)
    val logs = RelayVpnService.logs

    private val _nodeIdToProxyName = MutableStateFlow<Map<String, String>>(emptyMap())
    val nodeIdToProxyName: StateFlow<Map<String, String>> = _nodeIdToProxyName.asStateFlow()

    private val _settingsChangedWhileConnected = MutableStateFlow(false)
    val settingsChangedWhileConnected: StateFlow<Boolean> = _settingsChangedWhileConnected.asStateFlow()

    private val _updatingSubs = MutableStateFlow(false)
    val updatingSubs: StateFlow<Boolean> = _updatingSubs.asStateFlow()

    private val _testingDelays = MutableStateFlow(false)
    val testingDelays: StateFlow<Boolean> = _testingDelays.asStateFlow()

    private val _nodeHealthMap = MutableStateFlow<Map<String, NodeHealth>>(emptyMap())
    val nodeHealthMap: StateFlow<Map<String, NodeHealth>> = _nodeHealthMap.asStateFlow()

    private val _pinnedNodeOrder = MutableStateFlow<List<String>?>(null)
    val pinnedNodeOrder: StateFlow<List<String>?> = _pinnedNodeOrder.asStateFlow()

    private val _exitIp = MutableStateFlow<ExitIpInfo?>(null)
    val exitIp: StateFlow<ExitIpInfo?> = _exitIp.asStateFlow()

    private val _exitIpLoading = MutableStateFlow(false)
    val exitIpLoading: StateFlow<Boolean> = _exitIpLoading.asStateFlow()

    private val _exitIpError = MutableStateFlow<String?>(null)
    val exitIpError: StateFlow<String?> = _exitIpError.asStateFlow()

    private val _transferCheckStatus = MutableStateFlow<String?>(null)
    val transferCheckStatus: StateFlow<String?> = _transferCheckStatus.asStateFlow()

    private val _transferCheckRunning = MutableStateFlow(false)
    val transferCheckRunning: StateFlow<Boolean> = _transferCheckRunning.asStateFlow()

    private val _isNetworkUnmetered = MutableStateFlow(false)
    val isNetworkUnmetered: StateFlow<Boolean> = _isNetworkUnmetered.asStateFlow()

    private val _systemKillSwitchHints = MutableStateFlow(false to false)
    val killSwitchStatus: StateFlow<KillSwitchStatus> = combine(
        runtimeState,
        _storedState.map { it.settings.killSwitchEnabled }.distinctUntilChanged(),
        _systemKillSwitchHints,
    ) { rt, guardEnabled, hints ->
        val alwaysOn = rt.alwaysOnVpn || hints.first
        val lockdown = rt.lockdownEnabled || hints.second
        KillSwitchStatusHelper.evaluate(
            alwaysOnVpn = alwaysOn,
            lockdownEnabled = lockdown,
            inAppGuardEnabled = guardEnabled || rt.killSwitchGuardActive,
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        KillSwitchStatusHelper.evaluate(false, false, false),
    )

    private val _updatingGeo = MutableStateFlow(false)
    val updatingGeo: StateFlow<Boolean> = _updatingGeo.asStateFlow()

    private val _geoStatus = MutableStateFlow(GeoDatabaseStatus())
    val geoStatus: StateFlow<GeoDatabaseStatus> = _geoStatus.asStateFlow()

    private val _installedApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    val installedApps: StateFlow<List<InstalledAppInfo>> = _installedApps.asStateFlow()

    private val _bannerMessage = MutableStateFlow<String?>(null)
    val bannerMessage: StateFlow<String?> = _bannerMessage.asStateFlow()

    private val _pendingVpnPermission = MutableStateFlow<Intent?>(null)
    val pendingVpnPermission: StateFlow<Intent?> = _pendingVpnPermission.asStateFlow()

    private val _pulseState = MutableStateFlow(PulseState())
    val pulseState: StateFlow<PulseState> = _pulseState.asStateFlow()

    private val _detectedPerfTier = MutableStateFlow(GraphicsQuality.BALANCED)
    val effectiveGraphicsQuality: StateFlow<GraphicsQuality> = combine(
        _storedState.map { it.settings.graphicsQuality }.distinctUntilChanged(),
        _detectedPerfTier,
    ) { requested, detected ->
        if (requested == GraphicsQuality.AUTO) detected else requested
    }.stateIn(viewModelScope, SharingStarted.Eagerly, GraphicsQuality.BALANCED)

    private val _connections = MutableStateFlow<List<ConnectionItem>>(emptyList())
    val connections: StateFlow<List<ConnectionItem>> = _connections.asStateFlow()

    private val _leakAudit = MutableStateFlow<LeakAuditResult?>(null)
    val leakAudit: StateFlow<LeakAuditResult?> = _leakAudit.asStateFlow()

    private val _leakAuditRunning = MutableStateFlow(false)
    val leakAuditRunning: StateFlow<Boolean> = _leakAuditRunning.asStateFlow()

    private val backupJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private var pingJob: Job? = null
    private var refreshAllJob: Job? = null
    private var autoUpdateLoopJob: Job? = null
    private var geoJob: Job? = null
    private var pulseJob: Job? = null
    private var leakAuditJob: Job? = null
    private val activeSubsCount = AtomicInteger(0)
    private val activeSubJobs = ConcurrentHashMap<String, Job>()
    private val activeSubCalls = ConcurrentHashMap<String, AtomicReference<Call?>>()
    private val connectSwitchMutex = Mutex()
    private val connectSwitchGen = AtomicLong(0L)
    private var powerSaveReceiver: BroadcastReceiver? = null
    private var animScaleObserver: ContentObserver? = null

    @Volatile
    private var cachedCoreVersion: String = "Citrus"
    val coreVersion: String
        get() = cachedCoreVersion

    init {
        viewModelScope.launch(Dispatchers.IO) {
            _bootStage.value = "Загрузка профилей…"
            _detectedPerfTier.value = DevicePerfDetector.detect(getApplication())
            val loaded = repo.loadState()
            _storedState.value = loaded
            _nodeHealthMap.value = loaded.nodes.associate { it.id to HealthHelper.initialHealthFromDelay(it.delayMs) }
            refreshSystemStatusHints()
            val persistedProxyMap = repo.readActiveProxyNodeMap()
            if (persistedProxyMap.isNotEmpty()) {
                RelayVpnService.updateProxyNodeMap(persistedProxyMap)
                _nodeIdToProxyName.value = persistedProxyMap.entries.associate { (name, id) -> id to name }
            }
            _bootStage.value = "Подготовка ядра…"
            _stateLoaded.value = true
            GeoDatabaseManager.ensureBundledGeoDatabases(getApplication())
            _geoStatus.value = GeoDatabaseManager.getStatus(getApplication())
            AstatApp.coreReady.await()
            cachedCoreVersion = runCatching { CitrusEngine.coreVersion() }
                .getOrNull()?.takeIf { it.isNotBlank() } ?: "Citrus"
            _bootStage.value = "Готово"
            if (loaded.settings.autoUpdateSubscriptions) {
                checkAutoUpdateSubscriptions()
            }
            loadInstalledApps()
        }

        viewModelScope.launch {
            connectionState.collect { cs ->
                if (cs == ConnectionState.Disconnected) {
                    _settingsChangedWhileConnected.value = false
                    _connections.value = emptyList()
                    _exitIp.value = null
                    _exitIpError.value = null
                    _transferCheckStatus.value = null
                } else if (cs == ConnectionState.Connected) {
                    refreshConnections()
                    refreshSystemStatusHints()
                }
            }
        }

        viewModelScope.launch {
            activeNodeId.collect { liveId ->
                if (liveId != null && runtimeState.value.connectionState == ConnectionState.Connected) {
                    val cur = _storedState.value
                    if (cur.settings.selectedServerId != liveId && cur.nodes.any { it.id == liveId }) {
                        updateState(debounced = true) { st ->
                            st.copy(settings = st.settings.copy(selectedServerId = liveId))
                        }
                    }
                }
            }
        }
    }

    override fun onCleared() {
        autoUpdateLoopJob?.cancel()
        autoUpdateLoopJob = null
        refreshAllJob?.cancel()
        refreshAllJob = null
        activeSubJobs.values.forEach { it.cancel() }
        activeSubJobs.clear()
        activeSubCalls.values.forEach { it.getAndSet(null)?.cancel() }
        activeSubCalls.clear()
        val app = getApplication<Application>()
        powerSaveReceiver?.let { runCatching { app.unregisterReceiver(it) } }
        powerSaveReceiver = null
        animScaleObserver?.let { runCatching { app.contentResolver.unregisterContentObserver(it) } }
        animScaleObserver = null
        super.onCleared()
    }

    fun clearBanner() {
        _bannerMessage.value = null
    }

    fun loadInstalledApps() {
        viewModelScope.launch(Dispatchers.IO) {
            val ctx = getApplication<Application>()
            val pm = ctx.packageManager
            val packages = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledPackages(0)
            }
            val apps = packages.mapNotNull { pkg ->
                val ai = pkg.applicationInfo ?: return@mapNotNull null
                if (pkg.packageName == ctx.packageName) return@mapNotNull null
                val label = runCatching { pm.getApplicationLabel(ai).toString() }.getOrDefault(pkg.packageName)
                val isSys = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                InstalledAppInfo(
                    packageName = pkg.packageName,
                    label = label,
                    uid = ai.uid,
                    isSystem = isSys,
                )
            }.sortedWith(compareBy<InstalledAppInfo> { it.isSystem }.thenBy { it.label.lowercase() })
            _installedApps.value = apps
        }
    }

    private fun persistStateSafely(state: StoredRelayState) {
        val ok = runCatching { repo.saveState(state) }.getOrElse { err ->
            RelayVpnService.appendLog(
                "ERROR",
                "Ошибка сохранения состояния: ${err.message ?: err.javaClass.simpleName}",
            )
            false
        }
        if (!ok) {
            _bannerMessage.value = "Не удалось зашифровать и сохранить состояние (Keystore недоступен)"
        }
    }

    private fun schedulePersist(debounced: Boolean) {
        if (debounced) {
            debouncedSaveJob?.cancel()
            debouncedSaveJob = viewModelScope.launch(Dispatchers.IO) {
                delay(180L)
                persistMutex.withLock {
                    persistStateSafely(_storedState.value)
                }
            }
        } else {
            debouncedSaveJob?.cancel()
            viewModelScope.launch(Dispatchers.IO) {
                persistMutex.withLock {
                    persistStateSafely(_storedState.value)
                }
            }
        }
    }

    private fun updateState(
        debounced: Boolean = false,
        transform: (StoredRelayState) -> StoredRelayState,
    ) {
        var changed = false
        _storedState.update { st ->
            val next = transform(st)
            changed = (next !== st)
            next
        }
        if (changed) {
            schedulePersist(debounced)
        }
    }

    fun updateSettings(
        debounced: Boolean = false,
        transform: (AppSettings) -> AppSettings,
    ) {
        updateState(debounced) { it.copy(settings = transform(it.settings)) }
    }

    private fun updateTunnelSetting(
        debounced: Boolean = false,
        transform: (AppSettings) -> AppSettings,
    ) {
        val before = _storedState.value.settings
        val after = transform(before)
        if (before == after) return
        updateState(debounced) { it.copy(settings = after) }
        if (isTunnelActive()) {
            _settingsChangedWhileConnected.value = true
        }
    }

    fun setDarkMode(dark: Boolean) = updateSettings { it.copy(darkMode = dark) }
    fun setOpticalUiEnabled(enabled: Boolean) {
        updateSettings { st ->
            st.copy(opticalUiEnabled = enabled)
        }
    }
    fun setOpticalBackdropPreset(preset: BackdropPreset) = updateSettings {
        it.copy(opticalBackdropPreset = preset)
    }
    fun setFluteStrength(strength: Int) = updateSettings(debounced = true) {
        it.copy(fluteStrength = strength.coerceIn(0, 100))
    }
    fun setBackdropPreset(preset: BackdropPreset) = updateSettings { st ->
        if (st.opticalUiEnabled) st.copy(opticalBackdropPreset = preset) else st.copy(backdropPreset = preset)
    }
    fun setBackdropIntensity(intensity: Int) = updateSettings(debounced = true) {
        it.copy(backdropIntensity = intensity.coerceIn(35, 100))
    }
    fun setBackdropHueShift(hueShift: Int) = updateSettings(debounced = true) {
        it.copy(backdropHueShift = hueShift.coerceIn(-180, 180))
    }
    fun setBackdropSaturation(saturation: Int) = updateSettings(debounced = true) {
        it.copy(backdropSaturation = saturation.coerceIn(40, 150))
    }
    fun setBackdropSpeed(speed: Int) = updateSettings(debounced = true) {
        it.copy(backdropSpeed = speed.coerceIn(0, 250))
    }
    fun setBackdropShape(shape: BackdropShape) = updateSettings {
        it.copy(backdropShape = shape)
    }
    fun setServerSortMode(mode: ServerSortMode) = updateSettings {
        it.copy(serverSortMode = mode.id)
    }
    fun resetBackdropTuning() = updateSettings {
        it.copy(
            backdropIntensity = 90,
            backdropHueShift = 0,
            backdropSaturation = 105,
            backdropSpeed = 100,
            fluteStrength = 88,
        )
    }
    fun setHapticsEnabled(enabled: Boolean) = updateSettings { it.copy(hapticsEnabled = enabled) }
    fun setGraphicsQuality(quality: GraphicsQuality) {
        if (quality == GraphicsQuality.AUTO) {
            viewModelScope.launch(Dispatchers.IO) {
                _detectedPerfTier.value = DevicePerfDetector.detect(getApplication())
            }
        }
        updateSettings { it.copy(graphicsQuality = quality) }
    }
    fun setPerfProfile(profile: PerfProfile) = updateTunnelSetting { it.copy(perfProfile = profile) }
    fun setUseMrsRules(enabled: Boolean) = updateTunnelSetting { it.copy(useMrsRules = enabled) }

    fun refreshConnections() {
        if (runtimeState.value.connectionState != ConnectionState.Connected) {
            _connections.value = emptyList()
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val snap = CitrusEngine.queryConnectionsSnapshot()
            val mapped = snap.connections.map { conn ->
                val meta = conn.metadata
                val host = meta?.sniffHost?.takeIf { it.isNotBlank() }
                    ?: meta?.host?.takeIf { it.isNotBlank() }
                    ?: meta?.destinationIP.orEmpty()
                ConnectionItem(
                    id = conn.id,
                    host = host,
                    destinationIp = meta?.destinationIP.orEmpty(),
                    network = meta?.network.orEmpty(),
                    rule = listOfNotNull(
                        conn.rule.takeIf { it.isNotBlank() },
                        conn.rulePayload.takeIf { it.isNotBlank() },
                    ).joinToString(": "),
                    chains = conn.chains,
                    uploadBytes = conn.upload,
                    downloadBytes = conn.download,
                    process = meta?.process?.takeIf { it.isNotBlank() }
                        ?: meta?.processPath?.substringAfterLast('/').orEmpty(),
                )
            }
            _connections.value = mapped
        }
    }

    fun closeConnection(id: String) {
        if (id.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            CitrusEngine.closeConnection(id)
            refreshConnections()
        }
    }

    fun closeAllConnections() {
        viewModelScope.launch(Dispatchers.IO) {
            CitrusEngine.closeAllConnections()
            _connections.value = emptyList()
        }
    }

    fun runLeakAudit() {
        leakAuditJob?.cancel()
        leakAuditJob = viewModelScope.launch {
            val currentJob = coroutineContext[Job]
            _leakAuditRunning.value = true
            try {
                val connected = isTunnelActive()
                val res = PulseEngine.runLeakAudit(
                    isConnected = connected,
                    tunnelProxy = if (connected) activeTunnelProxyConfig() else null,
                )
                _leakAudit.value = res
            } catch (c: CancellationException) {
                throw c
            } catch (err: Throwable) {
                _bannerMessage.value = "Ошибка проверки утечек: ${err.message ?: err.javaClass.simpleName}"
            } finally {
                if (leakAuditJob === currentJob) {
                    _leakAuditRunning.value = false
                }
            }
        }
    }

    fun exportBackup(uri: Uri, passphrase: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = runCatching {
                val snapshot = _storedState.value
                val plain = backupJson.encodeToString(StoredRelayState.serializer(), snapshot)
                    .toByteArray(StandardCharsets.UTF_8)
                val encrypted = try {
                    BackupCrypto.encrypt(plain, passphrase)
                } finally {
                    plain.fill(0)
                }
                val out = getApplication<Application>().contentResolver.openOutputStream(uri)
                    ?: error("Не удалось открыть файл для записи")
                out.use { it.write(encrypted); it.flush() }
            }
            _bannerMessage.value = res.fold(
                onSuccess = { "Зашифрованная резервная копия сохранена" },
                onFailure = { "Ошибка экспорта: ${it.message ?: it.javaClass.simpleName}" },
            )
        }
    }

    fun importBackup(uri: Uri, passphrase: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = runCatching {
                val input = getApplication<Application>().contentResolver.openInputStream(uri)
                    ?: error("Не удалось открыть файл резервной копии")
                val bytes = input.use { stream ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    var total = 0
                    while (true) {
                        val n = stream.read(buf)
                        if (n < 0) break
                        total += n
                        require(total <= BackupCrypto.MAX_BACKUP_BYTES) {
                            "Файл резервной копии превышает допустимый размер"
                        }
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                }
                val plain = BackupCrypto.decrypt(bytes, passphrase)
                val restoredRaw = try {
                    backupJson.decodeFromString(
                        StoredRelayState.serializer(),
                        plain.toString(StandardCharsets.UTF_8),
                    )
                } finally {
                    plain.fill(0)
                }
                // Re-validate restored security settings, URLs, custom rules, and nodes (never weaken local policy silently).
                val currentSettings = _storedState.value.settings
                val allowHttpLocal = currentSettings.allowInsecureHttpSubscriptions
                val safeSubs = restoredRaw.subscriptions.filter { sub ->
                    val parsed = sub.url.trim().toHttpUrlOrNull() ?: return@filter false
                    val schemeOk = parsed.scheme == "https" || (allowHttpLocal && parsed.scheme == "http")
                    schemeOk && SubscriptionParser.isValidServerHost(parsed.host)
                }
                val safeNodes = filterSafeBackupNodes(restoredRaw.nodes)
                val safeCustomDns = restoredRaw.settings.customDnsUrl.takeIf {
                    it.isBlank() || CitrusConfigBuilder.validateCustomDnsUrl(it) == null
                }.orEmpty()
                val safeRules = restoredRaw.settings.customRules
                    .take(200)
                    .mapNotNull(CitrusConfigBuilder::validateCustomRule)
                    .distinct()
                val safeSettings = restoredRaw.settings.copy(
                    rejectInsecureTls = currentSettings.rejectInsecureTls || restoredRaw.settings.rejectInsecureTls,
                    sendDeviceIdentity = currentSettings.sendDeviceIdentity && restoredRaw.settings.sendDeviceIdentity,
                    allowInsecureHttpSubscriptions = allowHttpLocal,
                    customDnsUrl = safeCustomDns,
                    customRules = safeRules,
                )
                val restored = restoredRaw.copy(
                    settings = safeSettings,
                    subscriptions = safeSubs,
                    nodes = safeNodes,
                )
                persistMutex.withLock {
                    check(repo.saveState(restored)) {
                        "Не удалось зашифровать восстановленное состояние (Keystore недоступен)"
                    }
                }
                _storedState.value = restored
                _detectedPerfTier.value = DevicePerfDetector.detect(getApplication())
            }
            _bannerMessage.value = res.fold(
                onSuccess = { "Резервная копия успешно восстановлена" },
                onFailure = { "Ошибка импорта: ${it.message ?: it.javaClass.simpleName}" },
            )
        }
    }
    fun markVersionSeen(version: String) = updateSettings { it.copy(lastSeenVersion = version) }
    fun setAutoConnect(enabled: Boolean) = updateSettings { it.copy(autoConnectOnLaunch = enabled) }
    fun setAutoPingFailover(enabled: Boolean) = updateSettings { it.copy(autoPingFailover = enabled) }
    fun setCompactServerList(compact: Boolean) = updateSettings { it.copy(compactServerList = compact) }
    fun setSendDeviceIdentity(enabled: Boolean) = updateSettings { it.copy(sendDeviceIdentity = enabled) }
    fun setAllowInsecureHttpSubscriptions(enabled: Boolean) = updateSettings {
        it.copy(allowInsecureHttpSubscriptions = enabled)
    }
    fun setAutoUpdateSubscriptions(enabled: Boolean) = updateSettings {
        it.copy(autoUpdateSubscriptions = enabled)
    }

    fun onAppResume() {
        refreshSystemStatusHints()
        if (autoUpdateLoopJob?.isActive == true) return
        autoUpdateLoopJob = viewModelScope.launch {
            while (!_stateLoaded.value) {
                delay(150L)
            }
            while (true) {
                checkAutoUpdateSubscriptions()
                delay(AUTO_UPDATE_CHECK_INTERVAL_MS)
            }
        }
    }

    fun onAppPause() {
        autoUpdateLoopJob?.cancel()
        autoUpdateLoopJob = null
    }

    fun checkAutoUpdateSubscriptions(nowEpochMs: Long = System.currentTimeMillis()) {
        if (!_stateLoaded.value) return
        val snapshot = _storedState.value
        if (!snapshot.settings.autoUpdateSubscriptions) return
        val due = snapshot.subscriptions.filter { sub ->
            SubscriptionParser.isSubscriptionDueForUpdate(
                lastUpdatedEpochMs = sub.lastUpdatedEpochMs,
                serverIntervalHours = sub.updateIntervalHours,
                nowEpochMs = nowEpochMs,
            )
        }
        if (due.isEmpty()) return
        refreshAllSubscriptions(onlySubIds = due.mapTo(HashSet()) { it.id }, silent = true)
    }

    private fun activeTunnelProxyConfig() =
        if (runtimeState.value.connectionState == ConnectionState.Connected) {
            RelayVpnService.getActiveLocalProxy()
        } else {
            null
        }

    fun setIpv6Enabled(enabled: Boolean) = updateTunnelSetting { it.copy(ipv6Enabled = enabled) }
    fun setBypassLan(enabled: Boolean) = updateTunnelSetting { it.copy(bypassLan = enabled) }
    fun setTunStack(stack: TunStackMode) = updateTunnelSetting { it.copy(tunStack = stack) }
    fun setRejectInsecureTls(enabled: Boolean) = updateTunnelSetting { it.copy(rejectInsecureTls = enabled) }
    fun setDnsPreset(preset: String) = updateTunnelSetting {
        val allowed = setOf("yandex_doh", "cloudflare", "quad9", "adguard", "custom")
        it.copy(dnsPreset = preset.lowercase().takeIf { p -> p in allowed } ?: "yandex_doh")
    }
    fun setCustomDnsUrl(url: String) = updateTunnelSetting(debounced = true) {
        it.copy(customDnsUrl = url.trim())
    }
    fun setFakeIpEnabled(enabled: Boolean) = updateTunnelSetting { it.copy(fakeIpEnabled = enabled) }
    fun setClientFingerprint(fingerprint: String) = updateTunnelSetting {
        val allowed = setOf("", "chrome", "firefox", "safari", "random")
        it.copy(clientFingerprint = fingerprint.lowercase().takeIf { f -> f in allowed } ?: "")
    }
    fun refreshSystemStatusHints() {
        val app = getApplication<Application>()
        _isNetworkUnmetered.value = HealthHelper.isNetworkUnmetered(app)
        _systemKillSwitchHints.value = KillSwitchStatusHelper.readSystemHints(app)
    }

    fun setAutoFastestEnabled(enabled: Boolean) = updateTunnelSetting {
        it.copy(
            autoFastestEnabled = enabled,
            preferAutoProxy = if (!enabled) false else it.preferAutoProxy,
        )
    }

    fun setAutoGoal(goal: AutoGoal) {
        updateTunnelSetting {
            it.copy(
                autoGoal = goal,
                autoFastestEnabled = true,
                preferAutoProxy = true,
            )
        }
    }

    fun switchToAutoProxy() {
        updateSettings {
            it.copy(
                autoFastestEnabled = true,
                preferAutoProxy = true,
            )
        }
        if (runtimeState.value.connectionState == ConnectionState.Connected) {
            val st = _storedState.value
            val selected = st.nodes.firstOrNull { it.id == st.settings.selectedServerId && it.turn == null }
                ?: st.nodes.firstOrNull { it.turn == null }
                ?: return
            val hasAuto = st.nodes.count { it.turn == null } > 1
            if (hasAuto) {
                val ctx = getApplication<Application>()
                viewModelScope.launch(Dispatchers.IO) {
                    val patched = runCatching { CitrusEngine.patchSelector("PROXY", "AUTO") }.getOrDefault(false)
                    if (patched) {
                        val intent = RelayVpnService.buildSwitchProxyIntent(ctx, "AUTO")
                        runCatching { ctx.startService(intent) }
                    } else {
                        withContext(Dispatchers.Main) { startVpnWithNode(selected) }
                    }
                }
            } else {
                startVpnWithNode(selected)
            }
        }
    }

    fun setTransferCheckEnabled(enabled: Boolean) {
        refreshSystemStatusHints()
        updateSettings { it.copy(transferCheckEnabled = enabled) }
        if (!enabled) {
            _transferCheckStatus.value = null
        }
    }

    fun runOptInTransferCheck() {
        val app = getApplication<Application>()
        val unmetered = HealthHelper.isNetworkUnmetered(app)
        _isNetworkUnmetered.value = unmetered
        val enabled = _storedState.value.settings.transferCheckEnabled
        if (!enabled) {
            _transferCheckStatus.value = "Опция transfer_check выключена"
            return
        }
        if (!unmetered) {
            _transferCheckStatus.value = "Пропуск: мобильная сеть (работает только по Wi-Fi)"
            return
        }
        val proxy = activeTunnelProxyConfig()
        if (proxy == null) {
            _transferCheckStatus.value = "Подключите туннель для проверки скорости"
            return
        }
        viewModelScope.launch {
            _transferCheckRunning.value = true
            try {
                val res = HealthHelper.runTransferCheck(enabled = true, isUnmetered = true, tunnelProxy = proxy)
                _transferCheckStatus.value = res.fold(
                    onSuccess = { mbps -> String.format(java.util.Locale.US, "Активный туннель: %.1f Mbps (Wi-Fi)", mbps) },
                    onFailure = { err -> "Ошибка: ${err.message ?: err.javaClass.simpleName}" },
                )
            } finally {
                _transferCheckRunning.value = false
            }
        }
    }

    fun checkExitIp() {
        val proxy = activeTunnelProxyConfig()
        if (proxy == null) {
            _exitIpError.value = "Подключите туннель, чтобы проверить Exit IP без утечки"
            return
        }
        viewModelScope.launch {
            _exitIpLoading.value = true
            _exitIpError.value = null
            try {
                val res = ExitIpChecker.fetchViaTunnel(proxy)
                res.onSuccess { info ->
                    _exitIp.value = info
                }.onFailure { err ->
                    _exitIpError.value = err.message ?: "Не удалось определить Exit IP"
                }
            } finally {
                _exitIpLoading.value = false
            }
        }
    }

    fun setFixedMixedPortEnabled(enabled: Boolean) = updateTunnelSetting {
        it.copy(fixedMixedPortEnabled = enabled)
    }

    fun setFixedMixedPort(port: Int) = updateTunnelSetting {
        it.copy(fixedMixedPort = LanProxyHelper.sanitizePort(port))
    }

    fun setAllowLan(enabled: Boolean) {
        if (enabled) {
            val pw = _storedState.value.settings.lanProxyPassword
            if (!LanProxyHelper.isStrongLanPassword(pw)) {
                _bannerMessage.value = "Allow LAN отклонён: сначала задайте или сгенерируйте пароль (мин. ${LanProxyHelper.MIN_LAN_PASSWORD_LEN} символов)"
                return
            }
        }
        updateTunnelSetting { it.copy(allowLan = enabled) }
    }

    fun setLanProxyPassword(password: String) {
        val trimmed = password.trim()
        updateTunnelSetting(debounced = true) { st ->
            val keepLan = st.allowLan && LanProxyHelper.isStrongLanPassword(trimmed)
            st.copy(
                lanProxyPassword = trimmed,
                allowLan = keepLan,
            )
        }
    }

    fun generateLanProxyPassword() {
        val pw = LanProxyHelper.generateCsprngPassword(24)
        updateTunnelSetting { it.copy(lanProxyPassword = pw) }
    }

    fun setFragmentEnabled(enabled: Boolean) = updateTunnelSetting { it.copy(fragmentEnabled = enabled) }
    fun setFragmentLength(value: String) = updateTunnelSetting(debounced = true) { it.copy(fragmentLength = value.trim()) }
    fun setFragmentDelay(value: String) = updateTunnelSetting(debounced = true) { it.copy(fragmentDelay = value.trim()) }
    fun setFragmentMaxSplit(value: String) = updateTunnelSetting(debounced = true) { it.copy(fragmentMaxSplit = value.trim()) }
    fun setSingMuxEnabled(enabled: Boolean) = updateTunnelSetting { it.copy(singMuxEnabled = enabled) }
    fun setSingMuxProtocol(proto: String) = updateTunnelSetting {
        val safe = proto.lowercase().takeIf { p -> p in setOf("smux", "yamux", "h2mux") } ?: "h2mux"
        it.copy(singMuxProtocol = safe)
    }
    fun setSingMuxMaxConnections(count: Int) = updateTunnelSetting {
        it.copy(singMuxMaxConnections = count.coerceIn(1, 16))
    }
    fun setSingMuxOnlyTcp(onlyTcp: Boolean) = updateTunnelSetting { it.copy(singMuxOnlyTcp = onlyTcp) }
    fun setKillSwitchEnabled(enabled: Boolean) = updateTunnelSetting { it.copy(killSwitchEnabled = enabled) }
    fun setAdblockEnabled(enabled: Boolean) = updateTunnelSetting { it.copy(adblockEnabled = enabled) }

    fun setCustomRules(rules: List<String>) = updateTunnelSetting {
        val valid = rules.mapNotNull(CitrusConfigBuilder::validateCustomRule).distinct()
        it.copy(customRules = valid)
    }

    fun addCustomRule(rawRule: String): Boolean {
        val normalized = CitrusConfigBuilder.validateCustomRule(rawRule)
        if (normalized == null) {
            _bannerMessage.value = "Неверный формат правила. Пример: DOMAIN-SUFFIX,example.com,DIRECT"
            return false
        }
        val existing = _storedState.value.settings.customRules
        if (normalized in existing) {
            _bannerMessage.value = "Такое правило уже добавлено"
            return false
        }
        updateTunnelSetting { it.copy(customRules = it.customRules + normalized) }
        return true
    }

    fun removeCustomRule(rule: String) {
        updateTunnelSetting { it.copy(customRules = it.customRules - rule) }
    }

    fun setRoutingMode(mode: RoutingMode) {
        updateSettings { it.copy(routingMode = mode) }
        if (isTunnelActive()) restartConnection()
    }

    fun setSplitTunnelMode(mode: SplitTunnelMode) {
        updateSettings { it.copy(splitTunnelMode = mode) }
        if (isTunnelActive()) restartConnection()
    }

    fun toggleSplitTunnelPackage(packageName: String) {
        updateTunnelSetting { s ->
            val current = s.splitTunnelPackages.toMutableSet()
            if (!current.add(packageName)) current.remove(packageName)
            s.copy(splitTunnelPackages = current.toList().sorted())
        }
    }

    fun selectServer(serverId: String) {
        val node = _storedState.value.nodes.firstOrNull { it.id == serverId } ?: return
        updateSettings { it.copy(selectedServerId = serverId, preferAutoProxy = false) }
        if (runtimeState.value.connectionState == ConnectionState.Connected) {
            val gen = connectSwitchGen.incrementAndGet()
            val snapshot = _storedState.value
            viewModelScope.launch(Dispatchers.IO) {
                connectSwitchMutex.withLock {
                    if (connectSwitchGen.get() != gen ||
                        runtimeState.value.connectionState != ConnectionState.Connected
                    ) {
                        return@withLock
                    }
                    val built = try {
                        buildConfigForState(node, snapshot)
                    } catch (e: Exception) {
                        if (connectSwitchGen.get() == gen) {
                            _bannerMessage.value = e.message ?: "Не удалось переключить сервер"
                        }
                        return@withLock
                    }
                    if (connectSwitchGen.get() != gen ||
                        runtimeState.value.connectionState != ConnectionState.Connected
                    ) {
                        return@withLock
                    }
                    val proxyToNode = built.nodeIdToProxyName.entries.associate { (id, name) -> name to id }
                    RelayVpnService.updateProxyNodeMap(proxyToNode)
                    _nodeIdToProxyName.value = built.nodeIdToProxyName
                    val proxyName = built.nodeIdToProxyName[node.id] ?: built.selectedProxyName
                    repo.writeActiveProfileConfig(built.yaml, proxyName, proxyToNode)
                    if (connectSwitchGen.get() != gen ||
                        runtimeState.value.connectionState != ConnectionState.Connected
                    ) {
                        return@withLock
                    }
                    val ctx = getApplication<Application>()
                    val intent = RelayVpnService.buildSwitchProxyIntent(ctx, proxyName)
                    runCatching { ctx.startService(intent) }.onFailure { err ->
                        RelayVpnService.appendLog("ERROR", "Не удалось переключить сервер: ${err.message}")
                        _bannerMessage.value = "Не удалось переключить сервер — переподключитесь"
                    }
                }
            }
        }
    }

    fun connectToFastest() {
        val nodes = _storedState.value.nodes
        if (nodes.isEmpty()) {
            _bannerMessage.value = "Сначала добавьте сервер или подписку"
            return
        }
        val best = nodes.filter { (it.delayMs ?: 0) > 0 }.minByOrNull { it.delayMs ?: Int.MAX_VALUE }
            ?: nodes.firstOrNull { it.id == _storedState.value.settings.selectedServerId }
            ?: nodes.first()
        if (runtimeState.value.connectionState == ConnectionState.Connected) {
            selectServer(best.id)
        } else {
            updateSettings { it.copy(selectedServerId = best.id) }
            val prepareIntent = VpnService.prepare(getApplication())
            if (prepareIntent != null) {
                _pendingVpnPermission.value = prepareIntent
                return
            }
            startVpnWithNode(best)
        }
    }

    fun toggleFavorite(serverId: String) {
        updateSettings { s ->
            val next = s.favoriteServerIds.toMutableList()
            if (next.contains(serverId)) next.remove(serverId) else next.add(serverId)
            s.copy(favoriteServerIds = next)
        }
    }

    fun deleteServer(serverId: String) {
        updateState { st ->
            val remaining = st.nodes.filterNot { it.id == serverId }
            val nextSelected = if (st.settings.selectedServerId == serverId) {
                remaining.firstOrNull()?.id
            } else {
                st.settings.selectedServerId
            }
            st.copy(
                nodes = remaining,
                settings = st.settings.copy(
                    selectedServerId = nextSelected,
                    favoriteServerIds = st.settings.favoriteServerIds - serverId,
                ),
            )
        }
    }

    fun updateRecords(records: MinigameRecords) {
        updateState { it.copy(records = records) }
    }

    fun addSubscription(nameInput: String, urlInput: String) {
        val url = urlInput.trim()
        if (url.isEmpty()) return
        val allowHttp = _storedState.value.settings.allowInsecureHttpSubscriptions
        if (url.startsWith("http://", ignoreCase = true) && !allowHttp) {
            _bannerMessage.value = "Небезопасные ссылки http:// не поддерживаются — используйте https:// или включите разрешение в настройках"
            return
        }
        if (!url.startsWith("https://", ignoreCase = true) && !(allowHttp && url.startsWith("http://", ignoreCase = true))) {
            _bannerMessage.value = "Ссылка подписки должна начинаться с https://"
            return
        }
        val parsed = url.toHttpUrlOrNull()
        if (parsed == null || !SubscriptionParser.isValidServerHost(parsed.host)) {
            _bannerMessage.value = "Недопустимый адрес сервера подписки"
            return
        }
        val subId = SubscriptionParser.stableId("sub", url)
        val initialName = nameInput.trim().ifEmpty { "Подписка" }
        val existing = _storedState.value.subscriptions.any { it.id == subId }
        if (!existing) {
            val sub = Subscription(id = subId, name = initialName, url = url)
            updateState { it.copy(subscriptions = it.subscriptions + sub) }
        }
        refreshSubscription(subId)
    }

    private fun beginSubUpdate() {
        activeSubsCount.incrementAndGet()
        _updatingSubs.value = true
    }

    private fun endSubUpdate() {
        _updatingSubs.value = activeSubsCount.decrementAndGet().coerceAtLeast(0) > 0
    }

    fun refreshSubscription(subId: String) {
        val sub = _storedState.value.subscriptions.firstOrNull { it.id == subId } ?: return
        activeSubJobs.remove(subId)?.cancel()
        activeSubCalls.remove(subId)?.getAndSet(null)?.cancel()
        val callRef = AtomicReference<Call?>(null)
        activeSubCalls[subId] = callRef
        beginSubUpdate()
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val currentJob = coroutineContext[Job]
            try {
                val sendIdentity = _storedState.value.settings.sendDeviceIdentity
                val allowHttp = _storedState.value.settings.allowInsecureHttpSubscriptions
                val tunnelProxy = activeTunnelProxyConfig()
                val result = withContext(Dispatchers.IO) {
                    SubscriptionParser.fetchSubscription(
                        url = sub.url,
                        fallbackGroup = sub.name,
                        context = getApplication(),
                        sendDeviceIdentity = sendIdentity,
                        allowInsecureHttp = allowHttp,
                        callRef = callRef,
                        tunnelProxy = tunnelProxy,
                    )
                }
                result.onSuccess { res ->
                    if (res.nodes.isEmpty()) {
                        var applied = false
                        updateState { st ->
                            applySubscriptionError(st, subId, "Подписка вернула пустой список серверов")
                                .also { applied = (it !== st) }
                        }
                        if (applied) {
                            _bannerMessage.value = "Подписка «${sub.name}» вернула пустой список — кэш сохранён"
                        }
                        return@onSuccess
                    }
                    val updatedSub = sub.copy(
                        name = res.title ?: sub.name,
                        updatedAt = SubscriptionParser.nowLabel(),
                        nodeCount = res.nodes.size,
                        lastError = null,
                        isMikanPanel = res.isMikanPanel,
                        mikanConn = res.mikanConn,
                        updateIntervalHours = res.updateIntervalHours,
                        usedBytes = res.usedBytes,
                        totalBytes = res.totalBytes,
                        expireTs = res.expireTs,
                        webPageUrl = res.webPageUrl,
                        lastUpdatedEpochMs = System.currentTimeMillis(),
                    )
                    val newNodes = SubscriptionParser.scopeNodesToSubscription(
                        nodes = res.nodes,
                        subId = subId,
                        groupName = updatedSub.name,
                    )
                    var applied = false
                    updateState { st ->
                        applySubscriptionSuccess(st, subId, updatedSub, newNodes)
                            .also { applied = (it !== st) }
                    }
                    if (applied) {
                        _bannerMessage.value = "Подписка «${updatedSub.name}»: загружено серверов — ${res.nodes.size}"
                        autoProbeIfUnmetered(newNodes.mapTo(HashSet()) { it.id })
                    }
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    var applied = false
                    updateState { st ->
                        applySubscriptionError(st, subId, err.message ?: "Ошибка обновления")
                            .also { applied = (it !== st) }
                    }
                    if (applied) {
                        _bannerMessage.value = err.message ?: "Не удалось обновить подписку"
                    }
                }
            } finally {
                if (currentJob != null) {
                    activeSubJobs.remove(subId, currentJob)
                }
                activeSubCalls.remove(subId, callRef)
                callRef.set(null)
                endSubUpdate()
            }
        }
        activeSubJobs[subId] = job
        job.start()
    }

    fun refreshAllSubscriptions(
        onlySubIds: Set<String>? = null,
        silent: Boolean = false,
    ) {
        val subs = _storedState.value.subscriptions.let { all ->
            if (onlySubIds == null) all else all.filter { it.id in onlySubIds }
        }
        if (subs.isEmpty()) return
        refreshAllJob?.cancel()
        beginSubUpdate()
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val currentJob = coroutineContext[Job]
            try {
                for (sub in subs) {
                    if (_storedState.value.subscriptions.none { it.id == sub.id }) continue
                    // Cancel any conflicting concurrent single refresh for the same subscription.
                    activeSubJobs.remove(sub.id)?.cancel()
                    activeSubCalls.remove(sub.id)?.getAndSet(null)?.cancel()
                    val sendIdentity = _storedState.value.settings.sendDeviceIdentity
                    val allowHttp = _storedState.value.settings.allowInsecureHttpSubscriptions
                    val tunnelProxy = activeTunnelProxyConfig()
                    val callRef = AtomicReference<Call?>(null)
                    activeSubCalls[sub.id] = callRef
                    val res = try {
                        withContext(Dispatchers.IO) {
                            SubscriptionParser.fetchSubscription(
                                url = sub.url,
                                fallbackGroup = sub.name,
                                context = getApplication(),
                                sendDeviceIdentity = sendIdentity,
                                allowInsecureHttp = allowHttp,
                                callRef = callRef,
                                tunnelProxy = tunnelProxy,
                            )
                        }
                    } finally {
                        activeSubCalls.remove(sub.id, callRef)
                        callRef.set(null)
                    }
                    res.onSuccess { fetched ->
                        if (fetched.nodes.isEmpty()) {
                            updateState { st ->
                                applySubscriptionError(st, sub.id, "Подписка вернула пустой список серверов")
                            }
                            return@onSuccess
                        }
                        val updatedSub = sub.copy(
                            name = fetched.title ?: sub.name,
                            updatedAt = SubscriptionParser.nowLabel(),
                            nodeCount = fetched.nodes.size,
                            lastError = null,
                            isMikanPanel = fetched.isMikanPanel,
                            mikanConn = fetched.mikanConn,
                            updateIntervalHours = fetched.updateIntervalHours,
                            usedBytes = fetched.usedBytes,
                            totalBytes = fetched.totalBytes,
                            expireTs = fetched.expireTs,
                            webPageUrl = fetched.webPageUrl,
                            lastUpdatedEpochMs = System.currentTimeMillis(),
                        )
                        val newNodes = SubscriptionParser.scopeNodesToSubscription(
                            nodes = fetched.nodes,
                            subId = sub.id,
                            groupName = updatedSub.name,
                        )
                        updateState { st ->
                            applySubscriptionSuccess(st, sub.id, updatedSub, newNodes)
                        }
                        if (!silent) {
                            autoProbeIfUnmetered(newNodes.mapTo(HashSet()) { it.id })
                        }
                    }.onFailure { err ->
                        if (err is CancellationException) throw err
                        updateState { st ->
                            applySubscriptionError(st, sub.id, err.message ?: "Ошибка обновления")
                        }
                    }
                }
                if (!silent && subs.size > 1) {
                    _bannerMessage.value = "Обновление подписок завершено"
                }
            } finally {
                if (refreshAllJob === currentJob) {
                    refreshAllJob = null
                }
                endSubUpdate()
            }
        }
        refreshAllJob = job
        job.start()
    }

    fun deleteSubscription(subId: String) {
        activeSubJobs.remove(subId)?.cancel()
        activeSubCalls.remove(subId)?.getAndSet(null)?.cancel()
        updateState { st ->
            val remainingNodes = st.nodes.filterNot { it.subId == subId }
            val remainingIds = remainingNodes.mapTo(HashSet()) { it.id }
            val nextSelected = st.settings.selectedServerId
                ?.takeIf { sel -> sel in remainingIds }
                ?: remainingNodes.firstOrNull()?.id
            st.copy(
                subscriptions = st.subscriptions.filterNot { it.id == subId },
                nodes = remainingNodes,
                settings = st.settings.copy(
                    selectedServerId = nextSelected,
                    favoriteServerIds = st.settings.favoriteServerIds.filter { it in remainingIds },
                ),
            )
        }
    }

    fun importTextOrUrl(rawInput: String) {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return
        if ((trimmed.startsWith("http://", true) || trimmed.startsWith("https://", true)) &&
            !trimmed.contains('\n') && !trimmed.contains('@')
        ) {
            addSubscription("", trimmed)
            return
        }
        viewModelScope.launch {
            val parsed = withContext(Dispatchers.IO) {
                SubscriptionParser.parsePayload(trimmed, "Импорт")
            }
            if (parsed.isEmpty()) {
                _bannerMessage.value = "Не удалось распознать серверы в тексте (проверьте формат URI/YAML/JSON/Base64)"
                return@launch
            }
            var addedCount = 0
            updateState { st ->
                val existingIds = st.nodes.map { it.id }.toSet()
                val added = parsed.filterNot { it.id in existingIds }
                addedCount = added.size
                val combined = st.nodes + added
                val nextSelected = st.settings.selectedServerId ?: combined.firstOrNull()?.id
                st.copy(
                    nodes = combined,
                    settings = st.settings.copy(selectedServerId = nextSelected),
                )
            }
            _bannerMessage.value = if (addedCount > 0) {
                "Импортировано новых серверов: $addedCount"
            } else {
                "Все серверы (${parsed.size}) уже добавлены"
            }
            if (addedCount > 0) {
                val ids = parsed.mapTo(HashSet()) { it.id }
                autoProbeIfUnmetered(ids)
            }
        }
    }

    private fun autoProbeIfUnmetered(targetNodeIds: Set<String>) {
        if (HealthHelper.isNetworkUnmetered(getApplication())) {
            testAllDelays(targetNodeIds = targetNodeIds)
        }
    }

    fun testAllDelays(targetNodeIds: Set<String>? = null) {
        val snapshot = _storedState.value
        val allNodes = snapshot.nodes
        val targets = if (targetNodeIds == null) allNodes else allNodes.filter { it.id in targetNodeIds }
        if (targets.isEmpty()) return
        pingJob?.cancel()
        pingJob = viewModelScope.launch {
            val currentJob = coroutineContext[Job]
            _pinnedNodeOrder.value = allNodes.map { it.id }
            _testingDelays.value = true
            try {
                val healthUrl = snapshot.settings.autoGoal.healthUrl
                if (runtimeState.value.connectionState == ConnectionState.Connected) {
                    val nameToId = withContext(Dispatchers.IO) {
                        RelayVpnService.getProxyNodeMap().ifEmpty { repo.readActiveProxyNodeMap() }
                    }
                    val idToName = nameToId.entries.associate { (name, id) -> id to name }
                    val testable = targets.filter { it.turn == null && idToName.containsKey(it.id) }
                    withContext(Dispatchers.IO) {
                        HealthProbePool.run(
                            items = testable,
                            idOf = { it.id },
                            workers = HealthProbePool.DEFAULT_WORKERS,
                            silentReleaseMs = HealthProbePool.DEFAULT_SILENT_RELEASE_MS,
                            onTesting = { id -> setNodeHealth(id, NodeHealth.Testing) },
                            onResult = { id, health ->
                                setNodeHealth(id, health)
                                updateNodeDelay(
                                    id,
                                    when (health) {
                                        is NodeHealth.Alive -> health.delayMs
                                        is NodeHealth.Dead -> -1
                                        else -> null
                                    },
                                )
                            },
                        ) { node ->
                            val proxyName = idToName[node.id] ?: return@run NodeHealth.Untested
                            val delayMs = runCatching {
                                CitrusEngine.healthCheckProxy("PROXY", proxyName, healthUrl)
                            }.getOrNull()
                            if (delayMs != null && delayMs > 0) {
                                NodeHealth.Alive(delayMs)
                            } else {
                                NodeHealth.Dead("Нет ответа")
                            }
                        }
                    }
                } else {
                    val rejectInsecure = snapshot.settings.rejectInsecureTls
                    val testable = targets.filter { it.turn == null }
                    withContext(Dispatchers.IO) {
                        HealthProbePool.run(
                            items = testable,
                            idOf = { it.id },
                            workers = HealthProbePool.DEFAULT_WORKERS,
                            silentReleaseMs = HealthProbePool.DEFAULT_SILENT_RELEASE_MS,
                            onTesting = { id -> setNodeHealth(id, NodeHealth.Testing) },
                            onResult = { id, health ->
                                setNodeHealth(id, health)
                                updateNodeDelay(
                                    id,
                                    when (health) {
                                        is NodeHealth.Alive -> health.delayMs
                                        is NodeHealth.Dead -> -1
                                        else -> null
                                    },
                                )
                            },
                        ) { node ->
                            val yaml = CitrusConfigBuilder.buildSingleProxyYaml(
                                node,
                                rejectInsecureTls = rejectInsecure,
                            )
                            val res = CitrusEngine.urlTestProxyYaml(yaml, healthUrl)
                            if (res.delay > 0 && res.error.isBlank()) {
                                NodeHealth.Alive(res.delay)
                            } else {
                                NodeHealth.Dead(res.error.ifBlank { "Нет ответа" })
                            }
                        }
                    }
                }
            } finally {
                if (pingJob === currentJob) {
                    _testingDelays.value = false
                    _pinnedNodeOrder.value = null
                }
                withContext(Dispatchers.IO) {
                    persistMutex.withLock {
                        persistStateSafely(_storedState.value)
                    }
                }
            }
        }
    }

    private fun setNodeHealth(nodeId: String, health: NodeHealth) {
        _nodeHealthMap.update { cur -> cur + (nodeId to health) }
    }

    private fun updateNodeDelay(nodeId: String, delayMs: Int?) {
        _storedState.update { st ->
            val updated = st.nodes.map { if (it.id == nodeId) it.copy(delayMs = delayMs) else it }
            st.copy(nodes = updated)
        }
    }

    fun updateGeoDatabases() {
        geoJob?.cancel()
        geoJob = viewModelScope.launch {
            val currentJob = coroutineContext[Job]
            _updatingGeo.value = true
            try {
                val res = withContext(Dispatchers.IO) {
                    GeoDatabaseManager.downloadLatestGeoDatabases(getApplication())
                }
                res.onSuccess { status ->
                    _geoStatus.value = status
                    _bannerMessage.value = "GeoIP и GeoSite базы успешно обновлены"
                }.onFailure { err ->
                    _bannerMessage.value = "Ошибка обновления Geo-баз: ${err.message}"
                }
            } finally {
                if (geoJob === currentJob) {
                    _updatingGeo.value = false
                }
            }
        }
    }

    fun connectOrDisconnect() {
        val cs = runtimeState.value.connectionState
        if (cs == ConnectionState.Disconnecting) return
        if (isTunnelActive()) {
            disconnect()
        } else {
            connectSelected()
        }
    }

    fun connectSelected() {
        val cs = runtimeState.value.connectionState
        if (!shouldStartConnectFrom(cs)) return
        val st = _storedState.value
        val selected = st.nodes.firstOrNull { it.id == st.settings.selectedServerId }
            ?: st.nodes.firstOrNull()
        if (selected == null) {
            _bannerMessage.value = "Сначала добавьте сервер или подписку"
            return
        }

        val prepareIntent = VpnService.prepare(getApplication())
        if (prepareIntent != null) {
            _pendingVpnPermission.value = prepareIntent
            return
        }

        startVpnWithNode(selected)
    }

    fun onVpnPermissionResult(granted: Boolean) {
        _pendingVpnPermission.value = null
        if (granted) {
            connectSelected()
        } else {
            _bannerMessage.value = "Разрешение на запуск туннеля не предоставлено"
        }
    }

    fun reconnectCurrent() {
        restartConnection()
    }

    fun restartConnection() {
        if (runtimeState.value.connectionState == ConnectionState.Disconnecting) return
        val st = _storedState.value
        val selected = st.nodes.firstOrNull { it.id == st.settings.selectedServerId }
            ?: st.nodes.firstOrNull() ?: return
        _settingsChangedWhileConnected.value = false
        startVpnWithNode(selected)
    }

    fun disconnect() {
        connectSwitchGen.incrementAndGet()
        if (!isTunnelActive()) return
        _settingsChangedWhileConnected.value = false
        val ctx = getApplication<Application>()
        runCatching {
            ctx.startService(RelayVpnService.buildStopIntent(ctx))
        }.onFailure { err ->
            RelayVpnService.appendLog("ERROR", "Ошибка остановки службы: ${err.message}")
        }
    }

    private fun buildConfigForState(selected: ServerNode, st: StoredRelayState) =
        CitrusConfigBuilder.buildConfig(
            selected = selected,
            allNodes = st.nodes,
            routing = st.settings.routingMode,
            ipv6 = st.settings.ipv6Enabled,
            bypassLan = st.settings.bypassLan,
            debugLogging = BuildConfig.DEBUG,
            rejectInsecureTls = st.settings.rejectInsecureTls,
            dnsPreset = st.settings.dnsPreset,
            customDnsUrl = st.settings.customDnsUrl,
            fakeIpEnabled = st.settings.fakeIpEnabled,
            clientFingerprint = st.settings.clientFingerprint,
            autoFastestEnabled = st.settings.autoFastestEnabled,
            autoGoal = st.settings.autoGoal,
            preferAutoProxy = st.settings.preferAutoProxy,
            vpnActive = true,
            adblockEnabled = st.settings.adblockEnabled,
            customRules = st.settings.customRules,
            perfProfile = st.settings.perfProfile,
            useMrsRules = st.settings.useMrsRules,
            hasLocalRuMrs = RelayVpnService.hasLocalRuMrsFiles(getApplication()),
            fragmentEnabled = st.settings.fragmentEnabled,
            fragmentLength = st.settings.fragmentLength,
            fragmentDelay = st.settings.fragmentDelay,
            fragmentMaxSplit = st.settings.fragmentMaxSplit,
            singMuxEnabled = st.settings.singMuxEnabled,
            singMuxProtocol = st.settings.singMuxProtocol,
            singMuxMaxConnections = st.settings.singMuxMaxConnections,
            singMuxOnlyTcp = st.settings.singMuxOnlyTcp,
        )

    private fun startVpnWithNode(selected: ServerNode) {
        val ctx = getApplication<Application>()
        val st = _storedState.value
        val gen = connectSwitchGen.incrementAndGet()
        _settingsChangedWhileConnected.value = false
        viewModelScope.launch(Dispatchers.IO) {
            connectSwitchMutex.withLock {
                if (connectSwitchGen.get() != gen) return@withLock
                val built = try {
                    buildConfigForState(selected, st)
                } catch (e: Exception) {
                    if (connectSwitchGen.get() == gen) {
                        _bannerMessage.value = e.message ?: "Не удалось собрать профиль подключения"
                    }
                    return@withLock
                }
                if (connectSwitchGen.get() != gen) return@withLock
                val proxyToNode = built.nodeIdToProxyName.entries.associate { (id, name) -> name to id }
                RelayVpnService.updateProxyNodeMap(proxyToNode)
                _nodeIdToProxyName.value = built.nodeIdToProxyName
                val profileDir = repo.writeActiveProfileConfig(built.yaml, built.selectedProxyName, proxyToNode)
                if (connectSwitchGen.get() != gen) return@withLock
                val intent = RelayVpnService.buildStartIntent(
                    context = ctx,
                    profileDir = profileDir,
                    selectedProxyName = built.selectedProxyName,
                    tunStack = st.settings.tunStack.id,
                    tunMode = true,
                    ipv6 = st.settings.ipv6Enabled,
                    bypassLan = st.settings.bypassLan,
                    autoFailover = st.settings.autoPingFailover,
                    splitMode = st.settings.splitTunnelMode,
                    splitPackages = st.settings.splitTunnelPackages,
                    perfProfile = st.settings.perfProfile,
                    killSwitchEnabled = st.settings.killSwitchEnabled,
                )
                runCatching {
                    ContextCompat.startForegroundService(ctx, intent)
                }.onFailure { err ->
                    RelayVpnService.appendLog("ERROR", "Не удалось запустить службу туннеля: ${err.message}")
                    _bannerMessage.value = "Система запретила запуск фоновой службы. Попробуйте снова."
                }
            }
        }
    }

    private fun isTunnelActive(): Boolean {
        val cs = runtimeState.value.connectionState
        return cs == ConnectionState.Connected || cs == ConnectionState.Connecting
    }

    fun cancelPulse() {
        pulseJob?.cancel()
        pulseJob = null
        _pulseState.update { it.copy(stage = PulseStage.IDLE, progressPct = 0, currentStep = "", errorMessage = null) }
    }

    fun resetPulse() {
        pulseJob?.cancel()
        pulseJob = null
        _pulseState.value = PulseState()
    }

    fun runPulseBaseline(forceRefresh: Boolean = true) {
        if (isTunnelActive()) {
            _pulseState.update {
                it.copy(
                    stage = PulseStage.ERROR,
                    progressPct = 0,
                    currentStep = "",
                    errorMessage = "Отключите маршрут на главной, чтобы замерить чистый канал провайдера",
                )
            }
            return
        }
        pulseJob?.cancel()
        pulseJob = viewModelScope.launch {
            val existing = _pulseState.value.baseline
            val now = System.currentTimeMillis() / 1000L
            if (!forceRefresh && existing != null && (now - existing.timestampEpoch) < 1800L) {
                _pulseState.update {
                    it.copy(
                        stage = PulseStage.COMPLETED,
                        progressPct = 100,
                        currentStep = "Использован свежий эталонный замер (< 30 мин)",
                        errorMessage = null,
                    )
                }
                return@launch
            }

            _pulseState.update {
                it.copy(
                    stage = PulseStage.RUNNING_BASELINE,
                    progressPct = 8,
                    currentStep = "Эталонный замер прямого канала...",
                    errorMessage = null,
                )
            }
            try {
                val sample = PulseEngine.runSample(
                    modeLabel = "Прямой канал",
                    isBaseline = true,
                    tunnelProxy = null,
                ) { pct, step ->
                    _pulseState.update { it.copy(progressPct = pct, currentStep = step) }
                }
                _pulseState.update { cur ->
                    val updatedVerdict = cur.active?.let { act ->
                        PulseEngine.computeVerdict(sample, act, _storedState.value.settings.routingMode)
                    }
                    cur.copy(
                        baseline = sample,
                        verdict = updatedVerdict,
                        stage = PulseStage.COMPLETED,
                        progressPct = 100,
                        currentStep = "Эталонный профиль обновлён",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (err: Throwable) {
                _pulseState.update {
                    it.copy(
                        stage = PulseStage.ERROR,
                        progressPct = 0,
                        errorMessage = err.message ?: "Ошибка замера эталона",
                    )
                }
            }
        }
    }

    fun runPulseActive() {
        if (runtimeState.value.connectionState != ConnectionState.Connected) {
            _pulseState.update {
                it.copy(
                    stage = PulseStage.ERROR,
                    progressPct = 0,
                    errorMessage = "Подключите сервер для замера активного маршрута",
                )
            }
            return
        }
        val tunnelProxy = activeTunnelProxyConfig()
        if (tunnelProxy == null) {
            _pulseState.update {
                it.copy(
                    stage = PulseStage.ERROR,
                    progressPct = 0,
                    errorMessage = "Локальный прокси туннеля не активен — переподключитесь",
                )
            }
            return
        }
        pulseJob?.cancel()
        pulseJob = viewModelScope.launch {
            val modeLabel = "Туннель ASTAT"
            _pulseState.update {
                it.copy(
                    stage = PulseStage.RUNNING_ACTIVE,
                    progressPct = 8,
                    currentStep = "Замер через $modeLabel...",
                    errorMessage = null,
                )
            }
            try {
                val sample = PulseEngine.runSample(
                    modeLabel = modeLabel,
                    isBaseline = false,
                    tunnelProxy = tunnelProxy,
                ) { pct, step ->
                    _pulseState.update { it.copy(progressPct = pct, currentStep = step) }
                }
                _pulseState.update { cur ->
                    val verdict = PulseEngine.computeVerdict(
                        cur.baseline,
                        sample,
                        _storedState.value.settings.routingMode,
                    )
                    cur.copy(
                        active = sample,
                        verdict = verdict,
                        stage = PulseStage.COMPLETED,
                        progressPct = 100,
                        currentStep = "Диагностика завершена",
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (err: Throwable) {
                _pulseState.update {
                    it.copy(
                        stage = PulseStage.ERROR,
                        progressPct = 0,
                        errorMessage = err.message ?: "Ошибка замера через туннель",
                    )
                }
            }
        }
    }

    private fun refreshDetectedPerfTier() {
        viewModelScope.launch(Dispatchers.IO) {
            _detectedPerfTier.value = DevicePerfDetector.detect(getApplication())
        }
    }

    fun registerPowerSaveObservers() {
        if (powerSaveReceiver != null) return
        val app = getApplication<Application>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                refreshDetectedPerfTier()
            }
        }
        val filter = IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        runCatching {
            ContextCompat.registerReceiver(app, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
            powerSaveReceiver = receiver
        }
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                refreshDetectedPerfTier()
            }
        }
        runCatching {
            app.contentResolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
                false,
                observer,
            )
            animScaleObserver = observer
        }
    }

    companion object {
        internal const val AUTO_UPDATE_CHECK_INTERVAL_MS = 30L * 60L * 1000L

        internal fun shouldStartConnectFrom(state: ConnectionState): Boolean =
            state != ConnectionState.Connected &&
                state != ConnectionState.Connecting &&
                state != ConnectionState.Disconnecting

        internal fun filterSafeBackupNodes(nodes: List<ServerNode>): List<ServerNode> =
            nodes.filter { node ->
                if (node.port !in 1..65535) return@filter false
                if (!SubscriptionParser.isValidServerHost(node.server)) return@filter false
                val turn = node.turn
                turn == null || SubscriptionParser.isValidTurnParams(turn, allowDebugLoopback = false)
            }

        internal fun applySubscriptionSuccess(
            st: StoredRelayState,
            subId: String,
            updatedSub: Subscription,
            newNodes: List<ServerNode>,
        ): StoredRelayState {
            if (st.subscriptions.none { it.id == subId }) return st
            val preservedDelayById = st.nodes.associate { it.id to it.delayMs }
            val mergedSubNodes = newNodes.map { it.copy(delayMs = preservedDelayById[it.id]) }
            val otherNodes = st.nodes.filterNot { it.subId == subId }
            val combined = (otherNodes + mergedSubNodes).distinctBy { it.id }
            val combinedIds = combined.mapTo(HashSet()) { it.id }
            val nextSelected = st.settings.selectedServerId
                ?.takeIf { sel -> sel in combinedIds }
                ?: combined.firstOrNull()?.id
            return st.copy(
                subscriptions = st.subscriptions.map { if (it.id == subId) updatedSub else it },
                nodes = combined,
                settings = st.settings.copy(
                    selectedServerId = nextSelected,
                    favoriteServerIds = st.settings.favoriteServerIds.filter { it in combinedIds },
                ),
            )
        }

        internal fun applySubscriptionError(
            st: StoredRelayState,
            subId: String,
            errorMessage: String,
        ): StoredRelayState {
            if (st.subscriptions.none { it.id == subId }) return st
            return st.copy(
                subscriptions = st.subscriptions.map {
                    if (it.id == subId) it.copy(lastError = errorMessage) else it
                }
            )
        }
    }
}
