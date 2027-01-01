// SPDX-License-Identifier: GPL-3.0-or-later
package org.enpguard.app.qr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.camera.core.ImageProxy
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader

/**
 * Pure open-source ZXing QR decoder (Apache-2.0, compatible with GNU GPLv3).
 * Handles both live CameraX YUV_420_888 frames and still images/screenshots (including inverted
 * light-on-dark QR codes).
 */
object QrDecoder {

    private const val MAX_DECODE_DIMENSION = 1600

    private val decodeHints: Map<DecodeHintType, Any> = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        DecodeHintType.TRY_HARDER to true,
        DecodeHintType.CHARACTER_SET to "UTF-8",
    )

    private val readerLocal: ThreadLocal<QRCodeReader> = ThreadLocal.withInitial { QRCodeReader() }

    /**
     * Decodes a QR code from the luminance (Y) plane of a CameraX YUV_420_888 frame.
     * Caller remains responsible for closing [imageProxy].
     */
    fun decodeImageProxy(imageProxy: ImageProxy): String? {
        val width = imageProxy.width
        val height = imageProxy.height
        if (width <= 0 || height <= 0 || imageProxy.planes.isEmpty()) return null

        val yPlane = imageProxy.planes[0]
        val yBuffer = yPlane.buffer
        val rowStride = yPlane.rowStride
        val pixelStride = yPlane.pixelStride

        val tightY = ByteArray(width * height)
        if (pixelStride == 1 && rowStride == width) {
            yBuffer.rewind()
            yBuffer.get(tightY, 0, tightY.size)
        } else {
            val rowBuf = ByteArray(rowStride)
            yBuffer.rewind()
            for (row in 0 until height) {
                val remaining = yBuffer.remaining()
                if (remaining <= 0) break
                val toRead = minOf(rowStride, remaining)
                yBuffer.get(rowBuf, 0, toRead)
                val dstOffset = row * width
                if (pixelStride == 1) {
                    System.arraycopy(rowBuf, 0, tightY, dstOffset, minOf(width, toRead))
                } else {
                    for (col in 0 until width) {
                        val srcIdx = col * pixelStride
                        if (srcIdx < toRead) {
                            tightY[dstOffset + col] = rowBuf[srcIdx]
                        }
                    }
                }
            }
        }

        val source = PlanarYUVLuminanceSource(
            tightY,
            width,
            height,
            0,
            0,
            width,
            height,
            false,
        )
        return decodeLuminanceSource(source)
    }

    /**
     * Decodes a QR code from a gallery image or screenshot URI picked via Photo Picker.
     */
    fun decodeImageUri(context: Context, uri: Uri): String? {
        val resolver = context.contentResolver

        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, boundsOpts)
        } ?: return null

        val rawW = boundsOpts.outWidth
        val rawH = boundsOpts.outHeight
        if (rawW <= 0 || rawH <= 0) return null

        var sampleSize = 1
        while ((rawW / (sampleSize * 2)) >= MAX_DECODE_DIMENSION ||
            (rawH / (sampleSize * 2)) >= MAX_DECODE_DIMENSION
        ) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = resolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        } ?: return null

        val argb = if (decoded.config == Bitmap.Config.ARGB_8888) {
            decoded
        } else {
            decoded.copy(Bitmap.Config.ARGB_8888, false).also { decoded.recycle() }
        }

        return try {
            val w = argb.width
            val h = argb.height
            val pixels = IntArray(w * h)
            argb.getPixels(pixels, 0, w, 0, 0, w, h)
            decodeLuminanceSource(RGBLuminanceSource(w, h, pixels))
        } finally {
            argb.recycle()
        }
    }

    private fun decodeLuminanceSource(source: LuminanceSource): String? {
        val reader = readerLocal.get() ?: QRCodeReader()

        // 1. Standard HybridBinarizer
        tryDecode(reader, BinaryBitmap(HybridBinarizer(source)))?.let { return it }

        // 2. GlobalHistogramBinarizer fallback (low-contrast or uneven lighting)
        tryDecode(reader, BinaryBitmap(GlobalHistogramBinarizer(source)))?.let { return it }

        // 3. Inverted luminance fallback (light QR on dark screen / dark-mode screenshots)
        val inverted = source.invert()
        tryDecode(reader, BinaryBitmap(HybridBinarizer(inverted)))?.let { return it }

        return null
    }

    private fun tryDecode(reader: QRCodeReader, bitmap: BinaryBitmap): String? = try {
        reader.decode(bitmap, decodeHints)?.text?.trim()?.takeIf { it.isNotEmpty() }
    } catch (_: NotFoundException) {
        null
    } catch (_: Exception) {
        null
    } finally {
        reader.reset()
    }
}
