package com.remontyash.relay

import com.remontyash.relay.core.QrCodeDecoder
import com.remontyash.relay.core.QrPayloadResult
import com.remontyash.relay.data.BackdropShape
import com.remontyash.relay.data.ServerSortMode
import com.remontyash.relay.data.StoredRelayState
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QrAndSortTest {
    @Test
    fun qrDecoderClassifiesValidAndInvalidPayloads() {
        val sub = QrCodeDecoder.classifyPayload("https://example.com/sub/abc123")
        assertTrue(sub is QrPayloadResult.Valid)

        val httpSub = QrCodeDecoder.classifyPayload("http://example.com/sub/abc123")
        assertTrue(httpSub is QrPayloadResult.Invalid)

        val vless = QrCodeDecoder.classifyPayload("vless://11111111-2222-3333-4444-555555555555@example.com:443?security=reality#NL")
        assertTrue(vless is QrPayloadResult.Valid)

        val hy2 = QrCodeDecoder.classifyPayload("hy2://secret@example.com:443?sni=example.com#DE")
        assertTrue(hy2 is QrPayloadResult.Valid)

        val garbage = QrCodeDecoder.classifyPayload("hello world!")
        assertTrue(garbage is QrPayloadResult.Invalid)
    }

    @Test
    fun defaultSortAndLegacyProxyChainsJsonAreBackwardsCompatible() {
        val legacyJson = """
            {
              "schemaVersion": 1,
              "settings": {
                "proxyChains": [{"id":"c1","name":"Old","entryNodeId":"a","exitNodeId":"b"}],
                "rgbRibbonStrength": 77,
                "darkMode": true
              },
              "subscriptions": [{"id":"s1","name":"Sub","url":"https://example.com/sub"}],
              "nodes": []
            }
        """.trimIndent()
        val parser = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val loaded = parser.decodeFromString(StoredRelayState.serializer(), legacyJson)
        assertEquals(ServerSortMode.DEFAULT.id, loaded.settings.serverSortMode)
        assertEquals(BackdropShape.RINGS, loaded.settings.backdropShape)
        assertEquals(true, loaded.settings.autoUpdateSubscriptions)
        assertEquals(0L, loaded.subscriptions.first().lastUpdatedEpochMs)
    }
}
