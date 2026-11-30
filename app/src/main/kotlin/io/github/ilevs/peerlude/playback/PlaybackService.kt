package io.github.ilevs.peerlude.playback

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import io.github.ilevs.peerlude.MainActivity
import io.github.ilevs.peerlude.PeerludeApp

/**
 * Keeps playback alive in the background and exposes it to the notification, Bluetooth,
 * steering wheel buttons and Android Auto, which browses the library through [LibraryCallback].
 */
class PlaybackService : MediaLibraryService() {
    private var session: MediaLibrarySession? = null

    override fun onCreate() {
        super.onCreate()
        val graph = (application as PeerludeApp).graph
        session =
            MediaLibrarySession
                .Builder(this, graph.player, LibraryCallback(graph.stream, graph.settings, graph.scope))
                .setSessionActivity(showPlayer())
                .build()
                .also(::addSession)
    }

    // The system's media card and the notification open the app on the full player, alive or started anew.
    private fun showPlayer(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).setAction(MainActivity.SHOW_PLAYER)
        return PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onDestroy() {
        // The player belongs to the app graph and outlives the service; only the session goes.
        session?.release()
        session = null
        super.onDestroy()
    }
}
