package app.astat.android.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings
import app.astat.android.data.ExitIpInfo
import app.astat.android.data.HealthSummary
import app.astat.android.data.KillSwitchLevel
import app.astat.android.data.KillSwitchStatus
import app.astat.android.data.NodeHealth
import app.astat.android.data.ServerHealthFilter
import app.astat.android.data.ServerNode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class ResolvedMixedProxy(
    val port: Int,
    val allowLan: Boolean,
    val bindAddress: String,
    val authEntry: String,
    val refusedLanWithoutAuth: Boolean = false,
)

object LanProxyHelper {
    const val DEFAULT_MIXED_PORT = 7890
    const val MIN_PORT = 1024
    const val MAX_PORT = 65535
    const val MIN_LAN_PASSWORD_LEN = 12
    const val DEFAULT_USERNAME = "astat"

    private val rng = SecureRandom()

    fun generateCsprngPassword(numBytes: Int = 24): String {
        val safeBytes = numBytes.coerceIn(16, 48)
        val buf = ByteArray(safeBytes)
        rng.nextBytes(buf)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buf)
    }

    fun isStrongLanPassword(password: String?): Boolean {
        val trimmed = password?.trim().orEmpty()
        return trimmed.length >= MIN_LAN_PASSWORD_LEN &&
            trimmed.none { it.isISOControl() || it.isWhitespace() || it == ':' }
    }

    fun sanitizePort(port: Int, fallback: Int = DEFAULT_MIXED_PORT): Int =
        if (port in MIN_PORT..MAX_PORT) port else fallback

    /**
     * Resolves mixed-port binding rules fail-closed:
     * NEVER enables `allow-lan: true` without a non-empty strong CSPRNG password.
     */
    fun resolveMixedProxySettings(
        port: Int,
        allowLanRequested: Boolean,
        password: String?,
        fallbackUsername: String = DEFAULT_USERNAME,
    ): ResolvedMixedProxy? {
        if (port !in 1..65535) return null
        val trimmedPw = password?.trim().orEmpty()
        val hasStrongPw = isStrongLanPassword(trimmedPw)
        return if (allowLanRequested && hasStrongPw) {
            ResolvedMixedProxy(
                port = port,
                allowLan = true,
                bindAddress = "*",
                authEntry = "$fallbackUsername:$trimmedPw",
                refusedLanWithoutAuth = false,
            )
        } else {
            val effectivePw = trimmedPw.takeIf { it.isNotEmpty() } ?: return null
            ResolvedMixedProxy(
                port = port,
                allowLan = false,
                bindAddress = "127.0.0.1",
                authEntry = "$fallbackUsername:$effectivePw",
                refusedLanWithoutAuth = allowLanRequested,
            )
        }
    }
}

object HealthHelper {
    val MULTI_HEALTH_URLS: List<String> = listOf(
        "https://cp.cloudflare.com/generate_204",
        "https://www.gstatic.com/generate_204",
        "https://captive.apple.com/hotspot-detect.html",
    )

    const val TRANSFER_CHECK_URL = "https://speed.cloudflare.com/__down?bytes=131072"
    const val TRANSFER_CHECK_MAX_BYTES = 256 * 1024
    const val TRANSFER_CHECK_HARD_CAP_BYTES = 1024 * 1024

    fun isSafeTransferUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isISOControl() || it.isWhitespace() }) return false
        val parsed = trimmed.toHttpUrlOrNull() ?: return false
        if (parsed.scheme != "https") return false
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return false
        return SubscriptionParser.isValidServerHost(parsed.host)
    }

    fun initialHealthFromDelay(delayMs: Int?): NodeHealth = when {
        delayMs == null -> NodeHealth.Untested
        delayMs > 0 -> NodeHealth.Cached(delayMs)
        else -> NodeHealth.Dead()
    }

    fun healthOf(node: ServerNode, map: Map<String, NodeHealth>): NodeHealth =
        map[node.id] ?: initialHealthFromDelay(node.delayMs)

    fun computeSummary(nodes: List<ServerNode>, map: Map<String, NodeHealth>): HealthSummary {
        var alive = 0
        var cached = 0
        var dead = 0
        var testing = 0
        var untested = 0
        for (node in nodes) {
            when (healthOf(node, map)) {
                is NodeHealth.Alive -> alive++
                is NodeHealth.Cached -> cached++
                is NodeHealth.Dead -> dead++
                NodeHealth.Testing -> testing++
                NodeHealth.Untested -> untested++
            }
        }
        return HealthSummary(
            alive = alive,
            cached = cached,
            dead = dead,
            testing = testing,
            untested = untested,
            total = nodes.size,
        )
    }

    fun filterByHealth(
        nodes: List<ServerNode>,
        healthMap: Map<String, NodeHealth>,
        filter: ServerHealthFilter,
    ): List<ServerNode> = when (filter) {
        ServerHealthFilter.ALL -> nodes
        ServerHealthFilter.ALIVE -> nodes.filter { healthOf(it, healthMap).isAliveOrCached }
        ServerHealthFilter.HIDE_DEAD -> nodes.filter { healthOf(it, healthMap) !is NodeHealth.Dead }
    }

    /**
     * Locks row order during live streaming updates so rows never jump under the user's thumb.
     */
    fun applyPinnedOrder(
        nodes: List<ServerNode>,
        pinnedIds: List<String>?,
    ): List<ServerNode> {
        if (pinnedIds.isNullOrEmpty()) return nodes
        val indexMap = HashMap<String, Int>(pinnedIds.size)
        pinnedIds.forEachIndexed { idx, id -> indexMap[id] = idx }
        return nodes.sortedBy { indexMap[it.id] ?: Int.MAX_VALUE }
    }

    fun isTransferCheckAllowed(enabled: Boolean, isUnmetered: Boolean): Boolean =
        enabled && isUnmetered

    fun isNetworkUnmetered(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return@runCatching false
        val active = cm.activeNetwork ?: return@runCatching false
        val caps = cm.getNetworkCapabilities(active) ?: return@runCatching false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }.getOrDefault(false)

    /**
     * Opt-in bounded transfer check (<= 256 KiB) strictly gated by Wi-Fi / unmetered network
     * and routed exclusively through the active authenticated loopback tunnel proxy.
     */
    suspend fun runTransferCheck(
        enabled: Boolean,
        isUnmetered: Boolean,
        tunnelProxy: TunnelProxyConfig?,
        targetUrl: String = TRANSFER_CHECK_URL,
        maxBytes: Int = TRANSFER_CHECK_MAX_BYTES,
    ): Result<Double> = withContext(Dispatchers.IO) {
        if (!isTransferCheckAllowed(enabled, isUnmetered)) {
            return@withContext Result.failure(
                IllegalStateException("transfer_check доступен только при включённой опции и в сети Wi-Fi / безлимите")
            )
        }
        if (!isSafeTransferUrl(targetUrl)) {
            return@withContext Result.failure(
                SecurityException("Заблокирован небезопасный URL для transfer_check")
            )
        }
        val proxy = tunnelProxy
            ?: return@withContext Result.failure(
                IllegalStateException("transfer_check требует активного VPN-туннеля")
            )
        val safeCap = maxBytes.coerceIn(1024, TRANSFER_CHECK_HARD_CAP_BYTES)
        val client = SubscriptionParser.buildClientForProxy(proxy).newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
        val startNs = System.nanoTime()
        runCatching {
            val req = Request.Builder()
                .url(targetUrl)
                .header("User-Agent", AppBrand.userAgent(AppBrand.RELEASE_VERSION))
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val stream = resp.body?.byteStream() ?: error("Empty response")
                val buf = ByteArray(16 * 1024)
                var total = 0
                while (total < safeCap) {
                    val n = stream.read(buf, 0, minOf(buf.size, safeCap - total))
                    if (n <= 0) break
                    total += n
                }
                val secs = ((System.nanoTime() - startNs) / 1_000_000_000.0).coerceAtLeast(0.05)
                (total * 8.0) / (secs * 1_000_000.0)
            }
        }
    }
}

/**
 * Extracts real active node IDs carrying live traffic behind `AUTO`/`PROXY`
 * from Clash/Citrus `connections` snapshot `chains` (no fake per-node heuristics).
 */
object InUseTracker {
    private val RESERVED_CHAINS = setOf(
        "PROXY", "AUTO", "DIRECT", "REJECT", "REJECT-DROP", "PASS", "COMPATIBLE", "GLOBAL",
    )

    fun extractActiveNodeIds(
        chainsList: List<List<String>>,
        proxyNameToNodeId: Map<String, String>,
        autoNowProxyName: String? = null,
    ): Set<String> {
        if (chainsList.isEmpty() || proxyNameToNodeId.isEmpty()) return emptySet()
        val result = linkedSetOf<String>()
        var sawAutoGroupHop = false
        for (chains in chainsList) {
            for (hop in chains) {
                val clean = hop.trim()
                if (clean.isEmpty()) continue
                val upper = clean.uppercase(Locale.ROOT)
                if (upper == "AUTO") sawAutoGroupHop = true
                if (upper in RESERVED_CHAINS) continue
                proxyNameToNodeId[clean]?.let(result::add)
            }
        }
        if (result.isEmpty() && sawAutoGroupHop && !autoNowProxyName.isNullOrBlank()) {
            proxyNameToNodeId[autoNowProxyName.trim()]?.let(result::add)
        }
        return result
    }
}

/**
 * Clean-room bounded parallel health-check pool with 1.5s silent release:
 * while no node has answered alive yet, a probe running longer than [silentReleaseMs]
 * releases its primary worker slot (bounded by [maxSilentExtra]) so dead nodes at the
 * front of a subscription never block discovery of alive nodes behind them.
 */
object HealthProbePool {
    const val DEFAULT_WORKERS = 4
    const val DEFAULT_SILENT_RELEASE_MS = 1500L
    const val DEFAULT_MAX_SILENT_EXTRA = 2
    const val MAX_TOTAL_CONCURRENT = 6

    suspend fun <T> run(
        items: List<T>,
        idOf: (T) -> String,
        workers: Int = DEFAULT_WORKERS,
        silentReleaseMs: Long = DEFAULT_SILENT_RELEASE_MS,
        maxSilentExtra: Int = DEFAULT_MAX_SILENT_EXTRA,
        onTesting: (String) -> Unit = {},
        onResult: (String, NodeHealth) -> Unit = { _, _ -> },
        probe: suspend (T) -> NodeHealth,
    ): Map<String, NodeHealth> = coroutineScope {
        val safeWorkers = workers.coerceIn(1, 4)
        val safeSilentExtra = maxSilentExtra.coerceIn(0, (MAX_TOTAL_CONCURRENT - safeWorkers).coerceAtLeast(0))
        val workerSem = Semaphore(safeWorkers)
        val silentSem = Semaphore(safeSilentExtra)
        val anyAlive = AtomicBoolean(false)
        val results = java.util.concurrent.ConcurrentHashMap<String, NodeHealth>(items.size)
        val runningSilent = AtomicInteger(0)

        items.map { item ->
            async {
                val id = idOf(item)
                workerSem.acquire()
                var releasedWorkerEarly = false
                var acquiredSilentSlot = false
                onTesting(id)
                val probeDone = CompletableDeferred<NodeHealth>()
                val probeJob = launch {
                    val outcome = try {
                        probe(item)
                    } catch (c: CancellationException) {
                        throw c
                    } catch (e: Throwable) {
                        NodeHealth.Dead(e.javaClass.simpleName)
                    }
                    if (outcome is NodeHealth.Alive) {
                        anyAlive.set(true)
                    }
                    probeDone.complete(outcome)
                }
                try {
                    val fastOutcome = if (!anyAlive.get() && silentReleaseMs > 0L) {
                        withTimeoutOrNull(silentReleaseMs) { probeDone.await() }
                    } else {
                        probeDone.await()
                    }
                    val finalOutcome = if (fastOutcome != null) {
                        fastOutcome
                    } else {
                        if (!anyAlive.get() && silentSem.tryAcquire()) {
                            acquiredSilentSlot = true
                            runningSilent.incrementAndGet()
                            releasedWorkerEarly = true
                            workerSem.release()
                        }
                        probeDone.await()
                    }
                    results[id] = finalOutcome
                    onResult(id, finalOutcome)
                    finalOutcome
                } finally {
                    probeJob.cancel()
                    if (acquiredSilentSlot) {
                        runningSilent.decrementAndGet()
                        silentSem.release()
                    }
                    if (!releasedWorkerEarly) {
                        workerSem.release()
                    }
                }
            }
        }.awaitAll()

        results.toMap()
    }
}

object ExitIpChecker {
    private const val MAX_BODY_BYTES = 64 * 1024

    fun maskIp(ip: String): String {
        val trimmed = ip.trim()
        if (trimmed.isEmpty()) return "•••.•••.•••.•••"
        if (trimmed.contains(':')) {
            val first = trimmed.substringBefore(':').ifEmpty { "••••" }
            val last = trimmed.substringAfterLast(':').ifEmpty { "••••" }
            return "$first:••••:••••:$last"
        }
        val parts = trimmed.split('.')
        return if (parts.size == 4) {
            "${parts[0]}.•••.•••.${parts[3]}"
        } else {
            "•••.•••.•••.•••"
        }
    }

    internal fun parseExitIpJson(body: String, nowEpochSec: Long = System.currentTimeMillis() / 1000L): ExitIpInfo? =
        runCatching {
            val obj = JSONObject(body)
            val ip = obj.optString("ip").trim().takeIf { it.isNotEmpty() && isIpLike(it) } ?: return@runCatching null
            val cc = obj.optString("country_code").trim().uppercase(Locale.ROOT)
                .takeIf { it.length == 2 && it.all { c -> c in 'A'..'Z' } }
            val country = obj.optString("country").trim().takeIf { it.isNotEmpty() }
            val conn = obj.optJSONObject("connection")
            val ispRaw = (conn?.optString("isp")?.ifBlank { null }
                ?: obj.optString("isp").ifBlank { null }
                ?: obj.optString("organization").ifBlank { null })?.trim()
            val safeIsp = ispRaw?.let { LogSanitizer.redact(it, maskPublicIps = true) }
            ExitIpInfo(
                ip = ip,
                countryCode = cc,
                countryName = country,
                isp = safeIsp,
                checkedAtEpochSec = nowEpochSec,
            )
        }.getOrNull()

    private fun isIpLike(raw: String): Boolean {
        if (raw.length > 45 || raw.any { it.isWhitespace() || it.isISOControl() }) return false
        return raw.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == '.' || it == ':' }
    }

    /**
     * Opt-in Exit IP / Country lookup routed strictly through the active authenticated
     * loopback tunnel proxy (never leaks ISP IP when disconnected; redirects disabled).
     */
    suspend fun fetchViaTunnel(tunnelProxy: TunnelProxyConfig?): Result<ExitIpInfo> = withContext(Dispatchers.IO) {
        val proxy = tunnelProxy
            ?: return@withContext Result.failure(
                IllegalStateException("Подключите туннель для проверки Exit IP без утечки")
            )
        val client = SubscriptionParser.buildClientForProxy(proxy).newBuilder()
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .build()
        val endpoints = listOf("https://ipwho.is/", "https://api.ip.sb/geoip")
        var lastError = "Не удалось определить Exit IP"
        for (url in endpoints) {
            val res = runCatching {
                val req = Request.Builder()
                    .url(url)
                    .header("User-Agent", AppBrand.userAgent(AppBrand.RELEASE_VERSION))
                    .get()
                    .build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    val stream = resp.body?.byteStream() ?: error("Empty body")
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(4096)
                    var total = 0
                    while (total < MAX_BODY_BYTES) {
                        val n = stream.read(buf, 0, minOf(buf.size, MAX_BODY_BYTES - total))
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        total += n
                    }
                    parseExitIpJson(out.toString(Charsets.UTF_8.name()))
                        ?: error("Некорректный ответ сервиса IP")
                }
            }
            if (res.isSuccess) return@withContext res
            lastError = res.exceptionOrNull()?.message ?: lastError
        }
        Result.failure(IllegalStateException(lastError))
    }
}

object KillSwitchStatusHelper {
    fun evaluate(
        alwaysOnVpn: Boolean,
        lockdownEnabled: Boolean,
        inAppGuardEnabled: Boolean,
    ): KillSwitchStatus {
        val level = when {
            lockdownEnabled -> KillSwitchLevel.SYSTEM_LOCKDOWN
            alwaysOnVpn -> KillSwitchLevel.ALWAYS_ON_NO_LOCKDOWN
            inAppGuardEnabled -> KillSwitchLevel.ROUTE_TRAP_ONLY
            else -> KillSwitchLevel.INACTIVE
        }
        return KillSwitchStatus(
            level = level,
            alwaysOnVpn = alwaysOnVpn,
            lockdownEnabled = lockdownEnabled,
            inAppGuardEnabled = inAppGuardEnabled,
        )
    }

    /**
     * Reads best-effort Android system Always-On / Lockdown hints from Settings.Secure
     * when VpnService is not bound. Never throws on restricted OEM ROMs.
     */
    fun readSystemHints(context: Context): Pair<Boolean, Boolean> = runCatching {
        val cr = context.contentResolver
        val app = Settings.Secure.getString(cr, "always_on_vpn_app")?.trim().orEmpty()
        val isSelf = app == context.packageName
        if (!isSelf) return@runCatching false to false
        val lockdown = Settings.Secure.getInt(cr, "always_on_vpn_lockdown", 0) != 0
        true to lockdown
    }.getOrDefault(false to false)
}
