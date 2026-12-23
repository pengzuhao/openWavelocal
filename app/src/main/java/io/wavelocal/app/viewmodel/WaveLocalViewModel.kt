package io.wavelocal.app.viewmodel

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import io.wavelocal.app.data.InMemoryWaveStateStore
import io.wavelocal.app.data.WaveLocalCatalog
import io.wavelocal.app.data.WaveLocalPersistence
import io.wavelocal.app.data.WaveStateStore
import io.wavelocal.app.player.PlayerBridge
import io.wavelocal.app.player.PlayerPlaybackState
import io.wavelocal.app.player.WavePlaybackHost
import io.wavelocal.app.player.WaveTransportDelegate
import io.wavelocal.core.Album
import io.wavelocal.core.Artist
import io.wavelocal.core.EqualizerEngine
import io.wavelocal.core.EqualizerState
import io.wavelocal.core.M3u8Codec
import io.wavelocal.core.PlaybackQueue
import io.wavelocal.core.Playlist
import io.wavelocal.core.QueueState
import io.wavelocal.core.ReplayGainCalculator
import io.wavelocal.core.ReplayGainMode
import io.wavelocal.core.ReplayGainResult
import io.wavelocal.core.ReplayGainSettings
import io.wavelocal.core.ReplayGainTags
import io.wavelocal.core.RepeatMode
import io.wavelocal.core.ServerConfig
import io.wavelocal.core.ServerType
import io.wavelocal.core.SocketWebDavTransport
import io.wavelocal.core.SubsonicClient
import io.wavelocal.core.SubsonicCredentials
import io.wavelocal.core.Track
import io.wavelocal.core.WavePersistedSnapshot
import io.wavelocal.core.WebDavClient
import io.wavelocal.core.WebDavTransport
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class LibraryTab(val label: String) {
    ALBUMS("Albums"),
    ARTISTS("Artists"),
    TRACKS("Tracks")
}

data class WaveLocalUiState(
    val tracks: List<Track> = emptyList(),
    val playlists: List<Playlist> = emptyList(),
    val servers: List<ServerConfig> = emptyList(),
    val serverStatuses: Map<String, String> = emptyMap(),
    val libraryTab: LibraryTab = LibraryTab.ALBUMS,
    val searchQuery: String = "",
    val losslessOnly: Boolean = false,
    val queueState: QueueState = QueueState(),
    val playbackState: PlayerPlaybackState = PlayerPlaybackState(),
    val equalizerState: EqualizerState = EqualizerState(),
    val replayGainSettings: ReplayGainSettings = ReplayGainSettings(),
    val replayGainResult: ReplayGainResult = ReplayGainCalculator.calculate(ReplayGainTags(), ReplayGainSettings()),
    val lastExportedM3u8: String = "",
    val bannerMessage: String? = null
) {
    val filteredTracks: List<Track>
        get() = tracks.filter { track ->
            val matchesLossless = !losslessOnly || track.isLossless
            val q = searchQuery.trim()
            val matchesQuery = q.isEmpty() ||
                track.title.contains(q, ignoreCase = true) ||
                track.artist.contains(q, ignoreCase = true) ||
                track.album.contains(q, ignoreCase = true) ||
                track.format.displayName.contains(q, ignoreCase = true)
            matchesLossless && matchesQuery
        }

    val albums: List<Album>
        get() = filteredTracks
            .groupBy { it.albumId.ifBlank { "${it.album}-${it.albumArtist}" } }
            .map { (id, albumTracks) ->
                val first = albumTracks.first()
                Album(
                    id = id,
                    title = first.album,
                    artist = first.albumArtist,
                    year = first.year,
                    genre = first.genre,
                    trackCount = albumTracks.size,
                    durationMs = albumTracks.sumOf { it.durationMs },
                    coverArtId = first.coverArtId,
                    isLossless = albumTracks.any { it.isLossless },
                    source = first.source,
                    serverId = first.serverId
                )
            }
            .sortedBy { it.title }

    val artists: List<Artist>
        get() = filteredTracks
            .groupBy { it.artist }
            .map { (name, artistTracks) ->
                Artist(
                    id = "art-${name.lowercase().hashCode()}",
                    name = name,
                    albumCount = artistTracks.map { it.album }.distinct().size,
                    trackCount = artistTracks.size,
                    source = artistTracks.first().source
                )
            }
            .sortedBy { it.name }

    fun representativeTrackForAlbum(album: Album): Track? =
        tracks.firstOrNull { it.albumId == album.id }
            ?: tracks.firstOrNull { it.album == album.title && it.albumArtist == album.artist }
}

class WaveLocalViewModel(
    private val playerBridge: PlayerBridge,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val stateStore: WaveStateStore = InMemoryWaveStateStore(),
    private val webDavTransport: WebDavTransport = SocketWebDavTransport(),
    private val registerWithPlaybackHost: Boolean = false,
    initialTracks: List<Track>? = null
) : ViewModel() {

    private val queue = PlaybackQueue()
    private val equalizer: EqualizerEngine
    private var sleepTimerJob: Job? = null

    private val _uiState: MutableStateFlow<WaveLocalUiState>
    val uiState: StateFlow<WaveLocalUiState>

    init {
        val restored = stateStore.loadSnapshot()

        val initialEqState = if (restored != null) {
            EqualizerState(
                enabled = restored.equalizerEnabled,
                preampDb = EqualizerEngine.clampGain(restored.equalizerPreampDb),
                autoPreampHeadroom = restored.equalizerAutoHeadroom,
                bands = EqualizerEngine.defaultBands(restored.equalizerBandGainsDb),
                activePresetId = restored.activeEqPresetId,
                customPresets = restored.customEqPresets
            )
        } else {
            EqualizerState()
        }
        equalizer = EqualizerEngine(initialEqState)

        val resolvedTracks = initialTracks ?: restored?.libraryTracks ?: emptyList()
        val resolvedPlaylists = restored?.playlists ?: emptyList()
        val resolvedServers = restored?.servers ?: emptyList()
        val resolvedRgSettings = restored?.replayGainSettings ?: ReplayGainSettings()

        if (restored != null && restored.queueTracks.isNotEmpty()) {
            val startIdx = restored.queueCurrentIndex.coerceIn(0, restored.queueTracks.lastIndex)
            queue.setQueue(restored.queueTracks, startIndex = startIdx, preserveShuffle = restored.queueIsShuffled)
            queue.setRepeatMode(restored.queueRepeatMode)
        } else if (resolvedTracks.isNotEmpty()) {
            queue.setQueue(resolvedTracks, startIndex = 0)
        }

        _uiState = MutableStateFlow(
            WaveLocalUiState(
                tracks = resolvedTracks,
                playlists = resolvedPlaylists,
                servers = resolvedServers,
                queueState = queue.state,
                equalizerState = equalizer.state,
                replayGainSettings = resolvedRgSettings
            )
        )
        uiState = _uiState.asStateFlow()

        if (registerWithPlaybackHost) {
            WavePlaybackHost.attachTransportDelegate(
                object : WaveTransportDelegate {
                    override fun onTogglePlayPause() = togglePlayPause()
                    override fun onPlay() = play()
                    override fun onPause() = pause()
                    override fun onNextTrack(userInitiated: Boolean) = nextTrack(userInitiated)
                    override fun onPreviousTrack() = previousTrack()
                    override fun onSeekTo(positionMs: Long) = seekTo(positionMs)
                    override fun onStopPlayback() = stopPlayback()
                    override fun currentServers(): List<ServerConfig> = _uiState.value.servers
                }
            )
        }

        val initialTrack = queue.state.currentTrack
        if (initialTrack != null) {
            recomputeAndApplyDsp(initialTrack)
            if (playerBridge.playbackState.value.activeTrack == null) {
                playerBridge.loadAndPlay(initialTrack, autoPlay = false)
            }
        } else {
            recomputeAndApplyDsp(null)
        }

        viewModelScope.launch {
            playerBridge.playbackState.collect { playback ->
                _uiState.update { it.copy(playbackState = playback) }
            }
        }
    }

    // --- Persistence ---

    private fun persistNow() {
        val state = _uiState.value
        val q = queue.state
        val eq = equalizer.state
        val snapshot = WavePersistedSnapshot(
            servers = state.servers,
            playlists = state.playlists,
            libraryTracks = state.tracks,
            equalizerEnabled = eq.enabled,
            equalizerPreampDb = eq.preampDb,
            equalizerAutoHeadroom = eq.autoPreampHeadroom,
            equalizerBandGainsDb = eq.bands.map { it.gainDb },
            activeEqPresetId = eq.activePresetId,
            customEqPresets = eq.customPresets,
            replayGainSettings = state.replayGainSettings,
            queueTracks = q.orderedTracks,
            queueCurrentIndex = q.currentOrderIndex,
            queueIsShuffled = q.isShuffled,
            queueRepeatMode = q.repeatMode
        )
        stateStore.saveSnapshot(snapshot)
    }

    // --- Library & Scanning ---

    fun setLibraryTab(tab: LibraryTab) {
        _uiState.update { it.copy(libraryTab = tab) }
    }

    fun setSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun setLosslessOnly(enabled: Boolean) {
        _uiState.update { it.copy(losslessOnly = enabled) }
    }

    fun postBanner(message: String) {
        _uiState.update { it.copy(bannerMessage = message) }
    }

    fun clearBanner() {
        _uiState.update { it.copy(bannerMessage = null) }
    }

    fun scanLocalDeviceLibrary(context: Context) {
        viewModelScope.launch {
            val scanned = withContext(ioDispatcher) {
                WaveLocalCatalog.scanDeviceMediaStore(context)
            }
            if (scanned.isEmpty()) {
                _uiState.update {
                    it.copy(bannerMessage = "No local audio files found in MediaStore. Copy FLAC/MP3 files to Music/ or add a media server.")
                }
            } else {
                _uiState.update { state ->
                    val merged = (scanned + state.tracks).distinctBy { it.uri }
                    state.copy(
                        tracks = merged,
                        bannerMessage = "Scanned ${scanned.size} local audio tracks via AudioTagParser."
                    )
                }
                persistNow()
            }
        }
    }

    // --- Queue & Transport ---

    fun playTracks(tracks: List<Track>, startIndex: Int = 0) {
        if (tracks.isEmpty()) return
        val qState = queue.setQueue(tracks, startIndex = startIndex)
        val active = qState.currentTrack ?: return
        _uiState.update { it.copy(queueState = qState) }
        recomputeAndApplyDsp(active)
        playerBridge.loadAndPlay(active, autoPlay = true)
        persistNow()
    }

    fun playAlbum(album: Album) {
        val albumTracks = _uiState.value.tracks
            .filter { it.album == album.title && it.albumArtist == album.artist }
            .sortedWith(compareBy<Track> { it.discNumber }.thenBy { it.trackNumber })
        playTracks(albumTracks, startIndex = 0)
    }

    fun playArtist(artist: Artist) {
        val artistTracks = _uiState.value.tracks.filter { it.artist == artist.name }
        playTracks(artistTracks, startIndex = 0)
    }

    fun enqueueNext(track: Track) {
        val qState = queue.enqueueNext(track)
        _uiState.update {
            it.copy(
                queueState = qState,
                bannerMessage = "Queued \"${track.title}\" next"
            )
        }
        persistNow()
    }

    fun play() {
        val playback = _uiState.value.playbackState
        if (playback.activeTrack == null) {
            val current = queue.state.currentTrack ?: _uiState.value.tracks.firstOrNull() ?: return
            if (queue.state.isEmpty) {
                queue.setQueue(_uiState.value.tracks, startIndex = 0)
                _uiState.update { it.copy(queueState = queue.state) }
            }
            recomputeAndApplyDsp(current)
            playerBridge.loadAndPlay(current, autoPlay = true)
            persistNow()
            return
        }
        playerBridge.play()
    }

    fun pause() {
        playerBridge.pause()
    }

    fun togglePlayPause() {
        val playback = _uiState.value.playbackState
        if (playback.activeTrack == null) {
            play()
            return
        }
        if (playback.isPlaying) {
            playerBridge.pause()
        } else {
            playerBridge.play()
        }
    }

    fun stopPlayback() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        queue.cancelSleepTimer()
        playerBridge.stop()
        _uiState.update { it.copy(queueState = queue.state) }
    }

    fun seekTo(positionMs: Long) {
        playerBridge.seekTo(positionMs)
    }

    fun nextTrack(userInitiated: Boolean = true) {
        val next = queue.next(userInitiated = userInitiated)
        _uiState.update { it.copy(queueState = queue.state) }
        if (next != null) {
            recomputeAndApplyDsp(next)
            playerBridge.loadAndPlay(next, autoPlay = true)
        } else {
            playerBridge.pause()
        }
        persistNow()
    }

    fun previousTrack() {
        val posMs = _uiState.value.playbackState.positionMs
        val prev = queue.previous(currentPositionMs = posMs)
        _uiState.update { it.copy(queueState = queue.state) }
        if (posMs > 3_000L) {
            playerBridge.seekTo(0L)
        } else if (prev != null) {
            recomputeAndApplyDsp(prev)
            playerBridge.loadAndPlay(prev, autoPlay = true)
        }
        persistNow()
    }

    fun jumpToQueueIndex(orderIndex: Int) {
        val target = queue.jumpTo(orderIndex) ?: return
        _uiState.update { it.copy(queueState = queue.state) }
        recomputeAndApplyDsp(target)
        playerBridge.loadAndPlay(target, autoPlay = true)
        persistNow()
    }

    fun removeFromQueue(orderIndex: Int) {
        val beforeId = queue.state.currentTrack?.id
        val updated = queue.removeAt(orderIndex)
        _uiState.update { it.copy(queueState = updated) }
        val after = updated.currentTrack
        if (after != null && after.id != beforeId) {
            recomputeAndApplyDsp(after)
            playerBridge.loadAndPlay(after, autoPlay = _uiState.value.playbackState.isPlaying)
        } else if (after == null) {
            playerBridge.pause()
        }
        persistNow()
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        val updated = queue.move(fromIndex, toIndex)
        _uiState.update { it.copy(queueState = updated) }
        persistNow()
    }

    fun toggleShuffle(seed: Long = PlaybackQueue.DEFAULT_SHUFFLE_SEED) {
        val nextEnabled = !queue.state.isShuffled
        val updated = queue.setShuffle(nextEnabled, seed = seed)
        _uiState.update { it.copy(queueState = updated) }
        updated.currentTrack?.let { recomputeAndApplyDsp(it) }
        persistNow()
    }

    fun cycleRepeatMode() {
        val updated = queue.cycleRepeatMode()
        _uiState.update { it.copy(queueState = updated) }
        persistNow()
    }

    fun setSleepTimerMinutes(minutes: Int) {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        val updated = if (minutes <= 0) {
            queue.cancelSleepTimer()
        } else {
            queue.setSleepTimerMinutes(minutes)
        }
        _uiState.update {
            it.copy(
                queueState = updated,
                bannerMessage = if (minutes > 0) "Sleep timer set for $minutes min" else "Sleep timer cancelled"
            )
        }
        if (minutes > 0) {
            startSleepTimerLoop()
        }
    }

    fun setSleepAtEndOfTrack() {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        val updated = queue.setSleepAtEndOfTrack()
        _uiState.update {
            it.copy(
                queueState = updated,
                bannerMessage = "Playback will pause at end of current track"
            )
        }
    }

    /** Advances countdown sleep timer deterministically (also used by unit tests). */
    fun stepSleepTimerMs(elapsedMs: Long): Boolean {
        val expired = queue.tickSleepTimer(elapsedMs)
        _uiState.update { it.copy(queueState = queue.state) }
        if (expired) {
            sleepTimerJob?.cancel()
            sleepTimerJob = null
            playerBridge.pause()
            _uiState.update {
                it.copy(
                    queueState = queue.state,
                    bannerMessage = "Sleep timer expired — playback paused"
                )
            }
        }
        return expired
    }

    private fun startSleepTimerLoop() {
        sleepTimerJob?.cancel()
        sleepTimerJob = viewModelScope.launch {
            while (isActive && queue.state.sleepTimer.remainingMs > 0L) {
                delay(1_000L)
                if (stepSleepTimerMs(1_000L)) {
                    break
                }
            }
        }
    }

    // --- 10-Band EQ & ReplayGain ---

    fun setEqualizerEnabled(enabled: Boolean) {
        val eqState = equalizer.setEnabled(enabled)
        _uiState.update { it.copy(equalizerState = eqState) }
        applyDspNow()
        persistNow()
    }

    fun setAutoPreampHeadroom(enabled: Boolean) {
        val eqState = equalizer.setAutoPreampHeadroom(enabled)
        _uiState.update { it.copy(equalizerState = eqState) }
        applyDspNow()
        persistNow()
    }

    fun setEqPreampDb(gainDb: Float) {
        val eqState = equalizer.setPreampDb(gainDb)
        _uiState.update { it.copy(equalizerState = eqState) }
        applyDspNow()
        persistNow()
    }

    fun setEqBandGain(bandIndex: Int, gainDb: Float) {
        val eqState = equalizer.setBandGain(bandIndex, gainDb)
        _uiState.update { it.copy(equalizerState = eqState) }
        applyDspNow()
        persistNow()
    }

    fun applyEqPreset(presetId: String) {
        val eqState = equalizer.applyPreset(presetId)
        _uiState.update { it.copy(equalizerState = eqState) }
        applyDspNow()
        persistNow()
    }

    fun saveCustomEqPreset(name: String) {
        equalizer.saveCustomPreset(name)
        _uiState.update {
            it.copy(
                equalizerState = equalizer.state,
                bannerMessage = "Saved custom EQ preset \"$name\""
            )
        }
        persistNow()
    }

    fun deleteCustomEqPreset(presetId: String) {
        val eqState = equalizer.deleteCustomPreset(presetId)
        _uiState.update { it.copy(equalizerState = eqState) }
        persistNow()
    }

    fun setReplayGainMode(mode: ReplayGainMode) {
        _uiState.update {
            it.copy(replayGainSettings = it.replayGainSettings.copy(mode = mode))
        }
        applyDspNow()
        persistNow()
    }

    fun setReplayGainPreventClipping(prevent: Boolean) {
        _uiState.update {
            it.copy(replayGainSettings = it.replayGainSettings.copy(preventClipping = prevent))
        }
        applyDspNow()
        persistNow()
    }

    fun setReplayGainPreampDb(preampDb: Float) {
        _uiState.update {
            it.copy(replayGainSettings = it.replayGainSettings.copy(preampWithRgDb = preampDb.coerceIn(-12f, 12f)))
        }
        applyDspNow()
        persistNow()
    }

    private fun applyDspNow() {
        val track = queue.state.currentTrack
        recomputeAndApplyDsp(track)
    }

    private fun recomputeAndApplyDsp(track: Track?) {
        playerBridge.applyEqualizer(equalizer)
        val rgResult = ReplayGainCalculator.calculate(
            tags = track?.replayGain ?: ReplayGainTags(),
            settings = _uiState.value.replayGainSettings,
            isShuffled = queue.state.isShuffled,
            additionalHeadroomDb = equalizer.state.effectivePreampDb
        )
        playerBridge.applyReplayGain(rgResult)
        _uiState.update { it.copy(replayGainResult = rgResult) }
    }

    // --- Playlists & M3U8 ---

    fun exportPlaylistToM3u8(playlist: Playlist): String {
        val text = M3u8Codec.export(playlist.name, playlist.tracks)
        _uiState.update { it.copy(lastExportedM3u8 = text) }
        return text
    }

    fun exportCurrentQueueToM3u8(name: String = "Active Queue"): String {
        val text = M3u8Codec.export(name, queue.state.orderedTracks)
        _uiState.update { it.copy(lastExportedM3u8 = text) }
        return text
    }

    fun importM3u8Playlist(rawContent: String, fallbackName: String = "Imported M3U8"): Playlist? {
        val parsed = M3u8Codec.parse(rawContent, fallbackName = fallbackName)
        if (parsed.entries.isEmpty()) {
            _uiState.update { it.copy(bannerMessage = "No valid track entries found in M3U8 content.") }
            return null
        }
        val knownByUri = _uiState.value.tracks.associateBy { it.uri }
        val resolvedTracks = M3u8Codec.toTracks(parsed).map { imported ->
            knownByUri[imported.uri] ?: imported
        }
        val playlist = Playlist(
            id = "pl-m3u8-${System.currentTimeMillis()}",
            name = parsed.name,
            tracks = resolvedTracks
        )
        _uiState.update {
            it.copy(
                playlists = it.playlists + playlist,
                bannerMessage = "Imported playlist \"${playlist.name}\" (${playlist.tracks.size} tracks)"
            )
        }
        persistNow()
        return playlist
    }

    fun createPlaylistFromQueue(name: String) {
        val tracks = queue.state.orderedTracks
        if (tracks.isEmpty()) return
        val cleanName = name.trim().ifEmpty { "Queue Mix ${_uiState.value.playlists.size + 1}" }
        val playlist = Playlist(
            id = "pl-${System.currentTimeMillis()}",
            name = cleanName,
            tracks = tracks
        )
        _uiState.update {
            it.copy(
                playlists = it.playlists + playlist,
                bannerMessage = "Saved playlist \"$cleanName\""
            )
        }
        persistNow()
    }

    // --- Navidrome / OpenSubsonic & WebDAV Servers ---

    fun saveServer(config: ServerConfig): Boolean {
        val url = config.baseUrl.trim()
        val hasValidScheme = url.startsWith("https://", ignoreCase = true) ||
            url.startsWith("http://", ignoreCase = true)
        val hostPart = url.substringAfter("://", "").substringBefore('/').trim()
        if (!hasValidScheme || hostPart.isEmpty()) {
            _uiState.update { it.copy(bannerMessage = "Enter a valid http:// or https:// server URL") }
            return false
        }
        val cleanConfig = config.copy(
            name = config.name.trim().ifEmpty { hostPart },
            baseUrl = url,
            username = config.username.trim(),
            rootPath = config.rootPath.trim().ifEmpty { "/" }
        )
        _uiState.update { state ->
            val updated = state.servers.filterNot { it.id == cleanConfig.id } + cleanConfig
            state.copy(
                servers = updated,
                bannerMessage = "Saved ${cleanConfig.type.label} server \"${cleanConfig.name}\""
            )
        }
        persistNow()
        return true
    }

    fun deleteServer(serverId: String) {
        _uiState.update { state ->
            state.copy(
                servers = state.servers.filterNot { it.id == serverId },
                serverStatuses = state.serverStatuses - serverId
            )
        }
        persistNow()
    }

    fun testServerConnection(config: ServerConfig) {
        viewModelScope.launch {
            _uiState.update {
                it.copy(serverStatuses = it.serverStatuses + (config.id to "Testing connection..."))
            }
            val status = withContext(ioDispatcher) {
                runCatching {
                    when (config.type) {
                        ServerType.NAVIDROME_SUBSONIC -> {
                            val client = SubsonicClient(
                                SubsonicCredentials(
                                    baseUrl = config.baseUrl,
                                    username = config.username,
                                    password = config.password,
                                    serverId = config.id
                                )
                            )
                            val ping = client.ping()
                            val kind = ping.type ?: "Subsonic"
                            "Connected ($kind ${ping.serverVersion})"
                        }
                        ServerType.WEBDAV -> {
                            val ok = WebDavClient.testConnection(config, transport = webDavTransport)
                            if (ok) "Connected (WebDAV ready)" else "WebDAV returned non-2xx status"
                        }
                    }
                }.getOrElse { err ->
                    "Connection failed: ${sanitizeErrorMessage(err.message ?: err.javaClass.simpleName)}"
                }
            }
            _uiState.update {
                it.copy(serverStatuses = it.serverStatuses + (config.id to status))
            }
        }
    }

    /**
     * Synchronizes remote tracks for both Navidrome/OpenSubsonic (getAlbumList2 + getAlbum)
     * and WebDAV (RFC 4918 PROPFIND recursive audio directory discovery).
     */
    fun syncServer(config: ServerConfig) {
        viewModelScope.launch {
            val startMsg = when (config.type) {
                ServerType.NAVIDROME_SUBSONIC -> "Syncing Subsonic albums..."
                ServerType.WEBDAV -> "Syncing WebDAV directory via PROPFIND..."
            }
            _uiState.update {
                it.copy(serverStatuses = it.serverStatuses + (config.id to startMsg))
            }
            val result = withContext(ioDispatcher) {
                runCatching {
                    when (config.type) {
                        ServerType.NAVIDROME_SUBSONIC -> {
                            val client = SubsonicClient(
                                SubsonicCredentials(
                                    baseUrl = config.baseUrl,
                                    username = config.username,
                                    password = config.password,
                                    serverId = config.id
                                )
                            )
                            val albums = client.getAlbumList2(type = "newest", size = 20)
                            albums.flatMap { alb ->
                                runCatching { client.getAlbum(alb.id).tracks }.getOrDefault(emptyList())
                            }
                        }
                        ServerType.WEBDAV -> {
                            WebDavClient.syncAudioTracks(config = config, transport = webDavTransport)
                        }
                    }
                }
            }
            result.onSuccess { remoteTracks ->
                _uiState.update { state ->
                    val retained = state.tracks.filterNot { it.serverId == config.id }
                    val merged = (retained + remoteTracks).distinctBy { it.uri }
                    state.copy(
                        tracks = merged,
                        serverStatuses = state.serverStatuses + (config.id to "Synced ${remoteTracks.size} tracks"),
                        bannerMessage = "Synced ${remoteTracks.size} tracks from ${config.name}"
                    )
                }
                persistNow()
            }.onFailure { err ->
                _uiState.update { state ->
                    state.copy(
                        serverStatuses = state.serverStatuses + (config.id to "Sync failed: ${sanitizeErrorMessage(err.message ?: "error")}")
                    )
                }
            }
        }
    }

    fun syncSubsonicServer(config: ServerConfig) = syncServer(config)

    private fun sanitizeErrorMessage(raw: String): String =
        raw.replace(Regex("""([?&](?:p|t|s|password|token)=)[^&\s]+""", RegexOption.IGNORE_CASE), "$1***")
            .replace(Regex("""(https?://[^:\s/]+:)[^@\s/]+@""", RegexOption.IGNORE_CASE), "$1***@")

    override fun onCleared() {
        super.onCleared()
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        playerBridge.release()
    }

    class Factory(private val appContext: Context) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            val appCtx = appContext.applicationContext
            val persistence = WaveLocalPersistence(appCtx)
            val serviceBridge = WavePlaybackHost.createServiceBridge(appCtx)
            return WaveLocalViewModel(
                playerBridge = serviceBridge,
                stateStore = persistence,
                registerWithPlaybackHost = true
            ) as T
        }
    }
}
