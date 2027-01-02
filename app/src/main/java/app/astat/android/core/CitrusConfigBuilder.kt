package app.astat.android.core

import app.astat.android.data.AutoGoal
import app.astat.android.data.PerfProfile
import app.astat.android.data.Protocol
import app.astat.android.data.RoutingMode
import app.astat.android.data.ServerNode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.util.Locale

data class TunProfileParams(
    val mtu: Int,
    val gso: Boolean,
    val gsoMaxSize: Int,
    val keepAliveInterval: Int,
    val tcpConcurrent: Boolean,
)

data class BuiltCitrusConfig(
    val yaml: String,
    val selectedProxyName: String,
    val nodeIdToProxyName: Map<String, String>,
)

object CitrusConfigBuilder {
    private val json = Json { ignoreUnknownKeys = true }

    private val RESERVED_PROXY_NAMES = setOf(
        "proxy",
        "auto",
        "direct",
        "reject",
        "reject-drop",
        "pass",
        "compatible",
        "global",
    )

    private val VALID_CLIENT_FINGERPRINTS = setOf("chrome", "firefox", "safari", "random")
    private val VALID_SMUX_PROTOCOLS = setOf("smux", "yamux", "h2mux")
    private val FRAGMENT_RANGE_REGEX = Regex("""^\d+(?:-\d+)?$""")
    private val VALID_RULE_TYPES = setOf(
        "DOMAIN-SUFFIX",
        "DOMAIN",
        "DOMAIN-KEYWORD",
        "IP-CIDR",
        "IP-CIDR6",
        "GEOSITE",
        "GEOIP",
        "PROCESS-NAME",
    )
    private val VALID_RULE_ACTIONS = setOf("DIRECT", "PROXY", "REJECT")
    private val PORTS_VALUE_REGEX = Regex("""^[0-9,\-\s]+$""")
    private val DOMAIN_RULE_REGEX = Regex(
        """^(?=.{1,253}$)[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*$"""
    )

    private val ALLOWED_RAW_PROXY_KEYS = setOf(
        "type",
        "server",
        "port",
        "udp",
        "uuid",
        "password",
        "cipher",
        "flow",
        "network",
        "tls",
        "servername",
        "sni",
        "alpn",
        "client-fingerprint",
        "skip-cert-verify",
        "fingerprint",
        "packet-encoding",
        "reality-opts",
        "ws-opts",
        "grpc-opts",
        "h2-opts",
        "http-opts",
        "xhttp-opts",
        "ports",
        "mport",
        "up",
        "down",
        "obfs",
        "obfs-password",
        "obfs-strict",
        "backup-ports",
        "obfs-min-packet-size",
        "obfs-max-packet-size",
        "auth-str",
        "hop-interval",
        "congestion-controller",
        "udp-relay-mode",
        "reduce-rtt",
        "disable-sni",
        "heartbeat-interval",
        "request-timeout",
        "max-udp-relay-packet-size",
        "fast-open",
        "disable-mtu-discovery",
        "udp-mtu",
        "bbr-profile",
        "cwnd",
        "initial-stream-receive-window",
        "max-stream-receive-window",
        "initial-connection-receive-window",
        "max-connection-receive-window",
        "ip",
        "ipv6",
        "private-key",
        "public-key",
        "pre-shared-key",
        "reserved",
        "mtu",
        "peers",
        "remote-dns-resolve",
        "dns",
        "username",
        "idle-session-check-interval",
        "idle-session-timeout",
        "min-idle-session",
        "udp-over-tcp",
        "udp-over-tcp-version",
        "encryption",
        "header",
        "headers",
        "path",
        "host",
        "mode",
        "fragment-opts",
        "smux",
        "amnezia-wg-option",
    )

    internal fun resolveDnsServers(dnsPreset: String, customDnsUrl: String): List<String> {
        val defaultYandex = listOf(
            "https://common.dot.dns.yandex.net/dns-query",
            "https://dns.quad9.net/dns-query",
        )
        return when (dnsPreset.trim().lowercase(Locale.ROOT)) {
            "cloudflare" -> listOf("https://1.1.1.1/dns-query", "https://1.0.0.1/dns-query")
            "quad9" -> listOf("https://dns.quad9.net/dns-query", "https://9.9.9.9/dns-query")
            "adguard" -> listOf("https://dns.adguard-dns.com/dns-query", "https://unfiltered.adguard-dns.com/dns-query")
            "custom" -> {
                val cleaned = sanitizeCustomDnsUrl(customDnsUrl)
                if (cleaned != null) listOf(cleaned) else defaultYandex
            }
            else -> defaultYandex
        }
    }

    /**
     * Validates a custom DNS endpoint URL against scheme, control characters,
     * embedded credentials, and SSRF/loopback/link-local hosts.
     * Returns a localized error message on failure, or `null` when valid.
     */
    fun validateCustomDnsUrl(raw: String, requireHttps: Boolean = false): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "Укажите адрес сервера DoH"
        if (trimmed.any { it.isISOControl() || it.isWhitespace() }) {
            return "Адрес содержит недопустимые символы"
        }
        val lower = trimmed.lowercase(Locale.ROOT)
        val validScheme = if (requireHttps) {
            lower.startsWith("https://")
        } else {
            lower.startsWith("https://") || lower.startsWith("tls://") || lower.startsWith("quic://")
        }
        if (!validScheme) {
            return if (requireHttps) "Укажите адрес с https://" else "Неподдерживаемая схема DNS"
        }
        val afterScheme = trimmed.substringAfter("://")
        val authority = afterScheme.substringBefore('/').substringBefore('?').substringBefore('#')
        if (authority.isEmpty()) return "Укажите домен или IP сервера DoH"
        if (authority.contains('@')) return "Учётные данные в URL запрещены"
        val host = if (authority.startsWith("[")) {
            val end = authority.indexOf(']')
            if (end <= 1) return "Некорректный IPv6-адрес DoH"
            authority.substring(1, end)
        } else {
            authority.substringBefore(':')
        }
        val normHost = host.lowercase(Locale.ROOT).trimEnd('.')
        if (normHost.isEmpty()) return "Укажите домен или IP сервера DoH"
        if (normHost.endsWith(".local") || !SubscriptionParser.isValidServerHost(normHost)) {
            return "Локальные и служебные адреса DoH запрещены"
        }
        return null
    }

    internal fun sanitizeCustomDnsUrl(raw: String): String? {
        val trimmed = raw.trim()
        return if (validateCustomDnsUrl(trimmed) == null) trimmed else null
    }

    private val MAX_CUSTOM_RULES = 200
    private val MAX_RULE_LEN = 256
    private val MAX_RAW_NESTED_DEPTH = 4
    private val MAX_RAW_NESTED_ENTRIES = 32

    private fun isValidCidr(raw: String, ipv6: Boolean): Boolean {
        val slash = raw.indexOf('/')
        if (slash <= 0 || slash != raw.lastIndexOf('/')) return false
        val ipPart = raw.substring(0, slash)
        val prefix = raw.substring(slash + 1).toIntOrNull() ?: return false
        return if (ipv6) {
            prefix in 0..128 && ipPart.contains(':') &&
                ipPart.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }
        } else {
            val parts = ipPart.split('.')
            prefix in 0..32 && parts.size == 4 && parts.all { p ->
                p.isNotEmpty() && p.length <= 3 && p.all(Char::isDigit) && (p.toIntOrNull() in 0..255)
            }
        }
    }

    private fun isBoundedJsonElement(el: JsonElement, depth: Int = 0): Boolean {
        if (depth > MAX_RAW_NESTED_DEPTH) return false
        return when (el) {
            is JsonObject -> el.size <= MAX_RAW_NESTED_ENTRIES && el.values.all { isBoundedJsonElement(it, depth + 1) }
            is JsonArray -> el.size <= MAX_RAW_NESTED_ENTRIES && el.all { isBoundedJsonElement(it, depth + 1) }
            is JsonPrimitive -> el.content.length <= 2048
        }
    }

    fun validateCustomRule(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_RULE_LEN ||
            trimmed.any { it.isISOControl() || it == '"' || it == '\'' }
        ) return null
        val parts = trimmed.split(',').map { it.trim() }
        if (parts.size !in 3..4) return null
        val type = parts[0].uppercase(Locale.ROOT)
        val value = parts[1]
        val action = parts[2].uppercase(Locale.ROOT)
        if (type !in VALID_RULE_TYPES) return null
        if (value.isEmpty() || value.any { it.isWhitespace() }) return null
        if ((type == "DOMAIN" || type == "DOMAIN-SUFFIX") && !DOMAIN_RULE_REGEX.matches(value)) {
            return null
        }
        if (type == "IP-CIDR" && !isValidCidr(value, ipv6 = false)) return null
        if (type == "IP-CIDR6" && !isValidCidr(value, ipv6 = true)) return null
        if (type == "PROCESS-NAME" && (value.contains("..") || value.contains('/') || value.contains('\\'))) {
            return null
        }
        if (action !in VALID_RULE_ACTIONS) return null
        if (parts.size == 4) {
            val opt = parts[3].lowercase(Locale.ROOT)
            if (opt != "no-resolve" || type !in setOf("IP-CIDR", "IP-CIDR6", "GEOIP")) return null
            return "$type,$value,$action,no-resolve"
        }
        return "$type,$value,$action"
    }

    internal fun isAetheriaWebRtcNode(node: ServerNode): Boolean {
        if (node.obfs?.kind.equals("webrtc", ignoreCase = true)) return true
        val raw = node.rawProxyConfigJson ?: return false
        return runCatching {
            val obfsEl = json.parseToJsonElement(raw).jsonObject["obfs"]
            (obfsEl as? JsonPrimitive)?.content?.equals("webrtc", ignoreCase = true) == true
        }.getOrDefault(false)
    }

    /**
     * Resolves any forced TUN MTU override for the active selection.
     * Ensures Aetheria/WebRTC MTU = 1280 clamp also applies when `AUTO` can route through a WebRTC node.
     */
    fun resolveTunForcedMtu(
        selectedNode: ServerNode?,
        allNodes: List<ServerNode>,
        selectedProxyName: String,
    ): Int? {
        selectedNode?.turn?.mtu?.let { return it }
        if (selectedNode != null && isAetheriaWebRtcNode(selectedNode)) return 1280
        val isAutoMode = selectedProxyName.equals("AUTO", ignoreCase = true)
        if (isAutoMode && allNodes.any { it.turn == null && isAetheriaWebRtcNode(it) }) {
            return 1280
        }
        return null
    }

    fun tunParamsFor(profile: PerfProfile): TunProfileParams = when (profile) {
        PerfProfile.BALANCED -> TunProfileParams(
            mtu = 1500,
            gso = true,
            gsoMaxSize = 65536,
            keepAliveInterval = 30,
            tcpConcurrent = true,
        )
        PerfProfile.LOW_LATENCY -> TunProfileParams(
            mtu = 1420,
            gso = true,
            gsoMaxSize = 65536,
            keepAliveInterval = 15,
            tcpConcurrent = true,
        )
        PerfProfile.THROUGHPUT -> TunProfileParams(
            mtu = 1500,
            gso = true,
            gsoMaxSize = 65536,
            keepAliveInterval = 60,
            tcpConcurrent = true,
        )
    }

    fun buildConfig(
        selected: ServerNode,
        allNodes: List<ServerNode>,
        routing: RoutingMode,
        ipv6: Boolean = false,
        bypassLan: Boolean = true,
        debugLogging: Boolean = false,
        rejectInsecureTls: Boolean = true,
        dnsPreset: String = "yandex_doh",
        customDnsUrl: String = "",
        fakeIpEnabled: Boolean = true,
        clientFingerprint: String = "",
        autoFastestEnabled: Boolean = true,
        autoGoal: AutoGoal = AutoGoal.FASTEST,
        preferAutoProxy: Boolean = true,
        vpnActive: Boolean = false,
        adblockEnabled: Boolean = false,
        customRules: List<String> = emptyList(),
        perfProfile: PerfProfile = PerfProfile.BALANCED,
        useMrsRules: Boolean = true,
        hasLocalRuMrs: Boolean = false,
        vkTurnLocalPort: Int? = null,
        localProxyPort: Int? = null,
        localProxyAuth: String? = null,
        allowLan: Boolean = false,
        fragmentEnabled: Boolean = false,
        fragmentLength: String = "10-20",
        fragmentDelay: String = "0",
        fragmentMaxSplit: String = "0",
        singMuxEnabled: Boolean = false,
        singMuxProtocol: String = "h2mux",
        singMuxMaxConnections: Int = 4,
        singMuxOnlyTcp: Boolean = false,
    ): BuiltCitrusConfig {
        val normalizedFp = clientFingerprint.trim().lowercase(Locale.ROOT)
            .takeIf { it in VALID_CLIENT_FINGERPRINTS }
        val fragmentOptsObj = if (fragmentEnabled) {
            buildFragmentOptsObject(fragmentLength, fragmentDelay, fragmentMaxSplit)
        } else null
        val singMuxOptsObj = if (singMuxEnabled) {
            buildSingMuxObject(singMuxProtocol, singMuxMaxConnections, singMuxOnlyTcp)
        } else null

        val ordered = buildList {
            add(selected)
            allNodes.forEach { if (it.id != selected.id) add(it) }
        }

        val usedNamesLower = linkedSetOf<String>().apply { addAll(RESERVED_PROXY_NAMES) }
        val idToName = linkedMapOf<String, String>()
        val nodeById = linkedMapOf<String, ServerNode>()
        val proxiesList = mutableListOf<JsonObject>()
        val proxyNames = mutableListOf<JsonElement>()
        val autoNodeNames = mutableListOf<JsonElement>()

        for (node in ordered) {
            if (idToName.containsKey(node.id)) continue
            val rawType = node.rawProxyConfigJson?.let { raw ->
                runCatching { json.parseToJsonElement(raw).jsonObject["type"] }
                    .getOrNull()
                    ?.let { (it as? JsonPrimitive)?.content }
            }
            if (rawType.equals("vmess", ignoreCase = true)) continue
            if (node.turn != null && node.id != selected.id) continue

            val baseName = node.name.trim().ifEmpty { "${node.server}:${node.port}" }
            var candidate = baseName
            var suffix = 2
            while (!usedNamesLower.add(candidate.lowercase(Locale.ROOT))) {
                candidate = "$baseName #$suffix"
                suffix++
            }
            proxiesList.add(
                nodeToProxyObject(
                    node = node,
                    uniqueName = candidate,
                    rejectInsecureTls = rejectInsecureTls,
                    vkTurnLocalPort = vkTurnLocalPort,
                    clientFingerprintOverride = normalizedFp,
                    fragmentOpts = fragmentOptsObj,
                    singMuxOpts = singMuxOptsObj,
                )
            )
            val nameEl = JsonPrimitive(candidate)
            proxyNames.add(nameEl)
            if (node.turn == null) {
                autoNodeNames.add(nameEl)
            }
            idToName[node.id] = candidate
            nodeById[node.id] = node
        }

        require(proxiesList.isNotEmpty()) {
            "В профиле нет поддерживаемых серверов (vmess не поддерживается)"
        }

        val useMrsActive = useMrsRules && hasLocalRuMrs
        val rules = buildList {
            if (bypassLan) {
                add(JsonPrimitive("IP-CIDR,127.0.0.0/8,DIRECT,no-resolve"))
                add(JsonPrimitive("IP-CIDR,10.0.0.0/8,DIRECT,no-resolve"))
                add(JsonPrimitive("IP-CIDR,100.64.0.0/10,DIRECT,no-resolve"))
                add(JsonPrimitive("IP-CIDR,172.16.0.0/12,DIRECT,no-resolve"))
                add(JsonPrimitive("IP-CIDR,192.168.0.0/16,DIRECT,no-resolve"))
                add(JsonPrimitive("IP-CIDR,169.254.0.0/16,DIRECT,no-resolve"))
                add(JsonPrimitive("IP-CIDR,224.0.0.0/4,DIRECT,no-resolve"))
                add(JsonPrimitive("IP-CIDR6,::1/128,DIRECT,no-resolve"))
                add(JsonPrimitive("IP-CIDR6,fc00::/7,DIRECT,no-resolve"))
                add(JsonPrimitive("IP-CIDR6,fe80::/10,DIRECT,no-resolve"))
            }
            if (!ipv6) {
                add(JsonPrimitive("IP-CIDR6,::/0,REJECT,no-resolve"))
            }
            customRules.take(MAX_CUSTOM_RULES).mapNotNull(::validateCustomRule).distinct().forEach { rule ->
                add(JsonPrimitive(rule))
            }
            if (adblockEnabled) {
                if (useMrsActive) {
                    add(JsonPrimitive("RULE-SET,ads-reject,REJECT"))
                } else {
                    add(JsonPrimitive("GEOSITE,category-ads-all,REJECT"))
                }
            }
            when (routing) {
                RoutingMode.ALL_EXCEPT_RU -> {
                    if (useMrsActive) {
                        add(JsonPrimitive("RULE-SET,ru-direct,DIRECT"))
                        add(JsonPrimitive("RULE-SET,ru-ip,DIRECT,no-resolve"))
                    } else {
                        add(JsonPrimitive("GEOSITE,category-ru,DIRECT"))
                        add(JsonPrimitive("GEOIP,RU,DIRECT"))
                    }
                    add(JsonPrimitive("MATCH,PROXY"))
                }
                RoutingMode.RU_BLOCKED -> {
                    if (useMrsActive) {
                        add(JsonPrimitive("RULE-SET,ru-blocked-domain,PROXY"))
                        add(JsonPrimitive("RULE-SET,ru-blocked-ip,PROXY,no-resolve"))
                        add(JsonPrimitive("MATCH,DIRECT"))
                    } else {
                        add(JsonPrimitive("GEOSITE,category-ru,DIRECT"))
                        add(JsonPrimitive("GEOIP,RU,DIRECT"))
                        add(JsonPrimitive("MATCH,PROXY"))
                    }
                }
                RoutingMode.GLOBAL -> {
                    add(JsonPrimitive("MATCH,PROXY"))
                }
                RoutingMode.ONLY_RU -> {
                    if (useMrsActive) {
                        add(JsonPrimitive("RULE-SET,ru-direct,PROXY"))
                        add(JsonPrimitive("RULE-SET,ru-ip,PROXY,no-resolve"))
                    } else {
                        add(JsonPrimitive("GEOSITE,category-ru,PROXY"))
                        add(JsonPrimitive("GEOIP,RU,PROXY"))
                    }
                    add(JsonPrimitive("MATCH,DIRECT"))
                }
            }
        }

        val dnsServers = resolveDnsServers(dnsPreset, customDnsUrl)
        val dnsMap = linkedMapOf<String, JsonElement>(
            "enable" to JsonPrimitive(true),
            "ipv6" to JsonPrimitive(ipv6),
            "use-hosts" to JsonPrimitive(false),
            "respect-rules" to JsonPrimitive(true),
            "cache-algorithm" to JsonPrimitive("arc"),
            "enhanced-mode" to JsonPrimitive(if (fakeIpEnabled) "fake-ip" else "redir-host"),
        )
        if (fakeIpEnabled) {
            dnsMap["fake-ip-range"] = JsonPrimitive("198.18.0.1/16")
            dnsMap["fake-ip-filter-mode"] = JsonPrimitive("blacklist")
            dnsMap["fake-ip-filter"] = JsonArray(
                listOf(
                    "*.lan",
                    "*.local",
                    "localhost.ptlogin2.qq.com",
                    "+.msftconnecttest.com",
                    "+.msftncsi.com",
                    "time.*.com",
                    "ntp.*.com",
                ).map(::JsonPrimitive)
            )
        }
        dnsMap["proxy-server-nameserver"] = JsonArray(
            listOf("https://1.1.1.1/dns-query", "https://9.9.9.9/dns-query", "tls://1.1.1.1:853")
                .map(::JsonPrimitive)
        )
        dnsMap["default-nameserver"] = JsonArray(listOf("1.1.1.1", "9.9.9.9").map(::JsonPrimitive))
        dnsMap["nameserver"] = JsonArray(dnsServers.map(::JsonPrimitive))
        dnsMap["nameserver-policy"] = JsonObject(
            buildMap {
                put("*.lan", JsonPrimitive("system"))
                put("*.local", JsonPrimitive("system"))
                if (routing == RoutingMode.ALL_EXCEPT_RU || routing == RoutingMode.RU_BLOCKED) {
                    put(
                        if (useMrsActive) "rule-set:ru-direct" else "geosite:category-ru",
                        JsonArray(dnsServers.map(::JsonPrimitive)),
                    )
                }
            }
        )

        val useAuto = autoFastestEnabled && autoNodeNames.size > 1
        val proxyGroups = buildList {
            val selectMembers = if (useAuto) {
                listOf(JsonPrimitive("AUTO")) + proxyNames
            } else {
                proxyNames
            }
            add(
                JsonObject(
                    mapOf(
                        "name" to JsonPrimitive("PROXY"),
                        "type" to JsonPrimitive("select"),
                        "proxies" to JsonArray(selectMembers),
                    )
                )
            )
            if (useAuto) {
                val autoMap = linkedMapOf<String, JsonElement>(
                    "name" to JsonPrimitive("AUTO"),
                    "type" to JsonPrimitive(autoGoal.groupType),
                    "url" to JsonPrimitive(autoGoal.healthUrl),
                    "interval" to JsonPrimitive(autoGoal.intervalSec),
                    "timeout" to JsonPrimitive(5000),
                    "max-failed-times" to JsonPrimitive(3),
                    "expected-status" to JsonPrimitive("204"),
                    "lazy" to JsonPrimitive(!vpnActive),
                    "proxies" to JsonArray(autoNodeNames),
                )
                if (autoGoal.groupType == "url-test") {
                    autoMap["tolerance"] = JsonPrimitive(autoGoal.toleranceMs)
                }
                if (autoGoal.groupType == "load-balance" && autoGoal.strategy != null) {
                    autoMap["strategy"] = JsonPrimitive(autoGoal.strategy)
                }
                add(JsonObject(autoMap))
            }
        }

        val tunParams = tunParamsFor(perfProfile)
        val root = linkedMapOf<String, JsonElement>(
            "allow-lan" to JsonPrimitive(false),
            "mode" to JsonPrimitive("rule"),
            "log-level" to JsonPrimitive(if (debugLogging) "info" else "warning"),
            "ipv6" to JsonPrimitive(ipv6),
            "tcp-concurrent" to JsonPrimitive(tunParams.tcpConcurrent),
            "keep-alive-interval" to JsonPrimitive(tunParams.keepAliveInterval),
            "unified-delay" to JsonPrimitive(true),
            "geodata-loader" to JsonPrimitive("memconservative"),
            "geo-auto-update" to JsonPrimitive(false),
            "geox-url" to JsonObject(
                mapOf(
                    "geoip" to JsonPrimitive("https://github.com/runetfreedom/russia-v2ray-rules-dat/releases/latest/download/geoip.dat"),
                    "geosite" to JsonPrimitive("https://github.com/runetfreedom/russia-v2ray-rules-dat/releases/latest/download/geosite.dat"),
                )
            ),
            "find-process-mode" to JsonPrimitive("off"),
            "geodata-mode" to JsonPrimitive(!useMrsActive),
            "profile" to JsonObject(
                mapOf(
                    "store-selected" to JsonPrimitive(false),
                    "store-fake-ip" to JsonPrimitive(fakeIpEnabled),
                )
            ),
        )
        if (localProxyPort != null && localProxyPort in 1..65535 && !localProxyAuth.isNullOrBlank()) {
            val sep = localProxyAuth.indexOf(':')
            val pwPart = if (sep >= 0) localProxyAuth.substring(sep + 1) else ""
            val resolved = LanProxyHelper.resolveMixedProxySettings(
                port = localProxyPort,
                allowLanRequested = allowLan,
                password = pwPart,
                fallbackUsername = if (sep > 0) localProxyAuth.substring(0, sep) else LanProxyHelper.DEFAULT_USERNAME,
            )
            if (resolved != null) {
                root["allow-lan"] = JsonPrimitive(resolved.allowLan)
                root["bind-address"] = JsonPrimitive(resolved.bindAddress)
                root["mixed-port"] = JsonPrimitive(resolved.port)
                root["authentication"] = JsonArray(listOf(JsonPrimitive(resolved.authEntry)))
            }
        }
        if (useMrsActive) {
            root["rule-providers"] = JsonObject(
                mapOf(
                    "ru-direct" to JsonObject(
                        mapOf(
                            "type" to JsonPrimitive("file"),
                            "behavior" to JsonPrimitive("domain"),
                            "format" to JsonPrimitive("mrs"),
                            "path" to JsonPrimitive("./rules/category-ru.mrs"),
                        )
                    ),
                    "ru-ip" to JsonObject(
                        mapOf(
                            "type" to JsonPrimitive("file"),
                            "behavior" to JsonPrimitive("ipcidr"),
                            "format" to JsonPrimitive("mrs"),
                            "path" to JsonPrimitive("./rules/ru-ip.mrs"),
                        )
                    ),
                    "ru-blocked-domain" to JsonObject(
                        mapOf(
                            "type" to JsonPrimitive("file"),
                            "behavior" to JsonPrimitive("domain"),
                            "format" to JsonPrimitive("mrs"),
                            "path" to JsonPrimitive("./rules/ru-blocked-domain.mrs"),
                        )
                    ),
                    "ru-blocked-ip" to JsonObject(
                        mapOf(
                            "type" to JsonPrimitive("file"),
                            "behavior" to JsonPrimitive("ipcidr"),
                            "format" to JsonPrimitive("mrs"),
                            "path" to JsonPrimitive("./rules/ru-blocked-ip.mrs"),
                        )
                    ),
                    "ads-reject" to JsonObject(
                        mapOf(
                            "type" to JsonPrimitive("file"),
                            "behavior" to JsonPrimitive("domain"),
                            "format" to JsonPrimitive("mrs"),
                            "path" to JsonPrimitive("./rules/category-ads-all.mrs"),
                        )
                    ),
                )
            )
        }
        root["sniffer"] = JsonObject(
            mapOf(
                "enable" to JsonPrimitive(true),
                "force-dns-mapping" to JsonPrimitive(true),
                "parse-pure-ip" to JsonPrimitive(true),
                "override-destination" to JsonPrimitive(true),
                "sniff" to JsonObject(
                    mapOf(
                        "HTTP" to JsonObject(
                            mapOf(
                                "ports" to JsonArray(listOf(JsonPrimitive(80), JsonPrimitive("8080-8880"))),
                                "override-destination" to JsonPrimitive(true),
                            )
                        ),
                        "TLS" to JsonObject(
                            mapOf("ports" to JsonArray(listOf(JsonPrimitive(443), JsonPrimitive(8443))))
                        ),
                        "QUIC" to JsonObject(
                            mapOf("ports" to JsonArray(listOf(JsonPrimitive(443), JsonPrimitive(8443))))
                        ),
                    )
                ),
            )
        )
        root["dns"] = JsonObject(dnsMap)
        root["proxies"] = JsonArray(proxiesList)
        root["proxy-groups"] = JsonArray(proxyGroups)
        root["rules"] = JsonArray(rules)

        val selectedName = if (preferAutoProxy && useAuto && selected.turn == null) {
            "AUTO"
        } else {
            idToName[selected.id] ?: idToName.values.first()
        }
        val yaml = renderYaml(JsonObject(root))
        return BuiltCitrusConfig(
            yaml = yaml,
            selectedProxyName = selectedName,
            nodeIdToProxyName = idToName,
        )
    }

    internal fun buildFragmentOptsObject(
        length: String,
        delay: String,
        maxSplit: String,
    ): JsonObject? {
        val normLen = length.trim().ifEmpty { "10-20" }
        val normDelay = delay.trim().ifEmpty { "0" }
        val normMax = maxSplit.trim().ifEmpty { "0" }
        if (!FRAGMENT_RANGE_REGEX.matches(normLen) ||
            !FRAGMENT_RANGE_REGEX.matches(normDelay) ||
            !FRAGMENT_RANGE_REGEX.matches(normMax)
        ) return null
        val minLen = normLen.substringBefore('-').toIntOrNull() ?: return null
        val maxLen = normLen.substringAfter('-', normLen).toIntOrNull() ?: return null
        if (minLen < 1 || maxLen < 1) return null
        return JsonObject(
            linkedMapOf(
                "packets" to JsonPrimitive("tlshello"),
                "length" to JsonPrimitive(normLen),
                "delay" to JsonPrimitive(normDelay),
                "max-split" to JsonPrimitive(normMax),
            )
        )
    }

    internal fun buildSingMuxObject(
        protocol: String,
        maxConnections: Int,
        onlyTcp: Boolean,
    ): JsonObject {
        val safeProto = protocol.trim().lowercase(Locale.ROOT).takeIf { it in VALID_SMUX_PROTOCOLS } ?: "h2mux"
        val safeMaxConn = maxConnections.coerceIn(1, 16)
        return JsonObject(
            linkedMapOf(
                "enabled" to JsonPrimitive(true),
                "protocol" to JsonPrimitive(safeProto),
                "max-connections" to JsonPrimitive(safeMaxConn),
                "only-tcp" to JsonPrimitive(onlyTcp),
            )
        )
    }

    private val FRAGMENT_EXCLUDED_PLUGIN_KEYS = setOf("shadow-tls-opts", "restls-opts", "jls-opts")

    internal fun isFragmentEligible(
        proxyType: String?,
        obfsKind: String?,
        proxyMap: Map<String, JsonElement> = emptyMap(),
        tlsEnabled: Boolean? = null,
    ): Boolean {
        if (obfsKind.equals("webrtc", ignoreCase = true)) return false
        if (FRAGMENT_EXCLUDED_PLUGIN_KEYS.any { proxyMap.containsKey(it) }) return false
        return when (proxyType) {
            "vless" -> {
                val effectiveTls = tlsEnabled
                    ?: (proxyMap["tls"] as? JsonPrimitive)?.content?.equals("true", ignoreCase = true)
                    ?: false
                effectiveTls
            }
            "trojan", "anytls" -> true
            else -> false
        }
    }

    internal fun isSingMuxEligible(proxyType: String?, obfsKind: String?, isTurnNode: Boolean): Boolean {
        if (isTurnNode || obfsKind.equals("webrtc", ignoreCase = true)) return false
        return proxyType == "vless" || proxyType == "trojan" || proxyType == "ss" || proxyType == "anytls"
    }

    /**
     * Ensures an authenticated mixed HTTP/SOCKS proxy is configured in the generated
     * Clash/Citrus YAML. Fail-closed: refuses `allow-lan: true` without a strong password.
     */
    internal fun injectLocalProxyIntoYaml(
        yaml: String,
        port: Int,
        authEntry: String,
        allowLan: Boolean = false,
    ): String {
        require(port in 1..65535) { "Invalid local proxy port" }
        require(authEntry.isNotBlank() && authEntry.contains(':')) { "Invalid local proxy auth entry" }
        val sep = authEntry.indexOf(':')
        val userPart = authEntry.substring(0, sep).ifEmpty { LanProxyHelper.DEFAULT_USERNAME }
        val pwPart = authEntry.substring(sep + 1)
        val resolved = LanProxyHelper.resolveMixedProxySettings(
            port = port,
            allowLanRequested = allowLan,
            password = pwPart,
            fallbackUsername = userPart,
        ) ?: throw IllegalArgumentException("Invalid local proxy credentials")
        val dropPrefixes = listOf("mixed-port:", "port:", "socks-port:", "bind-address:", "allow-lan:", "authentication:")
        val srcLines = yaml.lineSequence().toList()
        val filtered = ArrayList<String>(srcLines.size + 6)
        var skippingList = false
        for (line in srcLines) {
            val isTopLevel = line.isNotEmpty() && !line[0].isWhitespace()
            if (isTopLevel) {
                skippingList = false
                val trimmed = line.trimStart()
                if (dropPrefixes.any { trimmed.startsWith(it) }) {
                    if (trimmed.startsWith("authentication:")) {
                        skippingList = true
                    }
                    continue
                }
            } else if (skippingList) {
                continue
            }
            filtered.add(line)
        }
        val header = buildList {
            add("allow-lan: ${resolved.allowLan}")
            add("bind-address: ${yamlScalar(resolved.bindAddress)}")
            add("mixed-port: ${resolved.port}")
            add("authentication:")
            add("  - ${yamlScalar(resolved.authEntry)}")
        }
        return (header + filtered).joinToString(separator = "\n", postfix = "\n")
    }

    fun buildSingleProxyYaml(node: ServerNode, rejectInsecureTls: Boolean = true): String {
        val obj = nodeToProxyObject(
            node,
            node.name.ifBlank { "${node.server}:${node.port}" },
            rejectInsecureTls = rejectInsecureTls,
        )
        return json.encodeToString(JsonObject.serializer(), obj)
    }

    private fun isAllowedProxyEntry(
        k: String,
        v: JsonElement,
        proxyType: String?,
        isTurnNode: Boolean,
        rejectInsecureTls: Boolean,
    ): Boolean {
        if (k !in ALLOWED_RAW_PROXY_KEYS) return false
        if (k == "dns" && proxyType != "wireguard" && proxyType != "wg") return false
        if (k == "skip-cert-verify" && rejectInsecureTls) return false
        if (!isBoundedJsonElement(v)) return false
        if (k == "server" && !isTurnNode) {
            val host = (v as? JsonPrimitive)?.content?.trim().orEmpty()
            if (!SubscriptionParser.isValidServerHost(host)) return false
        }
        if (k == "port" && !isTurnNode) {
            val prt = (v as? JsonPrimitive)?.content?.toIntOrNull()
            if (prt == null || prt !in 1..65535) return false
        }
        if (k == "ports" || k == "mport" || k == "backup-ports") {
            val s = (v as? JsonPrimitive)?.content ?: return false
            if (!PORTS_VALUE_REGEX.matches(s)) return false
        }
        if (k == "hop-interval") {
            val n = (v as? JsonPrimitive)?.content?.toIntOrNull()
            if (n == null || n <= 0) return false
        }
        if (k == "mtu") {
            val n = (v as? JsonPrimitive)?.content?.toIntOrNull()
            val validRange = if (proxyType == "wireguard" || proxyType == "wg") 1280..1420 else 576..1500
            if (n == null || n !in validRange) return false
        }
        if (k == "udp-mtu") {
            val n = (v as? JsonPrimitive)?.content?.toIntOrNull()
            if (n == null || n !in 576..1420) return false
        }
        if (k == "cwnd") {
            val n = (v as? JsonPrimitive)?.content?.toIntOrNull()
            if (n == null || n !in 1..65536) return false
        }
        if (k == "initial-stream-receive-window" || k == "max-stream-receive-window" ||
            k == "initial-connection-receive-window" || k == "max-connection-receive-window"
        ) {
            val n = (v as? JsonPrimitive)?.content?.toLongOrNull()
            if (n == null || n <= 0L) return false
        }
        if (k == "obfs-min-packet-size" || k == "obfs-max-packet-size") {
            val n = (v as? JsonPrimitive)?.content?.toIntOrNull()
            if (n == null || n !in 1..65535) return false
        }
        if (k == "fragment-opts") {
            val obj = v as? JsonObject ?: return false
            if (proxyType != "vless" && proxyType != "trojan" && proxyType != "anytls") return false
            val packets = (obj["packets"] as? JsonPrimitive)?.content ?: "tlshello"
            if (!packets.equals("tlshello", ignoreCase = true)) return false
            for (fk in listOf("length", "delay", "max-split")) {
                val fv = (obj[fk] as? JsonPrimitive)?.content ?: continue
                if (!FRAGMENT_RANGE_REGEX.matches(fv)) return false
            }
        }
        if (k == "smux") {
            val obj = v as? JsonObject ?: return false
            if (isTurnNode || proxyType == "hysteria2" || proxyType == "hy2" || proxyType == "tuic") return false
            val proto = (obj["protocol"] as? JsonPrimitive)?.content?.lowercase(Locale.ROOT)
            if (proto != null && proto !in VALID_SMUX_PROTOCOLS) return false
            val maxConn = (obj["max-connections"] as? JsonPrimitive)?.content?.toIntOrNull()
            if (maxConn != null && maxConn !in 0..16) return false
        }
        if (k == "amnezia-wg-option") {
            val obj = v as? JsonObject ?: return false
            if (proxyType != "wireguard" && proxyType != "wg") return false
            val intKeys = setOf("jc", "jmin", "jmax", "s1", "s2")
            val headerKeys = setOf("h1", "h2", "h3", "h4")
            for ((ak, av) in obj) {
                val lowerKey = ak.lowercase(Locale.ROOT)
                val raw = (av as? JsonPrimitive)?.content?.trim() ?: return false
                when (lowerKey) {
                    in intKeys -> {
                        val num = raw.toLongOrNull() ?: return false
                        if (num < 0L) return false
                    }
                    in headerKeys -> {
                        if (!FRAGMENT_RANGE_REGEX.matches(raw)) return false
                    }
                    else -> return false
                }
            }
        }
        return true
    }

    fun nodeToProxyObject(
        node: ServerNode,
        uniqueName: String,
        rejectInsecureTls: Boolean = true,
        vkTurnLocalPort: Int? = null,
        clientFingerprintOverride: String? = null,
        fragmentOpts: JsonObject? = null,
        singMuxOpts: JsonObject? = null,
    ): JsonObject {
        fun applyAdvancedOptions(
            map: MutableMap<String, JsonElement>,
            effectiveType: String?,
            rawKeys: Set<String> = emptySet(),
        ) {
            val obfsKind = (map["obfs"] as? JsonPrimitive)?.content ?: node.obfs?.kind
            if (clientFingerprintOverride != null &&
                (effectiveType == "vless" || effectiveType == "trojan" || effectiveType == "anytls")
            ) {
                map["client-fingerprint"] = JsonPrimitive(clientFingerprintOverride)
            }
            val hasExcludedPlugin = FRAGMENT_EXCLUDED_PLUGIN_KEYS.any { it in rawKeys || map.containsKey(it) }
            val fragEligible = !hasExcludedPlugin && isFragmentEligible(effectiveType, obfsKind, map)
            if (fragEligible) {
                if (fragmentOpts != null && !map.containsKey("fragment-opts")) {
                    map["fragment-opts"] = fragmentOpts
                }
            } else {
                map.remove("fragment-opts")
            }
            if (singMuxOpts != null && isSingMuxEligible(effectiveType, obfsKind, node.turn != null) && !map.containsKey("smux")) {
                map["smux"] = singMuxOpts
            }
        }

        node.rawProxyConfigJson?.let { raw ->
            runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()?.let { parsed ->
                val rawType = (parsed["type"] as? JsonPrimitive)?.content?.lowercase(Locale.ROOT)
                val map = linkedMapOf<String, JsonElement>()
                for ((k, v) in parsed) {
                    if (!isAllowedProxyEntry(k, v, rawType, isTurnNode = node.turn != null, rejectInsecureTls = rejectInsecureTls)) {
                        continue
                    }
                    map[k] = v
                }
                // Always pin server/port to loopback bridge port for vkturn/wbturn nodes (M-10).
                if (node.turn != null) {
                    map["server"] = JsonPrimitive("127.0.0.1")
                    map["port"] = JsonPrimitive((vkTurnLocalPort ?: node.port).coerceIn(1, 65535))
                    map["mtu"] = JsonPrimitive(node.turn.mtu.coerceIn(1280, 1420))
                } else {
                    if (!map.containsKey("server")) {
                        require(SubscriptionParser.isValidServerHost(node.server)) { "Недопустимый адрес сервера" }
                        map["server"] = JsonPrimitive(node.server)
                    }
                    if (!map.containsKey("port")) {
                        require(node.port in 1..65535) { "Недопустимый порт сервера" }
                        map["port"] = JsonPrimitive(node.port)
                    }
                }
                map["name"] = JsonPrimitive(uniqueName)
                if (!map.containsKey("udp")) map["udp"] = JsonPrimitive(true)
                if (rejectInsecureTls) {
                    map["skip-cert-verify"] = JsonPrimitive(false)
                }
                val isRawAetheria = (map["obfs"] as? JsonPrimitive)?.content?.equals("webrtc", ignoreCase = true) == true
                if (isRawAetheria) {
                    if (!map.containsKey("disable-mtu-discovery")) {
                        map["disable-mtu-discovery"] = JsonPrimitive(true)
                    }
                    if (!map.containsKey("udp-mtu")) {
                        map["udp-mtu"] = JsonPrimitive(1120)
                    }
                }
                applyAdvancedOptions(map, rawType, parsed.keys)
                return JsonObject(map)
            }
        }

        val effectiveSkipCert = node.skipCertVerify && !rejectInsecureTls

        val m = linkedMapOf<String, JsonElement>(
            "name" to JsonPrimitive(uniqueName),
            "server" to JsonPrimitive(node.server),
            "port" to JsonPrimitive(node.port),
            "udp" to JsonPrimitive(true),
        )

        when (node.protocol) {
            Protocol.HYSTERIA2 -> {
                m["type"] = JsonPrimitive("hysteria2")
                m["password"] = JsonPrimitive(node.credential)
                node.mport?.takeIf { PORTS_VALUE_REGEX.matches(it) }?.let { m["ports"] = JsonPrimitive(it) }
                node.upMbps?.let { m["up"] = JsonPrimitive("$it mbps") }
                node.downMbps?.let { m["down"] = JsonPrimitive("$it mbps") }
                node.obfs?.let { obfs ->
                    m["obfs"] = JsonPrimitive(obfs.kind)
                    if (obfs.password.isNotEmpty()) m["obfs-password"] = JsonPrimitive(obfs.password)
                    obfs.strict?.let { m["obfs-strict"] = JsonPrimitive(it) }
                    obfs.backupPorts?.takeIf { PORTS_VALUE_REGEX.matches(it) }?.let { m["backup-ports"] = JsonPrimitive(it) }
                    obfs.congestionController?.takeIf { it.isNotBlank() }?.let { m["congestion-controller"] = JsonPrimitive(it) }
                    obfs.minPacketSize?.let { m["obfs-min-packet-size"] = JsonPrimitive(it) }
                    obfs.maxPacketSize?.let { m["obfs-max-packet-size"] = JsonPrimitive(it) }
                    if (obfs.kind.equals("webrtc", ignoreCase = true)) {
                        m["disable-mtu-discovery"] = JsonPrimitive(true)
                        m["udp-mtu"] = JsonPrimitive(1120)
                    }
                }
                node.sni?.let { m["sni"] = JsonPrimitive(it) }
                if (node.alpn.isNotEmpty()) m["alpn"] = JsonArray(node.alpn.map(::JsonPrimitive))
                if (effectiveSkipCert) m["skip-cert-verify"] = JsonPrimitive(true)
                node.pinSha256?.let { m["fingerprint"] = JsonPrimitive(it) }
            }
            Protocol.VLESS -> {
                m["type"] = JsonPrimitive("vless")
                m["uuid"] = JsonPrimitive(node.credential)
                m["tls"] = JsonPrimitive(node.tls)
                node.flow?.let { m["flow"] = JsonPrimitive(it) }
                node.sni?.let { m["servername"] = JsonPrimitive(it) }
                node.fingerprint?.let { m["client-fingerprint"] = JsonPrimitive(it) }
                if (effectiveSkipCert) m["skip-cert-verify"] = JsonPrimitive(true)
                if (node.alpn.isNotEmpty()) m["alpn"] = JsonArray(node.alpn.map(::JsonPrimitive))
                node.reality?.let { r ->
                    val rm = linkedMapOf<String, JsonElement>("public-key" to JsonPrimitive(r.publicKey))
                    if (r.shortId.isNotEmpty()) rm["short-id"] = JsonPrimitive(r.shortId)
                    m["reality-opts"] = JsonObject(rm)
                }
                val net = node.transport.network
                m["network"] = JsonPrimitive(net)
                when (net) {
                    "ws" -> {
                        val ws = linkedMapOf<String, JsonElement>(
                            "path" to JsonPrimitive(node.transport.path ?: "/")
                        )
                        node.transport.host?.let { ws["headers"] = JsonObject(mapOf("Host" to JsonPrimitive(it))) }
                        m["ws-opts"] = JsonObject(ws)
                    }
                    "grpc" -> {
                        node.transport.serviceName?.let {
                            m["grpc-opts"] = JsonObject(mapOf("grpc-service-name" to JsonPrimitive(it)))
                        }
                    }
                    "xhttp", "splithttp" -> {
                        val xh = linkedMapOf<String, JsonElement>(
                            "path" to JsonPrimitive(node.transport.path ?: "/")
                        )
                        node.transport.host?.let { xh["host"] = JsonPrimitive(it) }
                        node.transport.mode?.let { xh["mode"] = JsonPrimitive(it) }
                        m["xhttp-opts"] = JsonObject(xh)
                    }
                }
            }
            Protocol.TROJAN -> {
                m["type"] = JsonPrimitive("trojan")
                m["password"] = JsonPrimitive(node.credential)
                node.sni?.let { m["sni"] = JsonPrimitive(it) }
                node.fingerprint?.let { m["client-fingerprint"] = JsonPrimitive(it) }
                if (effectiveSkipCert) m["skip-cert-verify"] = JsonPrimitive(true)
                if (node.alpn.isNotEmpty()) m["alpn"] = JsonArray(node.alpn.map(::JsonPrimitive))
                val net = node.transport.network
                if (net != "tcp") m["network"] = JsonPrimitive(net)
                if (net == "ws") {
                    val ws = linkedMapOf<String, JsonElement>("path" to JsonPrimitive(node.transport.path ?: "/"))
                    node.transport.host?.let { ws["headers"] = JsonObject(mapOf("Host" to JsonPrimitive(it))) }
                    m["ws-opts"] = JsonObject(ws)
                } else if (net == "grpc") {
                    node.transport.serviceName?.let {
                        m["grpc-opts"] = JsonObject(mapOf("grpc-service-name" to JsonPrimitive(it)))
                    }
                }
            }
            Protocol.SHADOWSOCKS -> {
                m["type"] = JsonPrimitive("ss")
                m["cipher"] = JsonPrimitive(node.cipher ?: "aes-256-gcm")
                m["password"] = JsonPrimitive(node.credential)
            }
            Protocol.TUIC -> {
                m["type"] = JsonPrimitive("tuic")
                m["uuid"] = JsonPrimitive(node.credential)
                node.cipher?.takeIf { it.isNotEmpty() }?.let { m["password"] = JsonPrimitive(it) }
                node.sni?.let { m["sni"] = JsonPrimitive(it) }
                if (node.alpn.isNotEmpty()) m["alpn"] = JsonArray(node.alpn.map(::JsonPrimitive))
                if (effectiveSkipCert) m["skip-cert-verify"] = JsonPrimitive(true)
                m["congestion-controller"] = JsonPrimitive("bbr")
                m["udp-relay-mode"] = JsonPrimitive("native")
            }
            Protocol.WIREGUARD -> {
                m["type"] = JsonPrimitive("wireguard")
                val turn = node.turn
                if (turn != null) {
                    m["server"] = JsonPrimitive("127.0.0.1")
                    m["port"] = JsonPrimitive(vkTurnLocalPort ?: node.port)
                    m["ip"] = JsonPrimitive(turn.innerIp.substringBefore("/").ifBlank { "10.66.66.2" })
                    m["mtu"] = JsonPrimitive(turn.mtu.coerceIn(1280, 1420))
                    m["dns"] = JsonArray(listOf(JsonPrimitive("1.1.1.1"), JsonPrimitive("8.8.8.8")))
                    val pub = turn.innerPublicKey.ifBlank { node.reality?.publicKey.orEmpty() }
                    if (pub.isNotEmpty()) m["public-key"] = JsonPrimitive(pub)
                } else {
                    node.reality?.publicKey?.takeIf { it.isNotEmpty() }?.let { m["public-key"] = JsonPrimitive(it) }
                }
                m["private-key"] = JsonPrimitive(node.credential)
                m["remote-dns-resolve"] = JsonPrimitive(true)
            }
            Protocol.ANYTLS -> {
                m["type"] = JsonPrimitive("anytls")
                m["password"] = JsonPrimitive(node.credential)
                node.sni?.let { m["sni"] = JsonPrimitive(it) }
                node.fingerprint?.let { m["client-fingerprint"] = JsonPrimitive(it) }
                if (effectiveSkipCert) m["skip-cert-verify"] = JsonPrimitive(true)
                if (node.alpn.isNotEmpty()) m["alpn"] = JsonArray(node.alpn.map(::JsonPrimitive))
            }
            Protocol.SOCKS5 -> {
                m["type"] = JsonPrimitive("socks5")
                node.flow?.takeIf { it.isNotEmpty() }?.let { m["username"] = JsonPrimitive(it) }
                if (node.credential.isNotEmpty()) m["password"] = JsonPrimitive(node.credential)
                if (node.tls) m["tls"] = JsonPrimitive(true)
                if (effectiveSkipCert) m["skip-cert-verify"] = JsonPrimitive(true)
            }
            Protocol.HTTP -> {
                m["type"] = JsonPrimitive("http")
                node.flow?.takeIf { it.isNotEmpty() }?.let { m["username"] = JsonPrimitive(it) }
                if (node.credential.isNotEmpty()) m["password"] = JsonPrimitive(node.credential)
                if (node.tls) m["tls"] = JsonPrimitive(true)
                node.sni?.let { m["sni"] = JsonPrimitive(it) }
                if (effectiveSkipCert) m["skip-cert-verify"] = JsonPrimitive(true)
            }
        }

        val effectiveType = (m["type"] as? JsonPrimitive)?.content?.lowercase(Locale.ROOT)
        node.extraParamsJson?.let { raw ->
            runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()?.forEach { (k, v) ->
                if (!m.containsKey(k) &&
                    isAllowedProxyEntry(
                        k = k,
                        v = v,
                        proxyType = effectiveType,
                        isTurnNode = node.turn != null,
                        rejectInsecureTls = rejectInsecureTls,
                    )
                ) {
                    m[k] = v
                }
            }
        }

        if (rejectInsecureTls && m.containsKey("skip-cert-verify")) {
            m["skip-cert-verify"] = JsonPrimitive(false)
        }

        applyAdvancedOptions(m, effectiveType)

        return JsonObject(m)
    }

    private fun renderYaml(root: JsonObject): String {
        val sb = StringBuilder()
        appendYamlObject(sb, root, indent = 0)
        return sb.toString()
    }

    private fun appendYamlObject(sb: StringBuilder, obj: JsonObject, indent: Int) {
        val pad = "  ".repeat(indent)
        for ((k, v) in obj) {
            val safeKey = yamlKey(k)
            when (v) {
                is JsonObject -> {
                    sb.append(pad).append(safeKey).append(":\n")
                    appendYamlObject(sb, v, indent + 1)
                }
                is JsonArray -> {
                    if (v.isEmpty()) {
                        sb.append(pad).append(safeKey).append(": []\n")
                    } else {
                        sb.append(pad).append(safeKey).append(":\n")
                        appendYamlArray(sb, v, indent + 1)
                    }
                }
                else -> {
                    sb.append(pad).append(safeKey).append(": ").append(yamlValue(v)).append('\n')
                }
            }
        }
    }

    private fun appendYamlArray(sb: StringBuilder, arr: JsonArray, indent: Int) {
        val pad = "  ".repeat(indent)
        for (item in arr) {
            when (item) {
                is JsonObject -> sb.append(pad).append("- ").append(json.encodeToString(JsonObject.serializer(), item)).append('\n')
                is JsonArray -> sb.append(pad).append("- ").append(json.encodeToString(JsonArray.serializer(), item)).append('\n')
                else -> sb.append(pad).append("- ").append(yamlValue(item)).append('\n')
            }
        }
    }

    private fun yamlValue(el: JsonElement): String {
        val prim = el as? JsonPrimitive ?: return el.toString()
        return if (prim.isString) yamlScalar(prim.content) else prim.content
    }

    private fun yamlKey(k: String): String =
        if (k.matches(Regex("[A-Za-z0-9_-]+"))) k else yamlScalar(k)

    internal fun yamlScalar(s: String): String {
        val sb = StringBuilder(s.length + 2)
        sb.append('"')
        for (ch in s) {
            when {
                ch == '\\' -> sb.append("\\\\")
                ch == '"' -> sb.append("\\\"")
                ch == '\n' -> sb.append("\\n")
                ch == '\r' -> sb.append("\\r")
                ch == '\t' -> sb.append("\\t")
                ch.code in 0x00..0x1F || ch.code == 0x7F || ch == '\u0085' || ch == '\u2028' || ch == '\u2029' ->
                    sb.append("\\u%04x".format(ch.code))
                else -> sb.append(ch)
            }
        }
        sb.append('"')
        return sb.toString()
    }
}
