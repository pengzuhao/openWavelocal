package io.wavelocal.app.player

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.wavelocal.app.MainActivity
import io.wavelocal.core.Track

/**
 * Foreground media playback notification helper for WaveLocal (API 26+).
 * Displays active track metadata, lossless bit-depth/sample-rate badge, and transport actions.
 */
object WaveMediaNotificationHelper {

    const val CHANNEL_ID = "wavelocal_playback_channel"
    const val NOTIFICATION_ID = 44100

    const val ACTION_PLAY_PAUSE = "io.wavelocal.app.action.PLAY_PAUSE"
    const val ACTION_NEXT = "io.wavelocal.app.action.NEXT"
    const val ACTION_PREV = "io.wavelocal.app.action.PREV"

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return
        val existing = manager.getNotificationChannel(CHANNEL_ID)
        if (existing != null) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            "WaveLocal Audio Playback",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Persistent media playback controls for local lossless and server streams"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    fun buildPlaybackNotification(
        context: Context,
        track: Track,
        isPlaying: Boolean,
        replayGainBadge: String? = null
    ): Notification {
        ensureChannel(context)

        val openAppIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val prevIntent = actionPendingIntent(context, ACTION_PREV, 1)
        val toggleIntent = actionPendingIntent(context, ACTION_PLAY_PAUSE, 2)
        val nextIntent = actionPendingIntent(context, ACTION_NEXT, 3)

        val subText = buildString {
            append(track.qualityBadge)
            if (!replayGainBadge.isNullOrBlank()) {
                append(" • ")
                append(replayGainBadge)
            }
        }

        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(track.title)
            .setContentText("${track.artist} — ${track.album}")
            .setSubText(subText)
            .setContentIntent(openAppIntent)
            .setOngoing(isPlaying)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(android.R.drawable.ic_media_previous, "Previous", prevIntent)
            .addAction(
                if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (isPlaying) "Pause" else "Play",
                toggleIntent
            )
            .addAction(android.R.drawable.ic_media_next, "Next", nextIntent)
            .build()
    }

    fun notifyPlayback(
        context: Context,
        track: Track,
        isPlaying: Boolean,
        replayGainBadge: String? = null
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return
        runCatching {
            manager.notify(
                NOTIFICATION_ID,
                buildPlaybackNotification(context, track, isPlaying, replayGainBadge)
            )
        }
    }

    fun cancelNotification(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return
        runCatching { manager.cancel(NOTIFICATION_ID) }
    }

    private fun actionPendingIntent(context: Context, action: String, requestCode: Int): PendingIntent {
        val intent = Intent(action).setPackage(context.packageName)
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
