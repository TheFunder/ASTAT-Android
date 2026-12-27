package com.remontyash.relay.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.camera.core.ImageProxy
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import kotlin.math.max

sealed class QrPayloadResult {
    data class Valid(val payload: String, val kindLabel: String) : QrPayloadResult()
    data class Invalid(val reason: String) : QrPayloadResult()
}

/**
 * 100% offline QR decoder backed by ZXing core (zero Google Play Services dependency).
 * - Camera frames read directly from the YUV luminance plane (zero Bitmap allocation).
 * - Gallery images are safely downscaled before decoding to avoid OOM.
 */
object QrCodeDecoder {
    private const val MAX_BITMAP_EDGE = 1280
    private val supportedSchemes = listOf(
        "vless://", "hysteria2://", "hy2://", "aetheria://", "trojan://", "ss://",
        "tuic://", "wireguard://", "wg://", "anytls://", "socks5://",
    )

    private val readerHints: Map<DecodeHintType, Any> = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        DecodeHintType.CHARACTER_SET to "UTF-8",
        DecodeHintType.TRY_HARDER to true,
    )

    private val threadLocalReader = ThreadLocal.withInitial {
        MultiFormatReader().apply { setHints(readerHints) }
    }

    fun classifyPayload(raw: String): QrPayloadResult {
        val text = raw.trim()
        if (text.isEmpty()) return QrPayloadResult.Invalid("QR-код пустой")
        val lower = text.lowercase()

        if (lower.startsWith("http://") && !text.contains('\n') && !text.contains('@')) {
            return QrPayloadResult.Invalid("Небезопасная ссылка http:// — нужна https://")
        }
        if (lower.startsWith("https://") && !text.contains('\n') && !text.contains('@')) {
            return QrPayloadResult.Valid(text, "Подписка HTTPS")
        }
        if (supportedSchemes.any { lower.startsWith(it) }) {
            return QrPayloadResult.Valid(text, "Конфигурация узла")
        }
        if (text.contains("proxies:", ignoreCase = true) ||
            (text.startsWith("{") && text.endsWith("}"))
        ) {
            return QrPayloadResult.Valid(text, "Профиль YAML/JSON")
        }
        // Multi-line URI bundle or Base64 subscription payload
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        if (lines.any { l -> supportedSchemes.any { l.lowercase().startsWith(it) } }) {
            return QrPayloadResult.Valid(text, "Список узлов")
        }
        val compact = text.filterNot { it.isWhitespace() }
        if (compact.length >= 24 && compact.all { it.isLetterOrDigit() || it in "+/=_-." }) {
            return QrPayloadResult.Valid(text, "Base64-подписка")
        }
        return QrPayloadResult.Invalid("QR-код не похож на подписку или ключ VPN")
    }

    fun decodeImageProxy(image: ImageProxy): String? {
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer
        val data = ByteArray(buffer.remaining())
        buffer.get(data)
        val width = image.width
        val height = image.height
        val rowStride = plane.rowStride

        // Handle row padding if rowStride > width
        val luminance = if (rowStride == width) {
            data
        } else {
            val tight = ByteArray(width * height)
            var dstOff = 0
            for (y in 0 until height) {
                val srcOff = y * rowStride
                val copyLen = minOf(width, data.size - srcOff)
                if (copyLen <= 0) break
                System.arraycopy(data, srcOff, tight, dstOff, copyLen)
                dstOff += width
            }
            tight
        }

        val source = PlanarYUVLuminanceSource(
            luminance,
            width,
            height,
            0,
            0,
            width,
            height,
            false,
        )
        return decodeSource(source)
    }

    fun decodeUri(context: Context, uri: Uri): String? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val maxSide = max(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (maxSide / sample > MAX_BITMAP_EDGE) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bitmap = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        } ?: return null
        return try {
            decodeBitmap(bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    fun decodeBitmap(bitmap: Bitmap): String? {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return null
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val source = RGBLuminanceSource(w, h, pixels)
        return decodeSource(source)
    }

    private fun decodeSource(source: com.google.zxing.LuminanceSource): String? {
        val reader = threadLocalReader.get() ?: return null
        return try {
            reader.decode(BinaryBitmap(HybridBinarizer(source))).text
        } catch (_: NotFoundException) {
            try {
                reader.decode(BinaryBitmap(HybridBinarizer(source.invert()))).text
            } catch (_: Throwable) {
                null
            }
        } catch (_: Throwable) {
            null
        } finally {
            reader.reset()
        }
    }
}
