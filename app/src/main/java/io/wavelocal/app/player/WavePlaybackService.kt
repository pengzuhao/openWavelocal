package io.wavelocal.app.player

import android.annotation.SuppressLint
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Binder
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import io.wavelocal.app.data.CoverArtLoader
import io.wavelocal.core.AudioFocusAction
import io.wavelocal.core.AudioFocusChange
import io.wavelocal.core.AudioFocusState
import io.wavelocal.core.AudioFocusStateMachine
import io.wavelocal.core.EqualizerEngine
import io.wavelocal.core.ReplayGainResult
import io.wavelocal.core.ServerConfig
import io.wavelocal.core.Track
import io.wavelocal.core.TrackSource
import io.wavelocal.core.WebDavClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Callback interface registered by [io.wavelocal.app.viewmodel.WaveLocalViewModel] so
 * MediaSession (Bluetooth AVRCP / lockscreen) and notification buttons drive the queue directly.
 */
interface WaveTransportDelegate {
    fun onTogglePlayPause()
    fun onPlay()
    fun onPause()
    fun onNextTrack(userInitiated: Boolean)
    fun onPreviousTrack()
    fun onSeekTo(positionMs: Long)
    fun onStopPlayback()
    fun currentServers(): List<ServerConfig>
}

/**
 * Process-wide playback host bridging [WavePlaybackService], [WavePlayerController],
 * [WaveMediaActionReceiver], and [io.wavelocal.app.viewmodel.WaveLocalViewModel].
 */
object WavePlaybackHost {

    @Volatile
    private var transportDelegate: WaveTransportDelegate? = null

    @Volatile
    private var serviceInstance: WavePlaybackService? = null

    @SuppressLint("StaticFieldLeak")
    @Volatile
    private var controller: WavePlayerController? = null

    private val _playbackState = MutableStateFlow(PlayerPlaybackState())
    val playbackState: StateFlow<PlayerPlaybackState> = _playbackState.asStateFlow()

    private val _serviceRunning = MutableStateFlow(false)
    val serviceRunning: StateFlow<Boolean> = _serviceRunning.asStateFlow()

    private val hostScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var mirrorJob: Job? = null

    fun attachTransportDelegate(delegate: WaveTransportDelegate?) {
        transportDelegate = delegate
    }

    internal fun attachService(service: WavePlaybackService, serviceController: WavePlayerController) {
        val previousFallback = controller
        serviceInstance = service
        controller = serviceController
        if (previousFallback != null && previousFallback !== serviceController) {
            runCatching { previousFallback.release() }
        }
        _serviceRunning.value = true
        mirrorJob?.cancel()
        mirrorJob = hostScope.launch {
            serviceController.playbackState.collect { state ->
                _playbackState.value = state
            }
        }
    }

    internal fun detachService(service: WavePlaybackService) {
        if (serviceInstance === service) {
            serviceInstance = null
            controller = null
            _serviceRunning.value = false
            mirrorJob?.cancel()
            mirrorJob = null
        }
    }

    fun resolveHeadersForTrack(track: Track): Map<String, String> {
        if (track.source != TrackSource.WEBDAV) return emptyMap()
        val server = transportDelegate?.currentServers()?.firstOrNull { it.id == track.serverId }
            ?: return emptyMap()
        if (server.username.isBlank()) return emptyMap()
        if (!WebDavClient.isSameOrigin(server.baseUrl, track.uri)) return emptyMap()
        return mapOf("Authorization" to WebDavClient.buildBasicAuthHeader(server.username, server.password))
    }

    fun currentServers(): List<ServerConfig> = transportDelegate?.currentServers().orEmpty()

    fun handleControlAction(action: String) {
        val delegate = transportDelegate
        when (action) {
            WaveMediaNotificationHelper.ACTION_PLAY_PAUSE -> {
                if (delegate != null) {
                    delegate.onTogglePlayPause()
                } else {
                    val ctrl = controller
                    if (ctrl != null) {
                        if (ctrl.playbackState.value.isPlaying) ctrl.pause() else ctrl.play()
                    }
                }
            }
            WaveMediaNotificationHelper.ACTION_NEXT -> {
                delegate?.onNextTrack(userInitiated = true)
            }
            WaveMediaNotificationHelper.ACTION_PREV -> {
                delegate?.onPreviousTrack()
            }
            WaveMediaNotificationHelper.ACTION_STOP -> {
                if (delegate != null) {
                    delegate.onStopPlayback()
                } else {
                    controller?.stop()
                }
                serviceInstance?.stopForegroundAndSelf()
            }
        }
    }

    fun handleMediaSessionPlay() {
        val delegate = transportDelegate
        if (delegate != null) delegate.onPlay() else controller?.play()
    }

    fun handleMediaSessionPause() {
        val delegate = transportDelegate
        if (delegate != null) delegate.onPause() else controller?.pause()
    }

    fun handleMediaSessionNext() {
        transportDelegate?.onNextTrack(userInitiated = true)
    }

    fun handleMediaSessionPrevious() {
        transportDelegate?.onPreviousTrack()
    }

    fun handleMediaSessionSeek(positionMs: Long) {
        val delegate = transportDelegate
        if (delegate != null) delegate.onSeekTo(positionMs) else controller?.seekTo(positionMs)
    }

    fun handleMediaSessionStop() {
        handleControlAction(WaveMediaNotificationHelper.ACTION_STOP)
    }

    fun handleTrackCompleted() {
        transportDelegate?.onNextTrack(userInitiated = false)
    }

    fun ensureController(appContext: Context): WavePlayerController {
        controller?.let { return it }
        val fallback = WavePlayerController(
            context = appContext.applicationContext,
            onTrackCompleted = { handleTrackCompleted() },
            requestHeadersProvider = { track -> resolveHeadersForTrack(track) }
        )
        controller = fallback
        mirrorJob?.cancel()
        mirrorJob = hostScope.launch {
            fallback.playbackState.collect { state ->
                _playbackState.value = state
            }
        }
        return fallback
    }

    /**
     * PlayerBridge used by [io.wavelocal.app.viewmodel.WaveLocalViewModel] that ensures
     * [WavePlaybackService] is started as a mediaPlayback foreground service when audio plays.
     */
    fun createServiceBridge(appContext: Context): PlayerBridge = WaveServicePlayerBridge(appContext.applicationContext)

    private class WaveServicePlayerBridge(
        private val appContext: Context
    ) : PlayerBridge {

        private var pendingEq: EqualizerEngine? = null
        private var pendingRg: ReplayGainResult? = null

        override val playbackState: StateFlow<PlayerPlaybackState>
            get() = WavePlaybackHost.playbackState

        override fun loadAndPlay(track: Track, autoPlay: Boolean) {
            if (autoPlay) {
                WavePlaybackService.startForPlayback(appContext)
            }
            val ctrl = serviceInstance?.playerController ?: ensureController(appContext)
            pendingEq?.let { ctrl.applyEqualizer(it) }
            pendingRg?.let { ctrl.applyReplayGain(it) }
            ctrl.loadAndPlay(track, autoPlay)
            serviceInstance?.syncSessionAndNotification(ctrl.playbackState.value)
        }

        override fun play() {
            WavePlaybackService.startForPlayback(appContext)
            val ctrl = serviceInstance?.playerController ?: ensureController(appContext)
            ctrl.play()
            serviceInstance?.syncSessionAndNotification(ctrl.playbackState.value)
        }

        override fun pause() {
            val ctrl = serviceInstance?.playerController ?: controller ?: return
            ctrl.pause()
            serviceInstance?.syncSessionAndNotification(ctrl.playbackState.value)
        }

        override fun stop() {
            val ctrl = serviceInstance?.playerController ?: controller
            ctrl?.stop()
            serviceInstance?.stopForegroundAndSelf()
        }

        override fun seekTo(positionMs: Long) {
            val ctrl = serviceInstance?.playerController ?: controller ?: return
            ctrl.seekTo(positionMs)
            serviceInstance?.syncSessionAndNotification(ctrl.playbackState.value)
        }

        override fun applyEqualizer(engine: EqualizerEngine) {
            pendingEq = engine
            val ctrl = serviceInstance?.playerController ?: controller
            ctrl?.applyEqualizer(engine)
        }

        override fun applyReplayGain(result: ReplayGainResult) {
            pendingRg = result
            val ctrl = serviceInstance?.playerController ?: controller
            ctrl?.applyReplayGain(result)
        }

        override fun setDuckMultiplier(multiplier: Float) {
            val ctrl = serviceInstance?.playerController ?: controller
            ctrl?.setDuckMultiplier(multiplier)
        }

        override fun release() {
            // Do NOT kill background playback when Activity/ViewModel is cleared if playing!
            val isPlaying = playbackState.value.isPlaying
            if (!isPlaying) {
                serviceInstance?.stopForegroundAndSelf()
            }
        }
    }
}

/**
 * Foreground mediaPlayback service hosting [WavePlayerController], Android [MediaSession]
 * (lockscreen media card & Bluetooth AVRCP), [AudioManager] AudioFocus lifecycle,
 * and ACTION_AUDIO_BECOMING_NOISY headphone-disconnect protection.
 */
class WavePlaybackService : Service() {

    inner class LocalBinder : Binder() {
        fun getService(): WavePlaybackService = this@WavePlaybackService
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var audioManager: AudioManager
    private lateinit var mediaSession: MediaSession
    private var audioFocusRequest: AudioFocusRequest? = null
    private val focusStateMachine = AudioFocusStateMachine()

    internal lateinit var playerController: WavePlayerController
        private set

    private var noisyReceiverRegistered = false
    private var isInForeground = false
    private var lastLoadedArtKey: String? = null
    private var lastLoadedArtBitmap: Bitmap? = null
    private var artLoadJob: Job? = null

    private val becomingNoisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                WavePlaybackHost.handleMediaSessionPause()
            }
        }
    }

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        val mapped = mapAudioFocusChange(focusChange) ?: return@OnAudioFocusChangeListener
        val isPlaying = playerController.playbackState.value.isPlaying
        when (focusStateMachine.onFocusChanged(mapped, isPlaying)) {
            AudioFocusAction.PAUSE -> {
                playerController.pause()
                syncSessionAndNotification(playerController.playbackState.value)
            }
            AudioFocusAction.DUCK -> {
                playerController.setDuckMultiplier(AudioFocusState.DUCK_VOLUME_MULTIPLIER)
            }
            AudioFocusAction.UNDUCK -> {
                playerController.setDuckMultiplier(1.0f)
            }
            AudioFocusAction.RESUME -> {
                playerController.setDuckMultiplier(1.0f)
                playerController.play()
                syncSessionAndNotification(playerController.playbackState.value)
            }
            AudioFocusAction.UNDUCK_AND_RESUME -> {
                playerController.setDuckMultiplier(1.0f)
                playerController.play()
                syncSessionAndNotification(playerController.playbackState.value)
            }
            AudioFocusAction.NONE -> Unit
        }
    }

    override fun onCreate() {
        super.onCreate()
        WaveMediaNotificationHelper.ensureChannel(this)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager

        mediaSession = MediaSession(this, MEDIA_SESSION_TAG).apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() {
                    WavePlaybackHost.handleMediaSessionPlay()
                }

                override fun onPause() {
                    WavePlaybackHost.handleMediaSessionPause()
                }

                override fun onSkipToNext() {
                    WavePlaybackHost.handleMediaSessionNext()
                }

                override fun onSkipToPrevious() {
                    WavePlaybackHost.handleMediaSessionPrevious()
                }

                override fun onSeekTo(pos: Long) {
                    WavePlaybackHost.handleMediaSessionSeek(pos)
                }

                override fun onStop() {
                    WavePlaybackHost.handleMediaSessionStop()
                }
            })
            isActive = true
        }

        playerController = WavePlayerController(
            context = applicationContext,
            onTrackCompleted = { WavePlaybackHost.handleTrackCompleted() },
            onRequestAudioFocus = { requestPlaybackAudioFocus() },
            onAbandonAudioFocus = { abandonPlaybackAudioFocus() },
            requestHeadersProvider = { track -> WavePlaybackHost.resolveHeadersForTrack(track) }
        )

        WavePlaybackHost.attachService(this, playerController)

        serviceScope.launch {
            playerController.playbackState.collect { state ->
                syncSessionAndNotification(state)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        when (action) {
            ACTION_START_FOREGROUND -> {
                promoteToForeground(playerController.playbackState.value)
            }
            WaveMediaNotificationHelper.ACTION_PLAY_PAUSE,
            WaveMediaNotificationHelper.ACTION_NEXT,
            WaveMediaNotificationHelper.ACTION_PREV,
            WaveMediaNotificationHelper.ACTION_STOP -> {
                WavePlaybackHost.handleControlAction(action)
            }
            else -> {
                if (!isInForeground) {
                    promoteToForeground(playerController.playbackState.value)
                }
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        artLoadJob?.cancel()
        unregisterNoisyReceiverIfNeeded()
        abandonPlaybackAudioFocus()
        runCatching {
            mediaSession.isActive = false
            mediaSession.release()
        }
        WavePlaybackHost.detachService(this)
        playerController.release()
        WaveMediaNotificationHelper.cancelNotification(this)
        serviceScope.cancel()
        super.onDestroy()
    }

    internal fun syncSessionAndNotification(state: PlayerPlaybackState) {
        val track = state.activeTrack
        if (track != null) {
            val artKey = CoverArtLoader.cacheKeyFor(track)
            if (artKey != lastLoadedArtKey) {
                lastLoadedArtKey = artKey
                lastLoadedArtBitmap = CoverArtLoader.getCached(artKey)
                if (lastLoadedArtBitmap == null) {
                    artLoadJob?.cancel()
                    artLoadJob = serviceScope.launch {
                        val loaded = CoverArtLoader.loadTrackArt(
                            context = applicationContext,
                            track = track,
                            servers = WavePlaybackHost.currentServers()
                        )
                        if (lastLoadedArtKey == artKey && loaded != null) {
                            lastLoadedArtBitmap = loaded
                            publishMediaSessionMetadata(track, state.durationMs, loaded)
                            updateForegroundOrNotification(playerController.playbackState.value)
                        }
                    }
                }
            }
            publishMediaSessionMetadata(track, state.durationMs, lastLoadedArtBitmap)
        }

        publishPlaybackState(state)

        if (state.isPlaying) {
            registerNoisyReceiverIfNeeded()
            promoteToForeground(state)
        } else {
            unregisterNoisyReceiverIfNeeded()
            updateForegroundOrNotification(state)
        }
    }

    internal fun stopForegroundAndSelf() {
        unregisterNoisyReceiverIfNeeded()
        abandonPlaybackAudioFocus()
        isInForeground = false
        runCatching {
            stopForeground(STOP_FOREGROUND_REMOVE)
        }
        WaveMediaNotificationHelper.cancelNotification(this)
        publishPlaybackState(PlayerPlaybackState())
        stopSelf()
    }

    private fun promoteToForeground(state: PlayerPlaybackState) {
        val notification = WaveMediaNotificationHelper.buildPlaybackNotification(
            context = this,
            track = state.activeTrack,
            isPlaying = state.isPlaying,
            sessionToken = mediaSession.sessionToken,
            albumArt = lastLoadedArtBitmap
        )
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    WaveMediaNotificationHelper.NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(WaveMediaNotificationHelper.NOTIFICATION_ID, notification)
            }
            isInForeground = true
        }
    }

    private fun updateForegroundOrNotification(state: PlayerPlaybackState) {
        if (state.activeTrack == null) {
            return
        }
        if (state.isPlaying) {
            promoteToForeground(state)
        } else {
            if (isInForeground) {
                runCatching { stopForeground(STOP_FOREGROUND_DETACH) }
                isInForeground = false
            }
            WaveMediaNotificationHelper.notifyPlayback(
                context = this,
                track = state.activeTrack,
                isPlaying = false,
                sessionToken = mediaSession.sessionToken,
                albumArt = lastLoadedArtBitmap
            )
        }
    }

    private fun publishMediaSessionMetadata(track: Track, durationMs: Long, art: Bitmap?) {
        val builder = MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_MEDIA_ID, track.id)
            .putString(MediaMetadata.METADATA_KEY_TITLE, track.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, track.artist)
            .putString(MediaMetadata.METADATA_KEY_ALBUM, track.album)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, durationMs.coerceAtLeast(track.durationMs))
        if (art != null) {
            builder.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art)
        }
        runCatching { mediaSession.setMetadata(builder.build()) }
    }

    private fun publishPlaybackState(state: PlayerPlaybackState) {
        val sessionState = computePlaybackStateCode(state)
        val speed = if (state.isPlaying) 1.0f else 0.0f
        val pbState = PlaybackState.Builder()
            .setActions(SUPPORTED_MEDIA_ACTIONS)
            .setState(sessionState, state.positionMs.coerceAtLeast(0L), speed)
            .build()
        runCatching { mediaSession.setPlaybackState(pbState) }
    }

    private fun requestPlaybackAudioFocus(): Boolean {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attrs)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener(audioFocusListener)
            .build()
        audioFocusRequest = request
        val result = runCatching { audioManager.requestAudioFocus(request) }
            .getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        val granted = result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        focusStateMachine.onFocusRequested(granted)
        return granted
    }

    private fun abandonPlaybackAudioFocus() {
        audioFocusRequest?.let { req ->
            runCatching { audioManager.abandonAudioFocusRequest(req) }
        }
        audioFocusRequest = null
        focusStateMachine.onFocusAbandoned()
    }

    private fun registerNoisyReceiverIfNeeded() {
        if (noisyReceiverRegistered) return
        val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        runCatching {
            ContextCompat.registerReceiver(
                this,
                becomingNoisyReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            noisyReceiverRegistered = true
        }
    }

    private fun unregisterNoisyReceiverIfNeeded() {
        if (!noisyReceiverRegistered) return
        runCatching { unregisterReceiver(becomingNoisyReceiver) }
        noisyReceiverRegistered = false
    }

    companion object {
        const val MEDIA_SESSION_TAG = "WaveLocalMediaSession"
        const val ACTION_START_FOREGROUND = "io.wavelocal.app.action.START_FOREGROUND"

        const val SUPPORTED_MEDIA_ACTIONS: Long =
            PlaybackState.ACTION_PLAY or
                PlaybackState.ACTION_PAUSE or
                PlaybackState.ACTION_PLAY_PAUSE or
                PlaybackState.ACTION_SKIP_TO_NEXT or
                PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                PlaybackState.ACTION_SEEK_TO or
                PlaybackState.ACTION_STOP

        internal fun mapAudioFocusChange(focusChange: Int): AudioFocusChange? = when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN -> AudioFocusChange.GAIN
            AudioManager.AUDIOFOCUS_LOSS -> AudioFocusChange.LOSS
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> AudioFocusChange.LOSS_TRANSIENT
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> AudioFocusChange.LOSS_TRANSIENT_CAN_DUCK
            else -> null
        }

        internal fun computePlaybackStateCode(state: PlayerPlaybackState): Int = when {
            state.activeTrack == null -> PlaybackState.STATE_STOPPED
            state.isPlaying -> PlaybackState.STATE_PLAYING
            else -> PlaybackState.STATE_PAUSED
        }

        fun startForPlayback(context: Context) {
            val intent = Intent(context, WavePlaybackService::class.java).apply {
                action = ACTION_START_FOREGROUND
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }
        }

        fun dispatchControlAction(context: Context, action: String) {
            if (WavePlaybackHost.serviceRunning.value) {
                WavePlaybackHost.handleControlAction(action)
                return
            }
            if (action == WaveMediaNotificationHelper.ACTION_STOP) {
                WavePlaybackHost.handleControlAction(action)
                WaveMediaNotificationHelper.cancelNotification(context)
                return
            }
            val intent = Intent(context, WavePlaybackService::class.java).apply {
                this.action = action
            }
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }
        }
    }
}
