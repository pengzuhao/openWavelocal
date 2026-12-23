package io.wavelocal.app.player

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.drawable.Icon
import android.media.session.MediaSession
import android.os.Build
import androidx.core.content.ContextCompat
import io.wavelocal.app.MainActivity
import io.wavelocal.core.Track

/**
 * Foreground media playback notification helper for WaveLocal (API 26+).
 * Uses native Android Notification.MediaStyle wired to [MediaSession.Token] with working
 * PREV / PLAY_PAUSE / NEXT / STOP actions dispatched to [WaveMediaActionReceiver].
 */
object WaveMediaNotificationHelper {

    const val CHANNEL_ID = "wavelocal_playback_channel"
    const val NOTIFICATION_ID = 44100

    const val ACTION_PLAY_PAUSE = "io.wavelocal.app.action.PLAY_PAUSE"
    const val ACTION_NEXT = "io.wavelocal.app.action.NEXT"
    const val ACTION_PREV = "io.wavelocal.app.action.PREV"
    const val ACTION_STOP = "io.wavelocal.app.action.STOP"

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
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        manager.createNotificationChannel(channel)
    }

    fun buildPlaybackNotification(
        context: Context,
        track: Track?,
        isPlaying: Boolean,
        sessionToken: MediaSession.Token? = null,
        albumArt: Bitmap? = null,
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

        val prevAction = Notification.Action.Builder(
            Icon.createWithResource(context, android.R.drawable.ic_media_previous),
            "Previous",
            actionPendingIntent(context, ACTION_PREV, 1)
        ).build()

        val playPauseAction = Notification.Action.Builder(
            Icon.createWithResource(
                context,
                if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
            ),
            if (isPlaying) "Pause" else "Play",
            actionPendingIntent(context, ACTION_PLAY_PAUSE, 2)
        ).build()

        val nextAction = Notification.Action.Builder(
            Icon.createWithResource(context, android.R.drawable.ic_media_next),
            "Next",
            actionPendingIntent(context, ACTION_NEXT, 3)
        ).build()

        val stopAction = Notification.Action.Builder(
            Icon.createWithResource(context, android.R.drawable.ic_menu_close_clear_cancel),
            "Stop",
            actionPendingIntent(context, ACTION_STOP, 4)
        ).build()

        val subText = if (track != null) {
            buildString {
                append(track.qualityBadge)
                if (!replayGainBadge.isNullOrBlank()) {
                    append(" • ")
                    append(replayGainBadge)
                }
            }
        } else {
            "WaveLocal Lossless Audio"
        }

        val mediaStyle = Notification.MediaStyle()
            .setShowActionsInCompactView(0, 1, 2)
        if (sessionToken != null) {
            mediaStyle.setMediaSession(sessionToken)
        }

        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(if (isPlaying) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause)
            .setContentTitle(track?.title ?: "WaveLocal")
            .setContentText(
                if (track != null) "${track.artist} — ${track.album}" else "Ready for playback"
            )
            .setSubText(subText)
            .setContentIntent(openAppIntent)
            .setDeleteIntent(actionPendingIntent(context, ACTION_STOP, 5))
            .setOngoing(isPlaying)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setStyle(mediaStyle)
            .addAction(prevAction)
            .addAction(playPauseAction)
            .addAction(nextAction)
            .addAction(stopAction)

        if (albumArt != null) {
            builder.setLargeIcon(albumArt)
        }

        return builder.build()
    }

    fun notifyPlayback(
        context: Context,
        track: Track?,
        isPlaying: Boolean,
        sessionToken: MediaSession.Token? = null,
        albumArt: Bitmap? = null,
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
                buildPlaybackNotification(
                    context = context,
                    track = track,
                    isPlaying = isPlaying,
                    sessionToken = sessionToken,
                    albumArt = albumArt,
                    replayGainBadge = replayGainBadge
                )
            )
        }
    }

    fun cancelNotification(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return
        runCatching { manager.cancel(NOTIFICATION_ID) }
    }

    fun actionPendingIntent(context: Context, action: String, requestCode: Int): PendingIntent {
        val intent = Intent(context, WaveMediaActionReceiver::class.java).apply {
            this.action = action
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
