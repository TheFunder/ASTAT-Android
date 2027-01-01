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
    private const val MAX_CACHED_BUFFER_BYTES = 4 * 1024 * 1024
    private const val MAX_LUMINANCE_BYTES = 16 * 1024 * 1024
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

    private val threadLocalLuminanceBuffer = ThreadLocal<ByteArray?>()
    private val threadLocalRawPlaneBuffer = ThreadLocal<ByteArray?>()

    internal fun obtainReusableBuffer(holder: ThreadLocal<ByteArray?>, minSize: Int): ByteArray {
        val existing = holder.get()
        if (existing != null && existing.size >= minSize) {
            return existing
        }
        val allocated = ByteArray(minSize)
        if (minSize <= MAX_CACHED_BUFFER_BYTES) {
            holder.set(allocated)
        }
        return allocated
    }

    internal fun obtainLuminanceBuffer(minSize: Int): ByteArray =
        obtainReusableBuffer(threadLocalLuminanceBuffer, minSize)

    internal fun copyRowPaddedLuminance(
        data: ByteArray,
        remaining: Int,
        tight: ByteArray,
        width: Int,
        height: Int,
        rowStride: Int,
    ) {
        var dstOff = 0
        for (y in 0 until height) {
            val srcOff = y * rowStride
            val copyLen = minOf(width, remaining - srcOff)
            if (copyLen <= 0) {
                java.util.Arrays.fill(tight, dstOff, dstOff + width, 0.toByte())
            } else {
                System.arraycopy(data, srcOff, tight, dstOff, copyLen)
                if (copyLen < width) {
                    java.util.Arrays.fill(tight, dstOff + copyLen, dstOff + width, 0.toByte())
                }
            }
            dstOff += width
        }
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
        val tightSizeLong = width.toLong() * height.toLong()
        if (tightSizeLong <= 0L || tightSizeLong > MAX_LUMINANCE_BYTES.toLong()) return null
        val tightSize = tightSizeLong.toInt()
        val remaining = buffer.remaining()
        if (remaining <= 0 || remaining > MAX_IMAGE_BYTES) return null
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride

        // Handle row padding (rowStride > width) and vendor devices with pixelStride != 1 using reusable buffers.
        val luminance = if (pixelStride == 1 && rowStride == width) {
            if (remaining < tightSize) return null
            val reuse = obtainLuminanceBuffer(tightSize)
            buffer.get(reuse, 0, tightSize)
            reuse
        } else if (pixelStride == 1) {
            val data = obtainReusableBuffer(threadLocalRawPlaneBuffer, remaining)
            buffer.get(data, 0, remaining)
            val tight = obtainLuminanceBuffer(tightSize)
            copyRowPaddedLuminance(data, remaining, tight, width, height, rowStride)
            tight
        } else if (pixelStride > 1) {
            val data = obtainReusableBuffer(threadLocalRawPlaneBuffer, remaining)
            buffer.get(data, 0, remaining)
            val tight = obtainLuminanceBuffer(tightSize)
            for (y in 0 until height) {
                val rowStart = y * rowStride
                for (x in 0 until width) {
                    val idx = rowStart + x * pixelStride
                    if (idx >= remaining) break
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

    private class BoundedInputStream(
        private val delegate: java.io.InputStream,
        private val maxBytes: Long,
    ) : java.io.InputStream() {
        var exceeded: Boolean = false
            private set
        private var readSoFar: Long = 0L

        override fun read(): Int {
            if (readSoFar >= maxBytes) {
                exceeded = true
                return -1
            }
            val b = delegate.read()
            if (b >= 0) readSoFar++
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len <= 0) return 0
            val remaining = maxBytes - readSoFar
            if (remaining <= 0L) {
                exceeded = true
                return -1
            }
            val toRead = minOf(len.toLong(), remaining).toInt()
            val n = delegate.read(b, off, toRead)
            if (n > 0) readSoFar += n
            return n
        }

        override fun close() {
            delegate.close()
        }
    }

    fun decodeUri(context: Context, uri: Uri): String? {
        if (uri.scheme != "content") return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val pass1Ok = context.contentResolver.openInputStream(uri)?.use { input ->
            val bounded = BoundedInputStream(input, MAX_IMAGE_BYTES.toLong())
            BitmapFactory.decodeStream(bounded, null, bounds)
            !bounded.exceeded
        } ?: false
        if (!pass1Ok) return null
        if (bounds.outWidth !in 1..MAX_IMAGE_DIM || bounds.outHeight !in 1..MAX_IMAGE_DIM) {
            return null
        }
        val maxSide = max(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (maxSide / sample > MAX_BITMAP_EDGE) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        var exceeded = false
        val bitmap = context.contentResolver.openInputStream(uri)?.use { input ->
            val bounded = BoundedInputStream(input, MAX_IMAGE_BYTES.toLong())
            val decoded = BitmapFactory.decodeStream(bounded, null, opts)
            if (bounded.exceeded) {
                exceeded = true
                decoded?.recycle()
                null
            } else {
                decoded
            }
        } ?: return null
        if (exceeded) {
            bitmap.recycle()
            return null
        }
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
