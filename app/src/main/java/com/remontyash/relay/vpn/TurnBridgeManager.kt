package com.remontyash.relay.vpn

import android.net.Network
import androidx.annotation.Keep
import com.remontyash.relay.BuildConfig
import com.remontyash.relay.core.SubscriptionParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicLong

@Keep
interface TurnSocketProtector {
    fun protect(fd: Int)
}

@Keep
object TurnNativeBridge {
    @Volatile
    private var loaded = false

    fun ensureLoaded() {
        if (loaded) return
        synchronized(this) {
            if (!loaded) {
                System.loadLibrary("vkturn")
                loaded = true
            }
        }
    }

    external fun nativeStartJson(
        configJson: String,
        protector: TurnSocketProtector,
    ): String

    external fun nativeStart(
        source: String,
        vkLink: String,
        peer: String,
        listen: String,
        streams: Int,
        useUdp: Boolean,
        watchdogSec: Int,
        dnsCsv: String,
        protector: TurnSocketProtector,
    ): String

    external fun nativeStop()
    external fun nativeNotifyNetworkChange()
    external fun nativeStatusJson(): String
}

@Serializable
data class TurnBridgeStatus(
    val running: Boolean = false,
    val source: String = "",
    val listenAddr: String = "",
    val activeStreams: Int = 0,
    val targetStreams: Int = 0,
    val packetsTx: Long = 0,
    val packetsRx: Long = 0,
    val watchdogResets: Long = 0,
    val networkResets: Long = 0,
    val lastError: String = "",
)

/**
 * Isolated manager for libvkturn.so (does not touch libclash.so / libbridge.so).
 */
object TurnBridgeManager {
    private val json = Json { ignoreUnknownKeys = true }
    private val lifecycleMutex = Mutex()
    private val nativeLock = Any()
    private val startGeneration = AtomicLong(0L)

    @Volatile
    private var activePort: Int = 0

    @Volatile
    private var activeNetwork: Network? = null

    fun currentLocalPort(): Int = activePort

    internal fun validateBrokerUrlWithDns(
        brokerUrl: String,
        allowDebugLoopback: Boolean = BuildConfig.DEBUG,
        dnsLookup: (String) -> List<InetAddress> = { SubscriptionParser.ssrfSafeDns.lookup(it) },
    ) {
        val trimmed = brokerUrl.trim()
        if (trimmed.isEmpty()) return
        if (!SubscriptionParser.isValidBrokerUrl(trimmed, allowDebugLoopback = allowDebugLoopback)) {
            throw SecurityException("Недопустимый адрес TURN-брокера")
        }
        val parsed = trimmed.toHttpUrlOrNull()
            ?: throw SecurityException("Некорректный адрес TURN-брокера")
        if (parsed.scheme.equals("https", ignoreCase = true)) {
            val resolved = try {
                dnsLookup(parsed.host)
            } catch (e: SecurityException) {
                throw e
            } catch (e: Exception) {
                throw SecurityException("Проверка DNS TURN-брокера отклонена: ${e.message ?: e.javaClass.simpleName}", e)
            }
            if (resolved.isEmpty() || resolved.any(SubscriptionParser::isBlockedInetAddress)) {
                throw SecurityException("Адрес TURN-брокера указывает на запрещённый IP-диапазон")
            }
        }
    }

    fun allocateFreeLocalUdpPort(): Int {
        return DatagramSocket(0, java.net.InetAddress.getByName("127.0.0.1")).use { it.localPort }
    }

    fun updateUnderlyingNetwork(network: Network?) {
        activeNetwork = network
    }

    fun status(): TurnBridgeStatus = runCatching {
        TurnNativeBridge.ensureLoaded()
        json.decodeFromString(TurnBridgeStatus.serializer(), TurnNativeBridge.nativeStatusJson())
    }.getOrDefault(TurnBridgeStatus())

    suspend fun start(
        source: String,
        vkLink: String,
        peer: String,
        listenPort: Int,
        streams: Int,
        useUdp: Boolean,
        watchdogSec: Int,
        dnsServers: List<String>,
        protectFn: (Int) -> Boolean,
        network: Network?,
        brokerUrl: String = "",
        brokerKey: String = "",
        readyTimeoutMs: Long = 30_000L,
    ): Int = withContext(Dispatchers.IO) {
        require(listenPort in 1..65535) { "Invalid TURN bridge port" }
        require(peer.isNotBlank() && !peer.any { it.isWhitespace() || it.isISOControl() }) { "Invalid TURN peer" }
        validateBrokerUrlWithDns(brokerUrl)

        lifecycleMutex.withLock {
            val myGen = startGeneration.incrementAndGet()
            var nativeStarted = false
            try {
                synchronized(nativeLock) {
                    stopNativeLocked()
                }
                if (startGeneration.get() != myGen) {
                    throw CancellationException("TURN bridge start cancelled")
                }

                TurnNativeBridge.ensureLoaded()
                activeNetwork = network

                val protector = object : TurnSocketProtector {
                    override fun protect(fd: Int) {
                        if (fd < 0) return
                        runCatching { protectFn(fd) }
                        // Bind socket to active physical network when available (best-effort)
                        val net = activeNetwork
                        if (net != null) {
                            runCatching {
                                val pfd = android.os.ParcelFileDescriptor.fromFd(fd)
                                try {
                                    net.bindSocket(pfd.fileDescriptor)
                                } finally {
                                    // Do NOT close the underlying fd owned by Go!
                                    pfd.detachFd()
                                }
                            }
                        }
                    }
                }

                val listenAddr = "127.0.0.1:$listenPort"
                val configPayload = buildJsonObject {
                    put("source", JsonPrimitive(source.lowercase()))
                    put("vkLink", JsonPrimitive(vkLink))
                    put("brokerUrl", JsonPrimitive(brokerUrl))
                    put("brokerKey", JsonPrimitive(brokerKey))
                    put("peer", JsonPrimitive(peer))
                    put("listen", JsonPrimitive(listenAddr))
                    put("streams", JsonPrimitive(streams.coerceIn(1, 8)))
                    put("udp", JsonPrimitive(useUdp))
                    put("watchdogSec", JsonPrimitive(watchdogSec.coerceAtLeast(5)))
                    put("dns", JsonArray(dnsServers.map(::JsonPrimitive)))
                }.toString()

                val res = synchronized(nativeLock) {
                    if (startGeneration.get() != myGen) {
                        throw CancellationException("TURN bridge start cancelled")
                    }
                    nativeStarted = true
                    TurnNativeBridge.nativeStartJson(
                        configJson = configPayload,
                        protector = protector,
                    )
                }
                if (!res.startsWith("OK:")) {
                    synchronized(nativeLock) {
                        if (startGeneration.get() == myGen) stopNativeLocked()
                    }
                    nativeStarted = false
                    throw IllegalStateException("VK/WB TURN мост: ${res.removePrefix("ERR:")}")
                }
                synchronized(nativeLock) {
                    if (startGeneration.get() != myGen) {
                        throw CancellationException("TURN bridge start cancelled")
                    }
                    activePort = listenPort
                }

                val ready = withTimeoutOrNull(readyTimeoutMs) {
                    while (true) {
                        if (startGeneration.get() != myGen) {
                            throw CancellationException("TURN bridge start cancelled")
                        }
                        val st = status()
                        if (st.activeStreams > 0) return@withTimeoutOrNull true
                        delay(250L)
                    }
                    @Suppress("UNREACHABLE_CODE")
                    false
                } ?: false

                if (!ready) {
                    val err = status().lastError.ifBlank { "таймаут установления DTLS/TURN потока" }
                    synchronized(nativeLock) {
                        if (startGeneration.get() == myGen) stopNativeLocked()
                    }
                    nativeStarted = false
                    throw IllegalStateException("VK/WB TURN: $err")
                }
                if (startGeneration.get() != myGen) {
                    throw CancellationException("TURN bridge start cancelled")
                }
                nativeStarted = false
                listenPort
            } catch (t: Throwable) {
                if (nativeStarted) {
                    withContext(NonCancellable) {
                        synchronized(nativeLock) {
                            if (startGeneration.get() == myGen) stopNativeLocked()
                        }
                    }
                }
                throw t
            }
        }
    }

    fun notifyNetworkChange(network: Network?) {
        activeNetwork = network
        if (activePort > 0) {
            runCatching { TurnNativeBridge.nativeNotifyNetworkChange() }
        }
    }

    fun stop() {
        startGeneration.incrementAndGet()
        synchronized(nativeLock) {
            stopNativeLocked()
        }
    }

    private fun stopNativeLocked() {
        activePort = 0
        runCatching {
            TurnNativeBridge.ensureLoaded()
            TurnNativeBridge.nativeStop()
        }
    }
}
