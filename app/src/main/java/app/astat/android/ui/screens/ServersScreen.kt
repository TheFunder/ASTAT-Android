package app.astat.android.ui.screens

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material.icons.filled.ViewStream
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.astat.android.core.ErrorHumanizer
import app.astat.android.core.ErrorKind
import app.astat.android.core.HealthHelper
import app.astat.android.data.ConnectionState
import app.astat.android.data.Formatters
import app.astat.android.data.NodeHealth
import app.astat.android.data.ServerHealthFilter
import app.astat.android.data.ServerNode
import app.astat.android.data.ServerSortMode
import app.astat.android.data.StoredRelayState
import app.astat.android.data.Subscription
import app.astat.android.ui.components.AstatWidthClass
import app.astat.android.ui.components.FrostedCard
import app.astat.android.ui.components.FrostedChip
import app.astat.android.ui.components.FrostedNested
import app.astat.android.ui.components.FrostedPillSwitch
import app.astat.android.ui.components.LocalAstatWidthClass
import app.astat.android.ui.components.PredictiveBackDialogContainer
import app.astat.android.ui.components.QrScannerDialog
import app.astat.android.ui.components.SectionLabel
import app.astat.android.ui.components.StatusStateCard
import app.astat.android.ui.components.bounceClickable
import app.astat.android.ui.haptics.HapticKind
import app.astat.android.ui.haptics.LocalAstatHaptics
import app.astat.android.ui.theme.AstatMotion
import app.astat.android.ui.theme.GolosFamily
import app.astat.android.ui.theme.LocalRelayColors
import app.astat.android.ui.theme.MonoFamily
import app.astat.android.ui.theme.UnboundedFamily
import app.astat.android.vpn.RelayRuntimeState
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class ServerConnSlice(
    val connectionState: ConnectionState,
    val activeNodeId: String?,
    val activeProxyName: String,
    val inUseNodeIds: Set<String> = emptySet(),
)

@Composable
fun ServersScreen(
    stored: StoredRelayState,
    runtimeFlow: StateFlow<RelayRuntimeState>,
    updatingSubs: Boolean,
    testingDelays: Boolean,
    compactList: Boolean = stored.settings.compactServerList,
    nodeIdToProxyName: Map<String, String> = emptyMap(),
    nodeHealthMap: Map<String, NodeHealth> = emptyMap(),
    pinnedNodeOrder: List<String>? = null,
    onSelectServer: (String) -> Unit,
    onToggleFavorite: (String) -> Unit,
    onDeleteServer: (String) -> Unit,
    onAddSubscription: (String, String) -> Unit,
    onImportRaw: (String) -> Unit,
    onRefreshSub: (String) -> Unit,
    onRefreshAllSubs: () -> Unit,
    onDeleteSub: (String) -> Unit,
    onTestAllDelays: () -> Unit,
    onToggleCompactList: (Boolean) -> Unit = {},
    onConnectFastest: () -> Unit = {},
    onSetServerSortMode: (ServerSortMode) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = LocalRelayColors.current
    val widthClass = LocalAstatWidthClass.current
    val haptics = LocalAstatHaptics.current
    val columns = if (widthClass == AstatWidthClass.COMPACT) 1 else 2
    val bottomInset = if (widthClass == AstatWidthClass.COMPACT) 108.dp else 24.dp

    val initialConn = remember(runtimeFlow) {
        val v = runtimeFlow.value
        ServerConnSlice(v.connectionState, v.activeNodeId, v.activeProxyName, v.inUseNodeIds)
    }
    val runtimeConn by remember(runtimeFlow) {
        runtimeFlow.map {
            ServerConnSlice(it.connectionState, it.activeNodeId, it.activeProxyName, it.inUseNodeIds)
        }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = initialConn)

    val liveNodeId = remember(runtimeConn, nodeIdToProxyName) {
        if (runtimeConn.connectionState != ConnectionState.Connected) null
        else runtimeConn.activeNodeId ?: nodeIdToProxyName.entries.firstOrNull { it.value == runtimeConn.activeProxyName }?.key
    }
    val inUseIds = if (runtimeConn.connectionState == ConnectionState.Connected) runtimeConn.inUseNodeIds else emptySet()

    var search by rememberSaveable { mutableStateOf("") }
    var activeGroup by rememberSaveable { mutableStateOf("Все") }
    var healthFilter by rememberSaveable { mutableStateOf(ServerHealthFilter.ALL) }
    val sortMode = remember(stored.settings.serverSortMode) {
        ServerSortMode.entries.firstOrNull { it.id == stored.settings.serverSortMode } ?: ServerSortMode.DEFAULT
    }
    var showAddDialog by rememberSaveable { mutableStateOf(false) }
    var showQrScanner by rememberSaveable { mutableStateOf(false) }
    var pendingDeleteSub by remember { mutableStateOf<Subscription?>(null) }
    var pendingDeleteNode by remember { mutableStateOf<ServerNode?>(null) }

    val healthSummary = remember(stored.nodes, nodeHealthMap) {
        HealthHelper.computeSummary(stored.nodes, nodeHealthMap)
    }

    val favIds = remember(stored.settings.favoriteServerIds) {
        stored.settings.favoriteServerIds.toSet()
    }

    val fastestNode = remember(stored.nodes) {
        stored.nodes.filter { (it.delayMs ?: 0) > 0 }.minByOrNull { it.delayMs ?: Int.MAX_VALUE }
    }

    val groups = remember(stored.nodes, favIds) {
        buildList {
            add("Все")
            if (favIds.isNotEmpty()) add("Избранное")
            stored.nodes.mapNotNull { it.group.takeIf { g -> g.isNotBlank() } }.distinct().forEach { add(it) }
        }
    }

    val safeGroup = if (activeGroup in groups) activeGroup else "Все"
    val query = search.trim().lowercase()

    val filtered = remember(stored.nodes, safeGroup, query, favIds, sortMode, healthFilter, nodeHealthMap, pinnedNodeOrder) {
        val groupAndSearch = stored.nodes.filter { node ->
            val groupOk = when (safeGroup) {
                "Все" -> true
                "Избранное" -> node.id in favIds
                else -> node.group == safeGroup
            }
            if (!groupOk) return@filter false
            if (query.isEmpty()) return@filter true
            val clean = Formatters.cleanNodeName(node.name, node.countryCode).lowercase()
            clean.contains(query) ||
                node.name.lowercase().contains(query) ||
                node.server.lowercase().contains(query) ||
                Formatters.protocolChip(node).lowercase().contains(query) ||
                node.group.lowercase().contains(query)
        }
        val base = HealthHelper.filterByHealth(groupAndSearch, nodeHealthMap, healthFilter)
        if (!pinnedNodeOrder.isNullOrEmpty()) {
            HealthHelper.applyPinnedOrder(base, pinnedNodeOrder)
        } else {
            when (sortMode) {
                ServerSortMode.DEFAULT -> base
                ServerSortMode.PING -> base.sortedWith(
                    compareBy<ServerNode> { node ->
                        when (val h = HealthHelper.healthOf(node, nodeHealthMap)) {
                            is NodeHealth.Alive -> h.delayMs
                            is NodeHealth.Cached -> 20_000 + h.delayMs
                            NodeHealth.Testing -> 50_000
                            NodeHealth.Untested -> 60_000
                            is NodeHealth.Dead -> Int.MAX_VALUE
                        }
                    }.thenBy { Formatters.cleanNodeName(it.name, it.countryCode).lowercase() },
                )
                ServerSortMode.NAME -> base.sortedBy {
                    Formatters.cleanNodeName(it.name, it.countryCode).lowercase()
                }
                ServerSortMode.PROTOCOL -> base.sortedWith(
                    compareBy<ServerNode> { Formatters.protocolChip(it) }
                        .thenBy { Formatters.cleanNodeName(it.name, it.countryCode).lowercase() },
                )
            }
        }
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            modifier = Modifier
                .widthIn(max = 1040.dp)
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            contentPadding = PaddingValues(top = 12.dp, bottom = bottomInset),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(span = { GridItemSpan(columns) }) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "Серверы",
                            fontFamily = UnboundedFamily,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 20.sp,
                            color = colors.text1,
                            maxLines = 1,
                            softWrap = false,
                        )
                        Text(
                            text = if (stored.nodes.isEmpty()) {
                                "Серверов: 0 · Подписок: ${stored.subscriptions.size}"
                            } else {
                                healthSummary.summaryText()
                            },
                            fontFamily = MonoFamily,
                            fontSize = 11.sp,
                            color = colors.text2,
                            maxLines = 1,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                        )
                        if (stored.nodes.isNotEmpty()) {
                            Spacer(Modifier.height(6.dp))
                            StackedHealthBar(
                                alive = healthSummary.alive,
                                cached = healthSummary.cached,
                                testing = healthSummary.testing,
                                dead = healthSummary.dead,
                                total = healthSummary.total,
                            )
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SmallGlassAction(
                            icon = Icons.Default.Speed,
                            label = if (testingDelays) "..." else "Пинг",
                            busy = testingDelays,
                            enabled = stored.nodes.isNotEmpty() && !testingDelays,
                            onClick = onTestAllDelays,
                        )
                        if (stored.subscriptions.isNotEmpty()) {
                            SmallGlassAction(
                                icon = Icons.Default.Refresh,
                                label = if (updatingSubs) "..." else "Обновить",
                                busy = updatingSubs,
                                enabled = !updatingSubs,
                                onClick = onRefreshAllSubs,
                            )
                        }
                        SmallGlassAction(
                            icon = if (compactList) Icons.Default.ViewAgenda else Icons.Default.ViewStream,
                            label = if (compactList) "Компактно" else "Удобно",
                            busy = false,
                            enabled = true,
                            onClick = { onToggleCompactList(!compactList) },
                        )
                        SmallGlassAction(
                            icon = Icons.Default.QrCodeScanner,
                            label = "QR",
                            busy = false,
                            enabled = true,
                            onClick = { showQrScanner = true },
                        )
                        SmallAccentAction(
                            icon = Icons.Default.Add,
                            label = "Добавить",
                            onClick = { showAddDialog = true },
                        )
                    }
                }
            }

            if (stored.subscriptions.isNotEmpty()) {
                item(span = { GridItemSpan(columns) }) {
                    FrostedCard(radius = 24.dp, contentPadding = PaddingValues(14.dp)) {
                        SectionLabel("Подписки")
                        Spacer(Modifier.height(8.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            stored.subscriptions.forEach { sub ->
                                SubscriptionItemRow(
                                    sub = sub,
                                    updating = updatingSubs,
                                    onRefresh = { onRefreshSub(sub.id) },
                                    onDelete = { pendingDeleteSub = sub },
                                )
                            }
                        }
                    }
                }
            }

            item(span = { GridItemSpan(columns) }) {
                FrostedCard(radius = 24.dp, contentPadding = PaddingValues(14.dp)) {
                    OutlinedTextField(
                        value = search,
                        onValueChange = { search = it },
                        singleLine = true,
                        placeholder = {
                            Text(
                                "Поиск сервера, хоста, протокола...",
                                fontFamily = GolosFamily,
                                fontSize = 13.sp,
                                color = colors.textMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        leadingIcon = {
                            Icon(Icons.Default.Search, contentDescription = null, tint = colors.textMuted, modifier = Modifier.size(18.dp))
                        },
                        trailingIcon = {
                            if (search.isNotEmpty()) {
                                IconButton(onClick = {
                                    haptics.tick()
                                    search = ""
                                }) {
                                    Icon(Icons.Default.Close, contentDescription = "Очистить", tint = colors.textMuted, modifier = Modifier.size(16.dp))
                                }
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = colors.input,
                            unfocusedContainerColor = colors.input,
                            focusedBorderColor = colors.accent,
                            unfocusedBorderColor = colors.glassBorder,
                            focusedTextColor = colors.text1,
                            unfocusedTextColor = colors.text1,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        FrostedPillSwitch(
                            options = ServerSortMode.entries.map { it to it.label },
                            selected = sortMode,
                            onSelect = onSetServerSortMode,
                        )
                        if (fastestNode != null) {
                            val shape = RoundedCornerShape(12.dp)
                            Row(
                                modifier = Modifier
                                    .clip(shape)
                                    .background(colors.accentSoft)
                                    .border(0.75.dp, colors.accent.copy(alpha = 0.35f), shape)
                                    .bounceClickable(scaleTarget = 0.96f, hapticKind = HapticKind.TAP) {
                                        onConnectFastest()
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Bolt,
                                    contentDescription = null,
                                    tint = colors.accent,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = "Самый быстрый · ${fastestNode.delayMs} ms",
                                    fontFamily = GolosFamily,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 11.5.sp,
                                    color = colors.accent,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    Box(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                        FrostedPillSwitch(
                            options = ServerHealthFilter.entries.map { it to it.label },
                            selected = healthFilter,
                            onSelect = { healthFilter = it },
                        )
                    }

                    if (groups.size > 1) {
                        Spacer(Modifier.height(10.dp))
                        Box(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                            FrostedPillSwitch(
                                options = groups.map { it to it },
                                selected = safeGroup,
                                onSelect = { activeGroup = it },
                            )
                        }
                    }
                }
            }

            if (filtered.isEmpty()) {
                item(span = { GridItemSpan(columns) }) {
                    val hasSubError = stored.subscriptions.firstOrNull { !it.lastError.isNullOrBlank() }?.lastError
                    when {
                        stored.nodes.isEmpty() && hasSubError != null -> {
                            val err = ErrorHumanizer.humanize(hasSubError)
                            StatusStateCard(
                                title = err.title,
                                message = err.message,
                                kind = err.kind,
                                detail = err.detail,
                                primaryActionLabel = "Обновить подписку",
                                onPrimaryAction = onRefreshAllSubs,
                                secondaryActionLabel = "Добавить вручную",
                                onSecondaryAction = { showAddDialog = true },
                            )
                        }
                        stored.nodes.isEmpty() -> {
                            StatusStateCard(
                                title = "Серверов пока нет",
                                message = "Нажмите «Добавить», чтобы вставить подписку или ссылку сервера (VLESS, Hysteria2 / WebRTC, Trojan, SS, TUIC, WG).",
                                kind = ErrorKind.EMPTY,
                                icon = Icons.Default.Dns,
                                primaryActionLabel = "Добавить сервер",
                                onPrimaryAction = { showAddDialog = true },
                            )
                        }
                        else -> {
                            StatusStateCard(
                                title = "Ничего не найдено",
                                message = "По текущему запросу или группе подходящих серверов нет.",
                                kind = ErrorKind.EMPTY,
                                icon = Icons.Default.SearchOff,
                                primaryActionLabel = "Сбросить фильтры",
                                onPrimaryAction = {
                                    search = ""
                                    activeGroup = "Все"
                                },
                            )
                        }
                    }
                }
            } else {
                items(filtered, key = { it.id }) { node ->
                    val isSelected = stored.settings.selectedServerId == node.id
                    val isConnectedHere = liveNodeId != null && liveNodeId == node.id
                    val isInUseHere = node.id in inUseIds
                    val isFav = node.id in favIds
                    val nodeHealth = HealthHelper.healthOf(node, nodeHealthMap)
                    ServerNodeRow(
                        node = node,
                        health = nodeHealth,
                        selected = isSelected,
                        connectedHere = isConnectedHere,
                        inUse = isInUseHere,
                        favorite = isFav,
                        testing = testingDelays,
                        compact = compactList,
                        modifier = Modifier.animateItem(
                            fadeInSpec = AstatMotion.effectsDefault(),
                            placementSpec = AstatMotion.spatialDefault(),
                            fadeOutSpec = AstatMotion.effectsFast(),
                        ),
                        onClick = { onSelectServer(node.id) },
                        onToggleFav = { onToggleFavorite(node.id) },
                        onDelete = { pendingDeleteNode = node },
                    )
                }
            }
        }
    }

    if (showAddDialog) {
        AddImportDialog(
            onAddSubscription = { name, url ->
                onAddSubscription(name, url)
                showAddDialog = false
            },
            onImportRaw = { text ->
                onImportRaw(text)
                showAddDialog = false
            },
            onOpenQrScanner = {
                showAddDialog = false
                showQrScanner = true
            },
            onDismiss = { showAddDialog = false },
        )
    }

    if (showQrScanner) {
        QrScannerDialog(
            onPayloadScanned = { payload ->
                showQrScanner = false
                onImportRaw(payload)
            },
            onDismiss = { showQrScanner = false },
        )
    }

    pendingDeleteSub?.let { sub ->
        ConfirmDeleteDialog(
            title = "Удалить подписку?",
            message = "Подписка «${sub.name.ifBlank { "Подписка" }}» и все связанные с ней серверы (${sub.nodeCount}) будут удалены.",
            onConfirm = {
                onDeleteSub(sub.id)
                pendingDeleteSub = null
            },
            onDismiss = { pendingDeleteSub = null },
        )
    }

    pendingDeleteNode?.let { node ->
        ConfirmDeleteDialog(
            title = "Удалить сервер?",
            message = "Сервер «${Formatters.cleanNodeName(node.name, node.countryCode)}» будет удалён из списка.",
            onConfirm = {
                onDeleteServer(node.id)
                pendingDeleteNode = null
            },
            onDismiss = { pendingDeleteNode = null },
        )
    }
}

private fun formatExpiryBadge(expireTs: Long?): Pair<String, Int>? {
    if (expireTs == null || expireTs <= 0L) return null
    val epochMs = if (expireTs > 1_000_000_000_000L) expireTs else expireTs * 1000L
    val nowMs = System.currentTimeMillis()
    val diffDays = ((epochMs - nowMs) / 86_400_000L).toInt()
    return when {
        epochMs <= nowMs -> "Истекла" to 2
        diffDays <= 7 -> {
            val label = if (diffDays == 0) "Истекает сегодня" else "Осталось ${diffDays}д"
            label to 1
        }
        else -> {
            val formatted = SimpleDateFormat("dd.MM.yyyy", Locale.getDefault()).format(Date(epochMs))
            "До $formatted" to 0
        }
    }
}

@Composable
private fun SubscriptionItemRow(
    sub: Subscription,
    updating: Boolean,
    onRefresh: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = LocalRelayColors.current
    val haptics = LocalAstatHaptics.current
    val view = LocalView.current
    val errInfo = sub.lastError?.let { ErrorHumanizer.humanize(it) }

    FrostedNested(radius = 14.dp, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = sub.name.ifBlank { "Подписка" },
                        fontFamily = GolosFamily,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.5.sp,
                        color = colors.text1,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (sub.isMikanPanel) {
                        FrostedChip(text = "Mikan", accented = true)
                    }
                    val expiry = remember(sub.expireTs) { formatExpiryBadge(sub.expireTs) }
                    if (expiry != null) {
                        val (label, severity) = expiry
                        val expColor = when (severity) {
                            2 -> colors.danger
                            1 -> colors.warn
                            else -> colors.text2
                        }
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(expColor.copy(alpha = 0.14f))
                                .border(0.75.dp, expColor.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = label,
                                fontFamily = MonoFamily,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = expColor,
                                maxLines = 1,
                                style = TextStyle(fontFeatureSettings = "tnum"),
                            )
                        }
                    }
                    val quotaRatio = if (sub.usedBytes != null && sub.totalBytes != null && sub.totalBytes > 0L) {
                        sub.usedBytes.toFloat() / sub.totalBytes.toFloat()
                    } else 0f
                    if (quotaRatio >= 0.85f) {
                        val qColor = if (quotaRatio >= 1f) colors.danger else colors.warn
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(qColor.copy(alpha = 0.14f))
                                .border(0.75.dp, qColor.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = if (quotaRatio >= 1f) "Лимит исчерпан" else "Мало трафика",
                                fontFamily = MonoFamily,
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = qColor,
                                maxLines = 1,
                            )
                        }
                    }
                }
                if (errInfo != null) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = errInfo.message,
                        fontFamily = GolosFamily,
                        fontSize = 11.5.sp,
                        lineHeight = 15.sp,
                        color = colors.danger,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    val meta = buildString {
                        append("Серверов: ${sub.nodeCount}")
                        if (sub.usedBytes != null && sub.totalBytes != null) {
                            append(" • ${Formatters.formatBytes(sub.usedBytes)} / ${Formatters.formatBytes(sub.totalBytes)}")
                        }
                        if (!sub.updatedAt.isNullOrBlank()) {
                            append(" • ${sub.updatedAt}")
                        }
                    }
                    Text(
                        text = meta,
                        fontFamily = MonoFamily,
                        fontSize = 10.5.sp,
                        color = colors.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                    )
                }
                if (sub.usedBytes != null && sub.totalBytes != null && sub.totalBytes > 0L) {
                    Spacer(Modifier.height(5.dp))
                    val ratio = (sub.usedBytes.toFloat() / sub.totalBytes.toFloat()).coerceIn(0f, 1f)
                    LinearProgressIndicator(
                        progress = { ratio },
                        color = if (ratio >= 0.9f) colors.warn else colors.accent,
                        trackColor = colors.item,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp)
                            .clip(RoundedCornerShape(999.dp)),
                    )
                }
            }
            IconButton(
                onClick = {
                    haptics.tap(view)
                    onRefresh()
                },
                enabled = !updating,
                modifier = Modifier.size(34.dp),
            ) {
                Icon(Icons.Default.Refresh, contentDescription = "Обновить подписку", tint = colors.text1, modifier = Modifier.size(18.dp))
            }
            IconButton(
                onClick = {
                    haptics.tap(view)
                    onDelete()
                },
                modifier = Modifier.size(34.dp),
            ) {
                Icon(Icons.Default.DeleteOutline, contentDescription = "Удалить", tint = colors.danger, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun StackedHealthBar(
    alive: Int,
    cached: Int,
    testing: Int,
    dead: Int,
    total: Int,
) {
    val colors = LocalRelayColors.current
    val safeTotal = total.coerceAtLeast(1).toFloat()
    val aW = alive / safeTotal
    val cW = cached / safeTotal
    val tW = testing / safeTotal
    val dW = dead / safeTotal
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(4.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(colors.item),
    ) {
        if (aW > 0f) Box(Modifier.weight(aW).fillMaxSize().background(Color(0xFF34D399)))
        if (cW > 0f) Box(Modifier.weight(cW).fillMaxSize().background(Color(0xFF38BDF8).copy(alpha = 0.7f)))
        if (tW > 0f) Box(Modifier.weight(tW).fillMaxSize().background(colors.accent.copy(alpha = 0.5f)))
        if (dW > 0f) Box(Modifier.weight(dW).fillMaxSize().background(Color(0xFFF43F5E)))
        val rem = (1f - (aW + cW + tW + dW)).coerceAtLeast(0f)
        if (rem > 0f) Spacer(Modifier.weight(rem))
    }
}

@Composable
private fun SemanticSignalBars(health: NodeHealth) {
    val colors = LocalRelayColors.current
    val activeBars = when (health) {
        is NodeHealth.Alive -> when {
            health.delayMs < 90 -> 4
            health.delayMs < 150 -> 3
            health.delayMs < 260 -> 2
            else -> 1
        }
        is NodeHealth.Cached -> when {
            health.delayMs < 130 -> 3
            health.delayMs < 260 -> 2
            else -> 1
        }
        is NodeHealth.Dead, NodeHealth.Testing, NodeHealth.Untested -> 0
    }
    val barColor = when (health) {
        is NodeHealth.Alive -> when {
            health.delayMs < 130 -> Color(0xFF34D399)
            health.delayMs < 260 -> Color(0xFFFBBF24)
            else -> Color(0xFFF43F5E)
        }
        is NodeHealth.Cached -> Color(0xFF38BDF8).copy(alpha = 0.72f)
        is NodeHealth.Dead -> Color(0xFFF43F5E).copy(alpha = 0.45f)
        else -> colors.item
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.Bottom,
        modifier = Modifier.height(12.dp),
    ) {
        for (i in 1..4) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height((3 + i * 2).dp)
                    .clip(RoundedCornerShape(1.dp))
                    .background(if (i <= activeBars) barColor else colors.item.copy(alpha = 0.7f)),
            )
        }
    }
}

@Composable
private fun InUseDot() {
    val pulse = rememberInfiniteTransition(label = "in_use_dot")
    val alpha by pulse.animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "in_use_alpha",
    )
    Box(
        modifier = Modifier
            .size(7.dp)
            .graphicsLayer { this.alpha = alpha }
            .clip(CircleShape)
            .background(Color(0xFF34D399)),
    )
}

@Composable
private fun ServerNodeRow(
    node: ServerNode,
    health: NodeHealth,
    selected: Boolean,
    connectedHere: Boolean,
    inUse: Boolean,
    favorite: Boolean,
    testing: Boolean,
    compact: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    onToggleFav: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = LocalRelayColors.current
    val haptics = LocalAstatHaptics.current
    val view = LocalView.current
    val favScale by animateFloatAsState(
        targetValue = if (favorite) 1.14f else 1f,
        animationSpec = AstatMotion.spatialExpressive(),
        label = "fav_scale",
    )

    FrostedNested(
        modifier = modifier,
        radius = if (compact) 15.dp else 20.dp,
        contentPadding = if (compact) {
            PaddingValues(horizontal = 11.dp, vertical = 7.dp)
        } else {
            PaddingValues(horizontal = 14.dp, vertical = 12.dp)
        },
        selected = selected,
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 10.dp),
        ) {
            Text(
                text = Formatters.countryFlagEmoji(node.countryCode),
                fontSize = if (compact) 19.sp else 24.sp,
            )
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = Formatters.cleanNodeName(node.name, node.countryCode),
                        fontFamily = GolosFamily,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = if (compact) 12.5.sp else 13.5.sp,
                        color = colors.text1,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (inUse) {
                        InUseDot()
                    }
                    if (connectedHere) {
                        FrostedChip(text = "LIVE", accented = true)
                    }
                    if (node.skipCertVerify || node.insecure) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(colors.warn.copy(alpha = 0.16f))
                                .border(0.75.dp, colors.warn.copy(alpha = 0.42f), RoundedCornerShape(8.dp))
                                .padding(horizontal = 5.dp, vertical = 1.5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.WarningAmber,
                                contentDescription = "Небезопасный TLS",
                                tint = colors.warn,
                                modifier = Modifier.size(10.dp),
                            )
                            Text(
                                text = "TLS !",
                                fontFamily = MonoFamily,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                color = colors.warn,
                                maxLines = 1,
                            )
                        }
                    }
                }
                if (!compact) {
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FrostedChip(
                            text = Formatters.protocolChip(node),
                            accented = node.obfs?.kind.equals("webrtc", ignoreCase = true) || node.turn != null,
                        )
                        Text(
                            text = "${node.server}:${node.port}",
                            fontFamily = MonoFamily,
                            fontSize = 10.5.sp,
                            color = colors.textMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(fontFeatureSettings = "tnum"),
                        )
                    }
                } else {
                    Text(
                        text = Formatters.protocolChip(node),
                        fontFamily = MonoFamily,
                        fontSize = 9.5.sp,
                        color = if (node.obfs?.kind.equals("webrtc", ignoreCase = true) || node.turn != null) colors.accent else colors.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            val delayColor = when (health) {
                is NodeHealth.Alive -> when {
                    health.delayMs < 130 -> Color(0xFF34D399)
                    health.delayMs < 260 -> Color(0xFFFBBF24)
                    else -> Color(0xFFF43F5E)
                }
                is NodeHealth.Cached -> Color(0xFF38BDF8).copy(alpha = 0.80f)
                NodeHealth.Testing -> colors.accent
                is NodeHealth.Dead -> Color(0xFFF43F5E)
                NodeHealth.Untested -> colors.textMuted
            }
            val delayText = when (health) {
                is NodeHealth.Alive -> "${health.delayMs} ms"
                is NodeHealth.Cached -> "~${health.delayMs} ms"
                NodeHealth.Testing -> "тест…"
                is NodeHealth.Dead -> "Нет ответа"
                NodeHealth.Untested -> if (testing) "…" else "—"
            }
            Column(horizontalAlignment = Alignment.End) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    if (health is NodeHealth.Alive || health is NodeHealth.Cached) {
                        SemanticSignalBars(health)
                    }
                    Text(
                        text = delayText,
                        fontFamily = MonoFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = if (health is NodeHealth.Dead) 10.sp else 11.5.sp,
                        color = delayColor,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                    )
                }
            }

            IconButton(
                onClick = {
                    haptics.favorite(!favorite, view)
                    onToggleFav()
                },
                modifier = Modifier.size(30.dp),
            ) {
                Icon(
                    imageVector = if (favorite) Icons.Default.Star else Icons.Default.StarBorder,
                    contentDescription = "Избранное",
                    tint = if (favorite) colors.accent else colors.textMuted,
                    modifier = Modifier
                        .size(18.dp)
                        .graphicsLayer {
                            scaleX = favScale
                            scaleY = favScale
                        },
                )
            }
            IconButton(
                onClick = {
                    haptics.tap(view)
                    onDelete()
                },
                modifier = Modifier.size(30.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.DeleteOutline,
                    contentDescription = "Удалить",
                    tint = colors.textMuted,
                    modifier = Modifier.size(17.dp),
                )
            }
        }
    }
}

@Composable
private fun SmallGlassAction(
    icon: ImageVector,
    label: String,
    busy: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = LocalRelayColors.current
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = Modifier
            .clip(shape)
            .background(colors.control)
            .border(0.75.dp, colors.glassBorder, shape)
            .bounceClickable(enabled = enabled, scaleTarget = 0.96f, hapticKind = HapticKind.TAP, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (busy) {
            CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 2.dp, color = colors.accent)
        } else {
            Icon(icon, contentDescription = null, tint = colors.text1, modifier = Modifier.size(14.dp))
        }
        Text(label, fontFamily = GolosFamily, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = colors.text1, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun SmallAccentAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    val colors = LocalRelayColors.current
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = Modifier
            .clip(shape)
            .background(colors.accent)
            .bounceClickable(scaleTarget = 0.96f, hapticKind = HapticKind.TAP, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(icon, contentDescription = null, tint = colors.onAccent, modifier = Modifier.size(14.dp))
        Text(label, fontFamily = GolosFamily, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = colors.onAccent, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun ConfirmDeleteDialog(
    title: String,
    message: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalRelayColors.current
    val haptics = LocalAstatHaptics.current
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.56f))
                .padding(18.dp),
            contentAlignment = Alignment.Center,
        ) {
            PredictiveBackDialogContainer(onDismiss = onDismiss) {
                FrostedCard(
                    modifier = Modifier.widthIn(max = 420.dp),
                    radius = 24.dp,
                    isModal = true,
                    contentPadding = PaddingValues(18.dp),
                ) {
                Text(
                    text = title,
                    fontFamily = UnboundedFamily,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 16.sp,
                    color = colors.text1,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = message,
                    fontFamily = GolosFamily,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = colors.text2,
                )
                Spacer(Modifier.height(16.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Отмена", fontFamily = GolosFamily, color = colors.text1)
                    }
                    Button(
                        onClick = {
                            haptics.tap()
                            onConfirm()
                        },
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = colors.danger, contentColor = Color.White),
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Удалить", fontFamily = GolosFamily, fontWeight = FontWeight.Bold)
                    }
                }
            }
            }
        }
    }
}

@Composable
private fun AddImportDialog(
    onAddSubscription: (String, String) -> Unit,
    onImportRaw: (String) -> Unit,
    onOpenQrScanner: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalRelayColors.current
    val haptics = LocalAstatHaptics.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var mode by rememberSaveable { mutableStateOf(0) }
    var subName by rememberSaveable { mutableStateOf("") }
    var subUrl by rememberSaveable { mutableStateOf("") }
    var rawText by rememberSaveable { mutableStateOf("") }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.56f))
                .imePadding()
                .padding(18.dp),
            contentAlignment = Alignment.Center,
        ) {
            PredictiveBackDialogContainer(onDismiss = onDismiss) {
            FrostedCard(
                modifier = Modifier
                    .widthIn(max = 540.dp)
                    .heightIn(max = 620.dp),
                radius = 24.dp,
                isModal = true,
                contentPadding = PaddingValues(18.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Добавить серверы",
                        fontFamily = UnboundedFamily,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 16.sp,
                        color = colors.text1,
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "Закрыть", tint = colors.text2)
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                ) {
                    Spacer(Modifier.height(10.dp))
                    FrostedPillSwitch(
                        options = listOf(0 to "Подписка URL", 1 to "URI / YAML / JSON / Base64"),
                        selected = mode,
                        onSelect = { mode = it },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(14.dp))

                    val tfColors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = colors.input,
                        unfocusedContainerColor = colors.input,
                        focusedBorderColor = colors.accent,
                        unfocusedBorderColor = colors.glassBorder,
                        focusedTextColor = colors.text1,
                        unfocusedTextColor = colors.text1,
                    )

                    if (mode == 0) {
                        OutlinedTextField(
                            value = subName,
                            onValueChange = { subName = it },
                            singleLine = true,
                            label = { Text("Название (необязательно)", fontFamily = GolosFamily, fontSize = 12.sp) },
                            shape = RoundedCornerShape(14.dp),
                            colors = tfColors,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(10.dp))
                        OutlinedTextField(
                            value = subUrl,
                            onValueChange = { subUrl = it },
                            singleLine = true,
                            label = { Text("Ссылка подписки (https://...)", fontFamily = GolosFamily, fontSize = 12.sp) },
                            leadingIcon = { Icon(Icons.Default.Link, contentDescription = null, tint = colors.textMuted) },
                            shape = RoundedCornerShape(14.dp),
                            colors = tfColors,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        OutlinedTextField(
                            value = rawText,
                            onValueChange = { rawText = it },
                            minLines = 4,
                            maxLines = 8,
                            label = { Text("vless://, hy2://, trojan://, ss://, tuic://, wg://, awg://, .conf, YAML, JSON", fontFamily = GolosFamily, fontSize = 11.5.sp) },
                            shape = RoundedCornerShape(14.dp),
                            colors = tfColors,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    Spacer(Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Button(
                            onClick = {
                                haptics.tap()
                                onOpenQrScanner()
                            },
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = colors.control, contentColor = colors.text1),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            Icon(Icons.Default.QrCodeScanner, contentDescription = "QR-код", modifier = Modifier.size(18.dp))
                        }
                        Button(
                            onClick = {
                                haptics.tap()
                                scope.launch {
                                    val clip = clipboard.getClipEntry()
                                        ?.clipData
                                        ?.takeIf { it.itemCount > 0 }
                                        ?.getItemAt(0)
                                        ?.text
                                        ?.toString()
                                        .orEmpty()
                                    if (clip.isNotBlank()) {
                                        if (mode == 0) subUrl = clip.trim() else rawText = clip
                                    }
                                }
                            },
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = colors.control, contentColor = colors.text1),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Default.ContentPaste, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Буфер", fontFamily = GolosFamily, fontWeight = FontWeight.SemiBold)
                        }
                        Button(
                            onClick = {
                                haptics.tap()
                                if (mode == 0) onAddSubscription(subName, subUrl)
                                else onImportRaw(rawText)
                            },
                            enabled = if (mode == 0) subUrl.isNotBlank() else rawText.isNotBlank(),
                            shape = RoundedCornerShape(14.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent),
                            modifier = Modifier.weight(1.3f),
                        ) {
                            Text(if (mode == 0) "Подключить" else "Импортировать", fontFamily = GolosFamily, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
            }
        }
    }
}
