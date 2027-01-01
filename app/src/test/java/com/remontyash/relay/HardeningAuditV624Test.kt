package com.remontyash.relay

import com.remontyash.relay.core.AppBrand
import com.remontyash.relay.core.CitrusConfigBuilder
import com.remontyash.relay.core.QrCodeDecoder
import com.remontyash.relay.core.QrPayloadResult
import com.remontyash.relay.core.SubscriptionParser
import com.remontyash.relay.data.AppSettings
import com.remontyash.relay.data.PerfProfile
import com.remontyash.relay.data.Protocol
import com.remontyash.relay.data.RelayRepository
import com.remontyash.relay.data.ServerNode
import com.remontyash.relay.data.StoredRelayState
import com.remontyash.relay.data.Subscription
import com.remontyash.relay.data.TurnParams
import com.remontyash.relay.update.AppUpdater
import com.remontyash.relay.update.UpdateInstallReceiver
import com.remontyash.relay.viewmodel.RelayViewModel
import com.remontyash.relay.vpn.GeoDatabaseManager
import com.remontyash.relay.vpn.TurnBridgeManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class HardeningAuditV624Test {
    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    @Test
    fun versionConstantMatchesCurrentRelease() {
        assertEquals("6.3.0", AppBrand.RELEASE_VERSION)
    }

    // --- AND-H1: Fail-closed state persistence ---
    @Test
    fun repositorySaveStateFailsClosedWhenEncryptionFails() {
        val dir = Files.createTempDirectory("astat-repo-failclosed-").toFile()
        try {
            val stateFile = File(dir, "relay_state.json")
            val bakFile = File(dir, "relay_state.json.bak")
            val initialBytes = "ASTATENC1initial-encrypted-blob".toByteArray(StandardCharsets.US_ASCII)
            val initialBak = "ASTATENC1backup-encrypted-blob".toByteArray(StandardCharsets.US_ASCII)
            stateFile.writeBytes(initialBytes)
            bakFile.writeBytes(initialBak)

            val logged = mutableListOf<Pair<String, String>>()
            val stateWithSecret = StoredRelayState(
                nodes = listOf(
                    ServerNode(
                        id = "n1",
                        name = "Test",
                        protocol = Protocol.VLESS,
                        server = "edge.example.test",
                        port = 443,
                        credential = "DO_NOT_LEAK_CRED",
                    )
                ),
            )

            val ok = RelayRepository.saveStateToFiles(
                stateFile = stateFile,
                stateBakFile = bakFile,
                state = stateWithSecret,
                json = json,
                encryptFn = { throw IllegalStateException("Keystore unavailable") },
                onLog = { level, msg -> logged += level to msg },
            )

            assertFalse(ok)
            assertArrayEquals(initialBytes, stateFile.readBytes())
            assertArrayEquals(initialBak, bakFile.readBytes())
            assertFalse(stateFile.readText(StandardCharsets.UTF_8).contains("DO_NOT_LEAK_CRED"))
            assertTrue(logged.any { (lvl, msg) -> lvl == "ERROR" && !msg.contains("DO_NOT_LEAK_CRED") })
            assertTrue(dir.listFiles()?.none { it.name.endsWith(".tmp") } == true)

            val okEmpty = RelayRepository.saveStateToFiles(
                stateFile = stateFile,
                stateBakFile = bakFile,
                state = stateWithSecret,
                json = json,
                encryptFn = { ByteArray(0) },
                onLog = { level, msg -> logged += level to msg },
            )
            assertFalse(okEmpty)
            assertArrayEquals(initialBytes, stateFile.readBytes())
            assertArrayEquals(initialBak, bakFile.readBytes())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun repositorySaveStateRotatesBackupAndNeverWritesPlaintext() {
        val dir = Files.createTempDirectory("astat-repo-ok-").toFile()
        try {
            val stateFile = File(dir, "relay_state.json")
            val bakFile = File(dir, "relay_state.json.bak")
            val fakeCipher = { plain: ByteArray ->
                "ENC:".toByteArray(StandardCharsets.US_ASCII) + plain.map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
            }
            val s1 = StoredRelayState(settings = AppSettings(selectedServerId = "s1"))
            val s2 = StoredRelayState(settings = AppSettings(selectedServerId = "s2"))

            assertTrue(RelayRepository.saveStateToFiles(stateFile, bakFile, s1, json, fakeCipher))
            val firstBlob = stateFile.readBytes()
            assertFalse(firstBlob.toString(StandardCharsets.UTF_8).contains("s1"))

            assertTrue(RelayRepository.saveStateToFiles(stateFile, bakFile, s2, json, fakeCipher))
            assertArrayEquals(firstBlob, bakFile.readBytes())
            assertFalse(stateFile.readText(StandardCharsets.UTF_8).contains("s2"))
            assertTrue(dir.listFiles()?.none { it.name.endsWith(".tmp") } == true)
        } finally {
            dir.deleteRecursively()
        }
    }

    // --- AND-H2: Concurrent multi-writer atomic safety & unique temp files ---
    @Test
    fun repositoryConcurrentWritesNeverCollideOrLeakTempFiles() {
        val dir = Files.createTempDirectory("astat-repo-race-").toFile()
        val threads = 12
        val iterations = 20
        val pool = Executors.newFixedThreadPool(threads)
        val startLatch = CountDownLatch(1)
        val doneLatch = CountDownLatch(threads)
        val errors = AtomicInteger(0)
        try {
            val stateFile = File(dir, "relay_state.json")
            val bakFile = File(dir, "relay_state.json.bak")
            val prefix = "ENC:".toByteArray(StandardCharsets.US_ASCII)
            repeat(threads) { t ->
                pool.submit {
                    try {
                        startLatch.await(5, TimeUnit.SECONDS)
                        repeat(iterations) { i ->
                            val st = StoredRelayState(settings = AppSettings(selectedServerId = "t$t-i$i"))
                            val ok = RelayRepository.saveStateToFiles(
                                stateFile = stateFile,
                                stateBakFile = bakFile,
                                state = st,
                                json = json,
                                encryptFn = { plain -> prefix + plain },
                            )
                            if (!ok) errors.incrementAndGet()
                        }
                    } catch (_: Throwable) {
                        errors.incrementAndGet()
                    } finally {
                        doneLatch.countDown()
                    }
                }
            }
            startLatch.countDown()
            assertTrue(doneLatch.await(20, TimeUnit.SECONDS))
            assertEquals(0, errors.get())
            assertTrue(stateFile.isFile && stateFile.length() > prefix.size)
            assertTrue(bakFile.isFile && bakFile.length() > prefix.size)

            val raw = stateFile.readBytes().copyOfRange(prefix.size, stateFile.length().toInt())
            val decoded = json.decodeFromString(StoredRelayState.serializer(), raw.toString(StandardCharsets.UTF_8))
            assertNotNull(decoded.settings.selectedServerId)

            val bakRaw = bakFile.readBytes().copyOfRange(prefix.size, bakFile.length().toInt())
            val decodedBak = json.decodeFromString(StoredRelayState.serializer(), bakRaw.toString(StandardCharsets.UTF_8))
            assertNotNull(decodedBak.settings.selectedServerId)

            assertTrue(
                "Leftover temp files found: ${dir.listFiles()?.map { it.name }}",
                dir.listFiles()?.none { it.name.endsWith(".tmp") } == true,
            )
        } finally {
            pool.shutdownNow()
            dir.deleteRecursively()
        }
    }

    // --- AND-H3: Prevent deleted subscription resurrection ---
    @Test
    fun deletedSubscriptionIsNeverResurrectedByLateRefreshResult() {
        val keepSub = Subscription(id = "sub-keep", name = "Keep", url = "https://keep.example.test/sub")
        val keepNode = ServerNode(
            id = "n-keep",
            name = "Keep Node",
            subId = "sub-keep",
            protocol = Protocol.HYSTERIA2,
            server = "keep.example.test",
            port = 443,
            credential = "dummy",
        )
        val stateAfterDelete = StoredRelayState(
            subscriptions = listOf(keepSub),
            nodes = listOf(keepNode),
            settings = AppSettings(selectedServerId = "n-keep", favoriteServerIds = listOf("n-keep")),
        )
        val ghostSub = Subscription(id = "sub-deleted", name = "Deleted", url = "https://gone.example.test/sub", nodeCount = 1)
        val ghostNode = ServerNode(
            id = "n-ghost",
            name = "Ghost Node",
            subId = "sub-deleted",
            protocol = Protocol.VLESS,
            server = "gone.example.test",
            port = 443,
            credential = "dummy",
        )

        val afterLateSuccess = RelayViewModel.applySubscriptionSuccess(
            st = stateAfterDelete,
            subId = "sub-deleted",
            updatedSub = ghostSub,
            newNodes = listOf(ghostNode),
        )
        assertSame(stateAfterDelete, afterLateSuccess)
        assertTrue(afterLateSuccess.nodes.none { it.id == "n-ghost" })

        val afterLateErr = RelayViewModel.applySubscriptionError(
            st = stateAfterDelete,
            subId = "sub-deleted",
            errorMessage = "timeout",
        )
        assertSame(stateAfterDelete, afterLateErr)

        // Live subscription still merges and preserves existing delays.
        val stateWithDelay = stateAfterDelete.copy(nodes = listOf(keepNode.copy(delayMs = 42)))
        val updatedKeep = keepSub.copy(nodeCount = 1, updatedAt = "now")
        val merged = RelayViewModel.applySubscriptionSuccess(
            st = stateWithDelay,
            subId = "sub-keep",
            updatedSub = updatedKeep,
            newNodes = listOf(keepNode.copy(delayMs = null)),
        )
        assertEquals(42, merged.nodes.single().delayMs)
        assertEquals("now", merged.subscriptions.single().updatedAt)
    }

    // --- AND-H4: TurnBridgeManager broker URL + DNS SSRF validation ---
    @Test
    fun turnBridgeRejectsUnsafeBrokerUrlsAndBlockedDnsResults() {
        val publicDns: (String) -> List<InetAddress> = { listOf(InetAddress.getByName("93.184.216.34")) }

        // Blank allowed (direct/static mode).
        TurnBridgeManager.validateBrokerUrlWithDns("", allowDebugLoopback = false, dnsLookup = publicDns)
        // Public HTTPS broker with public DNS allowed.
        TurnBridgeManager.validateBrokerUrlWithDns(
            "https://broker.example.test/v1/room",
            allowDebugLoopback = false,
            dnsLookup = publicDns,
        )

        val badUrls = listOf(
            "http://broker.example.test/v1/room",
            "http://127.0.0.1:8080/v1/room",
            "https://user:pass@broker.example.test/v1/room",
            "https://127.0.0.1/v1/room",
            "https://localhost/v1/room",
            "https://169.254.169.254/latest/meta-data",
            "https://broker.example.test/room path",
        )
        for (url in badUrls) {
            assertTrue(
                "Expected rejection for $url",
                runCatching {
                    TurnBridgeManager.validateBrokerUrlWithDns(url, allowDebugLoopback = false, dnsLookup = publicDns)
                }.exceptionOrNull() is SecurityException,
            )
        }

        val blockedIps = listOf(
            "127.0.0.1",
            "10.0.0.5",
            "100.64.0.1",
            "172.16.0.9",
            "192.168.1.1",
            "169.254.169.254",
            "::1",
            "fc00::1",
            "::ffff:127.0.0.1",
        )
        for (ip in blockedIps) {
            val err = runCatching {
                TurnBridgeManager.validateBrokerUrlWithDns(
                    "https://rebind.example.test/v1/room",
                    allowDebugLoopback = false,
                    dnsLookup = { listOf(InetAddress.getByName(ip)) },
                )
            }.exceptionOrNull()
            assertTrue("Expected SecurityException for resolved IP $ip, got $err", err is SecurityException)
        }

        // Empty DNS response and lookup exceptions must fail closed.
        assertTrue(
            runCatching {
                TurnBridgeManager.validateBrokerUrlWithDns(
                    "https://empty.example.test/v1/room",
                    allowDebugLoopback = false,
                    dnsLookup = { emptyList() },
                )
            }.exceptionOrNull() is SecurityException,
        )
        assertTrue(
            runCatching {
                TurnBridgeManager.validateBrokerUrlWithDns(
                    "https://fail.example.test/v1/room",
                    allowDebugLoopback = false,
                    dnsLookup = { throw java.net.UnknownHostException("nxdomain") },
                )
            }.exceptionOrNull() is SecurityException,
        )
    }

    // --- AND-M4: GeoDatabaseManager AtomicBoolean guard ---
    @Test
    fun geoDownloadGuardAllowsOnlyOneConcurrentRunAndReleasesOnError() {
        val threads = 8
        val pool = Executors.newFixedThreadPool(threads)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val rejectedLatch = CountDownLatch(threads - 1)
        val done = CountDownLatch(threads)
        val successes = AtomicInteger(0)
        val rejections = AtomicInteger(0)
        try {
            repeat(threads) {
                pool.submit {
                    try {
                        val res = GeoDatabaseManager.runWithDownloadGuard {
                            entered.countDown()
                            release.await(5, TimeUnit.SECONDS)
                            "ok"
                        }
                        if (res.isSuccess) {
                            successes.incrementAndGet()
                        } else {
                            rejections.incrementAndGet()
                            rejectedLatch.countDown()
                        }
                    } finally {
                        done.countDown()
                    }
                }
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertTrue(rejectedLatch.await(5, TimeUnit.SECONDS))
            assertTrue(GeoDatabaseManager.isDownloadInFlight())
            release.countDown()
            assertTrue(done.await(5, TimeUnit.SECONDS))
            assertEquals(1, successes.get())
            assertEquals(threads - 1, rejections.get())
            assertFalse(GeoDatabaseManager.isDownloadInFlight())

            // Must also release flag when block throws.
            val failed = GeoDatabaseManager.runWithDownloadGuard { error("boom") }
            assertTrue(failed.isFailure)
            assertFalse(GeoDatabaseManager.isDownloadInFlight())
        } finally {
            pool.shutdownNow()
        }
    }

    // --- AND-M5: CitrusConfigBuilder extraParamsJson hardening + THROUGHPUT MTU=1500 ---
    @Test
    fun throughputProfileClampsMtuTo1500() {
        assertEquals(1500, CitrusConfigBuilder.tunParamsFor(PerfProfile.THROUGHPUT).mtu)
        assertEquals(1500, CitrusConfigBuilder.tunParamsFor(PerfProfile.BALANCED).mtu)
        assertEquals(1420, CitrusConfigBuilder.tunParamsFor(PerfProfile.LOW_LATENCY).mtu)
    }

    @Test
    fun extraParamsJsonAppliesFullBoundsAndRangeValidation() {
        val deepObj = """{"a":{"b":{"c":{"d":{"e":"too-deep"}}}}}"""
        val hugeStr = "x".repeat(2500)
        val bigArr = (1..40).joinToString(prefix = "[", postfix = "]")
        val maliciousExtra = """
            {
              "headers": $deepObj,
              "path": "$hugeStr",
              "alpn": $bigArr,
              "mtu": 9000,
              "udp-mtu": 9000,
              "cwnd": 999999,
              "hop-interval": 0,
              "backup-ports": "8443;rm -rf /",
              "obfs-min-packet-size": 0,
              "obfs-max-packet-size": 70000,
              "initial-stream-receive-window": -1,
              "max-connection-receive-window": 0,
              "skip-cert-verify": true,
              "dns": ["1.1.1.1"],
              "unknown-key": "drop-me"
            }
        """.trimIndent()
        val nodeBad = ServerNode(
            id = "hy-bad",
            name = "HyBad",
            protocol = Protocol.HYSTERIA2,
            server = "edge.example.test",
            port = 443,
            credential = "dummy",
            extraParamsJson = maliciousExtra,
        )
        val objBad = CitrusConfigBuilder.nodeToProxyObject(nodeBad, "HyBad", rejectInsecureTls = true)
        listOf(
            "headers", "path", "alpn", "mtu", "udp-mtu", "cwnd", "hop-interval",
            "backup-ports", "obfs-min-packet-size", "obfs-max-packet-size",
            "initial-stream-receive-window", "max-connection-receive-window",
            "dns", "unknown-key",
        ).forEach { key ->
            assertFalse("Expected rejected extraParam key: $key in $objBad", objBad.containsKey(key))
        }
        assertNull(objBad["skip-cert-verify"])

        val validExtra = """
            {
              "mtu": 1400,
              "udp-mtu": 1200,
              "cwnd": 128,
              "hop-interval": 30,
              "backup-ports": "8443,9443",
              "obfs-min-packet-size": 100,
              "obfs-max-packet-size": 1200,
              "initial-stream-receive-window": 1048576
            }
        """.trimIndent()
        val nodeGood = nodeBad.copy(id = "hy-good", extraParamsJson = validExtra)
        val objGood = CitrusConfigBuilder.nodeToProxyObject(nodeGood, "HyGood", rejectInsecureTls = true)
        assertEquals("1400", objGood["mtu"]?.toString())
        assertEquals("1200", objGood["udp-mtu"]?.toString())
        assertEquals("128", objGood["cwnd"]?.toString())
        assertEquals("30", objGood["hop-interval"]?.toString())
        assertEquals("\"8443,9443\"", objGood["backup-ports"]?.toString())
        assertEquals("100", objGood["obfs-min-packet-size"]?.toString())
        assertEquals("1200", objGood["obfs-max-packet-size"]?.toString())
        assertEquals("1048576", objGood["initial-stream-receive-window"]?.toString())

        // WireGuard rawProxyConfigJson also enforces 1280..1420 mtu range.
        val wgBadMtu = ServerNode(
            id = "wg-bad",
            name = "WgBad",
            protocol = Protocol.WIREGUARD,
            server = "edge.example.test",
            port = 51820,
            credential = "dummy",
            rawProxyConfigJson = """{"type":"wireguard","server":"edge.example.test","port":51820,"mtu":1500}""",
        )
        assertFalse(CitrusConfigBuilder.nodeToProxyObject(wgBadMtu, "WgBad").containsKey("mtu"))
    }

    // --- AND-M6: AppUpdater AtomicBoolean busy guard ---
    @Test
    fun appUpdaterBusyGuardPreventsConcurrentExecutionAndReleasesOnError() {
        val threads = 8
        val pool = Executors.newFixedThreadPool(threads)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val rejectedLatch = CountDownLatch(threads - 1)
        val done = CountDownLatch(threads)
        val acquired = AtomicInteger(0)
        val skipped = AtomicInteger(0)
        try {
            repeat(threads) {
                pool.submit {
                    try {
                        val ran = AppUpdater.tryRunWithBusyGuard {
                            entered.countDown()
                            release.await(5, TimeUnit.SECONDS)
                        }
                        if (ran) {
                            acquired.incrementAndGet()
                        } else {
                            skipped.incrementAndGet()
                            rejectedLatch.countDown()
                        }
                    } finally {
                        done.countDown()
                    }
                }
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertTrue(rejectedLatch.await(5, TimeUnit.SECONDS))
            assertTrue(AppUpdater.isBusy())
            release.countDown()
            assertTrue(done.await(5, TimeUnit.SECONDS))
            assertEquals(1, acquired.get())
            assertEquals(threads - 1, skipped.get())
            assertFalse(AppUpdater.isBusy())

            assertTrue(runCatching { AppUpdater.tryRunWithBusyGuard { error("boom") } }.isFailure)
            assertFalse(AppUpdater.isBusy())
        } finally {
            pool.shutdownNow()
        }
    }

    // --- AND-L2: QrCodeDecoder buffer reuse & oversized payload rejection ---
    @Test
    fun qrCodeDecoderReusesThreadLocalBufferAndRejectsOversizedPayloads() {
        val holder = ThreadLocal<ByteArray?>()
        val first = QrCodeDecoder.obtainReusableBuffer(holder, 1024)
        val second = QrCodeDecoder.obtainReusableBuffer(holder, 512)
        assertSame(first, second)

        val grown = QrCodeDecoder.obtainReusableBuffer(holder, 4096)
        assertNotSame(first, grown)
        assertTrue(grown.size >= 4096)

        val tooLargeToCache = QrCodeDecoder.obtainReusableBuffer(holder, 5 * 1024 * 1024)
        val afterLarge = QrCodeDecoder.obtainReusableBuffer(holder, 4096)
        assertNotSame(tooLargeToCache, afterLarge)
        assertSame(grown, afterLarge)

        val oversizedText = "https://example.test/" + "a".repeat(300 * 1024)
        assertTrue(QrCodeDecoder.classifyPayload(oversizedText) is QrPayloadResult.Invalid)
        assertTrue(QrCodeDecoder.classifyPayload("   ") is QrPayloadResult.Invalid)
    }

    // --- AND-L5: Backup import re-validation of node.turn ---
    @Test
    fun backupFilterValidatesTurnBrokerSourceAndMtu() {
        val base = ServerNode(
            id = "t1",
            name = "Turn",
            protocol = Protocol.WIREGUARD,
            server = "203.0.113.10",
            port = 56000,
            credential = "dummy",
            turn = TurnParams(
                source = "wb",
                mtu = 1280,
                brokerUrl = "https://broker.example.test/v1/room",
                brokerKey = "dummy_key",
            ),
        )
        val candidates = listOf(
            base,
            base.copy(id = "ok-vk", turn = base.turn!!.copy(source = "vk", mtu = 1420, brokerUrl = "")),
            base.copy(id = "bad-server-loopback", server = "127.0.0.1"),
            base.copy(id = "bad-port", port = 0),
            base.copy(id = "bad-source", turn = base.turn!!.copy(source = "tg")),
            base.copy(id = "bad-source-case", turn = base.turn!!.copy(source = "WB")),
            base.copy(id = "bad-mtu-low", turn = base.turn!!.copy(mtu = 1279)),
            base.copy(id = "bad-mtu-high", turn = base.turn!!.copy(mtu = 1421)),
            base.copy(id = "bad-broker-http", turn = base.turn!!.copy(brokerUrl = "http://broker.example.test/v1/room")),
            base.copy(id = "bad-broker-loopback-http", turn = base.turn!!.copy(brokerUrl = "http://127.0.0.1:8080/v1/room")),
            base.copy(id = "bad-broker-loopback-https", turn = base.turn!!.copy(brokerUrl = "https://127.0.0.1/v1/room")),
            base.copy(id = "bad-broker-userinfo", turn = base.turn!!.copy(brokerUrl = "https://u:p@broker.example.test/v1/room")),
        )
        val filtered = RelayViewModel.filterSafeBackupNodes(candidates)
        assertEquals(listOf("t1", "ok-vk"), filtered.map { it.id })
        assertFalse(SubscriptionParser.isValidTurnParams(base.turn!!.copy(brokerUrl = "http://127.0.0.1/room"), allowDebugLoopback = false))
    }

    // --- AND-L6: strict DOMAIN_RULE_REGEX & UpdateInstallReceiver allowlist ---
    @Test
    fun customRuleEnforcesStrictDomainRegex() {
        assertEquals("DOMAIN,example.com,DIRECT", CitrusConfigBuilder.validateCustomRule("DOMAIN,example.com,DIRECT"))
        assertEquals("DOMAIN-SUFFIX,ru,DIRECT", CitrusConfigBuilder.validateCustomRule("DOMAIN-SUFFIX,ru,DIRECT"))
        assertEquals(
            "DOMAIN-SUFFIX,sub-1.xn--p1ai,PROXY",
            CitrusConfigBuilder.validateCustomRule("DOMAIN-SUFFIX,sub-1.xn--p1ai,PROXY"),
        )
        listOf(
            "DOMAIN,evil;com,DIRECT",
            "DOMAIN-SUFFIX,*.example.com,DIRECT",
            "DOMAIN,-bad.com,DIRECT",
            "DOMAIN,bad-.com,DIRECT",
            "DOMAIN,bad..com,DIRECT",
            "DOMAIN,bad.com.,DIRECT",
            "DOMAIN,under_score.com,DIRECT",
            "DOMAIN-SUFFIX," + "a".repeat(64) + ".com,DIRECT",
        ).forEach { bad ->
            assertNull("Expected rejection for rule: $bad", CitrusConfigBuilder.validateCustomRule(bad))
        }
    }

    @Test
    fun updateInstallReceiverRejectsLoosePackageInstallerSubstrings() {
        val self = "com.remontyash.relay"
        UpdateInstallReceiver.ALLOWED_INSTALLER_PACKAGES.forEach { pkg ->
            assertTrue("Expected allowed system installer: $pkg", UpdateInstallReceiver.isAllowedInstallerPackage(pkg, true, self))
            assertFalse("Expected rejected non-system installer: $pkg", UpdateInstallReceiver.isAllowedInstallerPackage(pkg, false, self))
        }
        assertFalse(UpdateInstallReceiver.isAllowedInstallerPackage("com.evil.packageinstaller", true, self))
        assertFalse(UpdateInstallReceiver.isAllowedInstallerPackage("org.fake.packageinstaller.helper", true, self))
        assertFalse(UpdateInstallReceiver.isAllowedInstallerPackage(self, true, self))
        assertFalse(UpdateInstallReceiver.isAllowedInstallerPackage("", true, self))
    }
}
