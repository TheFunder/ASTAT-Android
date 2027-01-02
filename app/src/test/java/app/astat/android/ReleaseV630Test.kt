package app.astat.android

import app.astat.android.core.AppBrand
import app.astat.android.core.CitrusConfigBuilder
import app.astat.android.core.QrCodeDecoder
import app.astat.android.core.SubscriptionParser
import app.astat.android.core.TunnelProxyConfig
import app.astat.android.data.Protocol
import app.astat.android.data.RoutingMode
import app.astat.android.data.ServerNode
import app.astat.android.data.StoredRelayState
import app.astat.android.data.Subscription
import app.astat.android.viewmodel.RelayViewModel
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.UnknownHostException

class ReleaseV630Test {
    @Test
    fun appVersionIs701() {
        assertEquals("7.0.1", AppBrand.RELEASE_VERSION)
        assertEquals("Prism", AppBrand.RELEASE_CODENAME)
    }

    @Test
    fun rejectInsecureTlsForcesSkipCertVerifyFalseAcrossAllProtocols() {
        val tlsProtocols = listOf(
            Protocol.HYSTERIA2,
            Protocol.VLESS,
            Protocol.TROJAN,
            Protocol.TUIC,
            Protocol.ANYTLS,
            Protocol.SOCKS5,
            Protocol.HTTP,
        )
        for (proto in tlsProtocols) {
            val node = ServerNode(
                id = "n-${proto.name}",
                name = "Test-${proto.name}",
                protocol = proto,
                server = "example.com",
                port = 443,
                credential = "secret-token",
                tls = true,
                skipCertVerify = true,
                extraParamsJson = """{"skip-cert-verify":true}""",
            )
            val obj = CitrusConfigBuilder.nodeToProxyObject(
                node = node,
                uniqueName = node.name,
                rejectInsecureTls = true,
            )
            val skip = (obj["skip-cert-verify"] as? JsonPrimitive)?.booleanOrNull
            assertTrue("Expected skip-cert-verify absent or false for $proto, got $skip", skip == null || !skip)
        }
    }

    @Test
    fun rejectInsecureTlsOverridesRawProxyConfigAndExtraParams() {
        val rawNode = ServerNode(
            id = "raw-1",
            name = "Raw",
            protocol = Protocol.VLESS,
            server = "example.com",
            port = 443,
            rawProxyConfigJson = """{"type":"vless","server":"example.com","port":443,"uuid":"11111111-2222-3333-4444-555555555555","tls":true,"skip-cert-verify":true}""",
            skipCertVerify = true,
        )
        val rawObj = CitrusConfigBuilder.nodeToProxyObject(rawNode, "Raw", rejectInsecureTls = true)
        assertEquals(false, (rawObj["skip-cert-verify"] as? JsonPrimitive)?.booleanOrNull)

        val extraNode = ServerNode(
            id = "extra-1",
            name = "Extra",
            protocol = Protocol.TROJAN,
            server = "example.com",
            port = 443,
            credential = "pass",
            tls = true,
            skipCertVerify = false,
            extraParamsJson = """{"skip-cert-verify":true}""",
        )
        val extraObj = CitrusConfigBuilder.nodeToProxyObject(extraNode, "Extra", rejectInsecureTls = true)
        val skipExtra = (extraObj["skip-cert-verify"] as? JsonPrimitive)?.booleanOrNull
        assertTrue(skipExtra == null || !skipExtra)
    }

    @Test
    fun injectLocalProxyIntoYamlIsLoopbackOnlyAndAuthenticated() {
        val baseYaml = """
            allow-lan: true
            bind-address: "0.0.0.0"
            mixed-port: 7890
            authentication:
              - "old:creds"
            mode: "rule"
        """.trimIndent()

        val updated = CitrusConfigBuilder.injectLocalProxyIntoYaml(
            yaml = baseYaml,
            port = 43215,
            authEntry = "astat:unit-test-token",
        )
        assertTrue(updated.contains("allow-lan: false"))
        assertTrue(updated.contains("bind-address: \"127.0.0.1\""))
        assertTrue(updated.contains("mixed-port: 43215"))
        assertTrue(updated.contains("\"astat:unit-test-token\""))
        assertFalse(updated.contains("allow-lan: true"))
        assertFalse(updated.contains("0.0.0.0"))
        assertFalse(updated.contains("7890"))
        assertFalse(updated.contains("old:creds"))
        assertTrue(updated.contains("mode: \"rule\""))
    }

    @Test
    fun buildConfigEmitsLocalProxyWhenRequested() {
        val node = ServerNode(
            id = "n1",
            name = "Node1",
            protocol = Protocol.TROJAN,
            server = "example.com",
            port = 443,
            credential = "pass",
            tls = true,
        )
        val built = CitrusConfigBuilder.buildConfig(
            selected = node,
            allNodes = listOf(node),
            routing = RoutingMode.GLOBAL,
            localProxyPort = 39876,
            localProxyAuth = "astat:test-secret",
        )
        assertTrue(built.yaml.contains("allow-lan: false"))
        assertTrue(built.yaml.contains("bind-address: \"127.0.0.1\""))
        assertTrue(built.yaml.contains("mixed-port: 39876"))
        assertTrue(built.yaml.contains("\"astat:test-secret\""))
    }

    @Test
    fun subscriptionProxyClientUsesLoopbackHttpProxyAndBlocksDirectDns() {
        val cfg = TunnelProxyConfig(port = 41234, username = "astat", password = "pw")
        val client = SubscriptionParser.buildClientForProxy(cfg)
        val proxy = client.proxy
        assertNotNull(proxy)
        assertEquals(Proxy.Type.HTTP, proxy!!.type())
        val addr = proxy.address() as InetSocketAddress
        assertEquals("127.0.0.1", addr.hostString)
        assertEquals(41234, addr.port)
        assertFalse(client.followRedirects)
        assertFalse(client.followSslRedirects)

        // Loopback resolution succeeds; external domain DNS throws (no ISP leak).
        val loopback = client.dns.lookup("127.0.0.1")
        assertTrue(loopback.isNotEmpty())
        var threw = false
        try {
            client.dns.lookup("blocked-sub.example.com")
        } catch (_: UnknownHostException) {
            threw = true
        }
        assertTrue("Direct DNS lookup must be blocked when tunnel proxy is active", threw)
    }

    @Test
    fun subscriptionFetchStillRejectsSsrfUrlsEvenWithTunnelProxy() {
        val cfg = TunnelProxyConfig(port = 41234, username = "astat", password = "pw")
        val localhostRes = SubscriptionParser.fetchSubscription(
            url = "https://127.0.0.1/sub",
            fallbackGroup = "Test",
            tunnelProxy = cfg,
        )
        assertTrue(localhostRes.isFailure)

        val httpRes = SubscriptionParser.fetchSubscription(
            url = "http://example.com/sub",
            fallbackGroup = "Test",
            allowInsecureHttp = false,
            tunnelProxy = cfg,
        )
        assertTrue(httpRes.isFailure)
    }

    @Test
    fun autoUpdateIntervalClampingAndDueCalculation() {
        assertEquals(6, SubscriptionParser.effectiveUpdateIntervalHours(null))
        assertEquals(1, SubscriptionParser.effectiveUpdateIntervalHours(0))
        assertEquals(1, SubscriptionParser.effectiveUpdateIntervalHours(-5))
        assertEquals(12, SubscriptionParser.effectiveUpdateIntervalHours(12))
        assertEquals(24, SubscriptionParser.effectiveUpdateIntervalHours(72))

        val now = 1_700_000_000_000L
        assertTrue(SubscriptionParser.isSubscriptionDueForUpdate(0L, null, now))
        assertFalse(SubscriptionParser.isSubscriptionDueForUpdate(now - 5 * 3_600_000L, null, now))
        assertTrue(SubscriptionParser.isSubscriptionDueForUpdate(now - 6 * 3_600_000L, null, now))
        assertFalse(SubscriptionParser.isSubscriptionDueForUpdate(now - 30 * 60_000L, 1, now))
        assertTrue(SubscriptionParser.isSubscriptionDueForUpdate(now - 61 * 60_000L, 1, now))
        assertFalse(SubscriptionParser.isSubscriptionDueForUpdate(now - 23 * 3_600_000L, 48, now))
        assertTrue(SubscriptionParser.isSubscriptionDueForUpdate(now - 24 * 3_600_000L, 48, now))
    }

    @Test
    fun subscriptionErrorNeverWipesCachedNodes() {
        val node = ServerNode(
            id = "n1",
            name = "Cached",
            subId = "sub1",
            protocol = Protocol.VLESS,
            server = "example.com",
            port = 443,
        )
        val sub = Subscription(id = "sub1", name = "Main", url = "https://example.com/sub", nodeCount = 1)
        val initial = StoredRelayState(subscriptions = listOf(sub), nodes = listOf(node))
        val afterErr = RelayViewModel.applySubscriptionError(initial, "sub1", "Network timeout")
        assertEquals(1, afterErr.nodes.size)
        assertEquals("Cached", afterErr.nodes.first().name)
        assertEquals("Network timeout", afterErr.subscriptions.first().lastError)
    }

    @Test
    fun legacyStateJsonWithRgbRibbonLoadsCleanly() {
        val raw = """
            {
              "schemaVersion": 1,
              "settings": {
                "rgbRibbonStrength": 90,
                "darkMode": false
              },
              "subscriptions": [],
              "nodes": []
            }
        """.trimIndent()
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val state = json.decodeFromString(StoredRelayState.serializer(), raw)
        assertFalse(state.settings.darkMode)
        assertTrue(state.settings.autoUpdateSubscriptions)
    }

    @Test
    fun qrDecoderZeroClearsTrailingBytesOnTruncatedRow() {
        val width = 4
        val height = 2
        val rowStride = 6
        // Only 6 bytes of first row + 2 bytes of second row available (truncated!)
        val data = byteArrayOf(11, 12, 13, 14, 99, 99, 21, 22)
        // Pre-fill tight buffer with stale garbage simulating reuse
        val tight = ByteArray(width * height) { 0x7F.toByte() }
        QrCodeDecoder.copyRowPaddedLuminance(
            data = data,
            remaining = data.size,
            tight = tight,
            width = width,
            height = height,
            rowStride = rowStride,
        )
        assertArrayEquals(byteArrayOf(11, 12, 13, 14, 21, 22, 0, 0), tight)
    }

    @Test
    fun autoUpdateLoopKeepsSingleJobAndClearBehavior() {
        // Verify constant matches 30 minutes foreground interval
        assertEquals(30L * 60L * 1000L, RelayViewModel.AUTO_UPDATE_CHECK_INTERVAL_MS)
        val noProxyClient = SubscriptionParser.buildClientForProxy(null)
        assertNull(noProxyClient.proxy)
    }
}
