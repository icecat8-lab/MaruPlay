package com.maru.play

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

/**
 * Keeps playback alive in the background: Media3 turns this service into a foreground
 * service with a media notification (cover, title, play/pause, seek bar) while playing.
 */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        // Tapping the notification brings the app back.
        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        session = MediaSession.Builder(this, PlayerHolder.get(applicationContext))
            .setSessionActivity(openApp)
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swiping the app away from the recents list resets everything: playback stops and
        // the notification goes away.
        PlayerHolder.reset()
        Core.clearSegments()
        stopSelf()
    }

    override fun onDestroy() {
        // The player is shared with the UI and lives as long as the process, so only the
        // session is released here.
        session?.release()
        session = null
        super.onDestroy()
    }
}
