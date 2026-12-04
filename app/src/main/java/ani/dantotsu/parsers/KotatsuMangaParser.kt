@file:OptIn(org.koitharu.kotatsu.parsers.DirectParsersAccess::class)

package ani.dantotsu.parsers

import ani.dantotsu.App
import android.os.SystemClock
import ani.dantotsu.FileUrl
import ani.dantotsu.media.manga.ImageData
import ani.dantotsu.media.manga.MangaCache
import ani.dantotsu.util.Logger
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.koitharu.kotatsu.parsers.model.ContentRating as KotatsuContentRating
import org.koitharu.kotatsu.parsers.model.ContentType as KotatsuContentType
import org.koitharu.kotatsu.parsers.model.Manga as KotatsuManga
import org.koitharu.kotatsu.parsers.model.MangaChapter as KotatsuChapter
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.parsers.model.MangaListFilterCapabilities
import org.koitharu.kotatsu.parsers.model.MangaListFilterOptions
import org.koitharu.kotatsu.parsers.model.SortOrder
import org.koitharu.kotatsu.parsers.model.MangaParserSource
import org.koitharu.kotatsu.parsers.InternalParsersApi
import org.koitharu.kotatsu.parsers.model.MangaState as KotatsuState
import org.koitharu.kotatsu.parsers.model.MangaTag as KotatsuTag
import java.util.Locale
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Source-provided metadata used by Kujaku's native manga information screen. */
data class KotatsuMangaMetadata(
    val rating: Float?,
    val genres: List<String>,
    val authors: List<String>,
    val alternativeTitles: List<String>,
    val description: String?,
    val status: String?,
    val chapterCount: Int?,
)

/** Adapts one Kotatsu parser to Kujaku's existing manga-source contract. */
class KotatsuMangaParser(
    private val kotatsuSource: MangaParserSource,
    private val allowBrowserVerification: Boolean = true,
) : MangaParser() {
    private val loaderContext: KotatsuMangaLoaderContext by lazy {
        val context = App.instance?.applicationContext
            ?: throw IllegalStateException("Application context is not available")
        KotatsuMangaLoaderContext(context, allowBrowserVerification)
    }

    private val kotatsuParser by lazy {
        loaderContext.newParserInstance(kotatsuSource).also { parser ->
            // Sources that declare ConfigKey.InterceptCloudflare need the verification WebView's
            // main request replayed without WebView-identifying headers (as Tsuki does).
            loaderContext.interceptCloudflareHeaders = runCatching {
                val keys = ArrayList<org.koitharu.kotatsu.parsers.config.ConfigKey<*>>()
                parser.onCreateConfig(keys)
                keys.filterIsInstance<org.koitharu.kotatsu.parsers.config.ConfigKey.InterceptCloudflare>()
                    .firstOrNull()?.defaultValue == true
            }.getOrDefault(false)
        }
    }
    private val downloadClient: OkHttpClient by lazy {
        loaderContext.httpClient.newBuilder().addInterceptor(kotatsuParser).build()
    }

    /** Human-readable source label used by Kujaku source selectors. */
    val displayName: String = kotatsuSource.title
    override val name: String = "Kotatsu: " + kotatsuSource.title + " (" + kotatsuSource.locale.ifBlank { "multi" } + ")"
    override val saveName: String = "Kotatsu_" + kotatsuSource.name
    override val hostUrl: String get() = kotatsuParser.domain
    override val isNSFW: Boolean = kotatsuSource.contentType == KotatsuContentType.HENTAI
    override val language: String = kotatsuSource.locale
        .takeIf { it.isNotBlank() }
        ?.let { Locale.forLanguageTag(it).displayLanguage }
        ?: "Multiple"

    /** Sort orders supported by this individual source. */
    val availableSortOrders: Set<SortOrder> get() = kotatsuParser.availableSortOrders

    /** Filter capabilities declared by this source. */
    val filterCapabilities: MangaListFilterCapabilities get() = kotatsuParser.filterCapabilities

    /** Load the source's own favicon rather than relying on a third-party favicon proxy. */
    @OptIn(InternalParsersApi::class)
    suspend fun getFaviconUrl(): String? = withContext(Dispatchers.IO) {
        retryVerification {
            val favicons = kotatsuParser.getFavicons()
            val baseUrl = kotatsuParser.domain.let {
                if (it.startsWith("http://", true) || it.startsWith("https://", true)) it else "https://$it"
            }
            val bitmapTypes = setOf("png", "jpg", "jpeg", "webp", "gif")
            favicons.find(96, bitmapTypes)?.url
                ?: favicons.find(48, bitmapTypes)?.url
                ?: favicons.find(32, bitmapTypes)?.url
                ?: runCatching { baseUrl.toHttpUrl().resolve("/favicon.ico")?.toString() }.getOrNull()
        }
    }

    /** Fetch full source metadata for the native Info tab. */
    suspend fun getMetadata(
        link: String,
        extra: Map<String, String>?,
        manga: SManga?,
    ): KotatsuMangaMetadata = withContext(Dispatchers.IO) {
        retryVerification {
            val sourceManga = manga ?: SManga.create().apply {
                title = link.substringAfterLast('/').ifBlank { name }
                url = link
            }
            val details = kotatsuParser.getDetails(toKotatsuManga(link, extra, sourceManga))
            updateSManga(sourceManga, details)
            KotatsuMangaMetadata(
                rating = details.rating.takeIf { details.hasRating }
                    ?: extra?.get(EXTRA_RATING)?.toFloatOrNull()?.takeIf { it > 0f && it <= 1f },
                genres = details.tags.map { it.title }.distinct(),
                authors = details.authors.toList(),
                alternativeTitles = details.altTitles.toList(),
                description = details.description,
                status = details.state.toDisplayStatus(),
                chapterCount = details.chapters?.size,
            )
        }
    }

    /** Fetch the filters that this source actually supports. */
    suspend fun getFilterOptions(): MangaListFilterOptions = withContext(Dispatchers.IO) {
        retryVerification { kotatsuParser.getFilterOptions() }
    }

    /** Browse a source page using its native sorting and filter implementation. */
    suspend fun getList(
        offset: Int,
        order: SortOrder,
        filter: MangaListFilter = MangaListFilter.EMPTY,
    ): List<ShowResponse> = try {
        withContext(Dispatchers.IO) {
            retryVerification {
                kotatsuParser.getList(offset, order, filter).map(::toShowResponse)
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (verificationCancelled: KotatsuVerificationCancelled) {
        throw verificationCancelled
    } catch (error: Exception) {
        Logger.log(error)
        emptyList()
    }

    override suspend fun search(query: String): List<ShowResponse> {
        val order = availableSortOrders.first()
        return getList(0, order, MangaListFilter(query = query))
    }

    override suspend fun loadChapters(
        mangaLink: String,
        extra: Map<String, String>?,
        sManga: SManga,
    ): List<MangaChapter> {
        val startedAt = SystemClock.elapsedRealtime()
        return try {
            withContext(Dispatchers.IO) {
                retryVerification {
                    val details = kotatsuParser.getDetails(toKotatsuManga(mangaLink, extra, sManga))
                    updateSManga(sManga, details)
                    details.chapters.orEmpty().map(::toKujakuChapter).also { chapters ->
                        Logger.log(
                            "Kotatsu chapter load: ${kotatsuSource.name}, ${chapters.size} chapters, " +
                                "${SystemClock.elapsedRealtime() - startedAt}ms"
                        )
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.log(
                "Kotatsu chapter load failed: ${kotatsuSource.name} after " +
                    "${SystemClock.elapsedRealtime() - startedAt}ms"
            )
            Logger.log(error)
            emptyList()
        }
    }

    override suspend fun loadImages(chapterLink: String, sChapter: SChapter): List<MangaImage> {
        val startedAt = SystemClock.elapsedRealtime()
        return try {
            withContext(Dispatchers.IO) {
                retryVerification {
                    val headers = getImageRequestHeaders(sChapter.url)
                    val pages = kotatsuParser.getPages(sChapter.toKotatsuChapter())
                    if (pages.isEmpty()) {
                        Logger.log(
                            "Kotatsu returned no reader pages: source=${kotatsuSource.name}, " +
                                "chapter=${sChapter.url}"
                        )
                    }
                    pages.mapIndexed { index, page ->
                        val imageUrl = kotatsuParser.getPageUrl(page)
                        val readerPage = Page(index, page.url, imageUrl)

                        // BaseImageAdapter resolves reader pages through MangaCache. Register the
                        // Kotatsu request here so Glide can load it with the parser's headers/interceptor.
                        Injekt.get<MangaCache>().put(
                            imageUrl,
                            ImageData.forKotatsu(
                                page = readerPage,
                                imageUrl = imageUrl,
                                headers = headers,
                                client = downloadClient,
                                requestExecutor = { client, request ->
                                    retryVerification { client.newCall(request).execute() }
                                },
                            ),
                        )

                        MangaImage(
                            url = FileUrl(imageUrl, headers.toKujakuHeaders()),
                            page = readerPage,
                        )
                    }.also { images ->
                        Logger.log(
                            "Kotatsu reader pages loaded: source=${kotatsuSource.name}, " +
                                "chapter=${sChapter.url}, pages=${images.size}, " +
                                "elapsed=${SystemClock.elapsedRealtime() - startedAt}ms"
                        )
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Logger.log(
                "Kotatsu reader page load failed: source=${kotatsuSource.name}, " +
                    "chapter=${sChapter.url}, elapsed=${SystemClock.elapsedRealtime() - startedAt}ms"
            )
            Logger.log(error)
            emptyList()
        }
    }

    override suspend fun imageList(sChapter: SChapter): List<ImageData> = try {
        withContext(Dispatchers.IO) { retryVerification {
            val headers = getImageRequestHeaders(sChapter.url)
            kotatsuParser.getPages(sChapter.toKotatsuChapter()).mapIndexed { index, page ->
                val imageUrl = kotatsuParser.getPageUrl(page)
                ImageData.forKotatsu(
                    page = Page(index, page.url, imageUrl),
                    imageUrl = imageUrl,
                    headers = headers,
                    client = downloadClient,
                    requestExecutor = { client, request ->
                        retryVerification { client.newCall(request).execute() }
                    },
                )
            }
        }
    } } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Logger.log(error)
        emptyList()
    }

    /**
     * Build source-aware headers for parser image requests.
     *
     * Parsers may provide their own Referer or User-Agent. Keep those values intact;
     * only fill the gaps with the source root and Kujaku's configured default UA.
     */
    private fun getImageRequestHeaders(chapterUrl: String? = null): Headers {
        val parserHeaders = kotatsuParser.getRequestHeaders()
        val builder = parserHeaders.newBuilder()

        if (parserHeaders["User-Agent"].isNullOrBlank()) {
            builder.set("User-Agent", loaderContext.getDefaultUserAgent())
        }

        if (parserHeaders["Referer"].isNullOrBlank()) {
            // Image CDNs commonly validate the page embedding the image, not just the
            // source homepage. Preserve parser-provided Referer; otherwise use the chapter
            // URL for reader pages and the source root for covers.
            val referer = runCatching {
                if (!chapterUrl.isNullOrBlank()) {
                    absoluteUrl(chapterUrl).toHttpUrl().toString()
                } else {
                    val domain = kotatsuParser.domain
                    val sourceUrl = if (
                        domain.startsWith("http://", ignoreCase = true) ||
                        domain.startsWith("https://", ignoreCase = true)
                    ) domain else "https://$domain"
                    sourceUrl.toHttpUrl().newBuilder()
                        .encodedPath("/")
                        .query(null)
                        .fragment(null)
                        .build()
                        .toString()
                }
            }.getOrNull()

            if (!referer.isNullOrBlank()) builder.set("Referer", referer)
        }

        return builder.build()
    }

    private suspend fun <T> retryVerification(block: suspend () -> T): T {
        return try {
            block()
        } catch (error: Exception) {
            // OkHttp's UncaughtExceptionInterceptor wraps the parser's sentinel in an
            // IOException. Unwrap the cause chain or the reader sees verification as a
            // fatal page-load error and returns to the chapter list instead of retrying.
            if (error.hasKotatsuVerificationComplete()) {
                Logger.log("Kotatsu request retrying after completed browser verification")
                block()
            } else {
                throw error
            }
        }
    }

    private fun Throwable.hasKotatsuVerificationComplete(): Boolean {
        val visited = java.util.Collections.newSetFromMap(
            java.util.IdentityHashMap<Throwable, Boolean>()
        )
        var current: Throwable? = this
        while (current != null && visited.add(current)) {
            if (current is KotatsuVerificationComplete) return true
            current = current.cause
        }
        return false
    }

    private fun toShowResponse(manga: KotatsuManga): ShowResponse {
        val sManga = SManga.create().apply {
            title = manga.title
            url = manga.url
            author = manga.authors.firstOrNull()
            artist = manga.authors.drop(1).takeIf { it.isNotEmpty() }?.joinToString(", ")
            description = manga.description
            genre = manga.tags.joinToString(", ") { it.title }
            status = manga.state.toSMangaStatus()
            thumbnail_url = manga.coverUrl ?: manga.largeCoverUrl
            initialized = true
        }
        // Covers use the same source-aware defaults as reader pages. The chapter
        // URL override is intentionally omitted here, so Manhwa18 covers use the
        // source root rather than an unrelated chapter Referer.
        val headers = getImageRequestHeaders().toKujakuHeaders()
        val extra = mutableMapOf(
            EXTRA_ID to manga.id.toString(),
            EXTRA_PUBLIC_URL to manga.publicUrl,
            EXTRA_ALT_TITLES to manga.altTitles.joinToString("\n"),
            EXTRA_RATING to manga.rating.toString(),
        )
        return ShowResponse(
            name = manga.title,
            link = manga.url,
            coverUrl = FileUrl(manga.coverUrl ?: manga.largeCoverUrl ?: defaultImage, headers),
            otherNames = manga.altTitles.toList(),
            total = manga.chapters?.size,
            extra = extra,
            sManga = sManga,
        )
    }

    private fun toKotatsuManga(link: String, extra: Map<String, String>?, manga: SManga): KotatsuManga {
        val url = manga.url.ifBlank { link }
        val publicUrl = extra?.get(EXTRA_PUBLIC_URL)?.takeIf { it.isNotBlank() } ?: absoluteUrl(url)
        val authors = listOfNotNull(manga.author, manga.artist)
            .flatMap { it.split(",") }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
        val tags = manga.getGenres().orEmpty().map {
            KotatsuTag(title = it, key = it, source = kotatsuParser.source)
        }.toSet()
        return KotatsuManga(
            id = extra?.get(EXTRA_ID)?.toLongOrNull() ?: url.hashCode().toLong(),
            title = manga.title,
            altTitles = extra?.get(EXTRA_ALT_TITLES)
                ?.split("\n")
                ?.filter { it.isNotBlank() }
                ?.toSet()
                .orEmpty(),
            url = url,
            publicUrl = publicUrl,
            rating = extra?.get(EXTRA_RATING)?.toFloatOrNull() ?: 0f,
            contentRating = if (isNSFW) KotatsuContentRating.ADULT else null,
            coverUrl = manga.thumbnail_url,
            tags = tags,
            state = manga.status.toKotatsuState(),
            authors = authors,
            description = manga.description,
            source = kotatsuParser.source,
        )
    }

    private fun updateSManga(target: SManga, details: KotatsuManga) {
        target.title = details.title
        target.url = details.url
        target.author = details.authors.firstOrNull()
        target.artist = details.authors.drop(1).takeIf { it.isNotEmpty() }?.joinToString(", ")
        target.description = details.description
        target.genre = details.tags.joinToString(", ") { it.title }
        target.status = details.state.toSMangaStatus()
        target.thumbnail_url = details.coverUrl ?: details.largeCoverUrl ?: target.thumbnail_url
        target.initialized = true
    }

    private fun toKujakuChapter(chapter: KotatsuChapter): MangaChapter {
        val scanlatorParts = listOfNotNull(
            chapter.scanlator?.takeIf { it.isNotBlank() },
            chapter.branch?.takeIf { it.isNotBlank() },
        ).distinct()
        val scanlator = scanlatorParts.joinToString(" / ").takeIf { it.isNotEmpty() }
        val chapterTitle = chapter.title?.takeIf { it.isNotBlank() }
            ?: chapter.numberString()
            ?: "Chapter"
        val sChapter = SChapter.create().apply {
            url = chapter.url
            name = chapterTitle
            chapter_number = chapter.number
            date_upload = chapter.uploadDate
            this.scanlator = scanlator
        }
        return MangaChapter(
            number = chapter.numberString() ?: chapter.title?.takeIf { it.isNotBlank() } ?: "0",
            link = chapter.url,
            title = chapter.title,
            description = null,
            scanlator = scanlator ?: "Unknown",
            sChapter = sChapter,
            date = chapter.uploadDate,
        )
    }

    private fun SChapter.toKotatsuChapter(): KotatsuChapter = KotatsuChapter(
        id = url.hashCode().toLong(),
        title = name,
        number = chapter_number,
        volume = 0,
        url = url,
        scanlator = scanlator,
        uploadDate = date_upload,
        branch = null,
        source = kotatsuParser.source,
    )

    private fun absoluteUrl(url: String): String {
        if (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)) {
            return url
        }
        val base = kotatsuParser.domain.let {
            if (it.startsWith("http://", true) || it.startsWith("https://", true)) it else "https://" + it
        }
        return runCatching { base.toHttpUrl().resolve(url)?.toString() }.getOrNull() ?: url
    }

    private fun Headers.toKujakuHeaders(): Map<String, String> =
        names().associateWith { header -> values(header).joinToString(", ") }

    private fun KotatsuState?.toDisplayStatus(): String? = when (this) {
        KotatsuState.ONGOING -> "Ongoing"
        KotatsuState.FINISHED -> "Completed"
        KotatsuState.ABANDONED -> "Cancelled"
        KotatsuState.PAUSED -> "On hiatus"
        KotatsuState.UPCOMING -> "Upcoming"
        KotatsuState.RESTRICTED -> "Restricted"
        null -> null
    }

    private fun Int.toKotatsuState(): KotatsuState? = when (this) {
        SManga.ONGOING -> KotatsuState.ONGOING
        SManga.COMPLETED, SManga.PUBLISHING_FINISHED -> KotatsuState.FINISHED
        SManga.CANCELLED -> KotatsuState.ABANDONED
        SManga.ON_HIATUS -> KotatsuState.PAUSED
        SManga.LICENSED -> KotatsuState.RESTRICTED
        else -> null
    }

    private fun KotatsuState?.toSMangaStatus(): Int = when (this) {
        KotatsuState.ONGOING -> SManga.ONGOING
        KotatsuState.FINISHED -> SManga.COMPLETED
        KotatsuState.ABANDONED -> SManga.CANCELLED
        KotatsuState.PAUSED -> SManga.ON_HIATUS
        KotatsuState.UPCOMING -> SManga.UNKNOWN
        KotatsuState.RESTRICTED -> SManga.LICENSED
        null -> SManga.UNKNOWN
    }

    private companion object {
        const val EXTRA_ID = "kotatsu.id"
        const val EXTRA_PUBLIC_URL = "kotatsu.public_url"
        const val EXTRA_ALT_TITLES = "kotatsu.alt_titles"
        const val EXTRA_RATING = "kotatsu.rating"
    }
}