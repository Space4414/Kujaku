package ani.dantotsu.media.manga

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import ani.dantotsu.util.Logger
import org.aomedia.avif.android.AvifDecoder
import java.nio.ByteBuffer

/**
 * Decodes manga images at full resolution by default, with optional reader downscaling.
 *
 * AVIF detection is performed in Kotlin because the native
 * AvifDecoder.isAvifImage() probe crashes on Android 7.
 */
object KotatsuImageDecoder {

    fun decode(bytes: ByteArray, mimeType: String?, downscale: Boolean = false): Bitmap? {
        val isAvif = mimeType?.contains("avif", ignoreCase = true) == true ||
            hasAvifFileType(bytes)

        return if (isAvif) {
            decodeAvif(ByteBuffer.wrap(bytes))
        } else {
            decodeRasterBitmap(bytes, mimeType, downscale)
        }
    }

    /**
     * Checks the ISO-BMFF ftyp box without entering the native AVIF decoder.
     * AVIF files normally advertise "avif" or "avis" as a major or compatible brand.
     */
    private fun hasAvifFileType(bytes: ByteArray): Boolean {
        if (bytes.size < 12 ||
            bytes[4] != 'f'.code.toByte() ||
            bytes[5] != 't'.code.toByte() ||
            bytes[6] != 'y'.code.toByte() ||
            bytes[7] != 'p'.code.toByte()
        ) return false

        val declaredBoxSize = (
            ((bytes[0].toLong() and 0xff) shl 24) or
                ((bytes[1].toLong() and 0xff) shl 16) or
                ((bytes[2].toLong() and 0xff) shl 8) or
                (bytes[3].toLong() and 0xff)
            )
        val boxEnd = if (declaredBoxSize in 16..bytes.size.toLong()) {
            declaredBoxSize.toInt()
        } else {
            minOf(bytes.size, 64)
        }

        fun isBrandAt(offset: Int): Boolean {
            if (offset + 4 > boxEnd) return false
            return bytes[offset] == 'a'.code.toByte() &&
                bytes[offset + 1] == 'v'.code.toByte() &&
                bytes[offset + 2] == 'i'.code.toByte() &&
                (bytes[offset + 3] == 'f'.code.toByte() ||
                    bytes[offset + 3] == 's'.code.toByte())
        }

        if (isBrandAt(8)) return true
        var offset = 16 // Skip the ftyp header and minor_version.
        while (offset + 4 <= boxEnd) {
            if (isBrandAt(offset)) return true
            offset += 4
        }
        return false
    }

    /**
     * Decode raster images at their full source dimensions. In particular, do not
     * set inSampleSize or RGB_565 here: manga pages need their original detail.
     */
    private fun decodeRasterBitmap(bytes: ByteArray, mimeType: String?, downscale: Boolean): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)

            // Optional compatibility mode for devices that struggle with very tall pages.
            // Default is off, preserving the original full-resolution reader behaviour.
            var sampleSize = 1
            if (downscale && bounds.outWidth > 0 && bounds.outHeight > 0) {
                while (
                    (bounds.outWidth.toLong() / (sampleSize * 2)) *
                    (bounds.outHeight.toLong() / (sampleSize * 2)) > 4_000_000L ||
                    maxOf(bounds.outWidth, bounds.outHeight) / (sampleSize * 2) > 12_000
                ) {
                    sampleSize *= 2
                }
            }

            val options = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inDither = false
                inSampleSize = sampleSize
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options).also { bitmap ->
                Logger.log(
                    "Kotatsu raster decode: source=" + bounds.outWidth + "x" + bounds.outHeight +
                        ", bitmap=" + (bitmap?.width ?: 0) + "x" + (bitmap?.height ?: 0) +
                        ", sampleSize=" + sampleSize + ", downscaleEnabled=" + downscale +
                        ", mime=" + mimeType
                )
            }
        } catch (oom: OutOfMemoryError) {
            Logger.log(
                "Kotatsu full-resolution image decode ran out of memory: bytes=" +
                    bytes.size + ", mime=" + mimeType
            )
            null
        }
    }

    private fun decodeAvif(bytes: ByteBuffer): Bitmap? {
        val decoder = AvifDecoder.create(bytes) ?: return null
        try {
            val config = if (decoder.depth == 8 || decoder.alphaPresent) {
                Bitmap.Config.ARGB_8888
            } else {
                Bitmap.Config.RGB_565
            }
            Logger.log("Kotatsu AVIF decode start: " + decoder.width + "x" + decoder.height + ", config=" + config)
            val bitmap = Bitmap.createBitmap(decoder.width, decoder.height, config)
            val result = decoder.nextFrame(bitmap)
            if (result != 0) {
                bitmap.recycle()
                return null
            }
            return bitmap
        } finally {
            decoder.release()
        }
    }
}
