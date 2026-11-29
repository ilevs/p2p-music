package io.github.ilevs.peerlude

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableIntStateOf
import io.github.ilevs.peerlude.playback.PlaybackService
import io.github.ilevs.peerlude.playback.linkTarget
import io.github.ilevs.peerlude.ui.MainScreen
import io.github.ilevs.peerlude.ui.theme.PeerludeTheme

class MainActivity : ComponentActivity() {
    private val graph get() = (application as PeerludeApp).graph

    // Counts the links opened, so the screen shows the opened album each time.
    private val links = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) openLink(intent)
        setContent {
            PeerludeTheme {
                MainScreen(graph, links.intValue)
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
        openLink(intent)
    }

    // A magnet, a slsk:// link or a shared page link: the album opens and the shared track plays.
    private fun openLink(intent: Intent?) {
        val target = intent?.dataString?.let(::linkTarget) ?: return
        graph.stream.open(target)
        links.intValue++
    }
}
