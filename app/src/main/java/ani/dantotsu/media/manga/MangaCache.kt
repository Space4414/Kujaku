package ani.dantotsu.media.manga

import android.content.ContentResolver
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.LruCache
import ani.dantotsu.snackString
import ani.dantotsu.util.Logger
import ani.dantotsu.settings.saving.PrefManager
import ani.dantotsu.settings.saving.PrefName
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.FileOutputStream
import java.security.MessageDigest

class ImageData private constructor(
    val page: Page,
    val source: HttpSource?,
    private val kotatsuRequest: KotatsuRequest?,
) {
    private data class KotatsuRequest(
        val client: OkHttpClient,
        val request: Request,
        val requestExecutor: suspend (OkHttpClient, Request) -> Response,
    )

    constructor(page: Page, source: HttpSource) : this(page, source, null)

    data class CachedPageFile(val file: File, val mimeType: String?)

    /**
     * Download a Kotatsu page into the app cache without decoding it into a full Bitmap.
     * SubsamplingScaleImageView can then region-decode tall pages directly from disk.
     */
    suspend fun fetchToCacheFile(context: android.content.Context): CachedPageFile? =
        withContext(Dispatchers.IO) {
            val requestData = kotatsuRequest ?: return@withContext null
            val key = MessageDigest.getInstance("SHA-256")
                .digest(requestData.request.url.toString().toByteArray())
                .joinToString("") { "%02x".format(it) }
            val directory = File(context.cacheDir, "kotatsu-reader-pages").apply { mkdirs() }
            val existing = directory.listFiles()?.firstOrNull {
                it.name.startsWith(key + ".") && it.isFile && it.length() > 0L
            }
            if (existing != null) return@withContext CachedPageFile(existing, mimeFromExtension(existing.extension))

            try {
                requestData.requestExecutor(requestData.client, requestData.request).use { response ->
                    if (!response.isSuccessful) {
                        Logger.log("Kotatsu page file request failed: HTTP ${response.code} ${requestData.request.url}")
                        return@withContext null
                    }
                    val body = response.body ?: return@withContext null
                    val mimeType = body.contentType()?.toString()
                    val extension = when {
                        mimeType?.contains("avif", true) == true -> "avif"
                        mimeType?.contains("png", true) == true -> "png"
                        mimeType?.contains("webp", true) == true -> "webp"
                        mimeType?.contains("gif", true) == true -> "gif"
                        else -> "jpg"
                    }
                    val target = File(directory, "$key.$extension")
                    val temporary = File(directory, "$key.tmp")
                    body.byteStream().use { input ->
                        FileOutputStream(temporary).use { output -> input.copyTo(output) }
                    }
                    if (target.exists()) target.delete()
                    if (!temporary.renameTo(target)) {
                        temporary.copyTo(target, overwrite = true)
                        temporary.delete()
                    }
                    if (target.length() <= 0L) {
                        target.delete()
                        return@withContext null
                    }
                    Logger.log("Kotatsu page cached as file: ${target.name}, bytes=${target.length()}, mime=$mimeType")
                    CachedPageFile(target, mimeType)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.log("Kotatsu page file download failed: ${error.message}")
                null
            }
        }

    private fun mimeFromExtension(extension: String): String? = when (extension.lowercase()) {
        "avif" -> "image/avif"
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "jpg", "jpeg" -> "image/jpeg"
        else -> null
    }

    suspend fun fetchAndProcessImage(
        page: Page = this.page,
        httpSource: HttpSource? = source,
    ): Bitmap? = withContext(Dispatchers.IO) {
        try {
            val response = kotatsuRequest?.let { request ->
                request.requestExecutor(request.client, request.request)
            } ?: run {
                val source = httpSource ?: return@withContext null
                source.getImage(page)
            }
            response.use { result ->
                if (!result.isSuccessful) {
                    val referer = result.request.header("Referer")
                    val contentType = result.header("Content-Type")
                    Logger.log(
                        "Image request failed: HTTP ${result.code} ${result.message} ${result.request.url} " +
                            "(referer=$referer, content-type=$contentType)"
                    )
                    return@withContext null
                }
                val body = result.body ?: run {
                    Logger.log("Image request returned an empty body: ${result.code} ${result.request.url}")
                    return@withContext null
                }
                val contentType = body.contentType()?.toString() ?: "unknown"
                val contentLength = body.contentLength()
                val bitmap = KotatsuImageDecoder.decode(
                    body.bytes(),
                    contentType,
                    downscale = PrefManager.getVal(PrefName.DownscaleReaderImages)
                )
                if (bitmap == null) {
                    Logger.log(
                        "Image decode failed: HTTP ${result.code} ${result.request.url} " +
                            "(content-type=$contentType, content-length=$contentLength)"
                    )
                } else {
                    Logger.log(
                        "Manga image loaded: ${result.request.url}, ${bitmap.width}x${bitmap.height}, " +
                            "content-type=$contentType"
                    )
                }
                bitmap
            }
        } catch (cancelled: CancellationException) {
            // A cancelled reader/download request is not an image failure. Preserve
            // structured cancellation so a newer chapter load is not affected.
            throw cancelled
        } catch (e: Exception) {
            Logger.log("An error occurred: " + e.message)
            snackString("An error occurred: " + e.message)
            null
        }
    }

    companion object {
        fun forKotatsu(
            page: Page,
            imageUrl: String,
            headers: Headers,
            client: OkHttpClient,
            requestExecutor: suspend (OkHttpClient, Request) -> Response,
        ): ImageData {
            val request = Request.Builder().url(imageUrl).headers(headers).build()
            return ImageData(page, null, KotatsuRequest(client, request, requestExecutor))
        }
    }
}
fun saveImage(
    bitmap: Bitmap,
    contentResolver: ContentResolver,
    filename: String,
    format: Bitmap.CompressFormat,
    quality: Int
) {
    try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val contentValues = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
                put(MediaStore.MediaColumns.MIME_TYPE, "image/${format.name.lowercase()}")
                put(
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    "${Environment.DIRECTORY_DOWNLOADS}/Dantotsu/Manga"
                )
            }

            val uri: Uri? =
                contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, contentValues)

            uri?.let {
                contentResolver.openOutputStream(it)?.use { os ->
                    bitmap.compress(format, quality, os)
                }
            }
        } else {
            val directory =
                File("${Environment.getExternalStorageDirectory()}${File.separator}Dantotsu${File.separator}Manga")
            if (!directory.exists()) {
                directory.mkdirs()
            }

            val file = File(directory, filename)
            FileOutputStream(file).use { outputStream ->
                bitmap.compress(format, quality, outputStream)
            }
        }
    } catch (e: Exception) {
        // Handle exception here
        println("Exception while saving image: ${e.message}")
    }
}

class MangaCache {
    private val maxMemory = (Runtime.getRuntime().maxMemory() / 1024 / 2).toInt()
    private val cache = LruCache<String, ImageData>(maxMemory)

    @Synchronized
    fun put(key: String, imageDate: ImageData) {
        cache.put(key, imageDate)
    }

    @Synchronized
    fun get(key: String): ImageData? = cache.get(key)

    @Synchronized
    fun remove(key: String) {
        cache.remove(key)
    }

    @Synchronized
    fun clear() {
        cache.evictAll()
    }

    fun size(): Int = cache.size()


}
