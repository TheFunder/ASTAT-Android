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
    private const val MAX_IMAGE_DIM = 16_384
    private const val MAX_IMAGE_BYTES = 20 * 1024 * 1024
    private const val MAX_QR_TEXT_BYTES = 256 * 1024
    private val PROXIES_KEY_REGEX = Regex("""(?im)^\s*proxies\s*:""")
    private val supportedSchemes = listOf(
        "vless://", "hysteria2://", "hy2://", "aetheria://", "vkturn://", "turn://",
        "trojan://", "ss://", "tuic://", "wireguard://", "wg://", "anytls://",
        "socks5://", "socks://",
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
        if (raw.length > MAX_QR_TEXT_BYTES) {
            return QrPayloadResult.Invalid("QR-код превышает допустимый размер")
        }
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
        if (PROXIES_KEY_REGEX.containsMatchIn(text) ||
            (text.startsWith("{") && text.endsWith("}"))
        ) {
            return QrPayloadResult.Valid(text, "Профиль YAML/JSON")
        }
        // Multi-line URI bundle or Base64 subscription payload
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.take(1500).toList()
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
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0 || width > MAX_IMAGE_DIM || height > MAX_IMAGE_DIM) return null
        val data = ByteArray(buffer.remaining())
        buffer.get(data)
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride

        // Handle row padding (rowStride > width) and vendor devices with pixelStride != 1.
        val luminance = if (pixelStride == 1 && rowStride == width) {
            data
        } else if (pixelStride == 1) {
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
        } else if (pixelStride > 1) {
            val tight = ByteArray(width * height)
            for (y in 0 until height) {
                val rowStart = y * rowStride
                for (x in 0 until width) {
                    val idx = rowStart + x * pixelStride
                    if (idx >= data.size) break
                    tight[y * width + x] = data[idx]
                }
            }
            tight
        } else {
            return null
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

    private fun readUriBytesBounded(context: Context, uri: Uri): ByteArray? {
        if (uri.scheme != "content") return null
        return context.contentResolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(32 * 1024)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > MAX_IMAGE_BYTES) return@use null
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    }

    fun decodeUri(context: Context, uri: Uri): String? {
        val rawBytes = readUriBytesBounded(context, uri) ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
        if (bounds.outWidth !in 1..MAX_IMAGE_DIM || bounds.outHeight !in 1..MAX_IMAGE_DIM) {
            return null
        }
        val maxSide = max(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (maxSide / sample > MAX_BITMAP_EDGE) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bitmap = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, opts) ?: return null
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
