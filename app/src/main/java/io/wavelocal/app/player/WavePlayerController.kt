package io.wavelocal.app.player

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.audiofx.Equalizer
import androidx.core.net.toUri
import io.wavelocal.core.EqualizerEngine
import io.wavelocal.core.ReplayGainResult
import io.wavelocal.core.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class PlayerPlaybackState(
    val activeTrack: Track? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val isHardwareAudioAttached: Boolean = false,
    val hardwareEqBandCount: Int = 0,
    val appliedVolumeLinear: Float = 1.0f,
    val isDucked: Boolean = false,
    val statusMessage: String? = null
)

interface PlayerBridge {
    val playbackState: StateFlow<PlayerPlaybackState>
    fun loadAndPlay(track: Track, autoPlay: Boolean = true)
    fun play()
    fun pause()
    fun stop()
    fun seekTo(positionMs: Long)
    fun applyEqualizer(engine: EqualizerEngine)
    fun applyReplayGain(result: ReplayGainResult)
    fun setDuckMultiplier(multiplier: Float) = Unit
    fun release()
}

/**
 * Android MediaPlayer + android.media.audiofx.Equalizer playback engine hosted inside
 * [WavePlaybackService]. Supports local files, MediaStore content:// URIs, OpenSubsonic
 * streams, and Basic-Auth-authenticated WebDAV streams, with ReplayGain + AudioFocus
 * ducking gain coupling and honest error reporting when a media source is unreachable.
 */
class WavePlayerController(
    private val context: Context?,
    private val onTrackCompleted: () -> Unit = {},
    private val onRequestAudioFocus: () -> Boolean = { true },
    private val onAbandonAudioFocus: () -> Unit = {},
    private val requestHeadersProvider: (Track) -> Map<String, String> = { emptyMap() }
) : PlayerBridge {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _playbackState = MutableStateFlow(PlayerPlaybackState())
    override val playbackState: StateFlow<PlayerPlaybackState> = _playbackState.asStateFlow()

    private var mediaPlayer: MediaPlayer? = null
    private var hardwareEqualizer: Equalizer? = null
    private var lastEqEngine: EqualizerEngine? = null
    private var currentGainLinear: Float = 1.0f
    private var duckMultiplier: Float = 1.0f
    private var progressJob: Job? = null
    private var prepareJob: Job? = null

    private fun effectiveVolume(): Float = (currentGainLinear * duckMultiplier).coerceIn(0.0f, 1.0f)

    override fun loadAndPlay(track: Track, autoPlay: Boolean) {
        prepareJob?.cancel()
        progressJob?.cancel()
        releasePlayerOnly()

        val ctx = context
        if (ctx == null || !isResolvableMediaSource(track.uri)) {
            _playbackState.value = PlayerPlaybackState(
                activeTrack = track,
                isPlaying = false,
                positionMs = 0L,
                durationMs = track.durationMs.coerceAtLeast(0L),
                isHardwareAudioAttached = false,
                hardwareEqBandCount = 0,
                appliedVolumeLinear = effectiveVolume(),
                isDucked = duckMultiplier < 0.99f,
                statusMessage = "Audio file not accessible: ${track.title}"
            )
            return
        }

        if (autoPlay && !onRequestAudioFocus()) {
            _playbackState.value = PlayerPlaybackState(
                activeTrack = track,
                isPlaying = false,
                positionMs = 0L,
                durationMs = track.durationMs.coerceAtLeast(0L),
                appliedVolumeLinear = effectiveVolume(),
                isDucked = duckMultiplier < 0.99f,
                statusMessage = "Waiting for audio focus"
            )
            return
        }

        _playbackState.value = PlayerPlaybackState(
            activeTrack = track,
            isPlaying = false,
            positionMs = 0L,
            durationMs = track.durationMs.coerceAtLeast(1_000L),
            isHardwareAudioAttached = false,
            hardwareEqBandCount = 0,
            appliedVolumeLinear = effectiveVolume(),
            isDucked = duckMultiplier < 0.99f,
            statusMessage = "Loading audio stream..."
        )
        prepareJob = scope.launch {
            val prepared = withContext(Dispatchers.IO) {
                tryPrepareMediaPlayer(ctx, track, autoPlay)
            }
            if (!isActive) return@launch
            if (prepared) {
                startProgressLoop()
            } else {
                onAbandonAudioFocus()
                _playbackState.value = PlayerPlaybackState(
                    activeTrack = track,
                    isPlaying = false,
                    positionMs = 0L,
                    durationMs = track.durationMs.coerceAtLeast(0L),
                    isHardwareAudioAttached = false,
                    hardwareEqBandCount = 0,
                    appliedVolumeLinear = effectiveVolume(),
                    isDucked = duckMultiplier < 0.99f,
                    statusMessage = "Unable to decode or reach audio stream for ${track.title}"
                )
            }
        }
    }

    override fun play() {
        val current = _playbackState.value
        val track = current.activeTrack ?: return
        val mp = mediaPlayer
        if (mp == null || !current.isHardwareAudioAttached) {
            loadAndPlay(track, autoPlay = true)
            return
        }
        if (!onRequestAudioFocus()) {
            _playbackState.update { it.copy(isPlaying = false, statusMessage = "Audio focus unavailable") }
            return
        }
        val vol = effectiveVolume()
        runCatching {
            mp.setVolume(vol, vol)
            mp.start()
        }
        _playbackState.update { it.copy(isPlaying = true, statusMessage = null) }
        startProgressLoop()
    }

    override fun pause() {
        runCatching {
            if (mediaPlayer?.isPlaying == true) {
                mediaPlayer?.pause()
            }
        }
        _playbackState.update { it.copy(isPlaying = false) }
    }

    override fun stop() {
        prepareJob?.cancel()
        progressJob?.cancel()
        releasePlayerOnly()
        onAbandonAudioFocus()
        _playbackState.update {
            it.copy(
                isPlaying = false,
                positionMs = 0L,
                isHardwareAudioAttached = false,
                hardwareEqBandCount = 0,
                isDucked = false,
                statusMessage = null
            )
        }
    }

    override fun seekTo(positionMs: Long) {
        val duration = _playbackState.value.durationMs.coerceAtLeast(1L)
        val clamped = positionMs.coerceIn(0L, duration)
        runCatching { mediaPlayer?.seekTo(clamped.toInt()) }
        _playbackState.update { it.copy(positionMs = clamped) }
    }

    override fun applyEqualizer(engine: EqualizerEngine) {
        lastEqEngine = engine
        val eq = hardwareEqualizer ?: return
        runCatching {
            eq.enabled = engine.state.enabled
            val bandCount = eq.numberOfBands.toInt()
            if (bandCount <= 0) return
            val range = eq.bandLevelRange
            val minMb = range[0].toInt()
            val maxMb = range[1].toInt()
            val centerFreqsHz = (0 until bandCount).map { idx ->
                (eq.getCenterFreq(idx.toShort()) / 1000).coerceAtLeast(20)
            }
            val mappedLevels = engine.mapToDeviceBands(centerFreqsHz, minMb, maxMb)
            mappedLevels.forEachIndexed { idx, levelMb ->
                eq.setBandLevel(idx.toShort(), levelMb)
            }
        }
    }

    override fun applyReplayGain(result: ReplayGainResult) {
        currentGainLinear = result.linearGain.coerceIn(0.0f, 1.0f)
        val vol = effectiveVolume()
        runCatching {
            mediaPlayer?.setVolume(vol, vol)
        }
        _playbackState.update { it.copy(appliedVolumeLinear = vol) }
    }

    override fun setDuckMultiplier(multiplier: Float) {
        duckMultiplier = multiplier.coerceIn(0.05f, 1.0f)
        val vol = effectiveVolume()
        runCatching {
            mediaPlayer?.setVolume(vol, vol)
        }
        _playbackState.update {
            it.copy(
                appliedVolumeLinear = vol,
                isDucked = duckMultiplier < 0.99f
            )
        }
    }

    override fun release() {
        prepareJob?.cancel()
        progressJob?.cancel()
        releasePlayerOnly()
        onAbandonAudioFocus()
        scope.cancel()
    }

    private fun tryPrepareMediaPlayer(ctx: Context, track: Track, autoPlay: Boolean): Boolean {
        return try {
            val vol = effectiveVolume()
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .build()
                )
                val uri = track.uri
                val headers = requestHeadersProvider(track)
                when {
                    uri.startsWith("content://") -> setDataSource(ctx, uri.toUri())
                    uri.startsWith("http://") || uri.startsWith("https://") -> {
                        if (headers.isNotEmpty()) {
                            setDataSource(ctx, uri.toUri(), headers)
                        } else {
                            setDataSource(uri)
                        }
                    }
                    else -> setDataSource(uri)
                }
                setVolume(vol, vol)
                setOnCompletionListener {
                    _playbackState.update { it.copy(isPlaying = false, positionMs = it.durationMs) }
                    onTrackCompleted()
                }
                setOnErrorListener { _, _, _ ->
                    _playbackState.update {
                        it.copy(isPlaying = false, statusMessage = "Playback error for ${track.title}")
                    }
                    true
                }
                prepare()
            }

            mediaPlayer = mp
            attachHardwareEqualizer(mp.audioSessionId)
            if (autoPlay) mp.start()

            val resolvedDuration = mp.duration.takeIf { it > 0 }?.toLong() ?: track.durationMs
            _playbackState.value = PlayerPlaybackState(
                activeTrack = track,
                isPlaying = autoPlay,
                positionMs = 0L,
                durationMs = resolvedDuration,
                isHardwareAudioAttached = true,
                hardwareEqBandCount = hardwareEqualizer?.numberOfBands?.toInt() ?: 0,
                appliedVolumeLinear = vol,
                isDucked = duckMultiplier < 0.99f,
                statusMessage = null
            )
            true
        } catch (_: Exception) {
            releasePlayerOnly()
            false
        }
    }

    private fun attachHardwareEqualizer(audioSessionId: Int) {
        runCatching {
            hardwareEqualizer?.release()
            val eq = Equalizer(0, audioSessionId)
            hardwareEqualizer = eq
            lastEqEngine?.let { applyEqualizer(it) }
        }
    }

    private fun isResolvableMediaSource(uri: String): Boolean {
        return when {
            uri.startsWith("content://") -> true
            uri.startsWith("http://") || uri.startsWith("https://") -> true
            uri.startsWith("/") -> File(uri).exists()
            else -> false
        }
    }

    private fun startProgressLoop() {
        progressJob?.cancel()
        progressJob = scope.launch {
            while (isActive) {
                delay(500L)
                val state = _playbackState.value
                if (!state.isPlaying) continue

                val mp = mediaPlayer
                if (mp != null && state.isHardwareAudioAttached) {
                    val pos = runCatching { mp.currentPosition.toLong() }.getOrDefault(state.positionMs)
                    _playbackState.update { it.copy(positionMs = pos.coerceAtLeast(0L)) }
                }
            }
        }
    }

    private fun releasePlayerOnly() {
        runCatching { hardwareEqualizer?.release() }
        hardwareEqualizer = null
        runCatching {
            mediaPlayer?.stop()
            mediaPlayer?.release()
        }
        mediaPlayer = null
    }
}
