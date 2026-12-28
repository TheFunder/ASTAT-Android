package com.remontyash.relay

import com.github.kr328.clash.core.bridge.Bridge
import com.github.kr328.clash.core.bridge.TunInterface
import com.remontyash.relay.core.CitrusConfigBuilder
import com.remontyash.relay.core.LogSanitizer
import com.remontyash.relay.core.SubscriptionParser
import com.remontyash.relay.data.Formatters
import com.remontyash.relay.data.ObfsParams
import com.remontyash.relay.data.Protocol
import com.remontyash.relay.data.RoutingMode
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebRtcRegressionTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun parsesAetheriaUriAndBuildsConfig() {
        val uri = "aetheria://mysecret@185.190.52.76:3478/?sni=panel.remontyash.top&backup-ports=19303-19340#FI-WebRTC"
        val node = SubscriptionParser.parseUri(uri, "Main")
        assertNotNull(node)
        node!!
        assertEquals(Protocol.HYSTERIA2, node.protocol)
        assertEquals("webrtc", node.obfs?.kind)
        assertEquals(true, node.obfs?.strict)
        assertEquals("19303-19340", node.obfs?.backupPorts)
        assertEquals("smart-brutal", node.obfs?.congestionController)
        assertEquals("HY2 · WEBRTC", Formatters.protocolChip(node))

        val built = CitrusConfigBuilder.buildConfig(
            selected = node,
            allNodes = listOf(node),
            routing = RoutingMode.ALL_EXCEPT_RU,
        )
        assertTrue(built.yaml.contains("\"obfs\":\"webrtc\""))
        assertTrue(built.yaml.contains("\"obfs-strict\":true"))
        assertTrue(built.yaml.contains("\"backup-ports\":\"19303-19340\""))
        assertTrue(built.yaml.contains("\"congestion-controller\":\"smart-brutal\""))
        assertTrue(built.yaml.contains("\"disable-mtu-discovery\":true"))
        assertTrue(built.yaml.contains("\"udp-mtu\":1120"))
    }

    @Test
    fun rawAetheriaProxyPreservesMtuAndCwndKeys() {
        val raw = """{"type":"hysteria2","name":"FI-Aetheria","server":"203.0.113.10","port":3478,"password":"pw","obfs":"webrtc","obfs-strict":true,"disable-mtu-discovery":true,"udp-mtu":1100,"cwnd":32}"""
        val node = SubscriptionParser.parsePayload("""{"proxies":[$raw]}""", "Raw").first()
        val built = CitrusConfigBuilder.buildConfig(
            selected = node,
            allNodes = listOf(node),
            routing = RoutingMode.ALL_EXCEPT_RU,
        )
        assertTrue(built.yaml.contains("\"disable-mtu-discovery\":true"))
        assertTrue(built.yaml.contains("\"udp-mtu\":1100"))
        assertTrue(built.yaml.contains("\"cwnd\":32"))
    }

    @Test
    fun preservesGeckoSalamanderAndVlessXhttp() {
        val gecko = SubscriptionParser.parseUri(
            "hy2://pw1@1.2.3.4:443/?obfs=gecko&obfs-password=gpw&sni=edge.test#FI-Gecko",
            "Legacy",
        )!!
        val salamander = SubscriptionParser.parseUri(
            "hy2://pw2@1.2.3.4:443/?obfs=salamander&obfs-password=spw&sni=edge.test#FI-Sal",
            "Legacy",
        )!!
        val xhttp = SubscriptionParser.parseUri(
            "vless://11111111-1111-1111-1111-111111111111@1.2.3.4:433/?type=xhttp&security=reality&pbk=pubkey123&sid=64872ac3&sni=www.remontyash.top&path=%2Ftest#FI-XHTTP",
            "Legacy",
        )!!
        assertEquals("HY2 GECKO", Formatters.protocolChip(gecko))
        assertEquals("HY2 SALAMANDER", Formatters.protocolChip(salamander))
        assertEquals("VLESS REALITY XHTTP", Formatters.protocolChip(xhttp))

        val built = CitrusConfigBuilder.buildConfig(
            selected = gecko,
            allNodes = listOf(gecko, salamander, xhttp),
            routing = RoutingMode.ALL_EXCEPT_RU,
        )
        assertTrue(built.yaml.contains("\"obfs\":\"gecko\""))
        assertTrue(built.yaml.contains("\"obfs\":\"salamander\""))
        assertTrue(built.yaml.contains("\"network\":\"xhttp\""))
    }

    @Test
    fun backwardsCompatibleObfsParamsFromV610Json() {
        // Older relay_state.json stored ObfsParams without strict/backupPorts/congestionController
        val oldJson = """{"kind":"gecko","password":"legacy","minPacketSize":512,"maxPacketSize":1200}"""
        val parsed = json.decodeFromString(ObfsParams.serializer(), oldJson)
        assertEquals("gecko", parsed.kind)
        assertEquals("legacy", parsed.password)
        assertNull(parsed.strict)
        assertNull(parsed.backupPorts)
        assertNull(parsed.congestionController)
    }

    @Test
    fun logSanitizerMasksAetheriaUri() {
        val raw = "connect failed for aetheria://supersecret123@185.190.52.76:3478/?sni=example.com#FI"
        val clean = LogSanitizer.redact(raw)
        assertFalse(clean.contains("supersecret123"))
    }

    @Test
    fun bridgeNativeStartTunKeepsSixArgAbi() {
        val method = Bridge::class.java.declaredMethods.firstOrNull { it.name == "nativeStartTun" }
        assertNotNull("Bridge.nativeStartTun must exist", method)
        val params = method!!.parameterTypes.toList()
        assertEquals(
            "nativeStartTun must keep 6-arg ABI matching prebuilt libbridge.so and libclash.so",
            listOf(
                Int::class.javaPrimitiveType,
                String::class.java,
                String::class.java,
                String::class.java,
                String::class.java,
                TunInterface::class.java,
            ),
            params,
        )
    }
}
