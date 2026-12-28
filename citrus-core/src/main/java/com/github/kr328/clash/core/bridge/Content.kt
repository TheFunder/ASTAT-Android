package com.github.kr328.clash.core.bridge

import android.net.Uri
import androidx.annotation.Keep
import java.io.FileNotFoundException

@Keep
object Content {
    @JvmStatic
    fun open(url: String): Int {
        val ctx = Bridge.requireContext()
        val uri = Uri.parse(url)
        if (uri.scheme != "content") {
            throw UnsupportedOperationException("Unsupported scheme ${uri.scheme}")
        }
        val authority = uri.authority.orEmpty()
        val allowedPrefix = ctx.packageName
        if (authority != allowedPrefix && !authority.startsWith("$allowedPrefix.")) {
            throw SecurityException("Disallowed content authority")
        }
        return ctx.contentResolver.openFileDescriptor(uri, "r")?.detachFd()
            ?: throw FileNotFoundException("Content URI not found")
    }
}
