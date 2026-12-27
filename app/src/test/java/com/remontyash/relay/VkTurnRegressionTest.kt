package com.remontyash.relay

import com.remontyash.relay.core.CitrusConfigBuilder
import com.remontyash.relay.core.LogSanitizer
import com.remontyash.relay.core.SubscriptionParser
import com.remontyash.relay.data.Formatters
import com.remontyash.relay.data.Protocol
import com.remontyash.relay.data.RoutingMode
import com.remontyash.relay.data.ServerNode
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VkTurnRegressionTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun parsesWbAndVkTurnUrisAndBuildsLoopbackMtu1280Config() {
        val wbUri = "vkturn://dummyPrivKey==@203.0.113.10:56000/?source=wb&streams=4&transport=tcp&mtu=1280&watchdog=5&inner=wg&wg_pub=dummyPubKey==&wg_ip=10.66.66.2/32#FI-WB"
        val wb = SubscriptionParser.parseUri(wbUri, "Main")
        assertNotNull(wb)
        wb!!
        assertEquals(Protocol.WIREGUARD, wb.protocol)
        assertEquals("wb", wb.turn?.source)
        assertEquals(4, wb.turn?.streams)
        assertEquals(1280, wb.turn?.mtu)
        assertEquals("WB · TURN", Formatters.protocolChip(wb))

        val vkUri = "turn://dummyPrivKey==@203.0.113.10:56000/?source=vk&link=https%3A%2F%2Fvk.com%2Fcall%2Fjoin%2FsecretLinkVal&streams=2&transport=udp&wg_pub=dummyPubKey==#FI-VK"
        val vk = SubscriptionParser.parseUri(vkUri, "Main")
        assertNotNull(vk)
        vk!!
        assertEquals("vk", vk.turn?.source)
        assertEquals(2, vk.turn?.streams)
        assertEquals("udp", vk.turn?.transport)
        assertEquals("VK · TURN", Formatters.protocolChip(vk))

        val built = CitrusConfigBuilder.buildConfig(
            selected = wb,
            allNodes = listOf(wb, vk),
            routing = RoutingMode.ALL_EXCEPT_RU,
            vkTurnLocalPort = 19123,
        )
        assertTrue(built.yaml.contains("\"type\":\"wireguard\""))
        assertTrue(built.yaml.contains("\"server\":\"127.0.0.1\""))
        assertTrue(built.yaml.contains("\"port\":19123"))
        assertTrue(built.yaml.contains("\"mtu\":1280"))
        assertTrue(built.yaml.contains("\"dns\":[\"1.1.1.1\",\"8.8.8.8\"]"))
    }

    @Test
    fun backwardsCompatibleServerNodeJsonAndLogRedaction() {
        val oldJson = """
            {"id":"old1","name":"FI Gecko","protocol":"HYSTERIA2","server":"1.2.3.4","port":443,"credential":"pw"}
        """.trimIndent()
        val parsed = json.decodeFromString(ServerNode.serializer(), oldJson)
        assertNull(parsed.turn)

        val redactedUri = LogSanitizer.redact("dial vkturn://mysecretkey@203.0.113.10:56000/?source=vk&link=https://vk.com/call/join/SECRET#FI")
        assertFalse(redactedUri.contains("mysecretkey"))
        assertFalse(redactedUri.contains("SECRET"))

        val redactedKv = LogSanitizer.redact("err link=https://vk.com/call/join/MYCALL wg_pub=PUBSECRET")
        assertFalse(redactedKv.contains("MYCALL"))
        assertFalse(redactedKv.contains("PUBSECRET"))

        val redactedBroker = LogSanitizer.redact("cfg broker=https://www.remontyash.top/SECRET_PATH_XYZ/v1/room&broker_key=BROKER_TOK_123")
        assertFalse(redactedBroker.contains("SECRET_PATH_XYZ"))
        assertFalse(redactedBroker.contains("BROKER_TOK_123"))
    }

    @Test
    fun parsesBrokerParamsAndAllowsVkWithBrokerWithoutStaticLink() {
        val wbBrokerUri = "vkturn://dummyPrivKey==@203.0.113.10:56000/?source=wb&broker=https%3A%2F%2Fbroker.example.test%2Fabc123%2Fv1%2Froom&broker_key=bk_secret_1&streams=4&wg_pub=dummyPubKey==#FI-WB-Broker"
        val wb = SubscriptionParser.parseUri(wbBrokerUri, "Main")
        assertNotNull(wb)
        wb!!
        assertEquals("https://broker.example.test/abc123/v1/room", wb.turn?.brokerUrl)
        assertEquals("bk_secret_1", wb.turn?.brokerKey)

        val vkBrokerUri = "vkturn://dummyPrivKey==@203.0.113.10:56000/?source=vk&broker=https%3A%2F%2Fbroker.example.test%2Fabc123%2Fv1%2Froom&broker-key=bk_secret_2#FI-VK-Broker"
        val vk = SubscriptionParser.parseUri(vkBrokerUri, "Main")
        assertNotNull(vk)
        vk!!
        assertEquals("vk", vk.turn?.source)
        assertEquals("bk_secret_2", vk.turn?.brokerKey)

        // Plain http on non-loopback must be rejected
        val bad = SubscriptionParser.parseUri("vkturn://k@203.0.113.10:56000/?source=wb&broker=http%3A%2F%2Fbroker.example.test%2Fv1%2Froom&broker_key=bk#Bad", "Main")
        assertNull(bad)

        // Missing broker_key when broker= is set must be rejected
        val noKey = SubscriptionParser.parseUri("vkturn://k@203.0.113.10:56000/?source=wb&broker=https%3A%2F%2Fbroker.example.test%2Fv1%2Froom#NoKey", "Main")
        assertNull(noKey)

        // Backward compat for TurnParams JSON without broker fields
        val oldNodeJson = """
            {"id":"t1","name":"Old WB","protocol":"WIREGUARD","server":"203.0.113.10","port":56000,"credential":"pw",
             "turn":{"source":"wb","link":"","streams":4,"transport":"tcp","mtu":1280}}
        """.trimIndent()
        val oldNode = json.decodeFromString(ServerNode.serializer(), oldNodeJson)
        assertEquals("", oldNode.turn?.brokerUrl)
        assertEquals("", oldNode.turn?.brokerKey)
    }
}
