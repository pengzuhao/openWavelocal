package io.wavelocal.app.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.util.LruCache
import androidx.core.net.toUri
import io.wavelocal.core.AudioTagParser
import io.wavelocal.core.ServerConfig
import io.wavelocal.core.ServerType
import io.wavelocal.core.SubsonicClient
import io.wavelocal.core.SubsonicCredentials
import io.wavelocal.core.Track
import io.wavelocal.core.TrackSource
import io.wavelocal.core.WebDavClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Loads embedded cover artwork (MediaMetadataRetriever, FLAC PICTURE / ID3v2 APIC, MediaStore album art)
 * and remote server artwork (Navidrome/OpenSubsonic getCoverArt or WebDAV cover.jpg) with bounded LRU caching.
 */
object CoverArtLoader {

    private const val MAX_CACHE_ENTRIES = 64
    private const val TARGET_DECODE_PX = 512

    private val cache = object : LruCache<String, Bitmap>(MAX_CACHE_ENTRIES) {}

    fun getCached(cacheKey: String): Bitmap? = cache.get(cacheKey)

    fun cacheKeyFor(track: Track): String {
        val artRef = track.coverArtId?.takeIf { it.isNotBlank() } ?: track.uri
        return "${track.source.name}:${track.serverId.orEmpty()}:$artRef"
    }

    suspend fun loadTrackArt(
        context: Context,
        track: Track,
        servers: List<ServerConfig>
    ): Bitmap? {
        val key = cacheKeyFor(track)
        cache.get(key)?.let { return it }

        val bitmap = withContext(Dispatchers.IO) {
            when (track.source) {
                TrackSource.LOCAL -> loadLocalCoverArt(context, track)
                TrackSource.SUBSONIC -> loadSubsonicCoverArt(track, servers)
                TrackSource.WEBDAV -> loadWebDavCoverArt(track, servers)
            }
        }
        if (bitmap != null) {
            cache.put(key, bitmap)
        }
        return bitmap
    }

    private fun loadLocalCoverArt(context: Context, track: Track): Bitmap? {
        // 1. Try MediaMetadataRetriever embeddedPicture
        val retrieverBytes = runCatching {
            val mmr = MediaMetadataRetriever()
            try {
                if (track.uri.startsWith("content://")) {
                    mmr.setDataSource(context, track.uri.toUri())
                } else if (File(track.uri).exists()) {
                    mmr.setDataSource(track.uri)
                } else {
                    return@runCatching null
                }
                mmr.embeddedPicture
            } finally {
                runCatching { mmr.release() }
            }
        }.getOrNull()
        if (retrieverBytes != null && retrieverBytes.isNotEmpty()) {
            decodeSampledBitmap(retrieverBytes)?.let { return it }
        }

        // 2. Fallback to binary FLAC PICTURE / ID3v2 APIC extraction
        val parsedBytes = runCatching {
            val stream = if (track.uri.startsWith("content://")) {
                context.contentResolver.openInputStream(track.uri.toUri())
            } else {
                File(track.uri).takeIf { it.exists() }?.inputStream()
            }
            stream?.use { input ->
                val buf = readCapped(input, MAX_ART_BYTES)
                AudioTagParser.extractEmbeddedCoverArt(buf)
            }
        }.getOrNull()
        if (parsedBytes != null && parsedBytes.isNotEmpty()) {
            decodeSampledBitmap(parsedBytes)?.let { return it }
        }

        // 3. Fallback to MediaStore albumart content URI if set
        val coverId = track.coverArtId
        if (!coverId.isNullOrBlank() && coverId.startsWith("content://")) {
            val albumArtBytes = runCatching {
                context.contentResolver.openInputStream(coverId.toUri())?.use { readCapped(it, MAX_ART_BYTES) }
            }.getOrNull()
            if (albumArtBytes != null && albumArtBytes.isNotEmpty()) {
                decodeSampledBitmap(albumArtBytes)?.let { return it }
            }
        }
        return null
    }

    private fun loadSubsonicCoverArt(track: Track, servers: List<ServerConfig>): Bitmap? {
        val coverArtId = track.coverArtId?.takeIf { it.isNotBlank() } ?: return null
        val server = servers.firstOrNull {
            it.id == track.serverId && it.type == ServerType.NAVIDROME_SUBSONIC
        } ?: return null

        val client = SubsonicClient(
            SubsonicCredentials(
                baseUrl = server.baseUrl,
                username = server.username,
                password = server.password,
                serverId = server.id
            )
        )
        val url = client.buildCoverArtUrl(coverArtId = coverArtId, sizePx = TARGET_DECODE_PX)
        return fetchRemoteBitmap(url, authHeader = null)
    }

    private fun loadWebDavCoverArt(track: Track, servers: List<ServerConfig>): Bitmap? {
        val url = track.coverArtId?.takeIf {
            it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
        } ?: return null
        val server = servers.firstOrNull { it.id == track.serverId }
        val authHeader = if (server != null &&
            server.username.isNotBlank() &&
            WebDavClient.isSameOrigin(server.baseUrl, url)
        ) {
            WebDavClient.buildBasicAuthHeader(server.username, server.password)
        } else {
            null
        }
        return fetchRemoteBitmap(url, authHeader = authHeader)
    }

    private fun fetchRemoteBitmap(urlString: String, authHeader: String?): Bitmap? {
        return runCatching {
            val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6_000
                readTimeout = 8_000
                if (!authHeader.isNullOrBlank()) {
                    setRequestProperty("Authorization", authHeader)
                }
            }
            try {
                if (conn.responseCode !in 200..299) return@runCatching null
                val bytes = conn.inputStream.use { readCapped(it, MAX_ART_BYTES) }
                decodeSampledBitmap(bytes)
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    internal fun decodeSampledBitmap(bytes: ByteArray, targetSizePx: Int = TARGET_DECODE_PX): Bitmap? {
        if (bytes.isEmpty()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        while ((bounds.outWidth / sampleSize) > targetSizePx * 2 ||
            (bounds.outHeight / sampleSize) > targetSizePx * 2
        ) {
            sampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private const val MAX_ART_BYTES = 4 * 1024 * 1024

    private fun readCapped(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (total < maxBytes) {
            val n = input.read(buf, 0, minOf(buf.size, maxBytes - total))
            if (n <= 0) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toByteArray()
    }
}
