package io.wavelocal.app.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import io.wavelocal.app.data.CoverArtLoader
import io.wavelocal.core.ServerConfig
import io.wavelocal.core.Track

/**
 * Displays embedded (FLAC PICTURE / ID3v2 APIC / MediaStore) or remote
 * (Navidrome/OpenSubsonic / WebDAV folder art) album artwork with LRU caching,
 * gracefully falling back to [placeholder] when artwork is unavailable.
 */
@Composable
fun TrackCoverArt(
    track: Track?,
    servers: List<ServerConfig>,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    placeholder: @Composable BoxScope.() -> Unit
) {
    val context = LocalContext.current
    val cacheKey = remember(track?.id, track?.coverArtId, track?.uri) {
        track?.let { CoverArtLoader.cacheKeyFor(it) }
    }
    var bitmap by remember(cacheKey) {
        mutableStateOf<Bitmap?>(cacheKey?.let { CoverArtLoader.getCached(it) })
    }

    LaunchedEffect(cacheKey, servers) {
        if (track != null && bitmap == null) {
            bitmap = CoverArtLoader.loadTrackArt(context, track, servers)
        }
    }

    Box(
        modifier = modifier.background(
            Brush.linearGradient(
                listOf(
                    MaterialTheme.colorScheme.primaryContainer,
                    MaterialTheme.colorScheme.secondaryContainer,
                    MaterialTheme.colorScheme.surfaceVariant
                )
            )
        ),
        contentAlignment = Alignment.Center
    ) {
        val loaded = bitmap
        if (loaded != null) {
            Image(
                bitmap = loaded.asImageBitmap(),
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            placeholder()
        }
    }
}
