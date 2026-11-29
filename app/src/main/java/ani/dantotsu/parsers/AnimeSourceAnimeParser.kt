package ani.dantotsu.parsers

import ani.dantotsu.FileUrl
import ani.dantotsu.util.Logger
import com.space4414.kujaku.anime.model.Anime
import com.space4414.kujaku.anime.model.Episode as SourceEpisode
import com.space4414.kujaku.anime.model.VideoSource
import com.space4414.kujaku.anime.source.AnimeSource
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.Track
import eu.kanade.tachiyomi.animesource.model.SEpisode
import java.net.URI

/**
 * Bridges the source-independent Kujaku anime parser contract into the app's
 * existing AnimeParser/player pipeline. New library sources can use this
 * adapter without needing another website-specific app parser.
 */
class AnimeSourceAnimeParser(
    private val source: AnimeSource,
) : AnimeParser() {
    override val name: String = source.name
    override val saveName: String = "AnimeSource_${source.id}"
    override val hostUrl: String = source.baseUrl

    override suspend fun search(query: String): List<ShowResponse> =
        source.search(query, 1).map { anime ->
            ShowResponse(
                name = anime.title,
                link = anime.url,
                coverUrl = anime.coverUrl ?: defaultImage,
                extra = mutableMapOf("anime_id" to anime.id),
            )
        }

    override suspend fun loadEpisodes(
        animeLink: String,
        extra: Map<String, String>?,
        sAnime: SAnime,
    ): List<Episode> {
        val anime = Anime(
            id = extra?.get("anime_id") ?: animeLink,
            title = sAnime.title,
            url = animeLink,
        )
        Logger.log("AnimeEpisodes: start source=${source.id} animeId=${anime.id} url=${anime.url}")
        val episodes = try {
            source.getEpisodes(anime)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.log("AnimeEpisodes: failed source=${source.id} animeId=${anime.id}")
            Logger.log(e)
            throw e
        }
        Logger.log("AnimeEpisodes: result source=${source.id} count=${episodes.size}")
        return episodes.map { episode ->
            Episode(
                number = episode.number?.let { number ->
                    if (number % 1.0 == 0.0) number.toInt().toString() else number.toString()
                } ?: episode.title,
                link = episode.url,
                title = episode.title,
                thumbnail = episode.thumbnailUrl?.let(::FileUrl),
                extra = mapOf("anime_id" to episode.animeId, "episode_id" to episode.id),
            )
        }
    }

    override suspend fun loadVideoServers(
        episodeLink: String,
        extra: Map<String, String>?,
        sEpisode: SEpisode,
    ): List<VideoServer> {
        val episode = SourceEpisode(
            id = extra?.get("episode_id") ?: episodeLink,
            animeId = extra?.get("anime_id").orEmpty(),
            title = sEpisode.name,
            url = episodeLink,
        )
        return source.getVideoSources(episode)
            .filter { it.url.isPlayableHttpUrl() }
            .distinctBy { it.url }
            .mapIndexed { index, video ->
                VideoServer(
                    name = video.quality ?: "${source.name} ${index + 1}",
                    embed = FileUrl(video.url, video.headers),
                    extraData = video.toPlayerMetadata(index),
                )
            }
    }

    override suspend fun getVideoExtractor(server: VideoServer): VideoExtractor =
        object : VideoExtractor() {
            override val server = server

            override suspend fun extract(): VideoContainer {
                val path = runCatching { URI(server.embed.url).path.orEmpty() }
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
                return VideoContainer(
                    videos = listOf(Video(quality, type, server.embed)),
                    subtitles = server.readSubtitles(),
                    audioTracks = server.readAudioTracks(),
                )
            }
        }

    private fun VideoSource.toPlayerMetadata(index: Int): Map<String, String> =
        buildMap {
            put("index", index.toString())
            mimeType?.let { put("mime_type", it) }
            put("subtitle_count", subtitles.size.toString())
            put("audio_track_count", audioTracks.size.toString())
            audioTracks.forEachIndexed { audioIndex, track ->
                put("audio_${audioIndex}_url", track.url)
                put("audio_${audioIndex}_language", track.language)
            }
            subtitles.forEachIndexed { subtitleIndex, subtitle ->
                put("subtitle_${subtitleIndex}_url", subtitle.url)
                put("subtitle_${subtitleIndex}_language", subtitle.language)
                subtitle.format?.let { put("subtitle_${subtitleIndex}_format", it) }
            }
        }

    private fun VideoServer.readAudioTracks(): List<Track> {
        val data = extraData ?: return emptyList()
        val count = data["audio_track_count"]?.toIntOrNull()?.coerceIn(0, 100) ?: return emptyList()
        return (0 until count).mapNotNull { index ->
            val url = data["audio_${index}_url"] ?: return@mapNotNull null
            val language = data["audio_${index}_language"] ?: "Unknown"
            if (!url.isPlayableHttpUrl()) return@mapNotNull null
            Track(url, language)
        }.distinctBy { it.url }
    }

    private fun VideoServer.readSubtitles(): List<Subtitle> {
        val data = extraData ?: return emptyList()
        val count = data["subtitle_count"]?.toIntOrNull()?.coerceIn(0, 100) ?: return emptyList()
        return (0 until count).mapNotNull { index ->
            val url = data["subtitle_${index}_url"] ?: return@mapNotNull null
            val language = data["subtitle_${index}_language"] ?: "Unknown"
            val type = when (data["subtitle_${index}_format"]?.lowercase()) {
                "vtt" -> SubtitleType.VTT
                "srt" -> SubtitleType.SRT
                "ass", "ssa" -> SubtitleType.ASS
                else -> SubtitleType.UNKNOWN
            }
            Subtitle(language, FileUrl(url, embed.headers), type)
        }.distinctBy { it.file.url }
    }

    private fun String.isPlayableHttpUrl(): Boolean = runCatching {
        val uri = URI(this)
        (uri.scheme == "https" || uri.scheme == "http") && !uri.host.isNullOrBlank()
    }.getOrDefault(false)
}
