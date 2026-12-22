package io.wavelocal.app.data

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import io.wavelocal.core.AudioFormat
import io.wavelocal.core.AudioTagParser
import io.wavelocal.core.Playlist
import io.wavelocal.core.ReplayGainTags
import io.wavelocal.core.ServerConfig
import io.wavelocal.core.ServerType
import io.wavelocal.core.Track
import io.wavelocal.core.TrackSource
import java.io.File

/**
 * Provides a curated starter catalog demonstrating lossless Hi-Res FLAC, CD FLAC,
 * MP3, M4A, and OGG tracks with ReplayGain metadata, plus a real Android MediaStore
 * scanner that extracts binary FLAC/ID3v2 tags via AudioTagParser.
 */
object WaveLocalCatalog {

    fun starterTracks(): List<Track> = listOf(
        Track(
            id = "loc-1",
            title = "Midnight Resonator",
            artist = "Aether Ensemble",
            album = "Glass Harmonics",
            albumId = "alb-glass",
            trackNumber = 1,
            year = 2024,
            genre = "Ambient Electronic",
            durationMs = 246_000L,
            uri = "/storage/emulated/0/Music/GlassHarmonics/01-midnight-resonator.flac",
            format = AudioFormat.FLAC,
            sampleRateHz = 96_000,
            bitDepth = 24,
            channels = 2,
            bitrateKbps = 2_980,
            replayGain = ReplayGainTags(
                trackGainDb = -6.85f,
                trackPeak = 0.982f,
                albumGainDb = -6.10f,
                albumPeak = 0.996f
            ),
            source = TrackSource.LOCAL
        ),
        Track(
            id = "loc-2",
            title = "Subharmonic Drift",
            artist = "Aether Ensemble",
            album = "Glass Harmonics",
            albumId = "alb-glass",
            trackNumber = 2,
            year = 2024,
            genre = "Ambient Electronic",
            durationMs = 312_000L,
            uri = "/storage/emulated/0/Music/GlassHarmonics/02-subharmonic-drift.flac",
            format = AudioFormat.FLAC,
            sampleRateHz = 96_000,
            bitDepth = 24,
            channels = 2,
            bitrateKbps = 3_120,
            replayGain = ReplayGainTags(
                trackGainDb = -5.40f,
                trackPeak = 0.941f,
                albumGainDb = -6.10f,
                albumPeak = 0.996f
            ),
            source = TrackSource.LOCAL
        ),
        Track(
            id = "loc-3",
            title = "Nocturne in C#",
            artist = "Clara Vance",
            album = "Analog Tape Studies",
            albumId = "alb-tape",
            trackNumber = 1,
            year = 2023,
            genre = "Modern Classical",
            durationMs = 218_000L,
            uri = "/storage/emulated/0/Music/AnalogTape/01-nocturne.flac",
            format = AudioFormat.FLAC,
            sampleRateHz = 44_100,
            bitDepth = 16,
            channels = 2,
            bitrateKbps = 910,
            replayGain = ReplayGainTags(
                trackGainDb = 2.40f,
                trackPeak = 0.840f,
                albumGainDb = 1.10f,
                albumPeak = 0.910f
            ),
            source = TrackSource.LOCAL
        ),
        Track(
            id = "loc-4",
            title = "Velvet Static",
            artist = "Clara Vance",
            album = "Analog Tape Studies",
            albumId = "alb-tape",
            trackNumber = 2,
            year = 2023,
            genre = "Modern Classical",
            durationMs = 274_000L,
            uri = "/storage/emulated/0/Music/AnalogTape/02-velvet-static.flac",
            format = AudioFormat.FLAC,
            sampleRateHz = 44_100,
            bitDepth = 16,
            channels = 2,
            bitrateKbps = 875,
            replayGain = ReplayGainTags(
                trackGainDb = -1.25f,
                trackPeak = 0.910f,
                albumGainDb = 1.10f,
                albumPeak = 0.910f
            ),
            source = TrackSource.LOCAL
        ),
        Track(
            id = "loc-5",
            title = "Signal & Echo",
            artist = "Kuroda Lab",
            album = "Tokyo Tape 24bit",
            albumId = "alb-tokyo",
            trackNumber = 1,
            year = 2025,
            genre = "Jazz Fusion",
            durationMs = 295_000L,
            uri = "/storage/emulated/0/Music/TokyoTape/01-signal-and-echo.mp3",
            format = AudioFormat.MP3,
            sampleRateHz = 48_000,
            bitDepth = null,
            channels = 2,
            bitrateKbps = 320,
            replayGain = ReplayGainTags(
                trackGainDb = -8.20f,
                trackPeak = 0.998f,
                albumGainDb = -7.90f,
                albumPeak = 0.998f
            ),
            source = TrackSource.LOCAL
        ),
        Track(
            id = "loc-6",
            title = "Harbor Rain (Live Acoustic)",
            artist = "Maren Solberg",
            album = "Nordic Sessions",
            albumId = "alb-nordic",
            trackNumber = 1,
            year = 2022,
            genre = "Acoustic Folk",
            durationMs = 232_000L,
            uri = "/storage/emulated/0/Music/NordicSessions/01-harbor-rain.m4a",
            format = AudioFormat.M4A,
            sampleRateHz = 44_100,
            bitDepth = null,
            channels = 2,
            bitrateKbps = 256,
            replayGain = ReplayGainTags(
                trackGainDb = -2.10f,
                trackPeak = 0.890f,
                albumGainDb = -2.10f,
                albumPeak = 0.890f
            ),
            source = TrackSource.LOCAL
        ),
        Track(
            id = "loc-7",
            title = "Solaris Sketch",
            artist = "Kuroda Lab",
            album = "Tokyo Tape 24bit",
            albumId = "alb-tokyo",
            trackNumber = 2,
            year = 2025,
            genre = "Jazz Fusion",
            durationMs = 198_000L,
            uri = "/storage/emulated/0/Music/TokyoTape/02-solaris-sketch.ogg",
            format = AudioFormat.OGG,
            sampleRateHz = 48_000,
            bitDepth = null,
            channels = 2,
            bitrateKbps = 256,
            replayGain = ReplayGainTags(
                trackGainDb = -4.50f,
                trackPeak = 0.950f
            ),
            source = TrackSource.LOCAL
        )
    )

    fun starterPlaylists(tracks: List<Track>): List<Playlist> = listOf(
        Playlist(
            id = "pl-lossless",
            name = "Hi-Res FLAC Reference",
            tracks = tracks.filter { it.isLossless }
        ),
        Playlist(
            id = "pl-latenight",
            name = "Late Night Studio Mix",
            tracks = tracks.take(5)
        )
    )

    fun starterServers(): List<ServerConfig> = listOf(
        ServerConfig(
            id = "srv-navidrome-1",
            name = "Home Navidrome",
            type = ServerType.NAVIDROME_SUBSONIC,
            baseUrl = "https://navidrome.local.example",
            username = "listener",
            password = "",
            enabled = true
        ),
        ServerConfig(
            id = "srv-webdav-1",
            name = "NAS Lossless WebDAV",
            type = ServerType.WEBDAV,
            baseUrl = "https://nas.local.example/dav",
            username = "audio",
            password = "",
            rootPath = "/FLAC",
            enabled = true
        )
    )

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
                    val displayName = cursor.getString(displayNameCol).orEmpty()
                    val contentUri = ContentUris.withAppendedId(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        id
                    )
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
                            albumId = "ms-alb-${cursor.getLong(albumIdCol)}",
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
                            source = TrackSource.LOCAL
                        )
                    )
                }
            }
        }
        return result
    }
}
