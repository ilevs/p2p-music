package io.github.ilevs.peerlude

import android.app.Application

class PeerludeApp : Application() {
    val graph: AppGraph by lazy { AppGraph(this) }
}
