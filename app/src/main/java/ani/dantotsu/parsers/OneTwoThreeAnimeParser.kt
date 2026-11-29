package ani.dantotsu.parsers

import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import com.space4414.kujaku.anime.model.Anime
import com.space4414.kujaku.anime.model.Episode as SourceEpisode
import com.space4414.kujaku.anime.sources.onetwothreeanime.OneTwoThreeAnimeSource

class OneTwoThreeAnimeParser : AnimeParser() {
    private val source = OneTwoThreeAnimeSource()
    override val name = "123Anime (Built-in)"
    override val saveName = "123AnimeBuiltIn"
    override val hostUrl = source.baseUrl

    override suspend fun search(query: String): List<ShowResponse> =
        source.search(query, 1).map {
            ShowResponse(it.title, it.url, it.coverUrl ?: defaultImage,
                extra = mutableMapOf("id" to it.id))
        }

    override suspend fun loadEpisodes(
        animeLink: String, extra: Map<String, String>?, sAnime: SAnime
    ): List<Episode> = source.getEpisodes(
        Anime(extra?.get("id") ?: animeLink, sAnime.title, animeLink)
    ).map {
        Episode(it.number?.toString() ?: it.title, it.url, it.title,
            it.thumbnailUrl?.let { url -> ani.dantotsu.FileUrl(url) })
    }

    override suspend fun loadVideoServers(
        episodeLink: String, extra: Map<String, String>?, sEpisode: SEpisode
    ): List<VideoServer> {
        val sources = try {
            source.getVideoSources(
                SourceEpisode(episodeLink, "", sEpisode.name, episodeLink)
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("123Anime", "Server extraction failed: ${e.javaClass.simpleName}")
            throw e
        }
        val playable = sources.filter { video ->
            runCatching {
                val uri = java.net.URI(video.url)
                (uri.scheme == "https" || uri.scheme == "http") && !uri.host.isNullOrBlank()
            }.getOrDefault(false)
        }
        if (playable.isEmpty()) {
            android.util.Log.w("123Anime", "Server extraction returned no streams")
        }
        return playable.distinctBy { it.url }.mapIndexed { index, video ->
            VideoServer(video.quality ?: "123Anime ${index + 1}", video.url,
                mapOf("index" to index.toString()))
        }
    }

    override suspend fun getVideoExtractor(server: VideoServer): VideoExtractor =
        object : VideoExtractor() {
            override val server = server
            override suspend fun extract(): VideoContainer {
                val path = java.net.URI(server.embed.url).path.orEmpty()
                val type = when {
                    path.endsWith(".m3u8", true) -> VideoType.M3U8
                    path.endsWith(".mpd", true) -> VideoType.DASH
                    else -> VideoType.CONTAINER
                }
                val quality = Regex("""\b(\d{3,4})p\b""", RegexOption.IGNORE_CASE)
                    .find(server.name)?.groupValues?.get(1)?.toIntOrNull()
                return VideoContainer(listOf(Video(quality, type, server.embed)))
            }
        }
}
