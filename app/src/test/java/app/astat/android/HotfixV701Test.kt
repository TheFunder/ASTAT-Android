package app.astat.android

import app.astat.android.core.CitrusConfigBuilder
import app.astat.android.core.HealthProbePool
import app.astat.android.core.PulseEngine
import app.astat.android.core.SubscriptionParser
import app.astat.android.core.TunnelProxyConfig
import app.astat.android.data.ConnectionState
import app.astat.android.data.Protocol
import app.astat.android.data.RoutingMode
import app.astat.android.data.ServerNode
import app.astat.android.data.TurnParams
import app.astat.android.update.AppUpdater
import app.astat.android.update.UpdateInfo
import app.astat.android.update.UpdateState
import app.astat.android.viewmodel.RelayViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class HotfixV701Test {

    private fun sampleNode(
        id: String,
        name: String,
        proto: Protocol = Protocol.VLESS,
        rawJson: String? = null,
    ) = ServerNode(
        id = id,
        name = name,
        protocol = proto,
        server = "203.0.113.10",
        port = 443,
        credential = "secret-cred",
        tls = true,
        rawProxyConfigJson = rawJson,
    )

    @Test
    fun manifestKeepsSingleLegacyQsTileAndLegacyVpnAndMainActivityStubs() {
        val manifest = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml"),
        ).firstOrNull { it.isFile }
        assertNotNull("Expected AndroidManifest.xml", manifest)
        val xml = manifest!!.readText()

        val qsTileCount = Regex("""android\.service\.quicksettings\.action\.QS_TILE"""").findAll(xml).count()
        assertEquals("Exactly one QS_TILE intent-filter must exist to avoid duplicate tiles", 1, qsTileCount)
        assertTrue(xml.contains("""android:name="com.remontyash.relay.vpn.RelayTileService""""))
        assertTrue(xml.contains("""android:name="com.remontyash.relay.vpn.RelayVpnService""""))
        assertTrue(xml.contains("""android:name="com.remontyash.relay.MainActivity""""))
        assertTrue(xml.contains("""android:targetActivity="app.astat.android.MainActivity""""))
    }

    @Test
    fun nameserverPolicyHonorsSelectedDohPreset() {
        val node = sampleNode("n1", "DE-Fast")
        val cf = CitrusConfigBuilder.buildConfig(
            selected = node,
            allNodes = listOf(node),
            routing = RoutingMode.ALL_EXCEPT_RU,
            dnsPreset = "cloudflare",
        )
        assertTrue(cf.yaml.contains("https://1.1.1.1/dns-query"))
        assertFalse(
            "nameserver-policy must not override Cloudflare DoH with Yandex DoH",
            cf.yaml.contains("common.dot.dns.yandex.net"),
        )

        val custom = CitrusConfigBuilder.buildConfig(
            selected = node,
            allNodes = listOf(node),
            routing = RoutingMode.RU_BLOCKED,
            dnsPreset = "custom",
            customDnsUrl = "https://dns.example.org/dns-query",
        )
        assertTrue(custom.yaml.contains("https://dns.example.org/dns-query"))
        assertFalse(
            "nameserver-policy must not override custom DoH with Yandex DoH",
            custom.yaml.contains("common.dot.dns.yandex.net"),
        )

        val yandex = CitrusConfigBuilder.buildConfig(
            selected = node,
            allNodes = listOf(node),
            routing = RoutingMode.ALL_EXCEPT_RU,
            dnsPreset = "yandex_doh",
        )
        assertTrue(yandex.yaml.contains("common.dot.dns.yandex.net"))
    }

    @Test
    fun autoModeClampsTunMtuWhenAetheriaWebRtcNodePresent() {
        val plain = sampleNode("p1", "Plain-VLESS")
        val webrtc = SubscriptionParser.parseUri(
            "hysteria2://pw@203.0.113.20:443/?obfs=webrtc&sni=test.org#Aetheria",
            "Main",
        )!!
        val rawWebRtc = sampleNode(
            "raw1",
            "Raw-WebRTC",
            Protocol.HYSTERIA2,
            rawJson = """{"type":"hysteria2","server":"203.0.113.21","port":443,"password":"pw","obfs":"webrtc"}""",
        )
        val turnNode = sampleNode("t1", "VK-Turn", Protocol.WIREGUARD).copy(
            turn = TurnParams(source = "vk", link = "https://vk.com/call/join/abc", mtu = 1320),
        )

        assertNull(CitrusConfigBuilder.resolveTunForcedMtu(plain, listOf(plain), "AUTO"))
        assertEquals(1280, CitrusConfigBuilder.resolveTunForcedMtu(null, listOf(plain, webrtc), "AUTO"))
        assertEquals(1280, CitrusConfigBuilder.resolveTunForcedMtu(null, listOf(plain, rawWebRtc), "AUTO"))
        assertEquals(1280, CitrusConfigBuilder.resolveTunForcedMtu(webrtc, listOf(plain, webrtc), "Aetheria"))
        assertNull(CitrusConfigBuilder.resolveTunForcedMtu(plain, listOf(plain, webrtc), "Plain-VLESS"))
        assertEquals(1320, CitrusConfigBuilder.resolveTunForcedMtu(turnNode, listOf(turnNode), "VK-Turn"))
    }

    @Test
    fun healthProbePoolCapsConcurrencyBetweenFourAndSix() = runTest {
        assertEquals(4, HealthProbePool.DEFAULT_WORKERS)
        assertEquals(2, HealthProbePool.DEFAULT_MAX_SILENT_EXTRA)
        assertEquals(6, HealthProbePool.MAX_TOTAL_CONCURRENT)

        val inFlight = AtomicInteger(0)
        val maxInFlight = AtomicInteger(0)
        val items = (1..16).map { "node-$it" }

        HealthProbePool.run(
            items = items,
            idOf = { it },
            workers = 20, // request way above cap
            silentReleaseMs = 20L,
            maxSilentExtra = 50, // request way above cap
        ) {
            val now = inFlight.incrementAndGet()
            maxInFlight.updateAndGet { prev -> maxOf(prev, now) }
            try {
                delay(80L)
                app.astat.android.data.NodeHealth.Dead("timeout")
            } finally {
                inFlight.decrementAndGet()
            }
        }
        assertTrue("Expected max concurrent <= 6, got ${maxInFlight.get()}", maxInFlight.get() <= 6)
    }

    @Test
    fun pulseSkipsDirectStunWhenTunnelProxyActiveAndFailsClosedWithoutProxy() = runTest {
        val proxy = TunnelProxyConfig(port = 7890, username = "astat", password = "secret-password-123")
        assertFalse(PulseEngine.shouldRunDirectStun(isConnected = true, tunnelProxy = proxy))
        assertTrue(PulseEngine.shouldRunDirectStun(isConnected = false, tunnelProxy = null))

        val failedActive = runCatching {
            PulseEngine.runSample(
                modeLabel = "Туннель ASTAT",
                isBaseline = false,
                tunnelProxy = null,
            ) { _, _ -> }
        }
        assertTrue("Active Pulse must fail closed without tunnel proxy", failedActive.isFailure)
    }

    @Test
    fun connectSelectedGuardBlocksRestartWhenAlreadyConnected() {
        assertTrue(RelayViewModel.shouldStartConnectFrom(ConnectionState.Disconnected))
        assertTrue(RelayViewModel.shouldStartConnectFrom(ConnectionState.Error("boom")))
        assertFalse(RelayViewModel.shouldStartConnectFrom(ConnectionState.Connected))
        assertFalse(RelayViewModel.shouldStartConnectFrom(ConnectionState.Connecting))
        assertFalse(RelayViewModel.shouldStartConnectFrom(ConnectionState.Disconnecting))
    }

    @Test
    fun appUpdaterMeteredGateAndDismissAndCancelRulesWork() {
        val info = UpdateInfo(
            version = "7.0.2",
            url = "https://github.com/TheFunder/ASTAT-Android/releases/download/v7.0.2/ASTAT-7.0.2-arm64-v8a-release.apk",
            size = 45_000_000L,
            sha256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            manifestCounter = 10L,
            manifestVerified = true,
        )
        assertFalse(AppUpdater.shouldAutoDownload(isUnmetered = false))
        assertTrue(AppUpdater.shouldAutoDownload(isUnmetered = true))
        assertTrue(AppUpdater.shouldCancelOnDismiss(UpdateState.Available(info, isMetered = true)))
        assertTrue(AppUpdater.shouldCancelOnDismiss(UpdateState.Failed("err", info)))
        assertFalse(AppUpdater.shouldCancelOnDismiss(UpdateState.Downloading("7.0.2", 0.5f)))
        AppUpdater.cancelDownload()
        assertEquals(UpdateState.Idle, AppUpdater.state.value)
    }

    @Test
    fun buildCitrusWebRtcScriptEnforces16KbPageSize() {
        val script = listOf(
            File("../scripts/build-citrus-webrtc.ps1"),
            File("scripts/build-citrus-webrtc.ps1"),
        ).firstOrNull { it.isFile }
        assertNotNull("Expected scripts/build-citrus-webrtc.ps1", script)
        assertTrue(script!!.readText().contains("-Wl,-z,max-page-size=16384"))
    }
}
