package ani.dantotsu.parsers

import ani.dantotsu.FileUrl
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import com.space4414.kujaku.anime.model.Anime
import com.space4414.kujaku.anime.model.Episode as SourceEpisode
import com.space4414.kujaku.anime.model.SubtitleTrack
import com.space4414.kujaku.anime.model.VideoSource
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
            it.thumbnailUrl?.let { url -> FileUrl(url) })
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
            VideoServer(
                name = video.quality ?: "123Anime ${index + 1}",
                embed = FileUrl(video.url, video.headers),
                extraData = video.toPlayerMetadata(index),
            )
        }
    }

    override suspend fun getVideoExtractor(server: VideoServer): VideoExtractor =
        object : VideoExtractor() {
            override val server = server

            override suspend fun extract(): VideoContainer {
                val path = runCatching { java.net.URI(server.embed.url).path.orEmpty() }
                    .getOrDefault("")
                val mimeType = server.extraData?.get("mime_type")
                    ?.substringBefore(';')
                    ?.trim()
                    ?.lowercase()
                val type = when {
                    path.endsWith(".m3u8", true) ||
                        mimeType in setOf("application/vnd.apple.mpegurl", "application/x-mpegurl") ->
                        VideoType.M3U8
                    path.endsWith(".mpd", true) || mimeType == "application/dash+xml" ->
                        VideoType.DASH
                    else -> VideoType.CONTAINER
                }
                val quality = Regex("""\b(\d{3,4})p\b""", RegexOption.IGNORE_CASE)
                    .find(server.name)?.groupValues?.get(1)?.toIntOrNull()
                val subtitles = server.readPlayerSubtitles()
                return VideoContainer(
                    videos = listOf(Video(quality, type, server.embed)),
                    subtitles = subtitles,
                )
            }
        }

    private fun VideoSource.toPlayerMetadata(index: Int): Map<String, String> =
        buildMap {
            put("index", index.toString())
            mimeType?.let { put("mime_type", it) }
            put("subtitle_count", subtitles.size.toString())
            subtitles.forEachIndexed { subtitleIndex, subtitle ->
                put("subtitle_${subtitleIndex}_url", subtitle.url)
                put("subtitle_${subtitleIndex}_language", subtitle.language)
                subtitle.format?.let { put("subtitle_${subtitleIndex}_format", it) }
            }
        }

    private fun VideoServer.readPlayerSubtitles(): List<Subtitle> {
        val data = extraData ?: return emptyList()
        val count = data["subtitle_count"]?.toIntOrNull()?.coerceIn(0, 100) ?: return emptyList()
        return (0 until count).mapNotNull { index ->
            val url = data["subtitle_${index}_url"] ?: return@mapNotNull null
            val language = data["subtitle_${index}_language"] ?: "Unknown"
            val format = data["subtitle_${index}_format"]
            val type = when (format?.lowercase()) {
                "vtt" -> SubtitleType.VTT
                "srt" -> SubtitleType.SRT
                "ass", "ssa" -> SubtitleType.ASS
                else -> SubtitleType.UNKNOWN
            }
            Subtitle(language, FileUrl(url, embed.headers), type)
        }.distinctBy { it.file.url }
    }
}
