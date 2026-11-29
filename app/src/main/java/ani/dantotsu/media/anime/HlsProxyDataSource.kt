package ani.dantotsu.media.anime

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.space4414.kujaku.anime.playback.HlsPlaylistRewriter
import com.space4414.kujaku.anime.playback.OneTwoThreeAnimeHlsTransformer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets

/**
 * Media3 data-source decorator that transparently routes HLS child resources through
 * an app-local URI scheme. Playlist responses are rewritten so variants, segments,
 * keys, maps, and subtitle renditions all return through this same data source.
 *
 * The upstream factory remains responsible for HTTP, headers, redirects, cookies,
 * and byte-range requests. This class only changes the URI used for HLS resources.
 */
@UnstableApi
internal class HlsProxyDataSource(
    private val upstream: DataSource,
    private val normalizeEchovideoPlaylists: Boolean = false,
) : DataSource {

    private var playlistStream: ByteArrayInputStream? = null
    private var resolvedUri: Uri? = null
    private var responseHeaders: Map<String, List<String>> = emptyMap()

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    @Throws(IOException::class)
    override fun open(dataSpec: DataSpec): Long {
        close()

        val requestedUri = dataSpec.uri
        val upstreamUri = decodeProxyUri(requestedUri) ?: requestedUri
        val upstreamSpec = if (upstreamUri == requestedUri) {
            dataSpec
        } else {
            dataSpec.buildUpon().setUri(upstreamUri).build()
        }

        val upstreamLength = upstream.open(upstreamSpec)
        responseHeaders = upstream.responseHeaders
        resolvedUri = upstream.uri ?: upstreamUri

        if (!isPlaylist(upstreamUri, responseHeaders)) {
            return upstreamLength
        }

        val playlistBytes = readUpstreamFully()
        val playlistText = String(playlistBytes, StandardCharsets.UTF_8)
        val normalizedPlaylist = if (normalizeEchovideoPlaylists) {
            OneTwoThreeAnimeHlsTransformer.transformPlaylist(playlistText)
        } else {
            playlistText
        }
        val playlistBaseUrl = resolvedUri?.toString() ?: upstreamUri.toString()
        val rewritten = HlsPlaylistRewriter.rewrite(
            playlistBody = normalizedPlaylist,
            playlistUrl = playlistBaseUrl,
            rewriteUrl = ::toProxyUrl,
        )
        val rewrittenBytes = rewritten.toByteArray(StandardCharsets.UTF_8)
        playlistStream = ByteArrayInputStream(rewrittenBytes)
        return rewrittenBytes.size.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val bufferedPlaylist = playlistStream
        return bufferedPlaylist?.read(buffer, offset, length)
            ?: upstream.read(buffer, offset, length)
    }

    override fun getUri(): Uri? = resolvedUri

    override fun getResponseHeaders(): Map<String, List<String>> = responseHeaders

    @Throws(IOException::class)
    override fun close() {
        playlistStream = null
        resolvedUri = null
        responseHeaders = emptyMap()
        upstream.close()
    }

    @Throws(IOException::class)
    private fun readUpstreamFully(): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            val count = upstream.read(buffer, 0, buffer.size)
            if (count == C.RESULT_END_OF_INPUT) break
            if (count > 0) output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    private fun decodeProxyUri(uri: Uri): Uri? {
        if (uri.scheme != PROXY_SCHEME) return null
        val target = uri.getQueryParameter(TARGET_QUERY_PARAMETER)
            ?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
            ?: throw IOException("Invalid Kujaku HLS proxy URI")
        return Uri.parse(target)
    }

    private fun toProxyUrl(absoluteUrl: String): String =
        Uri.Builder()
            .scheme(PROXY_SCHEME)
            .authority(PROXY_AUTHORITY)
            .appendQueryParameter(TARGET_QUERY_PARAMETER, absoluteUrl)
            .build()
            .toString()

    private fun isPlaylist(
        requestedUri: Uri,
        headers: Map<String, List<String>>,
    ): Boolean {
        if (requestedUri.path.orEmpty().substringBefore('?').endsWith(".m3u8", ignoreCase = true)) {
            return true
        }
        val contentType = headers.entries
            .firstOrNull { it.key.equals("content-type", ignoreCase = true) }
            ?.value
            ?.firstOrNull()
            ?.substringBefore(';')
            ?.trim()
            ?.lowercase()
            .orEmpty()
        return contentType in HLS_CONTENT_TYPES
    }

    private companion object {
        const val PROXY_SCHEME = "kujaku-hls"
        const val PROXY_AUTHORITY = "resource"
        const val TARGET_QUERY_PARAMETER = "url"

        val HLS_CONTENT_TYPES = setOf(
            "application/vnd.apple.mpegurl",
            "application/x-mpegurl",
            "application/mpegurl",
            "audio/mpegurl",
            "audio/x-mpegurl",
        )
    }
}
