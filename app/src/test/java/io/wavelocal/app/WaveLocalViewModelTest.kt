package io.wavelocal.app

import io.wavelocal.app.data.InMemoryKeyValueBacking
import io.wavelocal.app.data.InMemoryWaveStateStore
import io.wavelocal.app.data.SoftwareAesGcmCipher
import io.wavelocal.app.data.WaveLocalCatalog
import io.wavelocal.app.data.WaveLocalPersistence
import io.wavelocal.app.player.PlayerBridge
import io.wavelocal.app.player.PlayerPlaybackState
import io.wavelocal.app.player.WaveMediaActionReceiver
import io.wavelocal.app.player.WaveMediaNotificationHelper
import io.wavelocal.app.player.WavePlaybackHost
import io.wavelocal.app.player.WavePlaybackService
import io.wavelocal.app.viewmodel.WaveLocalViewModel
import io.wavelocal.core.AudioFocusChange
import io.wavelocal.core.AudioFormat
import io.wavelocal.core.EqualizerEngine
import io.wavelocal.core.ReplayGainMode
import io.wavelocal.core.ReplayGainResult
import io.wavelocal.core.ReplayGainTags
import io.wavelocal.core.RepeatMode
import io.wavelocal.core.ServerConfig
import io.wavelocal.core.ServerType
import io.wavelocal.core.Track
import io.wavelocal.core.TrackSource
import io.wavelocal.core.WebDavHttpResponse
import io.wavelocal.core.WebDavTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

private class FakePlayerBridge : PlayerBridge {
    private val _playbackState = MutableStateFlow(PlayerPlaybackState())
    override val playbackState: StateFlow<PlayerPlaybackState> = _playbackState.asStateFlow()

    var lastAppliedEqEnabled: Boolean = true
    var lastReplayGain: ReplayGainResult? = null
    var stopCalls: Int = 0

    override fun loadAndPlay(track: Track, autoPlay: Boolean) {
        _playbackState.value = PlayerPlaybackState(
            activeTrack = track,
            isPlaying = autoPlay,
            positionMs = 0L,
            durationMs = track.durationMs
        )
    }

    override fun play() {
        _playbackState.update { it.copy(isPlaying = true) }
    }

    override fun pause() {
        _playbackState.update { it.copy(isPlaying = false) }
    }

    override fun stop() {
        stopCalls++
        _playbackState.update { it.copy(isPlaying = false, positionMs = 0L) }
    }

    override fun seekTo(positionMs: Long) {
        _playbackState.update { it.copy(positionMs = positionMs) }
    }

    override fun applyEqualizer(engine: EqualizerEngine) {
        lastAppliedEqEnabled = engine.state.enabled
    }

    override fun applyReplayGain(result: ReplayGainResult) {
        lastReplayGain = result
    }

    override fun release() = Unit
}

@OptIn(ExperimentalCoroutinesApi::class)
class WaveLocalViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    private fun sampleTracks(): List<Track> = listOf(
        Track(
            id = "t-1",
            title = "Midnight Resonator",
            artist = "Aether Ensemble",
            album = "Glass Harmonics",
            albumId = "alb-glass",
            trackNumber = 1,
            year = 2024,
            durationMs = 246_000L,
            uri = "content://media/external/audio/media/101",
            format = AudioFormat.FLAC,
            sampleRateHz = 96_000,
            bitDepth = 24,
            replayGain = ReplayGainTags(trackGainDb = -6.8f, trackPeak = 0.98f, albumGainDb = -6.1f, albumPeak = 0.99f),
            source = TrackSource.LOCAL
        ),
        Track(
            id = "t-2",
            title = "Signal & Echo",
            artist = "Kuroda Lab",
            album = "Tokyo Tape",
            albumId = "alb-tokyo",
            trackNumber = 1,
            year = 2025,
            durationMs = 218_000L,
            uri = "content://media/external/audio/media/102",
            format = AudioFormat.MP3,
            sampleRateHz = 48_000,
            bitrateKbps = 320,
            replayGain = ReplayGainTags(trackGainDb = -4.0f, trackPeak = 0.95f),
            source = TrackSource.LOCAL
        )
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        WavePlaybackHost.attachTransportDelegate(null)
        Dispatchers.resetMain()
    }

    @Test
    fun `first launch uses clean honest empty state without broken placeholder tracks`() = runTest {
        assertTrue(WaveLocalCatalog.starterTracks().isEmpty())
        assertTrue(WaveLocalCatalog.starterServers().isEmpty())
        assertTrue(WaveLocalCatalog.starterPlaylists().isEmpty())

        val bridge = FakePlayerBridge()
        val vm = WaveLocalViewModel(
            playerBridge = bridge,
            ioDispatcher = testDispatcher,
            stateStore = InMemoryWaveStateStore()
        )
        advanceUntilIdle()

        assertTrue(vm.uiState.value.tracks.isEmpty())
        assertTrue(vm.uiState.value.servers.isEmpty())
        assertTrue(vm.uiState.value.playlists.isEmpty())
        assertFalse(vm.uiState.value.playbackState.isPlaying)

        vm.togglePlayPause()
        vm.nextTrack(userInitiated = true)
        vm.previousTrack()
        assertFalse(vm.uiState.value.playbackState.isPlaying)
    }

    @Test
    fun `controls playback queue, lossless filter, 10-band EQ, ReplayGain, and sleep timer`() = runTest {
        val bridge = FakePlayerBridge()
        val vm = WaveLocalViewModel(
            playerBridge = bridge,
            ioDispatcher = testDispatcher,
            initialTracks = sampleTracks()
        )
        advanceUntilIdle()

        val initial = vm.uiState.value
        assertEquals(2, initial.tracks.size)
        assertNotNull(initial.queueState.currentTrack)

        vm.setLosslessOnly(true)
        assertEquals(1, vm.uiState.value.filteredTracks.size)
        assertTrue(vm.uiState.value.filteredTracks.all { it.isLossless })

        vm.applyEqPreset("bass_boost")
        assertEquals("bass_boost", vm.uiState.value.equalizerState.activePresetId)
        vm.setReplayGainMode(ReplayGainMode.ALBUM)
        assertEquals(ReplayGainMode.ALBUM, vm.uiState.value.replayGainSettings.mode)
        assertNotNull(bridge.lastReplayGain)

        val firstId = vm.uiState.value.queueState.currentTrack?.id
        vm.nextTrack(userInitiated = true)
        advanceUntilIdle()
        val secondId = vm.uiState.value.queueState.currentTrack?.id
        assertFalse(firstId == secondId)

        vm.toggleShuffle(seed = 123L)
        assertTrue(vm.uiState.value.queueState.isShuffled)
        assertEquals(secondId, vm.uiState.value.queueState.currentTrack?.id)

        // Countdown sleep timer expires and pauses active playback
        vm.setSleepTimerMinutes(1)
        assertTrue(vm.uiState.value.queueState.sleepTimer.isActive)
        assertFalse(vm.stepSleepTimerMs(30_000L))
        assertTrue(vm.uiState.value.playbackState.isPlaying)
        assertTrue(vm.stepSleepTimerMs(30_000L))
        advanceUntilIdle()
        assertFalse(vm.uiState.value.playbackState.isPlaying)
    }

    @Test
    fun `WaveLocalPersistence round-trips servers with AES-GCM encrypted passwords, playlists, EQ, ReplayGain, and queue`() = runTest {
        val stateBacking = InMemoryKeyValueBacking()
        val credBacking = InMemoryKeyValueBacking()
        val cipher = SoftwareAesGcmCipher()
        val persistence = WaveLocalPersistence(stateBacking, credBacking, cipher)

        val bridge1 = FakePlayerBridge()
        val vm1 = WaveLocalViewModel(
            playerBridge = bridge1,
            ioDispatcher = testDispatcher,
            stateStore = persistence,
            initialTracks = sampleTracks()
        )
        advanceUntilIdle()

        val srv = ServerConfig(
            id = "srv-nav",
            name = "Home Navidrome",
            type = ServerType.NAVIDROME_SUBSONIC,
            baseUrl = "https://music.example.test",
            username = "admin",
            password = "top-secret-password-42"
        )
        assertTrue(vm1.saveServer(srv))
        vm1.setEqBandGain(0, 4.5f)
        vm1.saveCustomEqPreset("Studio Warm")
        vm1.setReplayGainMode(ReplayGainMode.ALBUM)
        vm1.createPlaylistFromQueue("Favorites")
        vm1.cycleRepeatMode()
        vm1.nextTrack(userInitiated = true)
        advanceUntilIdle()

        // Verify password is NEVER stored in plaintext in either backing store
        val allStateText = stateBacking.map.values.joinToString("\n")
        val allCredText = credBacking.map.values.joinToString("\n")
        assertFalse("State JSON must not contain plaintext password", allStateText.contains("top-secret-password-42"))
        assertFalse("Credential store must not contain plaintext password", allCredText.contains("top-secret-password-42"))
        assertTrue("Credential store must contain AES-GCM ciphertext", allCredText.contains("v1:gcm:"))

        // Recreate ViewModel from same persistence store (simulating app cold restart)
        val bridge2 = FakePlayerBridge()
        val vm2 = WaveLocalViewModel(
            playerBridge = bridge2,
            ioDispatcher = testDispatcher,
            stateStore = persistence
        )
        advanceUntilIdle()

        val restored = vm2.uiState.value
        assertEquals(1, restored.servers.size)
        assertEquals("top-secret-password-42", restored.servers.first().password)
        assertEquals(1, restored.playlists.size)
        assertEquals("Favorites", restored.playlists.first().name)
        assertEquals("custom-studio-warm", restored.equalizerState.activePresetId)
        assertTrue(restored.equalizerState.customPresets.any { it.name == "Studio Warm" })
        assertEquals(4.5f, restored.equalizerState.bands[0].gainDb, 0.01f)
        assertEquals(ReplayGainMode.ALBUM, restored.replayGainSettings.mode)
        assertEquals(RepeatMode.ALL, restored.queueState.repeatMode)
        assertEquals("t-2", restored.queueState.currentTrack?.id)
    }

    @Test
    fun `syncServer executes real WebDAV PROPFIND sync instead of OPTIONS testConnection`() = runTest {
        var optionsCalled = false
        var propfindCalled = false
        val fakeTransport = object : WebDavTransport {
            override fun options(url: String, authHeader: String?): Int {
                optionsCalled = true
                return 200
            }

            override fun propfind(url: String, authHeader: String?, depth: Int): WebDavHttpResponse {
                propfindCalled = true
                val xml = """
                    <?xml version="1.0" encoding="utf-8"?>
                    <D:multistatus xmlns:D="DAV:">
                      <D:response>
                        <D:href>/dav/Jazz/01%20-%20Blue%20Note.flac</D:href>
                        <D:propstat><D:prop><D:getcontentlength>18500000</D:getcontentlength></D:prop></D:propstat>
                      </D:response>
                      <D:response>
                        <D:href>/dav/Jazz/cover.jpg</D:href>
                        <D:propstat><D:prop><D:getcontentlength>54000</D:getcontentlength></D:prop></D:propstat>
                      </D:response>
                    </D:multistatus>
                """.trimIndent()
                return WebDavHttpResponse(207, xml)
            }
        }

        val store = InMemoryWaveStateStore()
        val vm = WaveLocalViewModel(
            playerBridge = FakePlayerBridge(),
            ioDispatcher = testDispatcher,
            stateStore = store,
            webDavTransport = fakeTransport
        )
        val webDavServer = ServerConfig(
            id = "srv-dav-1",
            name = "NAS Lossless",
            type = ServerType.WEBDAV,
            baseUrl = "https://nas.internal/dav",
            username = "listener",
            password = "pw",
            rootPath = "/Jazz"
        )
        vm.saveServer(webDavServer)
        vm.syncServer(webDavServer)
        advanceUntilIdle()

        assertTrue("WebDAV sync MUST call PROPFIND", propfindCalled)
        assertFalse("WebDAV sync MUST NOT redirect to OPTIONS testConnection", optionsCalled)
        assertEquals(1, vm.uiState.value.tracks.size)
        val synced = vm.uiState.value.tracks.first()
        assertEquals("Blue Note", synced.title)
        assertEquals(TrackSource.WEBDAV, synced.source)
        assertEquals("https://nas.internal/dav/Jazz/cover.jpg", synced.coverArtId)
        assertEquals("Synced 1 tracks", vm.uiState.value.serverStatuses["srv-dav-1"])
    }

    @Test
    fun `notification actions and MediaSession callbacks control ViewModel playback and queue`() = runTest {
        val bridge = FakePlayerBridge()
        val vm = WaveLocalViewModel(
            playerBridge = bridge,
            ioDispatcher = testDispatcher,
            registerWithPlaybackHost = true,
            initialTracks = sampleTracks()
        )
        advanceUntilIdle()

        // Supported receiver actions include all 4 controls
        assertTrue(WaveMediaNotificationHelper.ACTION_PLAY_PAUSE in WaveMediaActionReceiver.SUPPORTED_ACTIONS)
        assertTrue(WaveMediaNotificationHelper.ACTION_NEXT in WaveMediaActionReceiver.SUPPORTED_ACTIONS)
        assertTrue(WaveMediaNotificationHelper.ACTION_PREV in WaveMediaActionReceiver.SUPPORTED_ACTIONS)
        assertTrue(WaveMediaNotificationHelper.ACTION_STOP in WaveMediaActionReceiver.SUPPORTED_ACTIONS)

        // PLAY_PAUSE starts playback
        WavePlaybackHost.handleControlAction(WaveMediaNotificationHelper.ACTION_PLAY_PAUSE)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.playbackState.isPlaying)

        // NEXT advances track
        WavePlaybackHost.handleControlAction(WaveMediaNotificationHelper.ACTION_NEXT)
        advanceUntilIdle()
        assertEquals("t-2", vm.uiState.value.queueState.currentTrack?.id)

        // MediaSession seek & pause
        WavePlaybackHost.handleMediaSessionSeek(15_000L)
        advanceUntilIdle()
        assertEquals(15_000L, vm.uiState.value.playbackState.positionMs)

        WavePlaybackHost.handleMediaSessionPause()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.playbackState.isPlaying)

        // PREV while > 3s restarts track at 0ms, then second PREV returns to track 1
        WavePlaybackHost.handleControlAction(WaveMediaNotificationHelper.ACTION_PREV)
        advanceUntilIdle()
        assertEquals(0L, vm.uiState.value.playbackState.positionMs)

        WavePlaybackHost.handleControlAction(WaveMediaNotificationHelper.ACTION_PREV)
        advanceUntilIdle()
        assertEquals("t-1", vm.uiState.value.queueState.currentTrack?.id)

        // STOP stops playback cleanly
        WavePlaybackHost.handleControlAction(WaveMediaNotificationHelper.ACTION_STOP)
        advanceUntilIdle()
        assertFalse(vm.uiState.value.playbackState.isPlaying)
        assertEquals(1, bridge.stopCalls)

        // Verify AudioFocus & PlaybackState mapping helpers
        assertEquals(AudioFocusChange.GAIN, WavePlaybackService.mapAudioFocusChange(android.media.AudioManager.AUDIOFOCUS_GAIN))
        assertEquals(AudioFocusChange.LOSS, WavePlaybackService.mapAudioFocusChange(android.media.AudioManager.AUDIOFOCUS_LOSS))
        assertEquals(
            AudioFocusChange.LOSS_TRANSIENT_CAN_DUCK,
            WavePlaybackService.mapAudioFocusChange(android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        )
    }
}
