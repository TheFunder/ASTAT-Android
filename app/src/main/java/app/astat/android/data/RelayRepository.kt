package app.astat.android.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class RelayRepository(context: Context) {
    private val appContext = context.applicationContext
    private val stateFile = File(appContext.filesDir, "relay_state.json")
    private val stateBakFile = File(appContext.filesDir, "relay_state.json.bak")
    private val prefs = appContext.also { LegacyPrefsMigrator.migrateRuntimePrefs(it) }
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val profileDir = File(appContext.noBackupFilesDir, "active_profile")
    private val proxyMapFile = File(profileDir, "proxy_map.json")

    private val json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
        encodeDefaults = true
    }

    private val stringMapSerializer = MapSerializer(String.serializer(), String.serializer())

    fun loadState(): StoredRelayState = synchronized(FILE_LOCK) {
        loadStateFromFile(stateFile)?.let { (loaded, wasPlaintext) ->
            if (wasPlaintext) {
                // Transparently migrate legacy plaintext state file to Keystore AES-256-GCM.
                runCatching { saveState(loaded) }
            }
            return loaded
        }
        if (stateFile.isFile) {
            runCatching {
                app.astat.android.vpn.RelayVpnService.appendLog(
                    "WARN",
                    "Основной файл состояния повреждён — попытка восстановления из резервной копии",
                )
            }
        }
        loadStateFromFile(stateBakFile)?.let { (recovered, _) ->
            runCatching { saveState(recovered) }
            runCatching {
                app.astat.android.vpn.RelayVpnService.appendLog(
                    "INFO",
                    "Состояние восстановлено из резервной копии",
                )
            }
            return recovered
        }
        return StoredRelayState()
    }

    private fun loadStateFromFile(file: File): Pair<StoredRelayState, Boolean>? {
        if (!file.isFile || file.length() <= 0L) return null
        return runCatching {
            val rawBytes = file.readBytes()
            val isEncrypted = hasEncryptedHeader(rawBytes)
            val plainBytes = if (isEncrypted) decryptWithKeystore(rawBytes) else rawBytes
            try {
                val loaded = json.decodeFromString(
                    StoredRelayState.serializer(),
                    plainBytes.toString(StandardCharsets.UTF_8),
                )
                val normalized = if (loaded.settings.lastSeenVersion == null &&
                    (loaded.nodes.isNotEmpty() || loaded.subscriptions.isNotEmpty())
                ) {
                    loaded.copy(settings = loaded.settings.copy(lastSeenVersion = "2.1.2"))
                } else {
                    loaded
                }
                normalized to !isEncrypted
            } finally {
                if (isEncrypted) plainBytes.fill(0)
            }
        }.getOrNull()
    }

    fun saveState(state: StoredRelayState): Boolean = synchronized(FILE_LOCK) {
        val ok = saveStateToFiles(
            stateFile = stateFile,
            stateBakFile = stateBakFile,
            state = state,
            json = json,
            encryptFn = ::encryptWithKeystore,
            onLog = { level, msg ->
                runCatching { app.astat.android.vpn.RelayVpnService.appendLog(level, msg) }
            },
        )
        if (ok) {
            syncRuntimePrefs(state.settings)
        }
        ok
    }

    private fun hasEncryptedHeader(bytes: ByteArray): Boolean {
        if (bytes.size <= ENC_MAGIC.size + ENC_IV_LEN + 16) return false
        for (i in ENC_MAGIC.indices) {
            if (bytes[i] != ENC_MAGIC[i]) return false
        }
        return true
    }

    private fun getOrCreateKeystoreKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEYSTORE_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        gen.init(spec)
        return gen.generateKey()
    }

    private fun encryptWithKeystore(plaintext: ByteArray): ByteArray {
        val key = getOrCreateKeystoreKey()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        require(iv.size == ENC_IV_LEN) { "Unexpected GCM IV length" }
        val aad = ByteArray(ENC_MAGIC.size + ENC_IV_LEN).also {
            System.arraycopy(ENC_MAGIC, 0, it, 0, ENC_MAGIC.size)
            System.arraycopy(iv, 0, it, ENC_MAGIC.size, ENC_IV_LEN)
        }
        cipher.updateAAD(aad)
        val ct = cipher.doFinal(plaintext)
        return ByteArray(aad.size + ct.size).also { out ->
            System.arraycopy(aad, 0, out, 0, aad.size)
            System.arraycopy(ct, 0, out, aad.size, ct.size)
        }
    }

    private fun decryptWithKeystore(blob: ByteArray): ByteArray {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val key = ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey
            ?: error("Missing Keystore key for relay state")
        val headerLen = ENC_MAGIC.size + ENC_IV_LEN
        val aad = blob.copyOfRange(0, headerLen)
        val iv = blob.copyOfRange(ENC_MAGIC.size, headerLen)
        val ct = blob.copyOfRange(headerLen, blob.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        cipher.updateAAD(aad)
        return cipher.doFinal(ct)
    }

    fun updateSelectedServerId(serverId: String): Boolean = synchronized(FILE_LOCK) {
        if (serverId.isBlank()) return false
        val current = loadState()
        if (current.nodes.none { it.id == serverId }) return false
        if (current.settings.selectedServerId != serverId) {
            return saveState(current.copy(settings = current.settings.copy(selectedServerId = serverId)))
        }
        true
    }

    fun syncRuntimePrefs(settings: AppSettings) {
        prefs.edit()
            .putString(KEY_STACK, settings.tunStack.id)
            .putBoolean(KEY_IPV6, settings.ipv6Enabled)
            .putBoolean(KEY_BYPASS_LAN, settings.bypassLan)
            .putBoolean(KEY_AUTO_FAILOVER, settings.autoPingFailover)
            .putString(KEY_SPLIT_MODE, settings.splitTunnelMode.name)
            .putStringSet(KEY_SPLIT_PACKAGES, settings.splitTunnelPackages.toSet())
            .putString(KEY_SELECTED_SERVER_ID, settings.selectedServerId)
            .putString(KEY_PERF_PROFILE, settings.perfProfile.id)
            .apply()
    }

    fun writeActiveProfileConfig(
        configYaml: String,
        selectedProxyName: String,
        proxyNameToNodeId: Map<String, String>? = null,
    ): File = synchronized(FILE_LOCK) {
        profileDir.mkdirs()
        val configFile = File(profileDir, "config.yaml")
        writeFileAtomicBytes(configFile, configYaml.toByteArray(StandardCharsets.UTF_8), backupFile = null)
        if (proxyNameToNodeId != null) {
            val encodedMap = json.encodeToString(stringMapSerializer, proxyNameToNodeId)
            writeFileAtomicBytes(proxyMapFile, encodedMap.toByteArray(StandardCharsets.UTF_8), backupFile = null)
        }
        prefs.edit()
            .putString(KEY_PROFILE_DIR, profileDir.absolutePath)
            .putString(KEY_SELECTED_PROXY_NAME, selectedProxyName)
            .putBoolean(KEY_HAS_PROFILE, configYaml.isNotBlank())
            .apply()
        profileDir
    }

    fun readActiveProxyNodeMap(): Map<String, String> = synchronized(FILE_LOCK) {
        if (!proxyMapFile.isFile) return emptyMap()
        return runCatching {
            json.decodeFromString(stringMapSerializer, proxyMapFile.readText(StandardCharsets.UTF_8))
        }.getOrDefault(emptyMap())
    }

    /**
     * Atomically reads, transforms, and writes `config.yaml` inside [profileDir]
     * under [FILE_LOCK] so concurrent writers or process kills cannot truncate it.
     */
    fun mutateActiveProfileConfig(
        dir: File = profileDir,
        transform: (String) -> String,
    ): Boolean = synchronized(FILE_LOCK) {
        val cfgFile = File(dir, "config.yaml")
        if (!cfgFile.isFile) return@synchronized false
        val updated = transform(cfgFile.readText(StandardCharsets.UTF_8))
        writeFileAtomicBytes(cfgFile, updated.toByteArray(StandardCharsets.UTF_8), backupFile = null)
        true
    }

    fun activeProfileDir(): File = profileDir

    fun hasUsableProfile(context: Context = appContext): Boolean {
        LegacyPrefsMigrator.migrateRuntimePrefs(context)
        val p = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val configFile = File(profileDir, "config.yaml")
        return p.getBoolean(KEY_HAS_PROFILE, false) && configFile.isFile && configFile.length() > 32L
    }

    fun readTileParams(): TileLaunchParams {
        val splitMode = runCatching {
            SplitTunnelMode.valueOf(prefs.getString(KEY_SPLIT_MODE, SplitTunnelMode.DISABLED.name)!!)
        }.getOrDefault(SplitTunnelMode.DISABLED)
        val perfRaw = prefs.getString(KEY_PERF_PROFILE, PerfProfile.BALANCED.id)
        val perfProfile = PerfProfile.entries.firstOrNull { it.id == perfRaw || it.name == perfRaw }
            ?: PerfProfile.BALANCED
        return TileLaunchParams(
            profileDirPath = prefs.getString(KEY_PROFILE_DIR, profileDir.absolutePath)
                ?: profileDir.absolutePath,
            selectedProxyName = prefs.getString(KEY_SELECTED_PROXY_NAME, "").orEmpty(),
            tunStack = prefs.getString(KEY_STACK, TunStackMode.GVISOR.id) ?: TunStackMode.GVISOR.id,
            ipv6Enabled = prefs.getBoolean(KEY_IPV6, false),
            bypassLan = prefs.getBoolean(KEY_BYPASS_LAN, true),
            autoFailover = prefs.getBoolean(KEY_AUTO_FAILOVER, true),
            splitMode = splitMode,
            splitPackages = prefs.getStringSet(KEY_SPLIT_PACKAGES, emptySet())?.toSet() ?: emptySet(),
            perfProfile = perfProfile,
        )
    }

    data class TileLaunchParams(
        val profileDirPath: String,
        val selectedProxyName: String,
        val tunStack: String,
        val ipv6Enabled: Boolean,
        val bypassLan: Boolean,
        val autoFailover: Boolean,
        val splitMode: SplitTunnelMode,
        val splitPackages: Set<String>,
        val perfProfile: PerfProfile = PerfProfile.BALANCED,
    )

    companion object {
        private val FILE_LOCK = Any()
        private val ENC_MAGIC = "ASTATENC1".toByteArray(StandardCharsets.US_ASCII)
        private const val ENC_IV_LEN = 12
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEYSTORE_ALIAS = "astat_relay_state_key_v1"

        private const val PREFS_NAME = LegacyPrefsMigrator.TARGET_RUNTIME_PREFS
        private const val KEY_PROFILE_DIR = "profile_dir"
        private const val KEY_SELECTED_PROXY_NAME = "selected_proxy_name"
        private const val KEY_SELECTED_SERVER_ID = "selected_server_id"
        private const val KEY_HAS_PROFILE = "has_profile"
        private const val KEY_STACK = "tun_stack"
        private const val KEY_IPV6 = "ipv6_enabled"
        private const val KEY_BYPASS_LAN = "bypass_lan"
        private const val KEY_AUTO_FAILOVER = "auto_failover"
        private const val KEY_SPLIT_MODE = "split_mode"
        private const val KEY_SPLIT_PACKAGES = "split_packages"
        private const val KEY_PERF_PROFILE = "perf_profile"

        internal fun saveStateToFiles(
            stateFile: File,
            stateBakFile: File,
            state: StoredRelayState,
            json: Json,
            encryptFn: (ByteArray) -> ByteArray,
            onLog: (String, String) -> Unit = { _, _ -> },
        ): Boolean = synchronized(FILE_LOCK) {
            val plainBytes = json.encodeToString(StoredRelayState.serializer(), state)
                .toByteArray(StandardCharsets.UTF_8)
            val payload = try {
                encryptFn(plainBytes)
            } catch (e: Exception) {
                onLog(
                    "ERROR",
                    "Android Keystore недоступен — сохранение состояния отклонено (fail-closed): ${e.javaClass.simpleName}",
                )
                return@synchronized false
            } finally {
                plainBytes.fill(0)
            }
            if (payload.isEmpty()) {
                onLog("ERROR", "Шифрование состояния вернуло пустой буфер — сохранение отклонено")
                return@synchronized false
            }
            writeFileAtomicBytes(stateFile, payload, backupFile = stateBakFile)
            true
        }

        internal fun writeFileAtomicBytes(target: File, bytes: ByteArray, backupFile: File?) {
            synchronized(FILE_LOCK) {
                val parent = target.parentFile ?: error("Missing parent directory for ${target.name}")
                parent.mkdirs()
                val tmp = File.createTempFile("astat-", ".tmp", parent)
                try {
                    FileOutputStream(tmp).use { fos ->
                        fos.write(bytes)
                        fos.flush()
                        fos.fd.sync()
                    }
                    if (backupFile != null && target.isFile && target.length() > 0L) {
                        val bakTmp = File.createTempFile("astat-bak-", ".tmp", parent)
                        try {
                            runCatching {
                                target.copyTo(bakTmp, overwrite = true)
                                FileOutputStream(bakTmp, true).use { it.fd.sync() }
                                moveAtomically(bakTmp, backupFile)
                            }.onFailure {
                                bakTmp.delete()
                            }
                        } finally {
                            if (bakTmp.exists()) bakTmp.delete()
                        }
                    }
                    if (!moveAtomically(tmp, target)) {
                        error("Не удалось атомарно сохранить ${target.name}")
                    }
                } finally {
                    if (tmp.exists()) tmp.delete()
                }
            }
        }

        private fun moveAtomically(src: File, dest: File): Boolean {
            if (src.renameTo(dest)) return true
            return runCatching {
                Files.move(
                    src.toPath(),
                    dest.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            }.recoverCatching {
                Files.move(
                    src.toPath(),
                    dest.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }.isSuccess
        }
    }
}
