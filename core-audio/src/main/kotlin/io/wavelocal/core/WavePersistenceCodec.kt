package io.wavelocal.core

/**
 * Serializable snapshot of WaveLocal user state persisted across app restarts.
 * Server passwords are NEVER serialized into JSON by [WavePersistenceCodec]; they are stored
 * separately via Android Keystore AES-GCM encryption in WaveLocalPersistence.
 */
data class WavePersistedSnapshot(
    val servers: List<ServerConfig> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    val libraryTracks: List<Track> = emptyList(),
    val equalizerEnabled: Boolean = true,
    val equalizerPreampDb: Float = 0f,
    val equalizerAutoHeadroom: Boolean = true,
    val equalizerBandGainsDb: List<Float> = List(10) { 0f },
    val activeEqPresetId: String? = "flat",
    val customEqPresets: List<EqualizerPreset> = emptyList(),
    val replayGainSettings: ReplayGainSettings = ReplayGainSettings(),
    val queueTracks: List<Track> = emptyList(),
    val queueCurrentIndex: Int = -1,
    val queueIsShuffled: Boolean = false,
    val queueRepeatMode: RepeatMode = RepeatMode.OFF
)

/**
 * Pure Kotlin zero-dependency RFC 8259 JSON codec for [WavePersistedSnapshot].
 * Explicitly scrubs server passwords from JSON output so credentials remain isolated in Keystore.
 */
object WavePersistenceCodec {

    fun encode(snapshot: WavePersistedSnapshot): String {
        val sb = StringBuilder(2048)
        sb.append('{')
        sb.append("\"version\":1,")
        sb.append("\"equalizerEnabled\":").append(snapshot.equalizerEnabled).append(',')
        sb.append("\"equalizerPreampDb\":").append(safeFloat(snapshot.equalizerPreampDb)).append(',')
        sb.append("\"equalizerAutoHeadroom\":").append(snapshot.equalizerAutoHeadroom).append(',')
        sb.append("\"equalizerBandGainsDb\":[")
        snapshot.equalizerBandGainsDb.forEachIndexed { idx, v ->
            if (idx > 0) sb.append(',')
            sb.append(safeFloat(v))
        }
        sb.append("],")
        sb.append("\"activeEqPresetId\":").append(jsonStringOrNull(snapshot.activeEqPresetId)).append(',')

        sb.append("\"customEqPresets\":[")
        snapshot.customEqPresets.forEachIndexed { idx, preset ->
            if (idx > 0) sb.append(',')
            appendPreset(sb, preset)
        }
        sb.append("],")

        sb.append("\"replayGain\":{")
        sb.append("\"mode\":").append(jsonString(snapshot.replayGainSettings.mode.name)).append(',')
        sb.append("\"preventClipping\":").append(snapshot.replayGainSettings.preventClipping).append(',')
        sb.append("\"preampWithRgDb\":").append(safeFloat(snapshot.replayGainSettings.preampWithRgDb)).append(',')
        sb.append("\"preampWithoutRgDb\":").append(safeFloat(snapshot.replayGainSettings.preampWithoutRgDb))
        sb.append("},")

        sb.append("\"servers\":[")
        snapshot.servers.forEachIndexed { idx, srv ->
            if (idx > 0) sb.append(',')
            appendServerRedacted(sb, srv)
        }
        sb.append("],")

        sb.append("\"playlists\":[")
        snapshot.playlists.forEachIndexed { idx, pl ->
            if (idx > 0) sb.append(',')
            appendPlaylist(sb, pl)
        }
        sb.append("],")

        sb.append("\"libraryTracks\":[")
        snapshot.libraryTracks.forEachIndexed { idx, track ->
            if (idx > 0) sb.append(',')
            appendTrack(sb, track)
        }
        sb.append("],")

        sb.append("\"queue\":{")
        sb.append("\"currentIndex\":").append(snapshot.queueCurrentIndex).append(',')
        sb.append("\"isShuffled\":").append(snapshot.queueIsShuffled).append(',')
        sb.append("\"repeatMode\":").append(jsonString(snapshot.queueRepeatMode.name)).append(',')
        sb.append("\"tracks\":[")
        snapshot.queueTracks.forEachIndexed { idx, track ->
            if (idx > 0) sb.append(',')
            appendTrack(sb, track)
        }
        sb.append("]}")

        sb.append('}')
        return sb.toString()
    }

    fun decode(json: String): WavePersistedSnapshot {
        val root = SimpleJson.parse(json).asObj()
            ?: throw IllegalArgumentException("Expected JSON object")

        val bandGains = root.array("equalizerBandGainsDb")
            ?.map { (it as? SimpleJson.Num)?.raw?.toFloatOrNull() ?: 0f }
            ?.take(10)
            ?.let { list -> if (list.size == 10) list else list + List(10 - list.size) { 0f } }
            ?: List(10) { 0f }

        val customPresets = root.array("customEqPresets").orEmpty().mapNotNull { item ->
            val obj = item.asObj() ?: return@mapNotNull null
            val id = obj.string("id") ?: return@mapNotNull null
            val name = obj.string("name") ?: return@mapNotNull null
            val gains = obj.array("bandGainsDb")
                ?.map { (it as? SimpleJson.Num)?.raw?.toFloatOrNull() ?: 0f }
                ?: List(10) { 0f }
            EqualizerPreset(
                id = id,
                name = name,
                bandGainsDb = gains,
                preampDb = obj.float("preampDb") ?: 0f,
                isBuiltIn = false
            )
        }

        val rgObj = root.obj("replayGain")
        val rgSettings = ReplayGainSettings(
            mode = rgObj?.string("mode")?.let { name ->
                ReplayGainMode.entries.firstOrNull { it.name == name }
            } ?: ReplayGainMode.AUTO,
            preventClipping = rgObj?.boolean("preventClipping") ?: true,
            preampWithRgDb = rgObj?.float("preampWithRgDb") ?: 0f,
            preampWithoutRgDb = rgObj?.float("preampWithoutRgDb") ?: -3f
        )

        val servers = root.array("servers").orEmpty().mapNotNull { item ->
            val obj = item.asObj() ?: return@mapNotNull null
            val id = obj.string("id") ?: return@mapNotNull null
            val baseUrl = obj.string("baseUrl") ?: return@mapNotNull null
            val type = obj.string("type")?.let { t ->
                ServerType.entries.firstOrNull { it.name == t }
            } ?: ServerType.NAVIDROME_SUBSONIC
            ServerConfig(
                id = id,
                name = obj.string("name") ?: baseUrl,
                type = type,
                baseUrl = baseUrl,
                username = obj.string("username").orEmpty(),
                password = "", // hydrated from encrypted Keystore vault
                rootPath = obj.string("rootPath") ?: "/",
                enabled = obj.boolean("enabled") ?: true
            )
        }

        val playlists = root.array("playlists").orEmpty().mapNotNull { item ->
            val obj = item.asObj() ?: return@mapNotNull null
            val id = obj.string("id") ?: return@mapNotNull null
            val name = obj.string("name") ?: return@mapNotNull null
            val tracks = obj.array("tracks").orEmpty().mapNotNull { it.asObj()?.let(::decodeTrack) }
            Playlist(
                id = id,
                name = name,
                tracks = tracks,
                sourcePath = obj.string("sourcePath")
            )
        }

        val libraryTracks = root.array("libraryTracks").orEmpty().mapNotNull {
            it.asObj()?.let(::decodeTrack)
        }

        val queueObj = root.obj("queue")
        val queueTracks = queueObj?.array("tracks").orEmpty().mapNotNull {
            it.asObj()?.let(::decodeTrack)
        }
        val queueRepeat = queueObj?.string("repeatMode")?.let { m ->
            RepeatMode.entries.firstOrNull { it.name == m }
        } ?: RepeatMode.OFF

        return WavePersistedSnapshot(
            servers = servers,
            playlists = playlists,
            libraryTracks = libraryTracks,
            equalizerEnabled = root.boolean("equalizerEnabled") ?: true,
            equalizerPreampDb = root.float("equalizerPreampDb") ?: 0f,
            equalizerAutoHeadroom = root.boolean("equalizerAutoHeadroom") ?: true,
            equalizerBandGainsDb = bandGains,
            activeEqPresetId = root.string("activeEqPresetId"),
            customEqPresets = customPresets,
            replayGainSettings = rgSettings,
            queueTracks = queueTracks,
            queueCurrentIndex = queueObj?.int("currentIndex") ?: if (queueTracks.isEmpty()) -1 else 0,
            queueIsShuffled = queueObj?.boolean("isShuffled") ?: false,
            queueRepeatMode = queueRepeat
        )
    }

    private fun appendPreset(sb: StringBuilder, preset: EqualizerPreset) {
        sb.append('{')
        sb.append("\"id\":").append(jsonString(preset.id)).append(',')
        sb.append("\"name\":").append(jsonString(preset.name)).append(',')
        sb.append("\"preampDb\":").append(safeFloat(preset.preampDb)).append(',')
        sb.append("\"bandGainsDb\":[")
        preset.bandGainsDb.forEachIndexed { idx, v ->
            if (idx > 0) sb.append(',')
            sb.append(safeFloat(v))
        }
        sb.append("]}")
    }

    private fun appendServerRedacted(sb: StringBuilder, server: ServerConfig) {
        sb.append('{')
        sb.append("\"id\":").append(jsonString(server.id)).append(',')
        sb.append("\"name\":").append(jsonString(server.name)).append(',')
        sb.append("\"type\":").append(jsonString(server.type.name)).append(',')
        sb.append("\"baseUrl\":").append(jsonString(server.baseUrl)).append(',')
        sb.append("\"username\":").append(jsonString(server.username)).append(',')
        sb.append("\"rootPath\":").append(jsonString(server.rootPath)).append(',')
        sb.append("\"enabled\":").append(server.enabled)
        sb.append('}')
    }

    private fun appendPlaylist(sb: StringBuilder, playlist: Playlist) {
        sb.append('{')
        sb.append("\"id\":").append(jsonString(playlist.id)).append(',')
        sb.append("\"name\":").append(jsonString(playlist.name)).append(',')
        sb.append("\"sourcePath\":").append(jsonStringOrNull(playlist.sourcePath)).append(',')
        sb.append("\"tracks\":[")
        playlist.tracks.forEachIndexed { idx, track ->
            if (idx > 0) sb.append(',')
            appendTrack(sb, track)
        }
        sb.append("]}")
    }

    private fun appendTrack(sb: StringBuilder, track: Track) {
        sb.append('{')
        sb.append("\"id\":").append(jsonString(track.id)).append(',')
        sb.append("\"title\":").append(jsonString(track.title)).append(',')
        sb.append("\"artist\":").append(jsonString(track.artist)).append(',')
        sb.append("\"album\":").append(jsonString(track.album)).append(',')
        sb.append("\"albumId\":").append(jsonString(track.albumId)).append(',')
        sb.append("\"albumArtist\":").append(jsonString(track.albumArtist)).append(',')
        sb.append("\"trackNumber\":").append(track.trackNumber).append(',')
        sb.append("\"discNumber\":").append(track.discNumber).append(',')
        sb.append("\"year\":").append(track.year?.toString() ?: "null").append(',')
        sb.append("\"genre\":").append(jsonStringOrNull(track.genre)).append(',')
        sb.append("\"durationMs\":").append(track.durationMs).append(',')
        sb.append("\"uri\":").append(jsonString(track.uri)).append(',')
        sb.append("\"format\":").append(jsonString(track.format.name)).append(',')
        sb.append("\"sampleRateHz\":").append(track.sampleRateHz?.toString() ?: "null").append(',')
        sb.append("\"bitDepth\":").append(track.bitDepth?.toString() ?: "null").append(',')
        sb.append("\"channels\":").append(track.channels).append(',')
        sb.append("\"bitrateKbps\":").append(track.bitrateKbps?.toString() ?: "null").append(',')
        sb.append("\"coverArtId\":").append(jsonStringOrNull(track.coverArtId)).append(',')
        sb.append("\"source\":").append(jsonString(track.source.name)).append(',')
        sb.append("\"serverId\":").append(jsonStringOrNull(track.serverId)).append(',')
        sb.append("\"replayGain\":{")
        sb.append("\"trackGainDb\":").append(track.replayGain.trackGainDb?.let(::safeFloat) ?: "null").append(',')
        sb.append("\"trackPeak\":").append(track.replayGain.trackPeak?.let(::safeFloat) ?: "null").append(',')
        sb.append("\"albumGainDb\":").append(track.replayGain.albumGainDb?.let(::safeFloat) ?: "null").append(',')
        sb.append("\"albumPeak\":").append(track.replayGain.albumPeak?.let(::safeFloat) ?: "null")
        sb.append("}}")
    }

    private fun decodeTrack(obj: SimpleJson.Obj): Track? {
        val id = obj.string("id") ?: return null
        val uri = obj.string("uri") ?: return null
        val format = obj.string("format")?.let { f ->
            AudioFormat.entries.firstOrNull { it.name == f }
        } ?: AudioFormat.fromExtension(uri)
        val source = obj.string("source")?.let { s ->
            TrackSource.entries.firstOrNull { it.name == s }
        } ?: TrackSource.LOCAL
        val rgObj = obj.obj("replayGain")
        val rg = ReplayGainTags(
            trackGainDb = rgObj?.float("trackGainDb"),
            trackPeak = rgObj?.float("trackPeak"),
            albumGainDb = rgObj?.float("albumGainDb"),
            albumPeak = rgObj?.float("albumPeak")
        )
        return Track(
            id = id,
            title = obj.string("title") ?: "Untitled",
            artist = obj.string("artist") ?: "Unknown Artist",
            album = obj.string("album") ?: "Unknown Album",
            albumId = obj.string("albumId").orEmpty(),
            albumArtist = obj.string("albumArtist") ?: obj.string("artist") ?: "Unknown Artist",
            trackNumber = obj.int("trackNumber") ?: 1,
            discNumber = obj.int("discNumber") ?: 1,
            year = obj.int("year"),
            genre = obj.string("genre"),
            durationMs = obj.long("durationMs") ?: 0L,
            uri = uri,
            format = format,
            sampleRateHz = obj.int("sampleRateHz"),
            bitDepth = obj.int("bitDepth"),
            channels = obj.int("channels") ?: 2,
            bitrateKbps = obj.int("bitrateKbps"),
            replayGain = rg,
            coverArtId = obj.string("coverArtId"),
            source = source,
            serverId = obj.string("serverId")
        )
    }

    private fun safeFloat(value: Float): String = if (value.isFinite()) value.toString() else "0.0"

    private fun jsonStringOrNull(value: String?): String = if (value == null) "null" else jsonString(value)

    private fun jsonString(value: String): String {
        val sb = StringBuilder(value.length + 2)
        sb.append('"')
        for (c in value) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c.code < 0x20) {
                    sb.append(String.format("\\u%04x", c.code))
                } else {
                    sb.append(c)
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }
}
