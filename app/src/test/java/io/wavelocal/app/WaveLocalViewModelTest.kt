package io.wavelocal.app

import io.wavelocal.app.player.PlayerBridge
import io.wavelocal.app.player.PlayerPlaybackState
import io.wavelocal.app.viewmodel.WaveLocalViewModel
import io.wavelocal.core.EqualizerEngine
import io.wavelocal.core.ReplayGainMode
import io.wavelocal.core.ReplayGainResult
import io.wavelocal.core.ServerConfig
import io.wavelocal.core.ServerType
import io.wavelocal.core.Track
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

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `controls playback queue, lossless filter, 10-band EQ, and ReplayGain`() = runTest {
        val bridge = FakePlayerBridge()
        val vm = WaveLocalViewModel(playerBridge = bridge, ioDispatcher = testDispatcher)
        advanceUntilIdle()

        val initial = vm.uiState.value
        assertTrue(initial.tracks.isNotEmpty())
        assertNotNull(initial.queueState.currentTrack)

        // Filter to lossless tracks only
        vm.setLosslessOnly(true)
        assertTrue(vm.uiState.value.filteredTracks.all { it.isLossless })

        // Apply Bass Boost EQ preset & toggle ReplayGain mode
        vm.applyEqPreset("bass_boost")
        assertEquals("bass_boost", vm.uiState.value.equalizerState.activePresetId)
        vm.setReplayGainMode(ReplayGainMode.ALBUM)
        assertEquals(ReplayGainMode.ALBUM, vm.uiState.value.replayGainSettings.mode)
        assertNotNull(bridge.lastReplayGain)

        // Advance next track and shuffle
        val firstId = vm.uiState.value.queueState.currentTrack?.id
        vm.nextTrack(userInitiated = true)
        advanceUntilIdle()
        val secondId = vm.uiState.value.queueState.currentTrack?.id
        assertFalse(firstId == secondId)

        vm.toggleShuffle(seed = 123L)
        assertTrue(vm.uiState.value.queueState.isShuffled)
        assertEquals(secondId, vm.uiState.value.queueState.currentTrack?.id)
    }

    @Test
    fun `imports and exports M3U8 playlists and manages server configs safely`() = runTest {
        val bridge = FakePlayerBridge()
        val vm = WaveLocalViewModel(playerBridge = bridge, ioDispatcher = testDispatcher)
        advanceUntilIdle()

        val exported = vm.exportCurrentQueueToM3u8("Studio Session")
        assertTrue(exported.startsWith("#EXTM3U"))
        assertTrue(exported.contains("#PLAYLIST:Studio Session"))

        val beforeCount = vm.uiState.value.playlists.size
        val imported = vm.importM3u8Playlist(exported, "Fallback")
        assertNotNull(imported)
        assertEquals(beforeCount + 1, vm.uiState.value.playlists.size)

        val srv = ServerConfig(
            id = "srv-test",
            name = "My Navidrome",
            type = ServerType.NAVIDROME_SUBSONIC,
            baseUrl = "https://music.example.test",
            username = "admin",
            password = "top-secret-password"
        )
        vm.saveServer(srv)
        assertTrue(vm.uiState.value.servers.any { it.id == "srv-test" })
        assertFalse(srv.toString().contains("top-secret-password"))

        vm.deleteServer("srv-test")
        assertFalse(vm.uiState.value.servers.any { it.id == "srv-test" })
    }
}
