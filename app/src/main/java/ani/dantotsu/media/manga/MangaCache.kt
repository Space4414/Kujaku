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
import java.io.FileInputStream
import java.security.MessageDigest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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
     * Store the original compressed page in the same kind of bounded disk cache used by
     * Tsuki's PageLoader/LocalStorageCache. The request itself remains Kujaku's Kotatsu
     * request, so source headers, cookies, and the configured OkHttp executor are retained.
     */
    suspend fun fetchToCacheFile(context: android.content.Context): CachedPageFile? {
        val requestData = kotatsuRequest ?: return null
        return KotatsuPageDiskCache.getOrFetch(
            context = context,
            client = requestData.client,
            request = requestData.request,
            requestExecutor = requestData.requestExecutor
        )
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
/**
 * Bounded, persistent page cache adapted from Tsuki's LocalStorageCache.
 *
 * Pages are stored as their original compressed bytes. A small access-time based eviction
 * pass keeps the cache around 200 MiB instead of allowing a chapter history to grow without
 * limit. Writes go to a temporary file and are renamed only after the response is complete.
 */
object KotatsuPageDiskCache {
    private const val MIN_CACHE_LIMIT_MB = 50
    private const val MAX_CACHE_LIMIT_MB = 2048
    private const val CACHE_DIRECTORY = "kotatsu-reader-pages"

    fun getCacheSizeBytes(context: android.content.Context): Long {
        val directory = File(context.cacheDir, CACHE_DIRECTORY)
        return directory.listFiles()?.filter { it.isFile && !it.name.endsWith(".tmp") }
            ?.sumOf { it.length() } ?: 0L
    }

    suspend fun enforceLimit(context: android.content.Context) = withContext(Dispatchers.IO) {
        val directory = File(context.cacheDir, CACHE_DIRECTORY)
        if (!directory.exists()) return@withContext
        val newest = directory.listFiles()?.filter { it.isFile && !it.name.endsWith(".tmp") }
            ?.maxByOrNull { it.lastModified() } ?: return@withContext
        evictOldEntries(directory, newest)
    }

    suspend fun clear(context: android.content.Context) = withContext(Dispatchers.IO) {
        val directory = File(context.cacheDir, CACHE_DIRECTORY)
        directory.listFiles()?.forEach { it.deleteRecursively() }
        directory.delete()
    }

    private val lockGuard = Any()
    private val keyLocks = mutableMapOf<String, Mutex>()

    suspend fun getOrFetch(
        context: android.content.Context,
        client: OkHttpClient,
        request: Request,
        requestExecutor: suspend (OkHttpClient, Request) -> Response
    ): ImageData.CachedPageFile? = withContext(Dispatchers.IO) {
        val key = createKey(request)
        val directory = File(context.cacheDir, CACHE_DIRECTORY)
        if (!directory.exists() && !directory.mkdirs()) {
            Logger.log("Kotatsu page cache: unable to create ${directory.absolutePath}")
            return@withContext null
        }

        val mutex = synchronized(lockGuard) {
            keyLocks.getOrPut(key) { Mutex() }
        }

        mutex.withLock {
            findCachedFile(directory, key)?.let { cached ->
                cached.setLastModified(System.currentTimeMillis())
                evictOldEntries(directory, cached)
                Logger.log("Kotatsu page cache hit: ${cached.name}, bytes=${cached.length()}")
                return@withLock ImageData.CachedPageFile(cached, mimeFromExtension(cached.extension))
            }

            var temporary: File? = null
            try {
                requestExecutor(client, request).use { response ->
                    if (!response.isSuccessful) {
                        Logger.log(
                            "Kotatsu page cache request failed: HTTP ${response.code} " +
                                "${request.url} (content-type=${response.header("Content-Type")})"
                        )
                        return@withLock null
                    }

                    val body = response.body ?: run {
                        Logger.log("Kotatsu page cache received an empty body: ${request.url}")
                        return@withLock null
                    }
                    val mimeType = body.contentType()?.toString()
                    temporary = File(directory, "$key.tmp")
                    temporary!!.delete()
                    body.byteStream().use { input ->
                        FileOutputStream(temporary!!).use { output ->
                            input.copyTo(output)
                            output.fd.sync()
                        }
                    }

                    if (temporary!!.length() <= 0L) {
                        Logger.log("Kotatsu page cache received zero bytes: ${request.url}")
                        temporary!!.delete()
                        return@withLock null
                    }

                    val extension = detectExtension(temporary!!, mimeType, request.url.encodedPath)
                    val target = File(directory, "$key.$extension")
                    if (target.exists()) target.delete()
                    if (!temporary!!.renameTo(target)) {
                        temporary!!.copyTo(target, overwrite = true)
                        temporary!!.delete()
                    }
                    temporary = null
                    target.setLastModified(System.currentTimeMillis())

                    evictOldEntries(directory, target)
                    Logger.log(
                        "Kotatsu page cached: ${target.name}, bytes=${target.length()}, " +
                            "mime=$mimeType, url=${request.url}"
                    )
                    ImageData.CachedPageFile(target, mimeType ?: mimeFromExtension(extension))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Logger.log("Kotatsu page cache download failed: ${error.message}")
                null
            } finally {
                temporary?.delete()
            }
        }
    }

    private fun createKey(request: Request): String {
        // Include request headers in the key. Some sources serve different content depending
        // on Referer, Cookie, or User-Agent, even when the image URL is identical.
        val material = buildString {
            append(request.method)
            append('\n')
            append(request.url.toString())
            for (index in 0 until request.headers.size) {
                append('\n')
                append(request.headers.name(index).lowercase())
                append(':')
                append(request.headers.value(index))
            }
        }
        return MessageDigest.getInstance("SHA-256")
            .digest(material.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    private fun findCachedFile(directory: File, key: String): File? =
        directory.listFiles()?.firstOrNull {
            it.isFile && it.name.startsWith("$key.") &&
                !it.name.endsWith(".tmp") && it.length() > 0L
        }

    private fun detectExtension(file: File, mimeType: String?, urlPath: String): String {
        val mime = mimeType?.substringBefore(';')?.trim()?.lowercase()
        when (mime) {
            "image/avif", "image/avis" -> return "avif"
            "image/png" -> return "png"
            "image/webp" -> return "webp"
            "image/gif" -> return "gif"
            "image/jpeg", "image/jpg", "image/pjpeg" -> return "jpg"
        }

        val header = ByteArray(32)
        val count = FileInputStream(file).use { it.read(header) }
        if (count >= 12) {
            if (header[0] == 0x89.toByte() && header[1] == 0x50.toByte() &&
                header[2] == 0x4e.toByte() && header[3] == 0x47.toByte()
            ) return "png"

            if (header[0] == 'R'.code.toByte() && header[1] == 'I'.code.toByte() &&
                header[2] == 'F'.code.toByte() && header[3] == 'F'.code.toByte() &&
                header[8] == 'W'.code.toByte() && header[9] == 'E'.code.toByte() &&
                header[10] == 'B'.code.toByte() && header[11] == 'P'.code.toByte()
            ) return "webp"

            if (header[0] == 'G'.code.toByte() && header[1] == 'I'.code.toByte() &&
                header[2] == 'F'.code.toByte() && header[3] == '8'.code.toByte()
            ) return "gif"

            if (header[0] == 0xff.toByte() && header[1] == 0xd8.toByte() &&
                header[2] == 0xff.toByte()
            ) return "jpg"

            if (header[4] == 'f'.code.toByte() && header[5] == 't'.code.toByte() &&
                header[6] == 'y'.code.toByte() && header[7] == 'p'.code.toByte()
            ) {
                val brands = String(header, 8, (count - 8).coerceAtLeast(0), Charsets.US_ASCII)
                if (brands.contains("avif") || brands.contains("avis")) return "avif"
            }
        }

        val fromUrl = urlPath.substringAfterLast('.', "").lowercase()
        return when (fromUrl) {
            "jpg", "jpeg", "png", "webp", "gif", "avif" -> fromUrl
            else -> "img"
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

    private fun evictOldEntries(directory: File, newest: File) {
        if (PrefManager.getVal<Boolean>(PrefName.ReaderPageCacheUnlimited)) return
        val limitMb = PrefManager.getVal<Int>(PrefName.ReaderPageCacheLimitMB)
            .coerceIn(MIN_CACHE_LIMIT_MB, MAX_CACHE_LIMIT_MB)
        val maxCacheBytes = limitMb.toLong() * 1024L * 1024L
        val files = directory.listFiles()
            ?.filter { it.isFile && !it.name.endsWith(".tmp") }
            ?.sortedBy { it.lastModified() }
            ?: return

        var totalBytes = files.sumOf { it.length() }
        for (file in files) {
            if (totalBytes <= maxCacheBytes) break
            if (file == newest) continue
            val length = file.length()
            if (file.delete()) totalBytes -= length
        }
        // Keep a single page even when it is larger than the configured cache budget.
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
