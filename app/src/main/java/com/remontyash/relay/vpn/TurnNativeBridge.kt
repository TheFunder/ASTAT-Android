package com.remontyash.relay.vpn

import androidx.annotation.Keep

/**
 * Isolated JNI entry point kept under `com.remontyash.relay.vpn` solely because the
 * prebuilt `libvkturn.so` binaries export `Java_com_remontyash_relay_vpn_TurnNativeBridge_*`.
 * Mirrors `citrus-core` keeping `com.github.kr328.clash.core` for `libclash.so`.
 */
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
