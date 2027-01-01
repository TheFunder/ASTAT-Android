package app.astat.android

import app.astat.android.core.SubscriptionParser
import app.astat.android.data.AppSettings
import app.astat.android.data.Formatters
import app.astat.android.data.LegacyPrefsMigrator
import app.astat.android.data.MinigameRecords
import app.astat.android.data.Protocol
import app.astat.android.data.RoutingMode
import app.astat.android.data.ServerNode
import app.astat.android.data.StoredRelayState
import app.astat.android.data.Subscription
import app.astat.android.migration.MigrationExportProvider
import app.astat.android.update.AppUpdater
import app.astat.android.vpn.RelayVpnService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MigrationAndDelegacyTest {

    private class FakeKeyValueStore(
        initial: Map<String, Any?> = emptyMap(),
        var commitResult: Boolean = true,
    ) : LegacyPrefsMigrator.KeyValueStore {
        val data = LinkedHashMap<String, Any?>(initial)
        var writeCalls = 0
        var clearCalls = 0

        override fun allEntries(): Map<String, Any?> = LinkedHashMap(data)

        override fun getBoolean(key: String, defaultValue: Boolean): Boolean =
            (data[key] as? Boolean) ?: defaultValue

        override fun writeAllAndCommit(entries: Map<String, Any?>, sentinelKey: String): Boolean {
            writeCalls++
            if (!commitResult) return false
            data.putAll(entries)
            data[sentinelKey] = true
            return true
        }

        override fun clearAndCommit(): Boolean {
            clearCalls++
            if (!commitResult) return false
            data.clear()
            return true
        }
    }

    @Test
    fun prefsMigrationCopiesAllTypesOnceAndIsIdempotent() {
        val pkgs = linkedSetOf("org.telegram.messenger", "com.example.browser")
        val legacy = FakeKeyValueStore(
            mapOf(
                "tun_stack" to "gvisor",
                "ipv6_enabled" to true,
                "port_num" to 7890,
                "updated_at" to 1735689600000L,
                "scale" to 1.5f,
                "split_packages" to pkgs,
            ),
        )
        val target = FakeKeyValueStore()

        val firstRun = LegacyPrefsMigrator.migrateStore(legacy, target)
        assertTrue(firstRun)
        assertEquals(1, target.writeCalls)
        assertEquals(1, legacy.clearCalls)
        assertTrue(legacy.data.isEmpty())
        assertEquals("gvisor", target.data["tun_stack"])
        assertEquals(true, target.data["ipv6_enabled"])
        assertEquals(7890, target.data["port_num"])
        assertEquals(1735689600000L, target.data["updated_at"])
        assertEquals(1.5f, target.data["scale"])
        assertEquals(setOf("org.telegram.messenger", "com.example.browser"), target.data["split_packages"])
        assertEquals(true, target.data[LegacyPrefsMigrator.KEY_MIGRATED_SENTINEL])

        // Mutating original set must not affect migrated target copy
        pkgs.add("mutated.pkg")
        assertFalse((target.data["split_packages"] as Set<*>).contains("mutated.pkg"))

        // Second run is a strict no-op (idempotent)
        val secondRun = LegacyPrefsMigrator.migrateStore(legacy, target)
        assertFalse(secondRun)
        assertEquals(1, target.writeCalls)
        assertEquals(1, legacy.clearCalls)
    }

    @Test
    fun prefsMigrationDoesNotOverwriteNonEmptyTargetAndKeepsLegacyOnCommitFailure() {
        val legacy = FakeKeyValueStore(mapOf("tun_stack" to "system"))
        val failingTarget = FakeKeyValueStore(commitResult = false)
        assertFalse(LegacyPrefsMigrator.migrateStore(legacy, failingTarget))
        assertEquals("system", legacy.data["tun_stack"])
        assertEquals(0, legacy.clearCalls)

        val existingTarget = FakeKeyValueStore(mapOf("tun_stack" to "mixed"))
        assertFalse(LegacyPrefsMigrator.migrateStore(legacy, existingTarget))
        assertEquals("mixed", existingTarget.data["tun_stack"])
        assertEquals("system", legacy.data["tun_stack"])

        // If sentinel already set but legacy still lingering from a crash, clear legacy without overwriting
        val migratedTarget = FakeKeyValueStore(
            mapOf(
                "tun_stack" to "gvisor",
                LegacyPrefsMigrator.KEY_MIGRATED_SENTINEL to true,
            ),
        )
        assertFalse(LegacyPrefsMigrator.migrateStore(legacy, migratedTarget))
        assertEquals("gvisor", migratedTarget.data["tun_stack"])
        assertTrue(legacy.data.isEmpty())
    }

    @Test
    fun prefsMigrationOnEmptyStoresIsNoOp() {
        val legacy = FakeKeyValueStore()
        val target = FakeKeyValueStore()
        assertFalse(LegacyPrefsMigrator.migrateStore(legacy, target))
        assertTrue(target.data.isEmpty())
        assertEquals(0, target.writeCalls)
    }

    @Test
    fun noAutomaticServerRenamingPreservesExactNames() {
        assertEquals(
            "Helsinki Remontyash VPN",
            Formatters.cleanNodeName("Helsinki Remontyash VPN", null),
        )
        assertEquals(
            "Helsinki Remontyash VPN",
            Formatters.cleanNodeName("Helsinki Remontyash VPN", "FI"),
        )
        assertEquals(
            "Remontyash Relay Edge",
            Formatters.cleanNodeName("Remontyash Relay Edge", null),
        )
        assertEquals(
            "lumen-node-42",
            Formatters.cleanNodeName("lumen-node-42", null),
        )

        val uri = "vless://11111111-2222-3333-4444-555555555555@fi.example.test:443?encryption=none&security=tls#Helsinki%20Remontyash%20VPN"
        val parsed = SubscriptionParser.parseUri(uri, "Main")
        assertNotNull(parsed)
        assertEquals("Helsinki Remontyash VPN", parsed!!.name)
    }

    @Test
    fun migrationExportPayloadRoundTripsAndExcludesSecretsMeta() {
        val state = StoredRelayState(
            schemaVersion = 1,
            settings = AppSettings(
                routingMode = RoutingMode.ALL_EXCEPT_RU,
                selectedServerId = "n-fi-1",
                favoriteServerIds = listOf("n-fi-1"),
                customRules = listOf("DOMAIN-SUFFIX,example.test,DIRECT"),
                darkMode = false,
            ),
            subscriptions = listOf(
                Subscription(
                    id = "sub-1",
                    name = "Primary Sub",
                    url = "https://sub.example.test/list",
                    nodeCount = 1,
                ),
            ),
            nodes = listOf(
                ServerNode(
                    id = "n-fi-1",
                    name = "Helsinki Remontyash VPN",
                    subId = "sub-1",
                    countryCode = "FI",
                    protocol = Protocol.VLESS,
                    server = "fi.example.test",
                    port = 443,
                    credential = "dummy-credential",
                    tls = true,
                ),
            ),
            records = MinigameRecords(blockBlastBest = 123, snakeBest = 45),
        )

        val payload = MigrationExportProvider.buildExportPayload(
            state = state,
            sourcePackage = "com.remontyash.relay",
            sourceVersionName = "7.0.0",
            exportedAtEpochMs = 1796800000000L,
        )
        val encoded = MigrationExportProvider.encodeExportPayload(payload)

        assertFalse(encoded.contains("keystore", ignoreCase = true))
        assertFalse(encoded.contains("shared_prefs", ignoreCase = true))
        assertFalse(encoded.contains("relay_state.json", ignoreCase = true))

        val decoded = MigrationExportProvider.decodeExportPayload(encoded)
        assertEquals(MigrationExportProvider.EXPORT_SCHEMA_VERSION, decoded.schemaVersion)
        assertEquals("com.remontyash.relay", decoded.sourcePackage)
        assertEquals("7.0.0", decoded.sourceVersionName)
        assertEquals(1796800000000L, decoded.exportedAtEpochMs)
        assertEquals(state.subscriptions, decoded.subscriptions)
        assertEquals(state.nodes, decoded.nodes)
        assertEquals(listOf("DOMAIN-SUFFIX,example.test,DIRECT"), decoded.customRules)
        assertEquals(listOf("n-fi-1"), decoded.favoriteServerIds)
        assertEquals(state.settings, decoded.settings)
        assertEquals(state.records, decoded.records)
        assertEquals("Helsinki Remontyash VPN", decoded.nodes.first().name)
    }

    @Test
    fun migrationCertMatcherFailsClosed() {
        val digestA = MigrationExportProvider.sha256Hex("cert-a".toByteArray())
        val digestB = MigrationExportProvider.sha256Hex("cert-b".toByteArray())
        assertTrue(MigrationExportProvider.hasMatchingSigningCert(setOf(digestA), setOf(digestA)))
        assertFalse(MigrationExportProvider.hasMatchingSigningCert(setOf(digestA), setOf(digestB)))
        assertFalse(MigrationExportProvider.hasMatchingSigningCert(emptySet(), setOf(digestA)))
        assertFalse(MigrationExportProvider.hasMatchingSigningCert(setOf(digestA), emptySet()))
    }

    @Test
    fun delegacifiedActionConstantsUseAstatNamespace() {
        assertEquals("app.astat.android.UPDATE_INSTALL_RESULT", AppUpdater.ACTION_INSTALL_RESULT)
        assertEquals("app.astat.android.action.START_VPN", RelayVpnService.ACTION_START)
        assertEquals("app.astat.android.action.STOP_VPN", RelayVpnService.ACTION_STOP)
        assertEquals("app.astat.android.action.SWITCH_PROXY", RelayVpnService.ACTION_SWITCH_PROXY)
        assertEquals("com.remontyash.relay.migration", MigrationExportProvider.AUTHORITY)
        assertEquals("com.remontyash.relay.permission.MIGRATE_DATA", MigrationExportProvider.PERMISSION)
    }
}
