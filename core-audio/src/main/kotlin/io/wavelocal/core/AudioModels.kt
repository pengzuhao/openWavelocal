package io.wavelocal.core

import java.util.Locale

enum class AudioFormat(val displayName: String, val isLossless: Boolean) {
    FLAC("FLAC", true),
    WAV("WAV", true),
    ALAC("ALAC", true),
    MP3("MP3", false),
    M4A("M4A", false),
    OGG("OGG", false),
    OPUS("OPUS", false),
    UNKNOWN("AUDIO", false);

    companion object {
        fun fromExtension(pathOrName: String): AudioFormat {
            val clean = pathOrName.substringBefore('?').substringBefore('#')
            val ext = clean.substringAfterLast('.', "").lowercase(Locale.ROOT)
            return when (ext) {
                "flac" -> FLAC
                "wav", "wave" -> WAV
                "alac" -> ALAC
                "mp3" -> MP3
                "m4a", "aac", "mp4" -> M4A
                "ogg", "oga" -> OGG
                "opus" -> OPUS
                else -> UNKNOWN
            }
        }
    }
}

data class ReplayGainTags(
    val trackGainDb: Float? = null,
    val trackPeak: Float? = null,
    val albumGainDb: Float? = null,
    val albumPeak: Float? = null
) {
    val isEmpty: Boolean
        get() = trackGainDb == null && trackPeak == null && albumGainDb == null && albumPeak == null
}

data class ParsedAudioTags(
    val format: AudioFormat,
    val title: String? = null,
    val artist: String? = null,
    val albumArtist: String? = null,
    val album: String? = null,
    val trackNumber: Int? = null,
    val discNumber: Int? = null,
    val year: Int? = null,
    val genre: String? = null,
    val sampleRateHz: Int? = null,
    val bitDepth: Int? = null,
    val channels: Int? = null,
    val totalSamples: Long? = null,
    val durationMs: Long? = null,
    val bitrateKbps: Int? = null,
    val replayGain: ReplayGainTags = ReplayGainTags(),
    val rawComments: Map<String, List<String>> = emptyMap()
) {
    val isLossless: Boolean
        get() = format.isLossless
}

enum class TrackSource {
    LOCAL,
    SUBSONIC,
    WEBDAV
}

data class Track(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: String = "",
    val albumArtist: String = artist,
    val trackNumber: Int = 1,
    val discNumber: Int = 1,
    val year: Int? = null,
    val genre: String? = null,
    val durationMs: Long,
    val uri: String,
    val format: AudioFormat = AudioFormat.fromExtension(uri),
    val sampleRateHz: Int? = null,
    val bitDepth: Int? = null,
    val channels: Int = 2,
    val bitrateKbps: Int? = null,
    val replayGain: ReplayGainTags = ReplayGainTags(),
    val coverArtId: String? = null,
    val source: TrackSource = TrackSource.LOCAL,
    val serverId: String? = null
) {
    val isLossless: Boolean
        get() = format.isLossless

    val isHiRes: Boolean
        get() = isLossless && ((bitDepth ?: 0) >= 24 || (sampleRateHz ?: 0) > 48_000)

    val qualityBadge: String
        get() = buildString {
            append(format.displayName)
            if (bitDepth != null && sampleRateHz != null) {
                val khz = if (sampleRateHz % 1000 == 0) {
                    "${sampleRateHz / 1000}"
                } else {
                    String.format(Locale.US, "%.1f", sampleRateHz / 1000.0)
                }
                append(" ")
                append(bitDepth)
                append("-bit/")
                append(khz)
                append("kHz")
            } else if (sampleRateHz != null) {
                val khz = if (sampleRateHz % 1000 == 0) {
                    "${sampleRateHz / 1000}"
                } else {
                    String.format(Locale.US, "%.1f", sampleRateHz / 1000.0)
                }
                append(" ")
                append(khz)
                append("kHz")
            } else if (bitrateKbps != null) {
                append(" ")
                append(bitrateKbps)
                append("kbps")
            }
        }
}

data class Album(
    val id: String,
    val title: String,
    val artist: String,
    val year: Int? = null,
    val genre: String? = null,
    val trackCount: Int = 0,
    val durationMs: Long = 0L,
    val coverArtId: String? = null,
    val isLossless: Boolean = false,
    val source: TrackSource = TrackSource.LOCAL,
    val serverId: String? = null
)

data class Artist(
    val id: String,
    val name: String,
    val albumCount: Int = 0,
    val trackCount: Int = 0,
    val coverArtId: String? = null,
    val source: TrackSource = TrackSource.LOCAL
)

data class Playlist(
    val id: String,
    val name: String,
    val tracks: List<Track>,
    val sourcePath: String? = null
)

enum class ServerType(val label: String) {
    NAVIDROME_SUBSONIC("Navidrome / OpenSubsonic"),
    WEBDAV("WebDAV")
}

data class ServerConfig(
    val id: String,
    val name: String,
    val type: ServerType,
    val baseUrl: String,
    val username: String,
    val password: String,
    val rootPath: String = "/",
    val enabled: Boolean = true
) {
    override fun toString(): String {
        return "ServerConfig(id='$id', name='$name', type=$type, baseUrl='$baseUrl', username='$username', password='***', rootPath='$rootPath', enabled=$enabled)"
    }
}
