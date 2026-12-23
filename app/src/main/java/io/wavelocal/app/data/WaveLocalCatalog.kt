package io.wavelocal.app.data

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import androidx.core.net.toUri
import io.wavelocal.core.AudioFormat
import io.wavelocal.core.AudioTagParser
import io.wavelocal.core.Playlist
import io.wavelocal.core.ReplayGainTags
import io.wavelocal.core.ServerConfig
import io.wavelocal.core.Track
import io.wavelocal.core.TrackSource

/**
 * Local MediaStore scanner that enriches device audio files with binary FLAC STREAMINFO /
 * Vorbis Comment and ID3v2 tags via [AudioTagParser], plus local album art URIs.
 *
 * Starter collections are intentionally empty so first launch presents an honest empty state
 * (Scan Local Audio / Add Server) rather than broken placeholder file paths.
 */
object WaveLocalCatalog {

    private const val ALBUM_ART_BASE_URI = "content://media/external/audio/albumart"

    fun starterTracks(): List<Track> = emptyList()

    fun starterPlaylists(tracks: List<Track> = emptyList()): List<Playlist> = emptyList()

    fun starterServers(): List<ServerConfig> = emptyList()

    /**
     * Scans device audio files via MediaStore and enriches each accessible file with
     * real binary FLAC STREAMINFO / Vorbis Comment and ID3v2 tags via [AudioTagParser].
     */
    fun scanDeviceMediaStore(context: Context): List<Track> {
        val result = mutableListOf<Track>()
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.TRACK,
            MediaStore.Audio.Media.YEAR,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.DISPLAY_NAME
        )
        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
        val sortOrder = "${MediaStore.Audio.Media.ALBUM} ASC, ${MediaStore.Audio.Media.TRACK} ASC"

        runCatching {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                null,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val albumCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val albumIdCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                val trackCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TRACK)
                val yearCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.YEAR)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val displayNameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val albumLongId = cursor.getLong(albumIdCol)
                    val displayName = cursor.getString(displayNameCol).orEmpty()
                    val contentUri = ContentUris.withAppendedId(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        id
                    )
                    val albumArtUri = if (albumLongId > 0L) {
                        ContentUris.withAppendedId(ALBUM_ART_BASE_URI.toUri(), albumLongId).toString()
                    } else {
                        null
                    }
                    val parsed = runCatching {
                        context.contentResolver.openInputStream(contentUri)?.use { stream ->
                            AudioTagParser.parse(stream, displayName)
                        }
                    }.getOrNull()
                    val format = parsed?.format?.takeIf { it != AudioFormat.UNKNOWN }
                        ?: AudioFormat.fromExtension(displayName)
                    val fallbackTitle = displayName.substringBeforeLast('.').ifBlank { "Track $id" }

                    result.add(
                        Track(
                            id = "ms-$id",
                            title = parsed?.title ?: cursor.getString(titleCol) ?: fallbackTitle,
                            artist = parsed?.artist ?: cursor.getString(artistCol) ?: "Unknown Artist",
                            album = parsed?.album ?: cursor.getString(albumCol) ?: "Unknown Album",
                            albumId = "ms-alb-$albumLongId",
                            trackNumber = parsed?.trackNumber ?: (cursor.getInt(trackCol) % 1000).coerceAtLeast(1),
                            year = parsed?.year ?: cursor.getInt(yearCol).takeIf { it > 0 },
                            genre = parsed?.genre,
                            durationMs = parsed?.durationMs ?: cursor.getLong(durCol).coerceAtLeast(0L),
                            uri = contentUri.toString(),
                            format = format,
                            sampleRateHz = parsed?.sampleRateHz,
                            bitDepth = parsed?.bitDepth,
                            channels = parsed?.channels ?: 2,
                            bitrateKbps = parsed?.bitrateKbps,
                            replayGain = parsed?.replayGain ?: ReplayGainTags(),
                            coverArtId = albumArtUri,
                            source = TrackSource.LOCAL
                        )
                    )
                }
            }
        }
        return result
    }
}
