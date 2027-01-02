package app.astat.android

import app.astat.android.core.AppBrand
import app.astat.android.core.CitrusConfigBuilder
import app.astat.android.core.ExitIpChecker
import app.astat.android.core.HealthHelper
import app.astat.android.core.HealthProbePool
import app.astat.android.core.InUseTracker
import app.astat.android.core.KillSwitchStatusHelper
import app.astat.android.core.LanProxyHelper
import app.astat.android.core.LogSanitizer
import app.astat.android.core.SubscriptionParser
import app.astat.android.data.AppSettings
import app.astat.android.data.AutoGoal
import app.astat.android.data.Formatters
import app.astat.android.data.KillSwitchLevel
import app.astat.android.data.NodeHealth
import app.astat.android.data.Protocol
import app.astat.android.data.RoutingMode
import app.astat.android.data.ServerHealthFilter
import app.astat.android.data.ServerNode
import app.astat.android.data.StoredRelayState
import app.astat.android.data.TurnParams
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class PrismV7Test {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun sampleNode(id: String, name: String, proto: Protocol = Protocol.VLESS, delayMs: Int? = null) =
        ServerNode(
            id = id,
            name = name,
            protocol = proto,
            server = "203.0.113.10",
            port = 443,
            credential = "secret-cred",
            tls = true,
            delayMs = delayMs,
        )

    @Test
    fun versionAndGradleVersionCodeMatchPrism701() {
        assertEquals("7.0.1", AppBrand.RELEASE_VERSION)
        assertEquals("Prism", AppBrand.RELEASE_CODENAME)

        val gradleFile = listOf(File("build.gradle.kts"), File("app/build.gradle.kts")).firstOrNull { it.isFile }
        assertNotNull("Expected app/build.gradle.kts", gradleFile)
        val txt = gradleFile!!.readText()
        assertTrue(txt.contains("val appVersionName = \"7.0.1\""))
        assertTrue(txt.contains("val appBaseVersionCode = 70100"))
        assertTrue(txt.contains("useLegacyPackaging = true"))
    }

    @Test
    fun autoGoalsMapToExpectedCitrusGroupsAndExcludeVkTurn() {
        val n1 = sampleNode("n1", "DE-Fast")
        val n2 = sampleNode("n2", "FI-Stable")
        val vk = sampleNode("vk", "VK-Bridge", Protocol.WIREGUARD).copy(
            turn = TurnParams(source = "vk", link = "https://vk.com/call/join/abc", mtu = 1280),
        )

        val fastest = CitrusConfigBuilder.buildConfig(
            selected = n1,
            allNodes = listOf(n1, n2, vk),
            routing = RoutingMode.ALL_EXCEPT_RU,
            autoGoal = AutoGoal.FASTEST,
            preferAutoProxy = true,
            vpnActive = true,
        )
        assertEquals("AUTO", fastest.selectedProxyName)
        assertTrue(fastest.yaml.contains("\"name\":\"AUTO\""))
        assertTrue(fastest.yaml.contains("\"type\":\"url-test\""))
        assertTrue(fastest.yaml.contains("\"interval\":60"))
        assertTrue(fastest.yaml.contains("\"tolerance\":50"))
        assertTrue(fastest.yaml.contains("\"lazy\":false"))
        assertTrue(fastest.yaml.contains("unified-delay: true"))
        assertFalse(fastest.yaml.contains("global-client-fingerprint"))
        assertFalse("vkturn node must be excluded from AUTO", fastest.yaml.contains("VK-Bridge"))

        val stable = CitrusConfigBuilder.buildConfig(n1, listOf(n1, n2), RoutingMode.GLOBAL, autoGoal = AutoGoal.STABLE, vpnActive = false)
        assertTrue(stable.yaml.contains("\"type\":\"fallback\""))
        assertTrue(stable.yaml.contains("\"interval\":120"))
        assertTrue(stable.yaml.contains("\"lazy\":true"))

        val gaming = CitrusConfigBuilder.buildConfig(n1, listOf(n1, n2), RoutingMode.GLOBAL, autoGoal = AutoGoal.GAMING)
        assertTrue(gaming.yaml.contains("\"type\":\"url-test\""))
        assertTrue(gaming.yaml.contains("\"tolerance\":30"))

        val streaming = CitrusConfigBuilder.buildConfig(n1, listOf(n1, n2), RoutingMode.GLOBAL, autoGoal = AutoGoal.STREAMING)
        assertTrue(streaming.yaml.contains("\"type\":\"load-balance\""))
        assertTrue(streaming.yaml.contains("\"strategy\":\"sticky-sessions\""))

        val balance = CitrusConfigBuilder.buildConfig(n1, listOf(n1, n2), RoutingMode.GLOBAL, autoGoal = AutoGoal.BALANCE)
        assertTrue(balance.yaml.contains("\"type\":\"load-balance\""))
        assertTrue(balance.yaml.contains("\"strategy\":\"consistent-hashing\""))
        assertTrue(balance.yaml.contains("\"interval\":180"))

        // Manual pick overrides default AUTO selection
        val manual = CitrusConfigBuilder.buildConfig(n1, listOf(n1, n2), RoutingMode.GLOBAL, preferAutoProxy = false)
        assertEquals("DE-Fast", manual.selectedProxyName)
    }

    @Test
    fun legacyJsonDecodesCleanlyWithPrismV7Defaults() {
        val legacy = """
            {
              "schemaVersion": 1,
              "settings": {
                "darkMode": true,
                "routingMode": "ALL_EXCEPT_RU"
              },
              "subscriptions": [],
              "nodes": []
            }
        """.trimIndent()
        val decoded = json.decodeFromString(StoredRelayState.serializer(), legacy)
        val s = decoded.settings
        assertTrue(s.autoFastestEnabled)
        assertEquals(AutoGoal.FASTEST, s.autoGoal)
        assertTrue(s.preferAutoProxy)
        assertFalse(s.transferCheckEnabled)
        assertFalse(s.fixedMixedPortEnabled)
        assertEquals(7890, s.fixedMixedPort)
        assertFalse(s.allowLan)
        assertEquals("", s.lanProxyPassword)
        assertFalse(s.fragmentEnabled)
        assertFalse(s.singMuxEnabled)
        assertFalse(s.killSwitchEnabled)
        assertEquals(AppSettings(), s.copy(darkMode = true, routingMode = RoutingMode.ALL_EXCEPT_RU))
    }

    @Test
    fun nodeHealthSummaryFilteringAndPinnedOrderWorkCorrectly() {
        val a = sampleNode("a", "AliveNode", delayMs = 45)
        val c = sampleNode("c", "CachedNode", delayMs = 95)
        val d = sampleNode("d", "DeadNode", delayMs = -1)
        val u = sampleNode("u", "UntestedNode", delayMs = null)
        val t = sampleNode("t", "TestingNode", delayMs = null)
        val nodes = listOf(a, c, d, u, t)
        val healthMap = mapOf(
            "a" to NodeHealth.Alive(45),
            "c" to NodeHealth.Cached(95),
            "d" to NodeHealth.Dead("Timeout"),
            "t" to NodeHealth.Testing,
        )

        val summary = HealthHelper.computeSummary(nodes, healthMap)
        assertEquals(1, summary.alive)
        assertEquals(1, summary.cached)
        assertEquals(2, summary.reachable)
        assertEquals(1, summary.dead)
        assertEquals(1, summary.testing)
        assertEquals(1, summary.untested)
        assertEquals("2 / 5 живых · 1 не отвечают · 1 тест…", summary.summaryText())

        assertEquals(listOf("a", "c", "d", "u", "t"), HealthHelper.filterByHealth(nodes, healthMap, ServerHealthFilter.ALL).map { it.id })
        assertEquals(listOf("a", "c"), HealthHelper.filterByHealth(nodes, healthMap, ServerHealthFilter.ALIVE).map { it.id })
        assertEquals(listOf("a", "c", "u", "t"), HealthHelper.filterByHealth(nodes, healthMap, ServerHealthFilter.HIDE_DEAD).map { it.id })

        // Dead vs Untested never conflate
        assertTrue(HealthHelper.initialHealthFromDelay(-1) is NodeHealth.Dead)
        assertTrue(HealthHelper.initialHealthFromDelay(null) is NodeHealth.Untested)
        assertTrue(HealthHelper.initialHealthFromDelay(80) is NodeHealth.Cached)

        // _pinned row lock preserves original order during live updates
        val pinned = listOf("d", "u", "a")
        val reordered = HealthHelper.applyPinnedOrder(listOf(a, c, d, u), pinned)
        assertEquals(listOf("d", "u", "a", "c"), reordered.map { it.id })
    }

    @Test
    fun healthProbePoolSilentReleaseFreesWorkersBehindSlowNodes() = runTest {
        val items = listOf("slow1", "slow2", "fast")
        val started = AtomicInteger(0)
        val fastStartedBeforeSlowFinished = booleanArrayOf(false)
        val slowFinished = booleanArrayOf(false)

        val results = HealthProbePool.run(
            items = items,
            idOf = { it },
            workers = 2,
            silentReleaseMs = 1500L,
            maxSilentExtra = 4,
        ) { id ->
            started.incrementAndGet()
            if (id.startsWith("slow")) {
                delay(2400L)
                slowFinished[0] = true
                NodeHealth.Dead("timeout")
            } else {
                if (!slowFinished[0]) fastStartedBeforeSlowFinished[0] = true
                delay(50L)
                NodeHealth.Alive(33)
            }
        }
        assertTrue("Expected fast probe to start via silent release before slow nodes finished", fastStartedBeforeSlowFinished[0])
        assertEquals(NodeHealth.Alive(33), results["fast"])
        assertTrue(results["slow1"] is NodeHealth.Dead)
    }

    @Test
    fun allowLanRefusesMissingOrWeakPasswordFailClosed() {
        val refusedBlank = LanProxyHelper.resolveMixedProxySettings(
            port = 7890,
            allowLanRequested = true,
            password = "",
        )
        assertNull(refusedBlank)

        val refusedShort = LanProxyHelper.resolveMixedProxySettings(
            port = 7890,
            allowLanRequested = true,
            password = "short",
        )
        assertNotNull(refusedShort)
        assertFalse(refusedShort!!.allowLan)
        assertEquals("127.0.0.1", refusedShort.bindAddress)
        assertTrue(refusedShort.refusedLanWithoutAuth)

        val strongPw = LanProxyHelper.generateCsprngPassword()
        assertTrue(LanProxyHelper.isStrongLanPassword(strongPw))
        val allowed = LanProxyHelper.resolveMixedProxySettings(
            port = 7890,
            allowLanRequested = true,
            password = strongPw,
        )
        assertNotNull(allowed)
        assertTrue(allowed!!.allowLan)
        assertEquals("*", allowed.bindAddress)
        assertFalse(allowed.refusedLanWithoutAuth)

        val yamlFailClosed = CitrusConfigBuilder.injectLocalProxyIntoYaml(
            yaml = "mode: \"rule\"\n",
            port = 7890,
            authEntry = "astat:weak",
            allowLan = true,
        )
        assertTrue(yamlFailClosed.contains("allow-lan: false"))
        assertTrue(yamlFailClosed.contains("bind-address: \"127.0.0.1\""))

        val yamlAllowed = CitrusConfigBuilder.injectLocalProxyIntoYaml(
            yaml = "mode: \"rule\"\n",
            port = 7890,
            authEntry = "astat:$strongPw",
            allowLan = true,
        )
        assertTrue(yamlAllowed.contains("allow-lan: true"))
        assertTrue(yamlAllowed.contains("bind-address: \"*\""))
    }

    @Test
    fun transferCheckStrictlyRequiresOptInAndUnmeteredNetwork() {
        assertFalse(HealthHelper.isTransferCheckAllowed(enabled = false, isUnmetered = false))
        assertFalse(HealthHelper.isTransferCheckAllowed(enabled = false, isUnmetered = true))
        assertFalse(HealthHelper.isTransferCheckAllowed(enabled = true, isUnmetered = false))
        assertTrue(HealthHelper.isTransferCheckAllowed(enabled = true, isUnmetered = true))
    }

    @Test
    fun fragmentOptsAndSingMuxApplyOnlyToCompatibleProtocols() {
        val frag = CitrusConfigBuilder.buildFragmentOptsObject("10-20", "1-3", "4")
        val mux = CitrusConfigBuilder.buildSingMuxObject("h2mux", 4, onlyTcp = true)
        assertNotNull(frag)
        assertNull(CitrusConfigBuilder.buildFragmentOptsObject("0-10", "0", "0"))
        assertNull(CitrusConfigBuilder.buildFragmentOptsObject("bad", "0", "0"))

        val vless = sampleNode("v1", "VLESS", Protocol.VLESS)
        val vlessObj = CitrusConfigBuilder.nodeToProxyObject(vless, "VLESS", fragmentOpts = frag, singMuxOpts = mux)
        assertTrue(vlessObj["fragment-opts"] is JsonObject)
        assertTrue(vlessObj["smux"] is JsonObject)

        // Non-TLS VLESS must NOT receive fragment-opts (Go core rejects non-TLS fragment-opts!)
        val vlessPlain = vless.copy(id = "v-plain", tls = false)
        val vlessPlainObj = CitrusConfigBuilder.nodeToProxyObject(vlessPlain, "VLESS-Plain", fragmentOpts = frag, singMuxOpts = mux)
        assertFalse("fragment-opts must be skipped on non-TLS VLESS", vlessPlainObj.containsKey("fragment-opts"))
        assertTrue(vlessPlainObj["smux"] is JsonObject)

        // Plugin nodes (shadow-tls-opts / restls-opts / jls-opts) must NOT receive fragment-opts
        val vlessPlugin = vless.copy(
            id = "v-plugin",
            rawProxyConfigJson = """{"type":"vless","server":"203.0.113.10","port":443,"uuid":"11111111-2222-3333-4444-555555555555","tls":true,"fragment-opts":{"packets":"tlshello","length":"10-20"},"shadow-tls-opts":{}}""",
        )
        assertFalse(
            "fragment-opts must be dropped when shadow-tls-opts present",
            CitrusConfigBuilder.isFragmentEligible(
                "vless",
                null,
                mapOf("tls" to JsonPrimitive(true), "shadow-tls-opts" to JsonObject(emptyMap())),
            ),
        )
        assertFalse(
            "fragment-opts must be dropped when restls-opts present",
            CitrusConfigBuilder.isFragmentEligible(
                "vless",
                null,
                mapOf("tls" to JsonPrimitive(true), "restls-opts" to JsonObject(emptyMap())),
            ),
        )
        assertFalse(
            "fragment-opts must be dropped when jls-opts present",
            CitrusConfigBuilder.isFragmentEligible(
                "vless",
                null,
                mapOf("tls" to JsonPrimitive(true), "jls-opts" to JsonObject(emptyMap())),
            ),
        )
        // Raw JSON non-TLS VLESS carrying fragment-opts must have it stripped!
        val vlessRawNonTls = vless.copy(
            id = "v-raw-nontls",
            rawProxyConfigJson = """{"type":"vless","server":"203.0.113.10","port":443,"uuid":"11111111-2222-3333-4444-555555555555","tls":false,"fragment-opts":{"packets":"tlshello","length":"10-20"}}""",
        )
        assertFalse(
            "raw non-TLS VLESS fragment-opts must be stripped",
            CitrusConfigBuilder.nodeToProxyObject(vlessRawNonTls, "RawNonTls", fragmentOpts = frag).containsKey("fragment-opts"),
        )
        assertFalse(
            "raw VLESS with shadow-tls-opts must have fragment-opts stripped even when plugin filtered by allowlist",
            CitrusConfigBuilder.nodeToProxyObject(vlessPlugin, "RawPlugin", fragmentOpts = frag).containsKey("fragment-opts"),
        )

        val hy2WebRtc = SubscriptionParser.parseUri(
            "hysteria2://pw@203.0.113.20:443/?obfs=webrtc&sni=test.org#Aetheria",
            "Main",
        )!!
        val hy2Obj = CitrusConfigBuilder.nodeToProxyObject(hy2WebRtc, "Aetheria", fragmentOpts = frag, singMuxOpts = mux)
        assertFalse("fragment-opts must be skipped on Hysteria2/WebRTC", hy2Obj.containsKey("fragment-opts"))
        assertFalse("smux must be skipped on Hysteria2/WebRTC", hy2Obj.containsKey("smux"))
    }

    @Test
    fun amneziaWgUriAndIniParseCleanlyWithoutSecretLogging() {
        val uri = "awg://SUPER_PRIVATE_KEY_BASE64=@203.0.113.55:51820?publickey=PUBKEY123&address=10.8.1.2/32&mtu=1360&jc=4&jmin=40&jmax=70&s1=15&s2=25&h1=1001&h2=1002-2002&h3=1003&h4=1004-1009#DE-AWG"
        val node = SubscriptionParser.parseUri(uri, "AWG")
        assertNotNull(node)
        assertEquals(Protocol.WIREGUARD, node!!.protocol)
        assertEquals("AWG", Formatters.protocolChip(node))
        assertNull("rawUri must not duplicate private key", node.rawUri)

        val obj = CitrusConfigBuilder.nodeToProxyObject(node, "DE-AWG")
        val awgOpts = obj["amnezia-wg-option"] as? JsonObject
        assertNotNull(awgOpts)
        assertEquals("4", (awgOpts!!["jc"] as JsonPrimitive).content)
        assertEquals("1002-2002", (awgOpts["h2"] as JsonPrimitive).content)
        assertEquals("1004-1009", (awgOpts["h4"] as JsonPrimitive).content)

        val ini = """
            [Interface]
            PrivateKey = SECRET_INI_KEY
            Address = 10.9.0.2/32
            MTU = 1320
            Jc = 5
            Jmin = 50
            Jmax = 100
            S1 = 20
            S2 = 30
            H1 = 11
            H2 = 22
            H3 = 33
            H4 = 44

            [Peer]
            PublicKey = PEER_PUB_KEY
            Endpoint = 198.51.100.77:51820
        """.trimIndent()
        val fromIni = SubscriptionParser.parsePayload(ini, "INI")
        assertEquals(1, fromIni.size)
        assertEquals("AWG", Formatters.protocolChip(fromIni.first()))
        assertEquals(51820, fromIni.first().port)

        // SSRF check rejects loopback awg://
        assertNull(SubscriptionParser.parseUri("awg://KEY@127.0.0.1:51820#Bad", "AWG"))

        // LogSanitizer redacts awg:// URI and secrets
        val redacted = LogSanitizer.redact("Failed import $uri", maskPublicIps = true)
        assertFalse(redacted.contains("SUPER_PRIVATE_KEY_BASE64"))
        assertTrue(redacted.contains("awg://[REDACTED]"))
    }

    @Test
    fun exitIpMaskingParsingAndHonestKillSwitchEvaluation() = runTest {
        assertEquals("93.•••.•••.34", ExitIpChecker.maskIp("93.184.216.34"))
        assertEquals("2001:••••:••••:1", ExitIpChecker.maskIp("2001:db8::1"))
        val parsed = ExitIpChecker.parseExitIpJson(
            """{"ip":"93.184.216.34","country_code":"de","country":"Germany","connection":{"isp":"Test ISP"}}""",
            nowEpochSec = 100L,
        )
        assertNotNull(parsed)
        assertEquals("DE", parsed!!.countryCode)
        assertEquals("Germany", parsed.countryName)

        // Refuses when disconnected (no proxy)
        assertTrue(ExitIpChecker.fetchViaTunnel(null).isFailure)

        // Honest Android Kill Switch levels
        assertEquals(
            KillSwitchLevel.SYSTEM_LOCKDOWN,
            KillSwitchStatusHelper.evaluate(alwaysOnVpn = true, lockdownEnabled = true, inAppGuardEnabled = false).level,
        )
        assertEquals(
            KillSwitchLevel.ALWAYS_ON_NO_LOCKDOWN,
            KillSwitchStatusHelper.evaluate(alwaysOnVpn = true, lockdownEnabled = false, inAppGuardEnabled = true).level,
        )
        assertEquals(
            KillSwitchLevel.ROUTE_TRAP_ONLY,
            KillSwitchStatusHelper.evaluate(alwaysOnVpn = false, lockdownEnabled = false, inAppGuardEnabled = true).level,
        )
        assertEquals(
            KillSwitchLevel.INACTIVE,
            KillSwitchStatusHelper.evaluate(alwaysOnVpn = false, lockdownEnabled = false, inAppGuardEnabled = false).level,
        )
    }

    @Test
    fun inUseTrackerExtractsRealActiveNodesAndIgnoresReservedGroups() {
        val map = mapOf(
            "FI-Fast" to "n-fi",
            "DE-Backup" to "n-de",
        )
        val fromChains = InUseTracker.extractActiveNodeIds(
            chainsList = listOf(
                listOf("FI-Fast", "AUTO", "PROXY"),
                listOf("DIRECT"),
                listOf("DE-Backup", "AUTO", "PROXY"),
            ),
            proxyNameToNodeId = map,
            autoNowProxyName = "FI-Fast",
        )
        assertEquals(setOf("n-fi", "n-de"), fromChains)

        // Fallback to AUTO.now only when an active connection traversed AUTO without mapped leaf
        val fromAutoFallback = InUseTracker.extractActiveNodeIds(
            chainsList = listOf(listOf("AUTO", "PROXY")),
            proxyNameToNodeId = map,
            autoNowProxyName = "DE-Backup",
        )
        assertEquals(setOf("n-de"), fromAutoFallback)

        // Zero connections -> never emit fake active dot
        assertTrue(
            InUseTracker.extractActiveNodeIds(
                chainsList = emptyList(),
                proxyNameToNodeId = map,
                autoNowProxyName = "FI-Fast",
            ).isEmpty()
        )
    }

    @Test
    fun transferCheckUrlValidationBlocksSsrfAndCleartext() = runTest {
        assertTrue(HealthHelper.isSafeTransferUrl(HealthHelper.TRANSFER_CHECK_URL))
        assertFalse(HealthHelper.isSafeTransferUrl("http://speed.cloudflare.com/__down?bytes=131072"))
        assertFalse(HealthHelper.isSafeTransferUrl("https://127.0.0.1/__down?bytes=131072"))
        assertFalse(HealthHelper.isSafeTransferUrl("https://169.254.169.254/latest/meta-data"))
        assertFalse(HealthHelper.isSafeTransferUrl("https://user:pass@speed.cloudflare.com/__down"))
        assertFalse(HealthHelper.isSafeTransferUrl("https://192.168.1.1/test"))
        assertFalse(HealthHelper.isSafeTransferUrl("https://[::1]/test"))
        assertTrue(
            HealthHelper.runTransferCheck(
                enabled = true,
                isUnmetered = true,
                tunnelProxy = null,
                targetUrl = "https://127.0.0.1/evil",
            ).isFailure
        )
        assertTrue(
            HealthHelper.runTransferCheck(
                enabled = true,
                isUnmetered = false,
                tunnelProxy = null,
            ).isFailure
        )
    }
}
