package com.remontyash.relay

import com.remontyash.relay.core.CitrusConfigBuilder
import com.remontyash.relay.core.LogSanitizer
import com.remontyash.relay.core.QrCodeDecoder
import com.remontyash.relay.core.QrPayloadResult
import com.remontyash.relay.core.SubscriptionParser
import com.remontyash.relay.data.AppSettings
import com.remontyash.relay.data.BackupCrypto
import com.remontyash.relay.data.RoutingMode
import com.remontyash.relay.data.SplitTunnelMode
import com.remontyash.relay.update.AppUpdater
import com.remontyash.relay.vpn.GeoDatabaseManager
import com.remontyash.relay.vpn.SplitTunnelingConfig
import com.remontyash.relay.vpn.SplitTunnelingManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64

class SecurityAuditTest {
    @Test
    fun sanitizerMasksSecretsAndPublicIpsButPreservesPrivateRanges() {
        val raw = "Dial vless://11111111-2222-3333-4444-555555555555@8.8.8.8:443?pbk=secretkey#SE peer=8.8.8.8 password=pass123 Bearer tok999 local=192.168.1.10 fake=198.18.0.5"
        val clean = LogSanitizer.redact(raw, maskPublicIps = true)
        assertFalse(clean.contains("11111111-2222-3333-4444-555555555555"))
        assertFalse(clean.contains("8.8.8.8"))
        assertFalse(clean.contains("pass123"))
        assertFalse(clean.contains("tok999"))
        assertTrue(clean.contains("vless://[REDACTED]"))
        assertTrue(clean.contains("[IPv4]"))
        assertTrue(clean.contains("192.168.1.10"))
        assertTrue(clean.contains("198.18.0.5"))
    }

    @Test
    fun parserRejectsInvalidPortsAndHandlesDeepNesting() {
        assertNull(
            SubscriptionParser.parseUri(
                "vless://11111111-2222-3333-4444-555555555555@example.com:0#BadPort",
                "G",
            )
        )
        assertNull(
            SubscriptionParser.parseUri(
                "vless://11111111-2222-3333-4444-555555555555@bad%20host:443#BadHost",
                "G",
            )
        )
        val deepJson = "[".repeat(64) + "1" + "]".repeat(64)
        assertTrue(SubscriptionParser.parsePayload(deepJson, "Deep").isEmpty())
    }

    @Test
    fun sanitizerMasksExtendedCredentialsAndIpv6() {
        val raw = buildString {
            append("socks5://alice:s3cr3t@1.2.3.4:1080 ")
            append("https://bob:hpass@proxy.example.com:8443/sub ")
            append("https://panel.example.com/sub/BEARER_SUB_TOKEN ")
            append("short-id=ab12cd public-key=PUBKEY99 pre-shared-key=PSK88 auth-str=AUTH77 ")
            append("username=myuser obfs_password=OBFSPW x-hwid=deadbeef0123 ")
            append("compact=0123456789abcdef0123456789abcdef ")
            append("""{"password":"json\"pw","uuid":"my-uuid-val","authorization":"Bearer abc.def.ghi"} """)
            append("authorization: Bearer headerTok123\n")
            append("public-key: YamlPubKey456\n")
            append("remote=2001:0db8:85a3:0000:0000:8a2e:0370:7334 peer=2a00:1450:4001:80b::200e pub=fce::1 ")
            append("loop=::1 link=fe80::1 time=12:34:56")
        }
        val clean = LogSanitizer.redact(raw, maskPublicIps = true)
        listOf(
            "s3cr3t", "hpass", "BEARER_SUB_TOKEN", "ab12cd", "PUBKEY99", "PSK88", "AUTH77",
            "myuser", "OBFSPW", "deadbeef0123", "0123456789abcdef0123456789abcdef",
            "json\\\"pw", "my-uuid-val",
            "abc.def.ghi", "headerTok123", "YamlPubKey456",
            "2001:0db8:85a3:0000:0000:8a2e:0370:7334", "2a00:1450:4001:80b::200e", "fce::1",
        ).forEach { secret ->
            assertFalse("Secret leaked: $secret in $clean", clean.contains(secret))
        }
        assertTrue(clean.contains("socks5://[REDACTED]"))
        assertTrue(clean.contains("https://[REDACTED]"))
        assertTrue(clean.contains("https://panel.example.com/[REDACTED]"))
        assertTrue(clean.contains("[IPv6]"))
        assertTrue(clean.contains("::1"))
        assertTrue(clean.contains("fe80::1"))
        assertTrue(clean.contains("12:34:56"))
    }

    @Test
    fun splitTunnelingExcludesOwnPackage() {
        val cfg = SplitTunnelingConfig(
            mode = SplitTunnelMode.ALLOW_LIST,
            packages = setOf("com.remontyash.relay", "org.telegram.messenger"),
        )
        val clean = SplitTunnelingManager.withoutOwnPackage(cfg, "com.remontyash.relay")
        assertEquals(setOf("org.telegram.messenger"), clean.packages)
    }

    @Test
    fun customDnsUrlRejectsSsrfAndUnsafeHosts() {
        val blocked = listOf(
            "",
            "http://dns.example.com/dns-query",
            "https://user:pass@dns.example.com/dns-query",
            "https://localhost/dns-query",
            "https://localhost./dns-query",
            "https://sub.localhost/dns-query",
            "https://127.0.0.1/dns-query",
            "https://10.0.0.1/dns-query",
            "https://100.64.0.1/dns-query",
            "https://172.16.0.1/dns-query",
            "https://192.168.1.1/dns-query",
            "https://169.254.169.254/latest/meta-data",
            "https://2130706433/dns-query",
            "https://0x7f000001/dns-query",
            "https://127.1/dns-query",
            "https://0177.0.0.1/dns-query",
            "https://[::1]/dns-query",
            "https://[fc00::1]/dns-query",
            "https://[fd12:3456::1]/dns-query",
            "https://[::ffff:127.0.0.1]/dns-query",
            "https://[64:ff9b::127.0.0.1]/dns-query",
            "https://[2002:7f00:0001::]/dns-query",
            "https://[2001:0000::1]/dns-query",
            "https://metadata.google.internal/dns-query",
            "https://printer.local/dns-query",
            "https://dns.example.com/dns query",
            "https://dns.example.com/\ndns-query",
        )
        blocked.forEach { url ->
            assertTrue(
                "Expected blocked custom DNS URL: $url",
                CitrusConfigBuilder.validateCustomDnsUrl(url, requireHttps = true) != null,
            )
        }
        assertNull(CitrusConfigBuilder.validateCustomDnsUrl("https://dns.quad9.net/dns-query", requireHttps = true))
        assertNull(CitrusConfigBuilder.validateCustomDnsUrl("https://1.1.1.1/dns-query", requireHttps = true))
        assertNull(CitrusConfigBuilder.validateCustomDnsUrl("tls://dns.quad9.net", requireHttps = false))
    }

    @Test
    fun customRuleRejectsProcessNameTraversalAndBadCidrs() {
        assertNull(CitrusConfigBuilder.validateCustomRule("PROCESS-NAME,../bin/sh,DIRECT"))
        assertNull(CitrusConfigBuilder.validateCustomRule("PROCESS-NAME,/system/bin/sh,DIRECT"))
        assertNull(CitrusConfigBuilder.validateCustomRule("PROCESS-NAME,foo\\bar.exe,DIRECT"))
        assertNull(CitrusConfigBuilder.validateCustomRule("IP-CIDR,999.0.0.1/24,DIRECT"))
        assertNull(CitrusConfigBuilder.validateCustomRule("IP-CIDR,1.2.3.4/99,DIRECT"))
        assertNull(CitrusConfigBuilder.validateCustomRule("IP-CIDR6,not-an-ip/64,DIRECT"))
        assertEquals(
            "PROCESS-NAME,org.telegram.messenger,PROXY",
            CitrusConfigBuilder.validateCustomRule("PROCESS-NAME,org.telegram.messenger,PROXY"),
        )
        assertEquals(
            "IP-CIDR,198.51.100.0/24,DIRECT",
            CitrusConfigBuilder.validateCustomRule("IP-CIDR,198.51.100.0/24,DIRECT"),
        )
    }

    @Test
    fun hardenedDefaultSettingsAreFailClosed() {
        val defaults = AppSettings()
        assertTrue(defaults.rejectInsecureTls)
        assertFalse(defaults.sendDeviceIdentity)
        assertFalse(defaults.allowInsecureHttpSubscriptions)
    }

    @Test
    fun hwidIsUnlinkablePerOrigin() {
        val a = SubscriptionParser.deriveOriginHwid("seed-123", "sub-a.example.com")
        val b = SubscriptionParser.deriveOriginHwid("seed-123", "sub-b.example.com")
        val a2 = SubscriptionParser.deriveOriginHwid("seed-123", "SUB-A.EXAMPLE.COM")
        assertNotEquals(a, b)
        assertEquals(a, a2)
    }

    @Test
    fun backupCryptoDefaultsTo600kAndEnforces10CharMinOnEncrypt() {
        assertEquals(600_000, BackupCrypto.DEFAULT_ITERATIONS)
        assertEquals(10, BackupCrypto.MIN_PASSPHRASE_LENGTH)
        val payload = "secret".toByteArray(StandardCharsets.UTF_8)
        assertTrue(runCatching { BackupCrypto.encrypt(payload, "short9") }.isFailure)
        val ok = BackupCrypto.encrypt(payload, "strong-passphrase-1", iterations = 210_000)
        assertEquals("secret", BackupCrypto.decrypt(ok, "strong-passphrase-1").toString(StandardCharsets.UTF_8))
    }

    @Test
    fun manifestRejectsEqualCounterReplayDuplicateAssetsAndBadSizes() {
        val kpg = KeyPairGenerator.getInstance("Ed25519")
        val kp = kpg.generateKeyPair()
        val spkiB64 = Base64.getEncoder().encodeToString(kp.public.encoded)
        fun sign(bytes: ByteArray): String {
            val s = Signature.getInstance("Ed25519")
            s.initSign(kp.private)
            s.update(bytes)
            return "ed25519:" + Base64.getEncoder().encodeToString(s.sign())
        }
        val sha = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        val replayJson = """{"version":"6.2.3","counter":100,"assets":[{"name":"ASTAT-6.2.3.apk","sha256":"$sha","size":1000}]}""".toByteArray()
        assertTrue(
            AppUpdater.verifyAndParseManifest(replayJson, sign(replayJson), lastCounter = 100L, spkiBase64 = spkiB64, lastInstalledVersion = "6.2.2").isFailure
        )
        assertTrue(
            AppUpdater.verifyAndParseManifest(replayJson, sign(replayJson), lastCounter = 100L, spkiBase64 = spkiB64, lastInstalledVersion = "6.2.3").isSuccess
        )

        val dupJson = """{"version":"6.2.3","counter":101,"assets":[{"name":"a.apk","sha256":"$sha","size":100},{"name":"a.apk","sha256":"$sha","size":100}]}""".toByteArray()
        assertTrue(AppUpdater.verifyAndParseManifest(dupJson, sign(dupJson), 100L, spkiB64).isFailure)

        val zeroSize = """{"version":"6.2.3","counter":101,"assets":[{"name":"a.apk","sha256":"$sha","size":0}]}""".toByteArray()
        assertTrue(AppUpdater.verifyAndParseManifest(zeroSize, sign(zeroSize), 100L, spkiB64).isFailure)

        val traversal = """{"version":"6.2.3","counter":101,"assets":[{"name":"../a.apk","sha256":"$sha","size":100}]}""".toByteArray()
        assertTrue(AppUpdater.verifyAndParseManifest(traversal, sign(traversal), 100L, spkiB64).isFailure)

        assertFalse(AppUpdater.isAllowedReleaseAssetUrl("https://github.com/TheFunder/ASTAT-Android/releases/download/v6.2.3/%2e%2e/a.apk"))
    }

    @Test
    fun geoChecksumMatchesExpectedFilenameAndPinsRepo() {
        val h1 = "1111111111111111111111111111111111111111111111111111111111111111"
        val h2 = "2222222222222222222222222222222222222222222222222222222222222222"
        val sum = "$h1  geosite.dat\n$h2 *geoip.dat\n"
        assertEquals(h2, GeoDatabaseManager.parseSha256SumText(sum, "geoip.dat"))
        assertEquals(h1, GeoDatabaseManager.parseSha256SumText(sum, "geosite.dat"))
        assertNull(GeoDatabaseManager.parseSha256SumText(sum, "other.dat"))
        assertFalse(GeoDatabaseManager.isAllowedGeoUrl("https://github.com/attacker/repo/releases/latest/download/geoip.dat"))
        assertFalse(GeoDatabaseManager.isAllowedGeoUrl("https://github.com/runetfreedom/russia-v2ray-rules-dat/releases/%2e%2e/geoip.dat"))
    }

    @Test
    fun vkTurnRawProxyAlwaysPinsLoopbackAndRejectsInvalidServerHost() {
        val uri = "vkturn://priv==@203.0.113.10:56000/?source=wb&streams=4&wg_pub=pub==#WB"
        val node = SubscriptionParser.parseUri(uri, "G")!!.copy(
            rawProxyConfigJson = """{"type":"wireguard","server":"8.8.8.8","port":51820,"private-key":"priv==","public-key":"pub=="}""",
        )
        val built = CitrusConfigBuilder.buildConfig(
            selected = node,
            allNodes = listOf(node),
            routing = RoutingMode.GLOBAL,
            vkTurnLocalPort = 24567,
        )
        assertTrue(built.yaml.contains("\"server\":\"127.0.0.1\""))
        assertTrue(built.yaml.contains("\"port\":24567"))
        assertFalse(built.yaml.contains("\"8.8.8.8\""))

        val vkQr = QrCodeDecoder.classifyPayload(uri)
        assertTrue(vkQr is QrPayloadResult.Valid)
    }
}
