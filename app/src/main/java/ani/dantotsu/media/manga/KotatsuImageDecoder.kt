package ani.dantotsu.media.manga

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.aomedia.avif.android.AvifDecoder
import java.nio.ByteBuffer

/**
 * Decodes images returned by manga parsers on old Android releases too.
 *
 * Android's platform AVIF decoder is only available on newer releases. Tsuki uses
 * libavif for this reason; Kujaku's reader needs the same compatibility for devices
 * such as Android 7 where BitmapFactory cannot decode AVIF.
 */
object KotatsuImageDecoder {

    fun decode(bytes: ByteArray, mimeType: String?): Bitmap? {
        val buffer = ByteBuffer.wrap(bytes)
        val isAvif = mimeType?.contains("avif", ignoreCase = true) == true ||
            runCatching { AvifDecoder.isAvifImage(buffer) }.getOrDefault(false)

        return if (isAvif) {
            buffer.rewind()
            decodeAvif(buffer)
        } else {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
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
