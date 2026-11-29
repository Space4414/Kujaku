package ani.dantotsu.media

import android.content.Context
import ani.dantotsu.download.DownloadedType
import ani.dantotsu.download.DownloadsManager
import ani.dantotsu.parsers.SubtitleType
import ani.dantotsu.snackString
import ani.dantotsu.util.Logger
import com.anggrayudi.storage.file.openOutputStream
import eu.kanade.tachiyomi.network.NetworkHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class SubtitleDownloader {

    companion object {
        //doesn't really download the subtitles -\_(o_o)_/-
        suspend fun loadSubtitleType(
            url: String,
            headers: Map<String, String> = emptyMap()
        ): SubtitleType =
            withContext(Dispatchers.IO) {
                try {
                    val networkHelper = Injekt.get<NetworkHelper>()
                    val request = Request.Builder()
                        .url(url)
                        .apply {
                            headers.forEach { (name, value) -> header(name, value) }
                        }
                        .build()

                    networkHelper.client.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) {
                            SubtitleType.UNKNOWN
                        } else {
                            // Only inspect a small prefix. Subtitle files can be large, and
                            // downloading the entire body just to identify its format is wasteful.
                            val contentType = response.header("Content-Type")
                                ?.substringBefore(';')
                                ?.trim()
                                ?.lowercase()
                            val responseBody = response.peekBody(64L * 1024L).string()
                            when {
                                contentType?.contains("vtt") == true ||
                                    responseBody.contains("WEBVTT", ignoreCase = true) ->
                                    SubtitleType.VTT
                                contentType?.contains("subrip") == true ||
                                    responseBody.contains("[Script Info]", ignoreCase = true) ->
                                    if (responseBody.contains("[Script Info]", ignoreCase = true)) {
                                        SubtitleType.ASS
                                    } else {
                                        SubtitleType.SRT
                                    }
                                else -> SubtitleType.SRT
                            }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.log(e)
                    SubtitleType.UNKNOWN
                }
            }

        //actually downloads lol
        @Deprecated("handled externally")
        suspend fun downloadSubtitle(
            context: Context,
            url: String,
            downloadedType: DownloadedType
        ) {
            try {
                val directory = DownloadsManager.getSubDirectory(
                    context,
                    downloadedType.type,
                    false,
                    downloadedType.titleName,
                    downloadedType.chapterName
                ) ?: throw Exception("Could not create directory")
                val type = loadSubtitleType(url)
                directory.findFile("subtitle.${type}")?.delete()
                val subtitleFile = directory.createFile("*/*", "subtitle.${type}")
                    ?: throw Exception("Could not create subtitle file")

                val client = Injekt.get<NetworkHelper>().client
                val request = Request.Builder().url(url).build()
                val response = client.newCall(request).execute()

                if (!response.isSuccessful) {
                    snackString("Failed to download subtitle")
                    return
                }

                response.body.byteStream().use { input ->
                    subtitleFile.openOutputStream(context, false).use { output ->
                        if (output == null) throw Exception("Could not open output stream")
                        input.copyTo(output)
                    }
                }
            } catch (e: Exception) {
                snackString("Failed to download subtitle")
                e.printStackTrace()
                return
            }

        }
    }
}
