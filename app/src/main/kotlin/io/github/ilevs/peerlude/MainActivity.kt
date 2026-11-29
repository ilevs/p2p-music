package io.github.ilevs.peerlude

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import io.github.ilevs.peerlude.playback.PlaybackService
import io.github.ilevs.peerlude.ui.MainScreen
import io.github.ilevs.peerlude.ui.theme.PeerludeTheme

class MainActivity : ComponentActivity() {
    private val graph get() = (application as PeerludeApp).graph

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) openMagnet(intent)
        setContent {
            PeerludeTheme {
                MainScreen(graph)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // The session service promotes itself to foreground while playing, so music survives the app going away.
        startService(Intent(this, PlaybackService::class.java))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openMagnet(intent)
    }

    private fun openMagnet(intent: Intent?) {
        val uri = intent?.data
        if (uri?.scheme == "magnet") graph.stream.open(uri.toString())
    }
}
