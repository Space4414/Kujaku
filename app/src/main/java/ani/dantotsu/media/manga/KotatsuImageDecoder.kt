package ani.dantotsu.media.manga

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import ani.dantotsu.util.Logger
import org.aomedia.avif.android.AvifDecoder
import java.nio.ByteBuffer

/**
 * Decodes manga images safely on older / memory-constrained Android devices.
 * Bounds-check and sample large raster images before allocation to avoid exhausting
 * the app heap when tall manga pages are opened on older Android releases.
 */
object KotatsuImageDecoder {

    private const val MAX_DECODE_PIXELS = 4_000_000L
    private const val MAX_DECODE_DIMENSION = 12_000
    private const val MAX_SAMPLE_SIZE = 32

    fun decode(bytes: ByteArray, mimeType: String?): Bitmap? {
        // Do not call AvifDecoder.isAvifImage() here. Its native JNI probe
        // crashes on Android 7 for ordinary/unsupported image buffers
        // (SIGSEGV in libavif_android.so while calling memcpy).
        val isAvif = mimeType?.contains("avif", ignoreCase = true) == true ||
            hasAvifFileType(bytes)

        return if (isAvif) {
            decodeAvif(ByteBuffer.wrap(bytes))
        } else {
            decodeSampledBitmap(bytes, mimeType)
        }
    }

    /**
     * Safely checks the ISO-BMFF ftyp box without entering the native AVIF
     * decoder. AVIF files normally advertise "avif" or "avis" as a major or
     * compatible brand.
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
            return (bytes[offset] == 'a'.code.toByte() &&
                bytes[offset + 1] == 'v'.code.toByte() &&
                bytes[offset + 2] == 'i'.code.toByte() &&
                (bytes[offset + 3] == 'f'.code.toByte() ||
                    bytes[offset + 3] == 's'.code.toByte()))
        }

        if (isBrandAt(8)) return true
        var offset = 16 // Skip the ftyp header and minor_version.
        while (offset + 4 <= boxEnd) {
            if (isBrandAt(offset)) return true
            offset += 4
        }
        return false
    }

    private fun decodeSampledBitmap(bytes: ByteArray, mimeType: String?): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val sourceWidth = bounds.outWidth
        val sourceHeight = bounds.outHeight
        if (sourceWidth <= 0 || sourceHeight <= 0) {
            Logger.log("Kotatsu image has invalid dimensions: mime=" + mimeType + ", bytes=" + bytes.size)
            return null
        }

        var sampleSize = 1
        fun exceedsBudget(sample: Int): Boolean {
            val width = sourceWidth.toLong() / sample
            val height = sourceHeight.toLong() / sample
            return width * height > MAX_DECODE_PIXELS ||
                width > MAX_DECODE_DIMENSION || height > MAX_DECODE_DIMENSION
        }
        while (exceedsBudget(sampleSize) && sampleSize < MAX_SAMPLE_SIZE) {
            sampleSize *= 2
        }

        // JPEG manga pages do not need an alpha channel. RGB_565 halves their
        // decoded memory footprint, which is particularly useful on Android 7.
        val preferredConfig = if (bounds.outMimeType == "image/jpeg") {
            Bitmap.Config.RGB_565
        } else {
            Bitmap.Config.ARGB_8888
        }

        while (sampleSize <= MAX_SAMPLE_SIZE) {
            try {
                val options = BitmapFactory.Options().apply {
                    inJustDecodeBounds = false
                    inSampleSize = sampleSize
                    inPreferredConfig = preferredConfig
                    inDither = true
                }
                val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                if (bitmap != null) {
                    Logger.log(
                        "Kotatsu image decoded: source=" + sourceWidth + "x" + sourceHeight +
                            ", bitmap=" + bitmap.width + "x" + bitmap.height +
                            ", sample=" + sampleSize + ", config=" + bitmap.config +
                            ", mime=" + (bounds.outMimeType ?: mimeType)
                    )
                    return bitmap
                }
                Logger.log(
                    "Kotatsu image decoder returned null: source=" + sourceWidth + "x" + sourceHeight +
                        ", sample=" + sampleSize + ", mime=" + (bounds.outMimeType ?: mimeType)
                )
                return null
            } catch (oom: OutOfMemoryError) {
                Logger.log(
                    "Kotatsu image decode ran out of memory: source=" + sourceWidth + "x" + sourceHeight +
                        ", sample=" + sampleSize + "; retrying at a lower resolution"
                )
                sampleSize *= 2
                System.gc()
            }
        }
        return null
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
