package io.wavelocal.core

import kotlin.math.roundToInt

data class M3u8Entry(
    val uri: String,
    val title: String,
    val artist: String? = null,
    val durationSeconds: Int = -1
)

data class M3u8Playlist(
    val name: String,
    val entries: List<M3u8Entry>
)

/**
 * Extended M3U / M3U8 playlist parser and exporter supporting #EXTM3U,
 * #PLAYLIST, #EXTINF:<seconds>,<artist> - <title>, and URI/path lines.
 */
object M3u8Codec {

    fun parse(content: String, fallbackName: String = "Imported Playlist"): M3u8Playlist {
        val lines = content
            .removePrefix("\uFEFF")
            .replace("\r\n", "\n")
            .replace("\r", "\n")
            .split('\n')

        var playlistName = fallbackName
        var pendingDuration: Int? = null
        var pendingArtist: String? = null
        var pendingTitle: String? = null
        val entries = mutableListOf<M3u8Entry>()

        for (rawLine in lines) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue

            when {
                line.startsWith("#EXTM3U", ignoreCase = true) -> continue

                line.startsWith("#PLAYLIST:", ignoreCase = true) -> {
                    val parsedName = line.substringAfter(':').trim()
                    if (parsedName.isNotEmpty()) {
                        playlistName = parsedName
                    }
                }

                line.startsWith("#EXTINF:", ignoreCase = true) -> {
                    val body = line.substringAfter(':')
                    val commaIdx = body.indexOf(',')
                    val durationPart = if (commaIdx >= 0) body.substring(0, commaIdx) else body
                    val displayPart = if (commaIdx >= 0) body.substring(commaIdx + 1).trim() else ""

                    // Duration may be float or integer, or followed by attributes like tvg-name
                    val durationToken = durationPart.trim().substringBefore(' ')
                    pendingDuration = durationToken.toDoubleOrNull()?.roundToInt() ?: -1

                    val sepIdx = displayPart.indexOf(" - ")
                    if (sepIdx > 0) {
                        pendingArtist = displayPart.substring(0, sepIdx).trim().ifEmpty { null }
                        pendingTitle = displayPart.substring(sepIdx + 3).trim().ifEmpty { null }
                    } else {
                        pendingArtist = null
                        pendingTitle = displayPart.ifEmpty { null }
                    }
                }

                line.startsWith("#") -> continue

                else -> {
                    val fallbackTitle = line
                        .substringAfterLast('/')
                        .substringAfterLast('\\')
                        .substringBeforeLast('.')
                        .ifBlank { line }
                    entries.add(
                        M3u8Entry(
                            uri = line,
                            title = pendingTitle ?: fallbackTitle,
                            artist = pendingArtist,
                            durationSeconds = pendingDuration ?: -1
                        )
                    )
                    pendingDuration = null
                    pendingArtist = null
                    pendingTitle = null
                }
            }
        }

        return M3u8Playlist(name = playlistName, entries = entries)
    }

    fun export(playlistName: String, tracks: List<Track>): String {
        val entries = tracks.map { track ->
            M3u8Entry(
                uri = track.uri,
                title = track.title,
                artist = track.artist.takeIf { it.isNotBlank() },
                durationSeconds = if (track.durationMs > 0L) (track.durationMs / 1000L).toInt() else -1
            )
        }
        return exportEntries(M3u8Playlist(name = playlistName, entries = entries))
    }

    fun exportEntries(playlist: M3u8Playlist): String {
        val sb = StringBuilder()
        sb.append("#EXTM3U\n")
        if (playlist.name.isNotBlank()) {
            sb.append("#PLAYLIST:").append(sanitizeSingleLine(playlist.name)).append('\n')
        }
        for (entry in playlist.entries) {
            val label = if (!entry.artist.isNullOrBlank()) {
                "${sanitizeSingleLine(entry.artist)} - ${sanitizeSingleLine(entry.title)}"
            } else {
                sanitizeSingleLine(entry.title)
            }
            sb.append("#EXTINF:")
                .append(entry.durationSeconds)
                .append(',')
                .append(label)
                .append('\n')
            sb.append(sanitizeSingleLine(entry.uri)).append('\n')
        }
        return sb.toString()
    }

    fun toTracks(playlist: M3u8Playlist, idPrefix: String = "m3u8"): List<Track> {
        return playlist.entries.mapIndexed { idx, entry ->
            Track(
                id = "$idPrefix-${idx + 1}-${entry.uri.hashCode()}",
                title = entry.title,
                artist = entry.artist ?: "Unknown Artist",
                album = playlist.name,
                trackNumber = idx + 1,
                durationMs = if (entry.durationSeconds > 0) entry.durationSeconds * 1000L else 0L,
                uri = entry.uri,
                format = AudioFormat.fromExtension(entry.uri)
            )
        }
    }

    private fun sanitizeSingleLine(value: String): String =
        value.replace("\r", " ").replace("\n", " ").trim()
}
