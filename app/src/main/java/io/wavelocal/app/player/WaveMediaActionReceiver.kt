package io.wavelocal.app.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Manifest-registered BroadcastReceiver that handles notification transport buttons
 * (PLAY_PAUSE, NEXT, PREV, STOP) and routes them straight to [WavePlaybackService] /
 * [WavePlaybackHost] so every media notification button actively controls playback.
 */
class WaveMediaActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action !in SUPPORTED_ACTIONS) return
        WavePlaybackService.dispatchControlAction(context, action)
    }

    companion object {
        val SUPPORTED_ACTIONS: Set<String> = setOf(
            WaveMediaNotificationHelper.ACTION_PLAY_PAUSE,
            WaveMediaNotificationHelper.ACTION_NEXT,
            WaveMediaNotificationHelper.ACTION_PREV,
            WaveMediaNotificationHelper.ACTION_STOP
        )
    }
}
