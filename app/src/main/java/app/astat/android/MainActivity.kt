package app.astat.android

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DataUsage
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.astat.android.ui.theme.UnboundedFamily
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.astat.android.core.AppBrand
import app.astat.android.data.ConnectionState
import app.astat.android.data.GraphicsQuality
import app.astat.android.data.RoutingMode
import app.astat.android.ui.components.AstatWidthClass
import app.astat.android.ui.components.FrostedBottomBar
import app.astat.android.ui.components.FrostedNavRail
import app.astat.android.ui.components.GlassSculptureBackdrop
import app.astat.android.ui.components.LocalAstatWidthClass
import app.astat.android.ui.components.LocalEffectiveGraphicsQuality
import app.astat.android.ui.components.LocalGlassBackdropState
import app.astat.android.ui.components.LocalTiltSpecularState
import app.astat.android.ui.components.MinigameTab
import app.astat.android.ui.components.MinigamesModal
import app.astat.android.ui.components.NavBarItem
import app.astat.android.ui.components.OnboardingModal
import app.astat.android.ui.components.PulseDiagnosticModal
import app.astat.android.ui.components.WhatsNewModal
import app.astat.android.ui.components.isVersionBefore
import app.astat.android.ui.components.rememberGlassBackdropState
import app.astat.android.ui.components.rememberTiltSpecularState
import app.astat.android.ui.components.widthClassFor
import app.astat.android.ui.haptics.LocalAstatHaptics
import app.astat.android.ui.haptics.ProvideAstatHaptics
import app.astat.android.ui.screens.HomeScreen
import app.astat.android.ui.screens.ServersScreen
import app.astat.android.ui.screens.SettingsScreen
import app.astat.android.ui.screens.TrafficScreen
import app.astat.android.ui.theme.AstatMotion
import app.astat.android.ui.theme.GolosFamily
import app.astat.android.ui.theme.LocalRelayColors
import app.astat.android.ui.theme.AstatTheme
import app.astat.android.update.AppUpdater
import app.astat.android.update.UpdateDialog
import app.astat.android.viewmodel.RelayViewModel
import app.astat.android.vpn.RelayVpnService
import kotlinx.coroutines.delay

class MainActivity : ComponentActivity() {
    private val viewModel: RelayViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            val stored by viewModel.storedState.collectAsStateWithLifecycle()
            val rootConnection by viewModel.connectionState.collectAsStateWithLifecycle()
            val updatingSubs by viewModel.updatingSubs.collectAsStateWithLifecycle()
            val testingDelays by viewModel.testingDelays.collectAsStateWithLifecycle()
            val updatingGeo by viewModel.updatingGeo.collectAsStateWithLifecycle()
            val geoStatus by viewModel.geoStatus.collectAsStateWithLifecycle()
            val installedApps by viewModel.installedApps.collectAsStateWithLifecycle()
            val bannerMessage by viewModel.bannerMessage.collectAsStateWithLifecycle()
            val pendingVpnPerm by viewModel.pendingVpnPermission.collectAsStateWithLifecycle()
            val stateLoaded by viewModel.stateLoaded.collectAsStateWithLifecycle()
            val bootStage by viewModel.bootStage.collectAsStateWithLifecycle()
            val pulseState by viewModel.pulseState.collectAsStateWithLifecycle()
            val settingsChanged by viewModel.settingsChangedWhileConnected.collectAsStateWithLifecycle()
            val nodeIdToProxyName by viewModel.nodeIdToProxyName.collectAsStateWithLifecycle()
            val effectiveGraphicsQuality by viewModel.effectiveGraphicsQuality.collectAsStateWithLifecycle()
            val connections by viewModel.connections.collectAsStateWithLifecycle()
            val leakAudit by viewModel.leakAudit.collectAsStateWithLifecycle()
            val leakAuditRunning by viewModel.leakAuditRunning.collectAsStateWithLifecycle()
            val nodeHealthMap by viewModel.nodeHealthMap.collectAsStateWithLifecycle()
            val pinnedNodeOrder by viewModel.pinnedNodeOrder.collectAsStateWithLifecycle()
            val exitIp by viewModel.exitIp.collectAsStateWithLifecycle()
            val exitIpLoading by viewModel.exitIpLoading.collectAsStateWithLifecycle()
            val exitIpError by viewModel.exitIpError.collectAsStateWithLifecycle()
            val killSwitchStatus by viewModel.killSwitchStatus.collectAsStateWithLifecycle()
            val isNetworkUnmetered by viewModel.isNetworkUnmetered.collectAsStateWithLifecycle()
            val transferCheckStatus by viewModel.transferCheckStatus.collectAsStateWithLifecycle()
            val transferCheckRunning by viewModel.transferCheckRunning.collectAsStateWithLifecycle()

            val vpnPermLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.StartActivityForResult()
            ) { result ->
                viewModel.onVpnPermissionResult(result.resultCode == Activity.RESULT_OK)
            }

            val notifLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { _ -> }

            val context = LocalContext.current
            LaunchedEffect(Unit) {
                viewModel.registerPowerSaveObservers()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val granted = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.POST_NOTIFICATIONS,
                    ) == PackageManager.PERMISSION_GRANTED
                    if (!granted) {
                        notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
            }
            LaunchedEffect(stateLoaded) {
                if (stateLoaded && stored.settings.autoConnectOnLaunch && stored.nodes.isNotEmpty()) {
                    viewModel.connectSelected()
                }
            }

            LaunchedEffect(pendingVpnPerm) {
                pendingVpnPerm?.let { vpnPermLauncher.launch(it) }
            }

            LaunchedEffect(bannerMessage) {
                if (bannerMessage != null) {
                    delay(3400L)
                    viewModel.clearBanner()
                }
            }

            LaunchedEffect(stored.settings.darkMode) {
                val barStyle = if (stored.settings.darkMode) {
                    SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(
                        android.graphics.Color.TRANSPARENT,
                        android.graphics.Color.TRANSPARENT,
                    )
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle,
                )
            }

            val activeBackdropPreset = if (stored.settings.opticalUiEnabled) {
                stored.settings.opticalBackdropPreset
            } else {
                stored.settings.backdropPreset
            }
            ProvideAstatHaptics(enabled = stored.settings.hapticsEnabled) {
                AstatTheme(
                    darkTheme = stored.settings.darkMode,
                    backdropPreset = activeBackdropPreset,
                    backdropHueShift = stored.settings.backdropHueShift,
                    backdropSaturation = stored.settings.backdropSaturation,
                    opticalUiEnabled = stored.settings.opticalUiEnabled,
                    fluteStrength = stored.settings.fluteStrength / 100f,
                ) {
                    val haptics = LocalAstatHaptics.current
                    var currentTab by rememberSaveable { mutableStateOf("home") }
                    var trafficInitialSubTab by rememberSaveable { mutableIntStateOf(0) }
                    var showMinigames by rememberSaveable { mutableStateOf(false) }
                    var showPulse by rememberSaveable { mutableStateOf(false) }
                    var onboardingDismissed by rememberSaveable { mutableStateOf(false) }
                    var whatsNewDismissed by rememberSaveable { mutableStateOf(false) }
                    var powerButtonCenter by remember { mutableStateOf(Offset.Zero) }
                    val fullRipple = remember { Animatable(1f) }
                    val prevConnRef = remember { arrayOf<ConnectionState?>(null) }

                    LaunchedEffect(rootConnection) {
                        val prev = prevConnRef[0]
                        prevConnRef[0] = rootConnection
                        if (prev != null && prev != rootConnection) {
                            when (rootConnection) {
                                ConnectionState.Connecting -> haptics.connectStart()
                                ConnectionState.Connected -> haptics.connectSuccess()
                                ConnectionState.Disconnected -> {
                                    if (prev == ConnectionState.Connected || prev == ConnectionState.Disconnecting) {
                                        haptics.disconnect()
                                    }
                                }
                                is ConnectionState.Error -> haptics.error()
                                ConnectionState.Disconnecting -> Unit
                            }
                        }
                        if (rootConnection == ConnectionState.Connected && prev != null && prev != ConnectionState.Connected) {
                            fullRipple.snapTo(0f)
                            fullRipple.animateTo(
                                targetValue = 1f,
                                animationSpec = tween(
                                    durationMillis = 1350,
                                    easing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f),
                                ),
                            )
                        }
                    }

                    val navItems = remember {
                        listOf(
                            NavBarItem("home", "Главная", Icons.Default.Home),
                            NavBarItem("servers", "Серверы", Icons.Default.Dns),
                            NavBarItem("traffic", "Трафик", Icons.Default.DataUsage),
                            NavBarItem("settings", "Настройки", Icons.Default.Settings),
                        )
                    }

                    val glassBackdropState = rememberGlassBackdropState()
                    val tiltSpecularState = rememberTiltSpecularState(
                        enabled = effectiveGraphicsQuality == GraphicsQuality.HIGH,
                    )

                    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                        val widthClass = widthClassFor(maxWidth)
                        val useRail = widthClass != AstatWidthClass.COMPACT

                        CompositionLocalProvider(
                            LocalGlassBackdropState provides glassBackdropState,
                            LocalAstatWidthClass provides widthClass,
                            LocalEffectiveGraphicsQuality provides effectiveGraphicsQuality,
                            LocalTiltSpecularState provides tiltSpecularState,
                        ) {
                            Box(modifier = Modifier.fillMaxSize()) {
                                GlassSculptureBackdrop(
                                    dark = stored.settings.darkMode,
                                    preset = activeBackdropPreset,
                                    connected = rootConnection == ConnectionState.Connected,
                                    connecting = rootConnection == ConnectionState.Connecting,
                                    opticalV2 = stored.settings.opticalUiEnabled,
                                    graphicsQuality = effectiveGraphicsQuality,
                                    rippleProgress = fullRipple.value,
                                    rippleOrigin = powerButtonCenter,
                                    backdropState = glassBackdropState,
                                    intensity = stored.settings.backdropIntensity,
                                    hueShift = stored.settings.backdropHueShift,
                                    saturation = stored.settings.backdropSaturation,
                                    speed = stored.settings.backdropSpeed,
                                    backdropShape = stored.settings.backdropShape,
                                )

                                val tabOrder = remember { listOf("home", "servers", "traffic", "settings") }
                                val opticalV2 = stored.settings.opticalUiEnabled
                                val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
                                val pagesContent: @Composable (Modifier) -> Unit = { contentMod ->
                                    AnimatedContent(
                                        targetState = currentTab,
                                        transitionSpec = {
                                            val fromIdx = tabOrder.indexOf(initialState)
                                            val toIdx = tabOrder.indexOf(targetState)
                                            val dir = if (toIdx >= fromIdx) 1 else -1
                                            if (opticalV2) {
                                                (fadeIn(tween(260)) + slideInVertically(tween(290)) { (it * 0.025f * dir).toInt() }) togetherWith
                                                    (fadeOut(tween(150)) + slideOutVertically(tween(180)) { (-it * 0.02f * dir).toInt() })
                                            } else {
                                                (slideInHorizontally(
                                                    animationSpec = AstatMotion.spatialDefault(),
                                                    initialOffsetX = { fullWidth -> (fullWidth * 0.10f * dir).toInt() },
                                                ) + fadeIn(AstatMotion.effectsFast())) togetherWith (slideOutHorizontally(
                                                    animationSpec = AstatMotion.spatialDefault(),
                                                    targetOffsetX = { fullWidth -> (-fullWidth * 0.08f * dir).toInt() },
                                                ) + fadeOut(tween(120)))
                                            }
                                        },
                                        modifier = contentMod,
                                        label = "main_tab_transition",
                                    ) { activeTab ->
                                        when (activeTab) {
                                            "home" -> HomeScreen(
                                                stored = stored,
                                                runtimeFlow = viewModel.runtimeState,
                                                testingDelays = testingDelays,
                                                settingsChangedWhileConnected = settingsChanged,
                                                nodeIdToProxyName = nodeIdToProxyName,
                                                nodeHealthMap = nodeHealthMap,
                                                exitIp = exitIp,
                                                exitIpLoading = exitIpLoading,
                                                exitIpError = exitIpError,
                                                onConnectToggle = { viewModel.connectOrDisconnect() },
                                                onRestartCore = { viewModel.restartConnection() },
                                                onReconnect = { viewModel.reconnectCurrent() },
                                                onToggleSmartRu = { on ->
                                                    viewModel.setRoutingMode(if (on) RoutingMode.ALL_EXCEPT_RU else RoutingMode.GLOBAL)
                                                },
                                                onSetRoutingMode = { viewModel.setRoutingMode(it) },
                                                onSetAutoGoal = { viewModel.setAutoGoal(it) },
                                                onSwitchToAuto = { viewModel.switchToAutoProxy() },
                                                onCheckExitIp = { viewModel.checkExitIp() },
                                                onToggleFavorite = { viewModel.toggleFavorite(it) },
                                                onTestDelays = { viewModel.testAllDelays() },
                                                onOpenServers = { currentTab = "servers" },
                                                onOpenTraffic = {
                                                    trafficInitialSubTab = 0
                                                    currentTab = "traffic"
                                                },
                                                onOpenSplitTunneling = {
                                                    trafficInitialSubTab = 2
                                                    currentTab = "traffic"
                                                },
                                                onOpenSettings = { currentTab = "settings" },
                                                onOpenMinigames = { showMinigames = true },
                                                onOpenPulse = { showPulse = true },
                                                onPowerButtonPositioned = { powerButtonCenter = it },
                                                lastPulseScore = pulseState.verdict?.score,
                                            )
                                            "servers" -> ServersScreen(
                                                stored = stored,
                                                runtimeFlow = viewModel.runtimeState,
                                                updatingSubs = updatingSubs,
                                                testingDelays = testingDelays,
                                                compactList = stored.settings.compactServerList,
                                                nodeIdToProxyName = nodeIdToProxyName,
                                                nodeHealthMap = nodeHealthMap,
                                                pinnedNodeOrder = pinnedNodeOrder,
                                                onSelectServer = { viewModel.selectServer(it) },
                                                onToggleFavorite = { viewModel.toggleFavorite(it) },
                                                onDeleteServer = { viewModel.deleteServer(it) },
                                                onAddSubscription = { n, u -> viewModel.addSubscription(n, u) },
                                                onImportRaw = { viewModel.importTextOrUrl(it) },
                                                onRefreshSub = { viewModel.refreshSubscription(it) },
                                                onRefreshAllSubs = { viewModel.refreshAllSubscriptions() },
                                                onDeleteSub = { viewModel.deleteSubscription(it) },
                                                onTestAllDelays = { viewModel.testAllDelays() },
                                                onToggleCompactList = { viewModel.setCompactServerList(it) },
                                                onConnectFastest = { viewModel.connectToFastest() },
                                                onSetServerSortMode = { viewModel.setServerSortMode(it) },
                                            )
                                            "traffic" -> TrafficScreen(
                                                stored = stored,
                                                runtimeFlow = viewModel.runtimeState,
                                                installedApps = installedApps,
                                                connections = connections,
                                                initialSubTab = trafficInitialSubTab,
                                                onSetSplitMode = { viewModel.setSplitTunnelMode(it) },
                                                onToggleAppSplit = { viewModel.toggleSplitTunnelPackage(it) },
                                                onRefreshConnections = { viewModel.refreshConnections() },
                                                onCloseConnection = { viewModel.closeConnection(it) },
                                                onCloseAllConnections = { viewModel.closeAllConnections() },
                                                onAddCustomRule = { viewModel.addCustomRule(it) },
                                            )
                                            "settings" -> SettingsScreen(
                                                stored = stored,
                                                geoStatus = geoStatus,
                                                updatingGeo = updatingGeo,
                                                coreVersion = viewModel.coreVersion,
                                                logsFlow = viewModel.logs,
                                                effectiveGraphicsQuality = effectiveGraphicsQuality,
                                                killSwitchStatus = killSwitchStatus,
                                                isNetworkUnmetered = isNetworkUnmetered,
                                                transferCheckStatus = transferCheckStatus,
                                                transferCheckRunning = transferCheckRunning,
                                                onSetDarkMode = { viewModel.setDarkMode(it) },
                                                onSetOpticalUiEnabled = { viewModel.setOpticalUiEnabled(it) },
                                                onSetFluteStrength = { viewModel.setFluteStrength(it) },
                                                onSetBackdropPreset = { viewModel.setBackdropPreset(it) },
                                                onSetBackdropShape = { viewModel.setBackdropShape(it) },
                                                onSetBackdropIntensity = { viewModel.setBackdropIntensity(it) },
                                                onSetBackdropHueShift = { viewModel.setBackdropHueShift(it) },
                                                onSetBackdropSaturation = { viewModel.setBackdropSaturation(it) },
                                                onSetBackdropSpeed = { viewModel.setBackdropSpeed(it) },
                                                onResetBackdropTuning = { viewModel.resetBackdropTuning() },
                                                onSetHapticsEnabled = { viewModel.setHapticsEnabled(it) },
                                                onSetGraphicsQuality = { viewModel.setGraphicsQuality(it) },
                                                onSetCompactServerList = { viewModel.setCompactServerList(it) },
                                                onSetAutoConnect = { viewModel.setAutoConnect(it) },
                                                onSetAutoFailover = { viewModel.setAutoPingFailover(it) },
                                                onSetRoutingMode = { viewModel.setRoutingMode(it) },
                                                onSetTunStack = { viewModel.setTunStack(it) },
                                                onSetPerfProfile = { viewModel.setPerfProfile(it) },
                                                onSetIpv6 = { viewModel.setIpv6Enabled(it) },
                                                onSetBypassLan = { viewModel.setBypassLan(it) },
                                                onSetSendDeviceIdentity = { viewModel.setSendDeviceIdentity(it) },
                                                onSetRejectInsecureTls = { viewModel.setRejectInsecureTls(it) },
                                                onSetAllowInsecureHttpSubscriptions = { viewModel.setAllowInsecureHttpSubscriptions(it) },
                                                onSetAutoUpdateSubscriptions = { viewModel.setAutoUpdateSubscriptions(it) },
                                                onSetAdblockEnabled = { viewModel.setAdblockEnabled(it) },
                                                onSetDnsPreset = { viewModel.setDnsPreset(it) },
                                                onSetCustomDnsUrl = { viewModel.setCustomDnsUrl(it) },
                                                onSetFakeIpEnabled = { viewModel.setFakeIpEnabled(it) },
                                                onSetUseMrsRules = { viewModel.setUseMrsRules(it) },
                                                onSetClientFingerprint = { viewModel.setClientFingerprint(it) },
                                                onSetAutoFastestEnabled = { viewModel.setAutoFastestEnabled(it) },
                                                onSetAutoGoal = { viewModel.setAutoGoal(it) },
                                                onSetTransferCheckEnabled = { viewModel.setTransferCheckEnabled(it) },
                                                onRunTransferCheck = { viewModel.runOptInTransferCheck() },
                                                onSetFixedMixedPortEnabled = { viewModel.setFixedMixedPortEnabled(it) },
                                                onSetFixedMixedPort = { viewModel.setFixedMixedPort(it) },
                                                onSetAllowLan = { viewModel.setAllowLan(it) },
                                                onSetLanProxyPassword = { viewModel.setLanProxyPassword(it) },
                                                onGenerateLanPassword = { viewModel.generateLanProxyPassword() },
                                                onSetFragmentEnabled = { viewModel.setFragmentEnabled(it) },
                                                onSetFragmentLength = { viewModel.setFragmentLength(it) },
                                                onSetFragmentDelay = { viewModel.setFragmentDelay(it) },
                                                onSetFragmentMaxSplit = { viewModel.setFragmentMaxSplit(it) },
                                                onSetSingMuxEnabled = { viewModel.setSingMuxEnabled(it) },
                                                onSetSingMuxProtocol = { viewModel.setSingMuxProtocol(it) },
                                                onSetSingMuxMaxConnections = { viewModel.setSingMuxMaxConnections(it) },
                                                onSetSingMuxOnlyTcp = { viewModel.setSingMuxOnlyTcp(it) },
                                                onSetKillSwitchEnabled = { viewModel.setKillSwitchEnabled(it) },
                                                onAddCustomRule = { viewModel.addCustomRule(it) },
                                                onRemoveCustomRule = { viewModel.removeCustomRule(it) },
                                                onExportBackup = { uri, pass -> viewModel.exportBackup(uri, pass) },
                                                onImportBackup = { uri, pass -> viewModel.importBackup(uri, pass) },
                                                onUpdateGeo = { viewModel.updateGeoDatabases() },
                                                onOpenSplitTunneling = {
                                                    trafficInitialSubTab = 2
                                                    currentTab = "traffic"
                                                },
                                            )
                                        }
                                    }
                                }

                                if (useRail) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .statusBarsPadding()
                                            .navigationBarsPadding()
                                            .displayCutoutPadding()
                                            .imePadding(),
                                    ) {
                                        FrostedNavRail(
                                            items = navItems,
                                            selectedId = currentTab,
                                            onSelect = {
                                                if (it == "traffic") trafficInitialSubTab = 0
                                                currentTab = it
                                            },
                                            modifier = Modifier
                                                .fillMaxHeight()
                                                .padding(start = 14.dp, top = 12.dp, bottom = 14.dp),
                                        )
                                        pagesContent(
                                            Modifier
                                                .weight(1f)
                                                .fillMaxHeight(),
                                        )
                                    }
                                } else {
                                    pagesContent(
                                        Modifier
                                            .fillMaxSize()
                                            .statusBarsPadding()
                                            .displayCutoutPadding()
                                            .imePadding(),
                                    )
                                    if (!imeVisible) {
                                        FrostedBottomBar(
                                            items = navItems,
                                            selectedId = currentTab,
                                            onSelect = {
                                                if (it == "traffic") trafficInitialSubTab = 0
                                                currentTab = it
                                            },
                                            modifier = Modifier
                                                .align(Alignment.BottomCenter)
                                                .navigationBarsPadding()
                                                .displayCutoutPadding()
                                                .padding(horizontal = 16.dp, vertical = 6.dp),
                                        )
                                    }
                                }

                                AnimatedVisibility(
                                    visible = bannerMessage != null,
                                    enter = slideInVertically(
                                        animationSpec = AstatMotion.spatialDefault(),
                                        initialOffsetY = { -it },
                                    ) + fadeIn(AstatMotion.effectsFast()),
                                    exit = slideOutVertically(
                                        animationSpec = AstatMotion.spatialFast(),
                                        targetOffsetY = { -it },
                                    ) + fadeOut(AstatMotion.effectsFast()),
                                    modifier = Modifier
                                        .align(Alignment.TopCenter)
                                        .statusBarsPadding()
                                        .widthIn(max = 520.dp)
                                        .padding(horizontal = 16.dp, vertical = 10.dp),
                                ) {
                                    bannerMessage?.let { msg ->
                                        BannerToast(
                                            message = msg,
                                            onDismiss = { viewModel.clearBanner() },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (showMinigames) {
                        MinigamesModal(
                            initialTab = MinigameTab.BLAST,
                            records = stored.records,
                            onRecords = { viewModel.updateRecords(it) },
                            onDismiss = { showMinigames = false },
                        )
                    }

                    val showOnboarding = stateLoaded && stored.settings.lastSeenVersion == null && !onboardingDismissed
                    val showWhatsNew = stateLoaded && !showOnboarding &&
                        isVersionBefore(stored.settings.lastSeenVersion, BuildConfig.VERSION_NAME) &&
                        !whatsNewDismissed

                    if (showOnboarding) {
                        OnboardingModal(
                            settings = stored.settings,
                            onSetDarkMode = { viewModel.setDarkMode(it) },
                            onSetBackdropPreset = { viewModel.setBackdropPreset(it) },
                            onImportUriOrSub = { viewModel.importTextOrUrl(it) },
                            onFinish = {
                                onboardingDismissed = true
                                viewModel.markVersionSeen(AppBrand.RELEASE_VERSION)
                            },
                            onLaunchPulse = {
                                onboardingDismissed = true
                                viewModel.markVersionSeen(AppBrand.RELEASE_VERSION)
                                showPulse = true
                            },
                        )
                    } else if (showWhatsNew) {
                        WhatsNewModal(
                            onClose = {
                                whatsNewDismissed = true
                                viewModel.markVersionSeen(AppBrand.RELEASE_VERSION)
                            },
                            onLaunchPulse = {
                                whatsNewDismissed = true
                                viewModel.markVersionSeen(AppBrand.RELEASE_VERSION)
                                showPulse = true
                            },
                        )
                    }

                    if (showPulse) {
                        PulseDiagnosticModal(
                            pulse = pulseState,
                            isConnected = rootConnection == ConnectionState.Connected,
                            routingMode = stored.settings.routingMode,
                            leakAudit = leakAudit,
                            leakAuditRunning = leakAuditRunning,
                            onRunLeakAudit = { viewModel.runLeakAudit() },
                            onRunBaseline = { viewModel.runPulseBaseline(true) },
                            onRunActive = { viewModel.runPulseActive() },
                            onCancel = { viewModel.cancelPulse() },
                            onReset = { viewModel.resetPulse() },
                            onSwitchNode = { currentTab = "servers" },
                            onEnableSmartRu = { viewModel.setRoutingMode(RoutingMode.ALL_EXCEPT_RU) },
                            onDismiss = { showPulse = false },
                        )
                    }

                    val updateState by AppUpdater.state.collectAsStateWithLifecycle()
                    UpdateDialog(updateState)

                    AnimatedVisibility(
                        visible = !stateLoaded,
                        enter = fadeIn(tween(120)),
                        exit = fadeOut(tween(240)),
                    ) {
                        AstatLoadingScreen(stageText = bootStage)
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        RelayVpnService.setUiForeground(true)
        viewModel.onAppResume()
        AppUpdater.checkOnLaunch(applicationContext)
    }

    override fun onStop() {
        viewModel.onAppPause()
        RelayVpnService.setUiForeground(false)
        super.onStop()
    }
}

@Composable
private fun AstatLoadingScreen(stageText: String) {
    val pulseTransition = rememberInfiniteTransition(label = "astat_boot_pulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "boot_alpha",
    )
    val pulseScale by pulseTransition.animateFloat(
        initialValue = 0.90f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "boot_scale",
    )
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF07090F)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.padding(24.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .graphicsLayer {
                        scaleX = pulseScale
                        scaleY = pulseScale
                        alpha = pulseAlpha
                    }
                    .clip(CircleShape)
                    .background(Color(0xFF38BDF8).copy(alpha = 0.14f))
                    .border(1.dp, Color(0xFF38BDF8).copy(alpha = 0.55f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF38BDF8)),
                )
            }
            Text(
                text = "astat^core",
                fontFamily = UnboundedFamily,
                fontWeight = FontWeight.SemiBold,
                fontSize = 22.sp,
                color = Color(0xFFF1F5F9),
            )
            Text(
                text = stageText,
                fontFamily = GolosFamily,
                fontWeight = FontWeight.Normal,
                fontSize = 13.sp,
                color = Color(0xFF94A3B8),
            )
        }
    }
}

@Composable
private fun BannerToast(
    message: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = LocalRelayColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(colors.modal)
            .border(0.75.dp, colors.accent.copy(alpha = 0.36f), RoundedCornerShape(16.dp))
            .clickable(onClick = onDismiss)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = message,
            fontFamily = GolosFamily,
            fontWeight = FontWeight.Medium,
            fontSize = 12.5.sp,
            color = colors.text1,
        )
    }
}
