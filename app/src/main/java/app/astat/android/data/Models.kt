package app.astat.android.data

import kotlinx.serialization.Serializable
import java.util.Locale

enum class Protocol(val badge: String) {
    VLESS("VLESS"),
    HYSTERIA2("HY2"),
    TROJAN("TROJAN"),
    SHADOWSOCKS("SS"),
    TUIC("TUIC"),
    WIREGUARD("WG"),
    ANYTLS("ANYTLS"),
    SOCKS5("SOCKS5"),
    HTTP("HTTP");
}

enum class RoutingMode(val label: String, val subtitle: String, val shortLabel: String) {
    ALL_EXCEPT_RU("Умный (без РФ)", "Сайты и банки РФ идут напрямую, остальное — через ASTAT", "Без РФ"),
    RU_BLOCKED("Только заблокированное", "Через ASTAT идут только заблокированные ресурсы, минимум нагрузки", "Список"),
    GLOBAL("Весь трафик", "Все подключения устройства направляются через туннель", "Global"),
    ONLY_RU("Только РФ", "Через ASTAT идут только российские сайты и адреса", "РФ"),
}

enum class TunStackMode(val id: String, val label: String) {
    GVISOR("gvisor", "gVisor"),
    SYSTEM("system", "System"),
    MIPS("mips", "MIPS"),
}

enum class SplitTunnelMode(val label: String) {
    DISABLED("Все приложения"),
    ALLOW_LIST("Только выбранные"),
    DISALLOW_LIST("Исключить выбранные"),
}

enum class BackdropPreset(val id: String, val label: String) {
    SPOTIFY_WRAPPED("wrapped", "Солнечный янтарь"),
    SILICON_FROST("silicon", "Ледяной астат"),
    BIOS_MIDNIGHT("bios", "Полночный сапфир"),
    KERNEL_MATRIX("matrix", "Изумрудный нефрит"),
    THERMAL_THROTTLING("thermal", "Гранат и медь"),
    CYBERDECK_CRT("cyberdeck", "Аметист и роза"),
    GRAPHITE_CORE("graphite", "Титан и жемчуг"),
    AURORA_TEAL("aurora", "Северное сияние"),
    VELVET_SUNSET("sunset", "Бархатный закат"),
    OCEAN_ABYSS("ocean", "Глубокий океан"),
    MATCHA_MIST("matcha", "Нефритовый туман"),
    CHAMPAGNE_GOLD("champagne", "Тёплый шёлк"),
    ASTAT_OBSIDIAN("astat_obsidian", "Астат Obsidian"),
}

enum class GraphicsQuality(val id: String, val label: String) {
    AUTO("auto", "Авто"),
    HIGH("high", "Высокое"),
    BALANCED("balanced", "Баланс"),
    LITE("lite", "Лёгкий"),
}

enum class PerfProfile(val id: String, val label: String, val subtitle: String) {
    BALANCED("balanced", "Баланс", "Оптимальный баланс задержки, скорости и батареи"),
    LOW_LATENCY("low_latency", "Низкая задержка", "Приоритет отклика для игр и звонков"),
    THROUGHPUT("throughput", "Макс. скорость", "Увеличенный MTU и потоковая буферизация"),
}

@Serializable
enum class ServerSortMode(val id: String, val label: String) {
    DEFAULT("default", "Обычный"),
    PING("ping", "Пинг"),
    NAME("name", "Имя"),
    PROTOCOL("protocol", "Протокол"),
}

@Serializable
enum class AutoGoal(
    val id: String,
    val label: String,
    val subtitle: String,
    val groupType: String,
    val strategy: String?,
    val intervalSec: Int,
    val toleranceMs: Int,
    val healthUrl: String,
) {
    FASTEST(
        id = "fastest",
        label = "Быстрый",
        subtitle = "Минимальный пинг и быстрый отклик",
        groupType = "url-test",
        strategy = null,
        intervalSec = 60,
        toleranceMs = 50,
        healthUrl = "https://cp.cloudflare.com/generate_204",
    ),
    STABLE(
        id = "stable",
        label = "Стабильный",
        subtitle = "Минимум переключений и плавный резерв",
        groupType = "fallback",
        strategy = null,
        intervalSec = 120,
        toleranceMs = 500,
        healthUrl = "https://www.gstatic.com/generate_204",
    ),
    GAMING(
        id = "gaming",
        label = "Игры",
        subtitle = "Приоритет низкой задержки и частых проверок",
        groupType = "url-test",
        strategy = null,
        intervalSec = 60,
        toleranceMs = 30,
        healthUrl = "https://cp.cloudflare.com/generate_204",
    ),
    STREAMING(
        id = "streaming",
        label = "Стриминг",
        subtitle = "Устойчивые сессии для видео и загрузок",
        groupType = "load-balance",
        strategy = "sticky-sessions",
        intervalSec = 120,
        toleranceMs = 150,
        healthUrl = "https://www.gstatic.com/generate_204",
    ),
    BALANCE(
        id = "balance",
        label = "Баланс",
        subtitle = "Равномерное распределение по живым серверам",
        groupType = "load-balance",
        strategy = "consistent-hashing",
        intervalSec = 180,
        toleranceMs = 100,
        healthUrl = "https://cp.cloudflare.com/generate_204",
    ),
}

sealed class NodeHealth {
    data object Untested : NodeHealth()
    data object Testing : NodeHealth()
    data class Alive(val delayMs: Int) : NodeHealth()
    data class Cached(val delayMs: Int) : NodeHealth()
    data class Dead(val error: String = "Нет ответа") : NodeHealth()

    val isAliveOrCached: Boolean get() = this is Alive || this is Cached
    val effectiveDelayMs: Int? get() = when (this) {
        is Alive -> delayMs
        is Cached -> delayMs
        else -> null
    }
}

@Serializable
enum class ServerHealthFilter(val id: String, val label: String) {
    ALL("all", "Все"),
    ALIVE("alive", "Живые"),
    HIDE_DEAD("hide_dead", "Скрыть мёртвые"),
}

data class HealthSummary(
    val alive: Int,
    val cached: Int,
    val dead: Int,
    val testing: Int,
    val untested: Int,
    val total: Int,
) {
    val reachable: Int get() = alive + cached

    fun summaryText(): String = buildString {
        append("$reachable / $total живых")
        if (dead > 0) append(" · $dead не отвечают")
        if (testing > 0) append(" · $testing тест…")
    }
}

data class ExitIpInfo(
    val ip: String,
    val countryCode: String? = null,
    val countryName: String? = null,
    val isp: String? = null,
    val checkedAtEpochSec: Long = 0L,
)

enum class KillSwitchLevel(val label: String, val description: String) {
    SYSTEM_LOCKDOWN(
        label = "Системная блокировка активна",
        description = "Android Always-On VPN и Lockdown блокируют любой трафик вне ASTAT на уровне ОС.",
    ),
    ALWAYS_ON_NO_LOCKDOWN(
        label = "Постоянный VPN (без Lockdown)",
        description = "Always-On включён, но системная блокировка без VPN отключена. Включите её в настройках VPN.",
    ),
    ROUTE_TRAP_ONLY(
        label = "Только защита маршрутов",
        description = "Активен внутриприложенческий fail-closed режим. Для полной блокировки при сбое включите Lockdown в системе.",
    ),
    INACTIVE(
        label = "Не активен",
        description = "Защита от утечек при разрыве выключена. Рекомендуется включить Android Lockdown в настройках VPN.",
    ),
}

data class KillSwitchStatus(
    val level: KillSwitchLevel,
    val alwaysOnVpn: Boolean = false,
    val lockdownEnabled: Boolean = false,
    val inAppGuardEnabled: Boolean = false,
)

@Serializable
enum class BackdropShape(val id: String, val label: String, val shaderIndex: Float) {
    RINGS("rings", "Кольца", 0f),
    TORUS("torus", "Тор", 1f),
    MOBIUS("mobius", "Мёбиус", 2f),
    SPHERE("sphere", "Сфера", 3f),
    CUBE("cube", "Куб", 4f),
    CAPSULE("capsule", "Капсулы", 5f),
    WAVE("wave", "Волна", 6f),
    CRYSTAL("crystal", "Кристалл", 7f),
}

data class ConnectionItem(
    val id: String,
    val host: String,
    val destinationIp: String,
    val network: String,
    val rule: String,
    val chains: List<String>,
    val uploadBytes: Long,
    val downloadBytes: Long,
    val process: String = "",
)

data class LeakAuditResult(
    val ipv4: String? = null,
    val ipv6: String? = null,
    val stunIps: List<String> = emptyList(),
    val stunNote: String? = null,
    val hasLeak: Boolean = false,
    val dnsLeakWarning: Boolean = false,
    val services: List<app.astat.android.core.ServiceCheck> = emptyList(),
    val checkedAt: Long = 0L,
)

@Serializable
data class RealityParams(
    val publicKey: String,
    val shortId: String = "",
    val spiderX: String? = null,
)

@Serializable
data class ObfsParams(
    val kind: String,
    val password: String = "",
    val minPacketSize: Int? = null,
    val maxPacketSize: Int? = null,
    val strict: Boolean? = null,
    val backupPorts: String? = null,
    val congestionController: String? = null,
)

@Serializable
data class TransportParams(
    val network: String = "tcp",
    val path: String? = null,
    val host: String? = null,
    val mode: String? = null,
    val serviceName: String? = null,
)

@Serializable
data class TurnParams(
    val source: String = "wb", // "wb" | "vk"
    val link: String = "",
    val peerType: String = "proxy_v2",
    val streams: Int = 4,
    val transport: String = "tcp", // "tcp" | "udp"
    val mtu: Int = 1280,
    val watchdogSec: Int = 5,
    val innerProtocol: String = "wg", // "wg" | "hy2"
    val innerPublicKey: String = "",
    val innerIp: String = "10.66.66.2/32",
    val brokerUrl: String = "",
    val brokerKey: String = "",
)

@Serializable
data class ServerNode(
    val id: String,
    val name: String,
    val group: String = "Импорт",
    val subId: String? = null,
    val countryCode: String? = null,
    val protocol: Protocol,
    val server: String,
    val port: Int,
    val mport: String? = null,
    val credential: String = "",
    val flow: String? = null,
    val tls: Boolean = false,
    val sni: String? = null,
    val alpn: List<String> = emptyList(),
    val fingerprint: String? = null,
    val skipCertVerify: Boolean = false,
    val pinSha256: String? = null,
    val reality: RealityParams? = null,
    val obfs: ObfsParams? = null,
    val turn: TurnParams? = null,
    val upMbps: Int? = null,
    val downMbps: Int? = null,
    val transport: TransportParams = TransportParams(),
    val cipher: String? = null,
    val rawProxyConfigJson: String? = null,
    val extraParamsJson: String? = null,
    val delayMs: Int? = null,
    val rawUri: String? = null,
    val insecure: Boolean = false,
)

@Serializable
data class Subscription(
    val id: String,
    val name: String,
    val url: String,
    val updatedAt: String? = null,
    val nodeCount: Int = 0,
    val lastError: String? = null,
    val isMikanPanel: Boolean = false,
    val mikanConn: String? = null,
    val updateIntervalHours: Int? = null,
    val usedBytes: Long? = null,
    val totalBytes: Long? = null,
    val expireTs: Long? = null,
    val webPageUrl: String? = null,
    val lastUpdatedEpochMs: Long = 0L,
)

@Serializable
data class AppSettings(
    val darkMode: Boolean = true,
    val backdropPreset: BackdropPreset = BackdropPreset.SPOTIFY_WRAPPED,
    val backdropIntensity: Int = 90,
    val backdropHueShift: Int = 0,
    val backdropSaturation: Int = 105,
    val backdropSpeed: Int = 100,
    val backdropAnimated: Boolean = true,
    val opticalUiEnabled: Boolean = true,
    val opticalBackdropPreset: BackdropPreset = BackdropPreset.ASTAT_OBSIDIAN,
    val fluteStrength: Int = 88,
    val graphicsQuality: GraphicsQuality = GraphicsQuality.AUTO,
    val hapticsEnabled: Boolean = true,
    val lastSeenVersion: String? = null,
    val tunEnabled: Boolean = true,
    val routingMode: RoutingMode = RoutingMode.ALL_EXCEPT_RU,
    val tunStack: TunStackMode = TunStackMode.GVISOR,
    val ipv6Enabled: Boolean = false,
    val bypassLan: Boolean = true,
    val autoConnectOnLaunch: Boolean = false,
    val autoPingFailover: Boolean = true,
    val selectedServerId: String? = null,
    val favoriteServerIds: List<String> = emptyList(),
    val splitTunnelMode: SplitTunnelMode = SplitTunnelMode.DISABLED,
    val splitTunnelPackages: List<String> = emptyList(),
    val sendDeviceIdentity: Boolean = false,
    val rejectInsecureTls: Boolean = true,
    val allowInsecureHttpSubscriptions: Boolean = false,
    val dnsPreset: String = "yandex_doh",
    val customDnsUrl: String = "",
    val fakeIpEnabled: Boolean = true,
    val clientFingerprint: String = "",
    val autoFastestEnabled: Boolean = true,
    val autoGoal: AutoGoal = AutoGoal.FASTEST,
    val preferAutoProxy: Boolean = true,
    val transferCheckEnabled: Boolean = false,
    val fixedMixedPortEnabled: Boolean = false,
    val fixedMixedPort: Int = 7890,
    val allowLan: Boolean = false,
    val lanProxyPassword: String = "",
    val fragmentEnabled: Boolean = false,
    val fragmentLength: String = "10-20",
    val fragmentDelay: String = "0",
    val fragmentMaxSplit: String = "0",
    val singMuxEnabled: Boolean = false,
    val singMuxProtocol: String = "h2mux",
    val singMuxMaxConnections: Int = 4,
    val singMuxOnlyTcp: Boolean = false,
    val killSwitchEnabled: Boolean = false,
    val adblockEnabled: Boolean = false,
    val customRules: List<String> = emptyList(),
    val compactServerList: Boolean = false,
    val perfProfile: PerfProfile = PerfProfile.BALANCED,
    val useMrsRules: Boolean = true,
    val serverSortMode: String = ServerSortMode.DEFAULT.id,
    val backdropShape: BackdropShape = BackdropShape.RINGS,
    val autoUpdateSubscriptions: Boolean = true,
)

@Serializable
data class MinigameRecords(
    val blockBlastBest: Int = 0,
    val snakeBest: Int = 0,
)

@Serializable
data class StoredRelayState(
    val schemaVersion: Int = 1,
    val settings: AppSettings = AppSettings(),
    val subscriptions: List<Subscription> = emptyList(),
    val nodes: List<ServerNode> = emptyList(),
    val records: MinigameRecords = MinigameRecords(),
)

sealed class ConnectionState {
    data object Disconnected : ConnectionState()
    data object Connecting : ConnectionState()
    data object Connected : ConnectionState()
    data object Disconnecting : ConnectionState()
    data class Error(val message: String) : ConnectionState()
}

data class AppTrafficRow(
    val key: String,
    val displayName: String,
    val packageName: String?,
    val activeConnections: Int,
    val downBytes: Long,
    val upBytes: Long,
)

data class LogEntry(
    val timestamp: String,
    val level: String,
    val message: String,
)

data class InstalledAppInfo(
    val packageName: String,
    val label: String,
    val uid: Int,
    val isSystem: Boolean,
)

data class GeoDatabaseStatus(
    val geoIpExists: Boolean = false,
    val geoIpSizeBytes: Long = 0L,
    val geoSiteExists: Boolean = false,
    val geoSiteSizeBytes: Long = 0L,
    val mrsReady: Boolean = false,
    val mrsCount: Int = 0,
    val mrsSizeBytes: Long = 0L,
    val lastUpdatedLabel: String = "Компактные правила .mrs",
)

object Formatters {
    fun cleanNodeName(name: String, countryCode: String?): String {
        val stripped = buildString {
            var i = 0
            while (i < name.length) {
                val cp = name.codePointAt(i)
                val count = Character.charCount(cp)
                if (cp !in 0x1F1E6..0x1F1FF) {
                    appendCodePoint(cp)
                }
                i += count
            }
        }.trim()
        val cleaned = if (!countryCode.isNullOrBlank()) {
            val upper = stripped.uppercase(Locale.ROOT)
            val cc = countryCode.uppercase(Locale.ROOT)
            when {
                upper.startsWith("$cc-") -> stripped.substring(cc.length + 1).trim()
                upper.startsWith("$cc ") -> stripped.substring(cc.length + 1).trim()
                else -> stripped
            }
        } else {
            stripped
        }
        return cleaned.ifBlank { name.trim() }
    }

    fun protocolChip(node: ServerNode): String {
        return when (node.protocol) {
            Protocol.VLESS -> when {
                node.reality != null && (node.transport.network == "xhttp" || node.transport.network == "splithttp") ->
                    "VLESS REALITY XHTTP"
                node.reality != null -> "VLESS REALITY"
                node.transport.network == "xhttp" || node.transport.network == "splithttp" -> "VLESS XHTTP"
                node.transport.network != "tcp" -> "VLESS ${node.transport.network.uppercase(Locale.ROOT)}"
                else -> "VLESS"
            }
            Protocol.HYSTERIA2 -> when {
                node.obfs?.kind.equals("webrtc", ignoreCase = true) -> "HY2 · WEBRTC"
                node.obfs?.kind.equals("gecko", ignoreCase = true) -> "HY2 GECKO"
                node.obfs != null -> "HY2 ${node.obfs.kind.uppercase(Locale.ROOT)}"
                else -> "HY2"
            }
            Protocol.TROJAN -> if (node.transport.network != "tcp") {
                "TROJAN ${node.transport.network.uppercase(Locale.ROOT)}"
            } else {
                "TROJAN"
            }
            Protocol.SHADOWSOCKS -> "SS"
            Protocol.TUIC -> "TUIC"
            Protocol.WIREGUARD -> when {
                node.turn?.source.equals("vk", ignoreCase = true) -> "VK · TURN"
                node.turn != null -> "WB · TURN"
                node.extraParamsJson?.contains("amnezia-wg-option") == true -> "AWG"
                else -> "WG"
            }
            Protocol.ANYTLS -> "ANYTLS"
            Protocol.SOCKS5 -> "SOCKS5"
            Protocol.HTTP -> "HTTP"
        }
    }

    fun countryFlagEmoji(countryCode: String?): String {
        if (countryCode.isNullOrBlank() || countryCode.length != 2) return "🌐"
        val upper = countryCode.uppercase(Locale.ROOT)
        if (upper[0] !in 'A'..'Z' || upper[1] !in 'A'..'Z') return "🌐"
        val first = Character.toChars(0x1F1E6 + (upper[0].code - 'A'.code))
        val second = Character.toChars(0x1F1E6 + (upper[1].code - 'A'.code))
        return String(first) + String(second)
    }

    fun formatRate(bytesPerSec: Double): String {
        val bps = bytesPerSec.coerceAtLeast(0.0)
        return when {
            bps >= 1024.0 * 1024.0 * 1024.0 -> String.format(Locale.US, "%.2f GB/s", bps / (1024.0 * 1024.0 * 1024.0))
            bps >= 1024.0 * 1024.0 -> String.format(Locale.US, "%.1f MB/s", bps / (1024.0 * 1024.0))
            bps >= 1024.0 -> String.format(Locale.US, "%.1f KB/s", bps / 1024.0)
            else -> String.format(Locale.US, "%.0f B/s", bps)
        }
    }

    fun formatBytes(bytes: Long): String {
        val b = bytes.coerceAtLeast(0L).toDouble()
        return when {
            b >= 1024.0 * 1024.0 * 1024.0 -> String.format(Locale.US, "%.2f GB", b / (1024.0 * 1024.0 * 1024.0))
            b >= 1024.0 * 1024.0 -> String.format(Locale.US, "%.1f MB", b / (1024.0 * 1024.0))
            b >= 1024.0 -> String.format(Locale.US, "%.1f KB", b / 1024.0)
            else -> "$bytes B"
        }
    }

    fun formatDuration(seconds: Long): String {
        val s = seconds.coerceAtLeast(0L)
        val h = s / 3600L
        val m = (s % 3600L) / 60L
        val sec = s % 60L
        return if (h > 0L) {
            String.format(Locale.US, "%02d:%02d:%02d", h, m, sec)
        } else {
            String.format(Locale.US, "%02d:%02d", m, sec)
        }
    }
}
