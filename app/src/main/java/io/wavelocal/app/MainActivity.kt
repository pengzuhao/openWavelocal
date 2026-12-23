package io.wavelocal.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.wavelocal.app.ui.components.TrackCoverArt
import io.wavelocal.app.ui.screens.EqualizerScreen
import io.wavelocal.app.ui.screens.LibraryScreen
import io.wavelocal.app.ui.screens.NowPlayingScreen
import io.wavelocal.app.ui.screens.PlaylistsScreen
import io.wavelocal.app.ui.screens.ServersScreen
import io.wavelocal.app.ui.theme.WaveLocalTheme
import io.wavelocal.app.viewmodel.WaveLocalUiState
import io.wavelocal.app.viewmodel.WaveLocalViewModel

enum class WaveDestination(val label: String, val icon: ImageVector) {
    LIBRARY("Library", Icons.Default.LibraryMusic),
    NOW_PLAYING("Playing", Icons.Default.GraphicEq),
    EQ("EQ Studio", Icons.Default.Equalizer),
    PLAYLISTS("Playlists", Icons.AutoMirrored.Filled.QueueMusic),
    SERVERS("Servers", Icons.Default.Cloud)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            WaveLocalTheme {
                val context = LocalContext.current
                val viewModel: WaveLocalViewModel = viewModel(
                    factory = WaveLocalViewModel.Factory(context.applicationContext)
                )
                WaveLocalRoot(viewModel = viewModel)
            }
        }
    }
}

@Composable
fun WaveLocalRoot(viewModel: WaveLocalViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    var destination by rememberSaveable { mutableStateOf(WaveDestination.LIBRARY) }
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    val audioPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.scanLocalDeviceLibrary(context)
        } else {
            viewModel.postBanner("Audio permission denied — grant permission in Settings to scan local FLAC/MP3 files.")
        }
    }

    fun requestLocalLibraryScan() {
        val granted = ContextCompat.checkSelfPermission(context, audioPermission) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            viewModel.scanLocalDeviceLibrary(context)
        } else {
            audioPermissionLauncher.launch(audioPermission)
        }
    }

    LaunchedEffect(state.bannerMessage) {
        val msg = state.bannerMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearBanner()
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        bottomBar = {
            Column {
                val activeTrack = state.playbackState.activeTrack ?: state.queueState.currentTrack
                if (activeTrack != null && destination != WaveDestination.NOW_PLAYING) {
                    MiniPlayerBar(
                        state = state,
                        onOpenNowPlaying = { destination = WaveDestination.NOW_PLAYING },
                        onTogglePlayPause = viewModel::togglePlayPause,
                        onNext = { viewModel.nextTrack(userInitiated = true) }
                    )
                }
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                    WaveDestination.entries.forEach { dest ->
                        NavigationBarItem(
                            selected = destination == dest,
                            onClick = { destination = dest },
                            icon = { Icon(dest.icon, contentDescription = dest.label) },
                            label = { Text(dest.label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .background(MaterialTheme.colorScheme.background)
        ) {
            when (destination) {
                WaveDestination.LIBRARY -> LibraryScreen(
                    state = state,
                    onSelectTab = viewModel::setLibraryTab,
                    onSearchChange = viewModel::setSearchQuery,
                    onToggleLosslessOnly = viewModel::setLosslessOnly,
                    onScanLocal = { requestLocalLibraryScan() },
                    onAddServer = { destination = WaveDestination.SERVERS },
                    onPlayTrackList = { tracks, index ->
                        viewModel.playTracks(tracks, index)
                        destination = WaveDestination.NOW_PLAYING
                    },
                    onPlayAlbum = { album ->
                        viewModel.playAlbum(album)
                        destination = WaveDestination.NOW_PLAYING
                    },
                    onPlayArtist = { artist ->
                        viewModel.playArtist(artist)
                        destination = WaveDestination.NOW_PLAYING
                    },
                    onEnqueueNext = viewModel::enqueueNext
                )

                WaveDestination.NOW_PLAYING -> NowPlayingScreen(
                    state = state,
                    onTogglePlayPause = viewModel::togglePlayPause,
                    onNext = { viewModel.nextTrack(userInitiated = true) },
                    onPrevious = viewModel::previousTrack,
                    onSeekTo = viewModel::seekTo,
                    onToggleShuffle = { viewModel.toggleShuffle() },
                    onCycleRepeat = viewModel::cycleRepeatMode,
                    onSetSleepMinutes = viewModel::setSleepTimerMinutes,
                    onSetSleepEndOfTrack = viewModel::setSleepAtEndOfTrack,
                    onJumpToQueueIndex = viewModel::jumpToQueueIndex,
                    onRemoveQueueItem = viewModel::removeFromQueue,
                    onMoveQueueItem = viewModel::moveQueueItem
                )

                WaveDestination.EQ -> EqualizerScreen(
                    state = state,
                    onToggleEnabled = viewModel::setEqualizerEnabled,
                    onToggleAutoHeadroom = viewModel::setAutoPreampHeadroom,
                    onPreampChange = viewModel::setEqPreampDb,
                    onBandGainChange = viewModel::setEqBandGain,
                    onApplyPreset = viewModel::applyEqPreset,
                    onSaveCustomPreset = viewModel::saveCustomEqPreset,
                    onDeleteCustomPreset = viewModel::deleteCustomEqPreset,
                    onSelectReplayGainMode = viewModel::setReplayGainMode,
                    onTogglePreventClipping = viewModel::setReplayGainPreventClipping,
                    onReplayGainPreampChange = viewModel::setReplayGainPreampDb
                )

                WaveDestination.PLAYLISTS -> PlaylistsScreen(
                    state = state,
                    onPlayPlaylist = { playlist ->
                        viewModel.playTracks(playlist.tracks, 0)
                        destination = WaveDestination.NOW_PLAYING
                    },
                    onCreateFromQueue = viewModel::createPlaylistFromQueue,
                    onExportPlaylist = viewModel::exportPlaylistToM3u8,
                    onExportQueue = viewModel::exportCurrentQueueToM3u8,
                    onImportM3u8 = { content, name -> viewModel.importM3u8Playlist(content, name) }
                )

                WaveDestination.SERVERS -> ServersScreen(
                    state = state,
                    onSaveServer = viewModel::saveServer,
                    onDeleteServer = viewModel::deleteServer,
                    onTestConnection = viewModel::testServerConnection,
                    onSyncServer = viewModel::syncServer
                )
            }
        }
    }
}

@Composable
private fun MiniPlayerBar(
    state: WaveLocalUiState,
    onOpenNowPlaying: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit
) {
    val track = state.playbackState.activeTrack ?: state.queueState.currentTrack ?: return
    val duration = state.playbackState.durationMs.coerceAtLeast(1L)
    val progress = (state.playbackState.positionMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)

    Surface(
        tonalElevation = 4.dp,
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenNowPlaying)
    ) {
        Column {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp),
                color = MaterialTheme.colorScheme.primary
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TrackCoverArt(
                    track = track,
                    servers = state.servers,
                    contentDescription = track.album,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(8.dp))
                ) {
                    Icon(
                        imageVector = Icons.Default.GraphicEq,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${track.artist} • ${track.qualityBadge}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    IconButton(onClick = onTogglePlayPause) {
                        Icon(
                            imageVector = if (state.playbackState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = "Play or Pause"
                        )
                    }
                    IconButton(onClick = onNext) {
                        Icon(
                            imageVector = Icons.Default.SkipNext,
                            contentDescription = "Next Track"
                        )
                    }
                }
            }
        }
    }
}
