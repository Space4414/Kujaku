package ani.dantotsu.parsers

import android.content.Context
import ani.dantotsu.FileUrl
import ani.dantotsu.currContext
import ani.dantotsu.media.MediaNameAdapter
import ani.dantotsu.media.manga.ImageData
import ani.dantotsu.media.manga.MangaCache
import ani.dantotsu.snackString
import ani.dantotsu.util.Logger
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Track
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.extension.anime.model.AnimeExtension
import eu.kanade.tachiyomi.extension.manga.model.MangaExtension
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.interceptor.CloudflareBypassException
import eu.kanade.tachiyomi.source.anime.getPreferenceKey
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.lang.awaitSingle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import okhttp3.Request
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.UnsupportedEncodingException
import java.net.MalformedURLException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.net.URL
import java.net.URLDecoder

private suspend fun invokeExtensionSuspend(source: Any, name: String, argument: Any): Any? =
        kotlin.coroutines.suspendCoroutine { continuation ->
            val method = source.javaClass.methods.firstOrNull {
                it.name == name && it.parameterTypes.size == 2 &&
                    it.parameterTypes[0].isAssignableFrom(argument.javaClass)
            } ?: throw NoSuchMethodException(name)
            try {
                val result = method.invoke(source, argument, continuation)
                if (result !== kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED) {
                    continuation.resumeWith(Result.success(result))
                }
            } catch (e: java.lang.reflect.InvocationTargetException) {
                continuation.resumeWith(Result.failure(e.targetException))
            }
        }

class DynamicAnimeParser(extension: AnimeExtension.Installed) : AnimeParser() {
    val extension: AnimeExtension.Installed
    var sourceLanguage = 0

    init {
        this.extension = extension
    }

    override val name = extension.name
    override val saveName = extension.name
    override val hostUrl =
        (extension.sources.first() as? AnimeHttpSource)?.baseUrl ?: extension.sources.first().name
    override val isNSFW = extension.isNsfw
    override val icon = extension.icon

    override var selectDub: Boolean
        get() = getDub()
        set(value) {
            setDub(value)
        }

    private fun getDub(): Boolean {
        if (sourceLanguage >= extension.sources.size) {
            sourceLanguage = extension.sources.size - 1
        }
        val configurableSource = extension.sources[sourceLanguage] as? ConfigurableAnimeSource
            ?: return false
        currContext()?.let { context ->
            val sharedPreferences =
                context.getSharedPreferences(
                    configurableSource.getPreferenceKey(),
                    Context.MODE_PRIVATE
                )
            sharedPreferences.all.filterValues { MediaNameAdapter.getSubDub(it.toString()) != MediaNameAdapter.SubDubType.NULL }
                .forEach { value ->
                    return when (MediaNameAdapter.getSubDub(value.value.toString())) {
                        MediaNameAdapter.SubDubType.SUB -> false
                        MediaNameAdapter.SubDubType.DUB -> true
                        MediaNameAdapter.SubDubType.NULL -> false
                    }
                }
        }
        return false
    }

    private fun setDub(setDub: Boolean) {
        if (sourceLanguage >= extension.sources.size) {
            sourceLanguage = extension.sources.size - 1
        }
        val configurableSource = extension.sources[sourceLanguage] as? ConfigurableAnimeSource
            ?: return
        val type = when (setDub) {
            true -> MediaNameAdapter.SubDubType.DUB
            false -> MediaNameAdapter.SubDubType.SUB
        }
        currContext()?.let { context ->
            val sharedPreferences =
                context.getSharedPreferences(
                    configurableSource.getPreferenceKey(),
                    Context.MODE_PRIVATE
                )
            sharedPreferences.all.filterValues { MediaNameAdapter.getSubDub(it.toString()) != MediaNameAdapter.SubDubType.NULL }
                .forEach { value ->
                    val setValue = MediaNameAdapter.setSubDub(value.value.toString(), type)
                    if (setValue != null) {
                        sharedPreferences.edit().putString(value.key, setValue).apply()
                    }
                }
        }
    }

    override fun isDubAvailableSeparately(sourceLang: Int?): Boolean {
        val configurableSource = extension.sources[sourceLanguage] as? ConfigurableAnimeSource
            ?: return false
        currContext()?.let { context ->
            Logger.log("isDubAvailableSeparately: ${configurableSource.getPreferenceKey()}")
            val sharedPreferences =
                context.getSharedPreferences(
                    configurableSource.getPreferenceKey(),
                    Context.MODE_PRIVATE
                )
            sharedPreferences.all.filterValues {
                MediaNameAdapter.setSubDub(
                    it.toString(),
                    MediaNameAdapter.SubDubType.NULL
                ) != null
            }
                .forEach { _ -> return true }
        }
        return false
    }

    override suspend fun loadEpisodes(
        animeLink: String,
        extra: Map<String, String>?,
        sAnime: SAnime
    ): List<Episode> {
        val source = try {
            extension.sources[sourceLanguage]
        } catch (e: Exception) {
            sourceLanguage = 0
            extension.sources[sourceLanguage]
        } as? AnimeHttpSource ?: (extension.sources[sourceLanguage] as? AnimeCatalogueSource
            ?: return emptyList())
        try {
            val res = source.getEpisodeList(sAnime)

            val sortedEpisodes = if (res[0].episode_number == -1f) {
                // Find the number in the string and sort by that number
                val sortedByStringNumber = res.sortedBy {
                    val matchResult = MediaNameAdapter.findEpisodeNumber(it.name)
                    val number = matchResult ?: Float.MAX_VALUE
                    it.episode_number = number  // Store the found number in episode_number
                    number
                }

                // If there is no number, reverse the order and give them an incrementing number
                var incrementingNumber = 1f
                sortedByStringNumber.map {
                    if (it.episode_number == Float.MAX_VALUE) {
                        it.episode_number =
                            incrementingNumber++  // Update episode_number with the incrementing number
                    }
                    it
                }
            } else if (episodesAreIncrementing(res)) {
                res.sortedBy { it.episode_number }
            } else {
                var episodeCounter = 1f
                // Group by season, sort within each season, and then renumber while keeping episode number 0 as is
                val seasonGroups =
                    res.groupBy { MediaNameAdapter.findSeasonNumber(it.name) ?: 0 }
                seasonGroups.keys.sortedBy { it }
                    .flatMap { season ->
                        seasonGroups[season]?.sortedBy { it.episode_number }?.map { episode ->
                            if (episode.episode_number != 0f) { // Skip renumbering for episode number 0
                                val potentialNumber =
                                    MediaNameAdapter.findEpisodeNumber(episode.name)
                                if (potentialNumber != null) {
                                    episode.episode_number = potentialNumber
                                } else {
                                    episode.episode_number = episodeCounter
                                }
                                episodeCounter++
                            }
                            episode
                        } ?: emptyList()
                    }
            }
            return sortedEpisodes.map { sEpisodeToEpisode(it) }
        } catch (e: Exception) {
            Logger.log("Exception: $e")
        }
        return emptyList()
    }

    private fun episodesAreIncrementing(episodes: List<SEpisode>): Boolean {
        val sortedEpisodes = episodes.sortedBy { it.episode_number }
        val takenNumbers = mutableListOf<Float>()
        sortedEpisodes.forEach {
            if (it.episode_number !in takenNumbers) {
                takenNumbers.add(it.episode_number)
            } else {
                return false
            }
        }
        return true
    }

    override suspend fun loadVideoServers(
        episodeLink: String,
        extra: Map<String, String>?,
        sEpisode: SEpisode
    ): List<VideoServer> {
        val source = try {
            extension.sources[sourceLanguage]
        } catch (e: Exception) {
            sourceLanguage = 0
            extension.sources[sourceLanguage]
        } as? AnimeHttpSource ?: (extension.sources[sourceLanguage] as? AnimeCatalogueSource
            ?: return emptyList())

        return try {
            val videos = try {
                val hosters = invokeExtensionSuspend(source, "getHosterList", sEpisode)
                    as? List<*> ?: emptyList<Any>()
                if (hosters.isEmpty()) source.getVideoList(sEpisode) else {
                    hosters.filterIsInstance<eu.kanade.tachiyomi.animesource.model.Hoster>()
                        .filterNot { it.lazy }
                        .ifEmpty { hosters.filterIsInstance<eu.kanade.tachiyomi.animesource.model.Hoster>().take(1) }
                        .flatMap { hoster ->
                            try {
                                hoster.videoList ?: (invokeExtensionSuspend(source, "getVideoList", hoster)
                                    as? List<*>)?.filterIsInstance<Video>().orEmpty()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Logger.log("Hoster resolution failed: ${hoster.hosterName}: $e")
                                emptyList()
                            }
                        }
                }
            } catch (e: NoSuchMethodException) {
                source.getVideoList(sEpisode)
            } catch (e: IllegalStateException) {
                source.getVideoList(sEpisode)
            }
            Logger.log("Anime video resolution: source=$name episode=${sEpisode.name} count=${videos.size}")
            if (videos.isEmpty()) {
                reportSourceMessage(name, "$name returned no video streams for this episode.")
            }
            videos.mapNotNull { video ->
                val resolved = if (video.videoUrl.isNullOrBlank() || video.videoUrl == "null") {
                    try {
                        val url = (source as? AnimeHttpSource)?.getVideoUrl(video)
                        if (!url.isNullOrBlank() && url != "null") video.apply { videoUrl = url } else null
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Logger.log("Legacy video resolution failed: $e")
                        null
                    }
                } else video
                if (resolved == null || resolved.videoUrl.isNullOrBlank() || resolved.videoUrl == "null") {
                    Logger.log("Skipping unresolved anime video: ${video.quality}")
                    return@mapNotNull null
                }
                videoToVideoServer(resolved)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.log("Exception occurred loading video list: $e")
            Logger.log(e)
            reportSourceError(name, e)
            emptyList()
        }
    }


    override suspend fun getVideoExtractor(server: VideoServer): VideoExtractor {
        return VideoServerPassthrough(server, extension.sources.getOrNull(sourceLanguage) as? AnimeHttpSource)
    }

    override suspend fun search(query: String): List<ShowResponse> {
        val source = try {
            extension.sources[sourceLanguage]
        } catch (e: Exception) {
            sourceLanguage = 0
            extension.sources[sourceLanguage]
        } as? AnimeHttpSource ?: (extension.sources[sourceLanguage] as? AnimeCatalogueSource
            ?: return emptyList())
        return try {
            val res = source.getSearchAnime(1, query, source.getFilterList())
            Logger.log("query: $query")
            convertAnimesPageToShowResponse(res)
        } catch (e: CloudflareBypassException) {
            Logger.log("Exception in search: $e")
            Logger.log(e)
            withContext(Dispatchers.Main) {
                snackString("Failed to bypass Cloudflare")
            }
            emptyList()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.log("General exception in search: $e")
            Logger.log(e)
            reportSourceError(name, e)
            emptyList()
        }
    }


    private fun convertAnimesPageToShowResponse(animesPage: AnimesPage): List<ShowResponse> {
        return animesPage.animes.map { sAnime ->
            // Extract required fields from sAnime
            val name = sAnime.title
            val link = sAnime.url
            val coverUrl = sAnime.thumbnail_url ?: ""

            // Create a new ShowResponse
            ShowResponse(name, link, coverUrl, sAnime)
        }
    }

    private fun sEpisodeToEpisode(sEpisode: SEpisode): Episode {
        //if the float episode number is a whole number, convert it to an int
        val episodeNumberInt =
            if (sEpisode.episode_number % 1 == 0f) {
                sEpisode.episode_number.toInt()
            } else {
                sEpisode.episode_number
            }
        return Episode(
            if (episodeNumberInt.toInt() != -1) {
                if (sEpisode.episode_number % 1 == 0f) {
                    episodeNumberInt.toInt().toString()
                } else {
                    sEpisode.episode_number.toString()
                }
            } else {
                sEpisode.name
            },
            sEpisode.url,
            sEpisode.name,
            null,
            null,
            false,
            null,
            sEpisode
        )
    }

    private fun videoToVideoServer(video: Video): VideoServer {
        return VideoServer(
            video.quality,
            video.url,
            null,
            video
        )
    }
}

class DynamicMangaParser(extension: MangaExtension.Installed) : MangaParser() {
    private val mangaCache = Injekt.get<MangaCache>()
    val extension: MangaExtension.Installed
    var sourceLanguage = 0

    init {
        this.extension = extension
    }

    override val name = extension.name
    override val saveName = extension.name
    override val hostUrl =
        (extension.sources.first() as? HttpSource)?.baseUrl ?: extension.sources.first().name
    override val isNSFW = extension.isNsfw
    override val icon = extension.icon

    override suspend fun loadChapters(
        mangaLink: String,
        extra: Map<String, String>?,
        sManga: SManga
    ): List<MangaChapter> {
        val source = try {
            extension.sources[sourceLanguage]
        } catch (e: Exception) {
            sourceLanguage = 0
            extension.sources[sourceLanguage]
        } as? HttpSource ?: return emptyList()

        return try {
            val res = source.getChapterList(sManga)
            val reversedRes = res.reversed()
            val chapterList = reversedRes.map { sChapterToMangaChapter(it) }
            chapterList
        } catch (e: Exception) {
            Logger.log("loadChapters Exception: $e")
            emptyList()
        }
    }


    override suspend fun loadImages(chapterLink: String, sChapter: SChapter): List<MangaImage> {
        val source = try {
            extension.sources[sourceLanguage]
        } catch (e: Exception) {
            sourceLanguage = 0
            extension.sources[sourceLanguage]
        } as? HttpSource ?: return emptyList()
        val imageDataList: MutableList<ImageData> = mutableListOf()
        val ret = coroutineScope {
            try {
                Logger.log("source.name " + source.name)
                val res = source.getPageList(sChapter)
                val reIndexedPages =
                    res.mapIndexed { index, page -> Page(index, page.url, page.imageUrl, page.uri) }

                val deferreds = reIndexedPages.map { page ->
                    async(Dispatchers.IO) {
                        mangaCache.put(page.imageUrl ?: "", ImageData(page, source))
                        imageDataList += ImageData(page, source)
                        Logger.log("put page: ${page.imageUrl}")
                        pageToMangaImage(page)
                    }
                }

                deferreds.awaitAll()

            } catch (e: Exception) {
                Logger.log("loadImages Exception: $e")
                snackString("Failed to load images: $e")
                emptyList()
            }
        }
        return ret
    }

    override suspend fun imageList(sChapter: SChapter): List<ImageData> {
        val source = try {
            extension.sources[sourceLanguage]
        } catch (e: Exception) {
            sourceLanguage = 0
            extension.sources[sourceLanguage]
        } as? HttpSource ?: return emptyList()

        return coroutineScope {
            try {
                Logger.log("source.name " + source.name)
                val res = source.getPageList(sChapter)
                val reIndexedPages =
                    res.mapIndexed { index, page -> Page(index, page.url, page.imageUrl, page.uri) }

                val semaphore = Semaphore(5)
                val deferreds = reIndexedPages.map { page ->
                    async(Dispatchers.IO) {
                        semaphore.withPermit {
                            ImageData(page, source)
                        }
                    }
                }

                deferreds.awaitAll()
            } catch (e: Exception) {
                Logger.log("loadImages Exception: $e")
                snackString("Failed to load images: $e")
                emptyList()
            }
        }
    }

    override suspend fun search(query: String): List<ShowResponse> {
        val source = try {
            extension.sources[sourceLanguage]
        } catch (e: Exception) {
            sourceLanguage = 0
            extension.sources[sourceLanguage]
        } as? HttpSource ?: return emptyList()

        return try {
            val res = source.fetchSearchManga(1, query, source.getFilterList()).awaitSingle()
            Logger.log("res observable: $res")
            convertMangasPageToShowResponse(res)
        } catch (e: CloudflareBypassException) {
            Logger.log("Exception in search: $e")
            withContext(Dispatchers.Main) {
                snackString("Failed to bypass Cloudflare")
            }
            emptyList()
        } catch (e: Exception) {
            Logger.log("General exception in search: $e")
            emptyList()
        }
    }


    private fun convertMangasPageToShowResponse(mangasPage: MangasPage): List<ShowResponse> {
        return mangasPage.mangas.map { sManga ->
            // Extract required fields from sManga
            val name = sManga.title
            val link = sManga.url
            val coverUrl = sManga.thumbnail_url ?: ""

            // Create a new ShowResponse
            ShowResponse(name, link, coverUrl, sManga)
        }
    }

    private fun pageToMangaImage(page: Page): MangaImage {
        var headersMap = mapOf<String, String>()
        var url = ""

        page.imageUrl?.let {
            val splitUrl = it.split("&")
            url = it

            headersMap = splitUrl.mapNotNull { part ->
                val idx = part.indexOf("=")
                if (idx != -1) {
                    try {
                        val key = URLDecoder.decode(part.substring(0, idx), "UTF-8")
                        val value = URLDecoder.decode(part.substring(idx + 1), "UTF-8")
                        Pair(key, value)
                    } catch (e: UnsupportedEncodingException) {
                        null
                    }
                } else {
                    null
                }
            }.toMap()
        }

        return MangaImage(
            FileUrl(url, headersMap),
            false,
            page
        )
    }


    private fun sChapterToMangaChapter(sChapter: SChapter): MangaChapter {
        return MangaChapter(
            sChapter.name,
            sChapter.url,
            sChapter.name,
            null,
            sChapter.scanlator ?: "Unknown",
            sChapter,
            sChapter.date_upload
        )
    }
}

class VideoServerPassthrough(private val videoServer: VideoServer, private val source: AnimeHttpSource?) : VideoExtractor() {
    override val server: VideoServer
        get() = videoServer

    override suspend fun extract(): VideoContainer {
        val video = videoServer.video
        val resolved = if (video?.usesHttpServer() == true) {
            val method = source?.javaClass?.methods?.firstOrNull {
                it.name == "createHttpServer" && it.parameterCount == 0
            } ?: throw Exception("Extension HTTP server unavailable")
            val httpServer = method.invoke(source) as? eu.kanade.tachiyomi.animesource.model.HttpServer
                ?: throw Exception("Extension HTTP server unavailable")
            httpServer.start()
            video.copyHttpServer(httpServer.listeningPort)
        } else video
        val vidList = listOfNotNull(resolved?.let { aniVideoToSaiVideo(it) })
        val subList = videoServer.video?.subtitleTracks?.map { trackToSubtitle(it) } ?: emptyList()
        val audioList = videoServer.video?.audioTracks ?: emptyList()

        return if (vidList.isNotEmpty()) {
            VideoContainer(vidList, subList, audioList)
        } else {
            throw Exception("No videos found")
        }
    }

    private suspend fun aniVideoToSaiVideo(aniVideo: Video): ani.dantotsu.parsers.Video {
        // Find the number value from the .quality string
        val number = Regex("""\d+""").find(aniVideo.quality)?.value?.toInt() ?: 0

        // Check for null video URL
        val videoUrl = aniVideo.videoUrl ?: throw Exception("Video URL is null")

        val headersMap: Map<String, String> =
            aniVideo.headers?.toMultimap()?.mapValues { it.value.joinToString() } ?: mapOf()

        var format: VideoType? = null
        try {
            format = detectFormatFromUrl(videoUrl)

            // Last resort: look at the first bytes of the stream (HLS playlists start with #EXTM3U).
            if (format == null) {
                format = sniffFormat(videoUrl, headersMap)
            }
            if (format == null) {
                Logger.log("Unknown video format, assuming a plain file: $videoUrl")
                format = VideoType.CONTAINER
            }
        } catch (malformed: MalformedURLException) {
            if (videoUrl.startsWith("magnet:") || videoUrl.endsWith(".torrent"))
                format = VideoType.CONTAINER
            else
                throw malformed
        }

        return Video(
            number,
            format!!,
            FileUrl(videoUrl, headersMap),
            if (aniVideo.totalContentLength == 0L) null else aniVideo.bytesDownloaded.toDouble()
        )
    }

    /**
     * Works out HLS / DASH / plain file from the URL alone.
     * Some extensions (MissAV, for one) serve streams through a local proxy such as
     * http://localhost:38001/m3u8?url=https%3A%2F%2F...%2Fvideo.m3u8 where the path is just
     * "/m3u8" and the real .m3u8 file name is inside a query value, so the path alone isn't enough.
     */
    private fun detectFormatFromUrl(videoUrl: String): VideoType? {
        val urlObj = URL(videoUrl) // throws MalformedURLException for magnet: links etc.

        // 1) the path itself, e.g. https://host/a/b/video.m3u8
        getVideoType(urlObj.path)?.let { return it }
        if (urlObj.path.endsWith("/m3u8", ignoreCase = true)) return VideoType.M3U8

        // 2) any query value, e.g. ?file=video.mp4 or ?url=https://.../video.m3u8
        val query = urlObj.query
        if (query != null) {
            for (pair in query.split("&")) {
                val idx = pair.indexOf("=")
                if (idx < 0) continue
                val value = try {
                    URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                } catch (e: Exception) {
                    pair.substring(idx + 1)
                }
                getVideoType(value.substringBefore("?"))?.let { return it }
            }
        }

        // 3) looser check on the fully decoded link, HLS first because it is the most common
        //    thing hiding behind a proxy
        val decoded = try {
            URLDecoder.decode(videoUrl, "UTF-8")
        } catch (e: Exception) {
            videoUrl
        }
        return when {
            decoded.contains(".m3u8", ignoreCase = true) -> VideoType.M3U8
            decoded.contains(".mpd", ignoreCase = true) -> VideoType.DASH
            else -> null
        }
    }

    /** Reads the first bytes of the stream to tell HLS / DASH / file apart. Runs off the main thread. */
    private suspend fun sniffFormat(videoUrl: String, headers: Map<String, String>): VideoType? =
        withContext(Dispatchers.IO) {
            if (!videoUrl.startsWith("http", ignoreCase = true)) return@withContext null
            try {
                val client = Injekt.get<NetworkHelper>().client.newBuilder()
                    .callTimeout(10, TimeUnit.SECONDS)
                    .build()
                val request = Request.Builder()
                    .url(videoUrl)
                    .apply { headers.forEach { (k, v) -> header(k, v) } }
                    .header("Range", "bytes=0-1023")
                    .build()
                client.newCall(request).execute().use { response ->
                    val contentType = response.header("Content-Type").orEmpty().lowercase()
                    val buffer = ByteArray(512)
                    val read = response.body.byteStream().read(buffer)
                    val head = if (read > 0) String(buffer, 0, read) else ""
                    when {
                        head.trimStart().startsWith("#EXTM3U") || contentType.contains("mpegurl") ->
                            VideoType.M3U8
                        head.contains("<MPD", ignoreCase = true) || contentType.contains("dash+xml") ->
                            VideoType.DASH
                        contentType.contains("video/") || contentType.contains("matroska") ->
                            VideoType.CONTAINER
                        else -> null
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.log("Could not sniff video format: $e")
                null
            }
        }

    private fun getVideoType(fileName: String): VideoType? {
        val type = when {
            fileName.endsWith(".mp4", ignoreCase = true) || fileName.endsWith(
                ".mkv",
                ignoreCase = true
            ) -> VideoType.CONTAINER

            fileName.endsWith(".m3u8", ignoreCase = true) -> VideoType.M3U8
            fileName.endsWith(".mpd", ignoreCase = true) -> VideoType.DASH
            else -> null
        }

        return type
    }

    @Suppress("unused")
    private fun headRequest(fileName: String, networkHelper: NetworkHelper): VideoType? {
        return try {
            Logger.log("attempting head request for $fileName")
            val request = Request.Builder()
                .url(fileName)
                .head()
                .build()

            networkHelper.client.newCall(request).execute().use { response ->
                val contentType = response.header("Content-Type")
                val contentDisposition = response.header("Content-Disposition")

                if (contentType != null) {
                    when {
                        contentType.contains("mpegurl", ignoreCase = true) -> VideoType.M3U8
                        contentType.contains("dash", ignoreCase = true) -> VideoType.DASH
                        contentType.contains("mp4", ignoreCase = true) -> VideoType.CONTAINER
                        else -> null
                    }
                } else if (contentDisposition != null) {
                    when {
                        contentDisposition.contains("mpegurl", ignoreCase = true) -> VideoType.M3U8
                        contentDisposition.contains("dash", ignoreCase = true) -> VideoType.DASH
                        contentDisposition.contains("mp4", ignoreCase = true) -> VideoType.CONTAINER
                        else -> null
                    }
                } else {
                    Logger.log("failed head request for $fileName")
                    null
                }

            }
        } catch (e: Exception) {
            Logger.log("Exception in headRequest: $e")
            null
        }

    }

    private fun trackToSubtitle(track: Track): Subtitle {
        //use Dispatchers.IO to make a HTTP request to determine the subtitle type
        var type: SubtitleType?
        runBlocking {
            type = findSubtitleType(track.url)
        }
        return Subtitle(track.lang, track.url, type ?: SubtitleType.SRT)
    }

    private fun findSubtitleType(url: String): SubtitleType {
        // First, try to determine the type based on the URL file extension
        val type: SubtitleType = when {
            url.endsWith(".vtt", true) -> SubtitleType.VTT
            url.endsWith(".ass", true) -> SubtitleType.ASS
            url.endsWith(".srt", true) -> SubtitleType.SRT
            else -> SubtitleType.UNKNOWN
        }

        return type
    }
}


// ---- Source error reporting -------------------------------------------------------------
// Extensions fail quietly (blocked DNS, timeouts, Cloudflare...) and the app used to show an
// empty list with no explanation. This turns the failure into a short message for the user.
private val lastSourceErrorToast = ConcurrentHashMap<String, Long>()

private fun friendlySourceError(sourceName: String, e: Throwable): String {
    val root = generateSequence(e) { it.cause }.last()
    return when {
        root is UnknownHostException -> {
            val host = Regex("\"([^\"]+)\"").find(root.message.orEmpty())?.groupValues?.get(1)
            "$sourceName can't reach ${host ?: "its server"}. Your DNS may be blocking it. " +
                "Try Settings > Common > Extension-specific DNS."
        }
        e.message.orEmpty().contains("Cloudflare", true) ->
            "$sourceName is behind a Cloudflare check the app couldn't solve. Update " +
                "Android System WebView, or tap the WebView button on this page, solve the " +
                "check, then try again."
        root is SocketTimeoutException || root.message.orEmpty().contains("timed out", true) ->
            "$sourceName timed out. Check your connection or try again."
        else -> "$sourceName failed: ${(e.message ?: e.javaClass.simpleName).take(90)}"
    }
}

private suspend fun reportSourceMessage(sourceName: String, message: String) {
    val now = System.currentTimeMillis()
    val last = lastSourceErrorToast[sourceName] ?: 0L
    if (now - last < 15_000L) return // don't spam one toast per request
    lastSourceErrorToast[sourceName] = now
    withContext(Dispatchers.Main) { snackString(message) }

    private suspend fun invokeExtensionSuspend(source: Any, name: String, argument: Any): Any? =
        kotlin.coroutines.suspendCoroutine { continuation ->
            val method = source.javaClass.methods.firstOrNull {
                it.name == name && it.parameterTypes.size == 2 &&
                    it.parameterTypes[0].isAssignableFrom(argument.javaClass)
            } ?: throw NoSuchMethodException(name)
            try {
                val result = method.invoke(source, argument, continuation)
                if (result !== kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED) {
                    continuation.resumeWith(Result.success(result))
                }
            } catch (e: java.lang.reflect.InvocationTargetException) {
                continuation.resumeWith(Result.failure(e.targetException))
            }
        }
}

private suspend fun reportSourceError(sourceName: String, e: Throwable) =
    reportSourceMessage(sourceName, friendlySourceError(sourceName, e))
