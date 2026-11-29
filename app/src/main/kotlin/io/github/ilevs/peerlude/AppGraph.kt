package io.github.ilevs.peerlude

import android.content.Context
import android.net.nsd.NsdManager
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import io.github.ilevs.peerlude.cast.CastController
import io.github.ilevs.peerlude.cast.Discovery
import io.github.ilevs.peerlude.cast.MediaServer
import io.github.ilevs.peerlude.cast.openMedia
import io.github.ilevs.peerlude.catalog.CatalogController
import io.github.ilevs.peerlude.catalog.Deezer
import io.github.ilevs.peerlude.catalog.Discogs
import io.github.ilevs.peerlude.catalog.ITunes
import io.github.ilevs.peerlude.catalog.MusicBrainz
import io.github.ilevs.peerlude.engine.SoulseekEngine
import io.github.ilevs.peerlude.engine.SoulseekStalledException
import io.github.ilevs.peerlude.engine.TorrentEngine
import io.github.ilevs.peerlude.playback.Crossfader
import io.github.ilevs.peerlude.playback.SoulseekDataSource
import io.github.ilevs.peerlude.playback.StreamController
import io.github.ilevs.peerlude.playback.TorrentDataSource
import io.github.ilevs.peerlude.search.AllSources
import io.github.ilevs.peerlude.search.Knaben
import io.github.ilevs.peerlude.search.NnmClub
import io.github.ilevs.peerlude.search.ProxySettings
import io.github.ilevs.peerlude.search.Rutor
import io.github.ilevs.peerlude.search.SearchController
import io.github.ilevs.peerlude.search.TorrentsCsv
import io.github.ilevs.peerlude.search.trackerHttpClient
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File

// Start playing after half a second of audio; keep up to two minutes decoded ahead,
// the file is on disk anyway. Tune with the startup numbers from the stream screen.
private const val MIN_BUFFER_MS = 15_000
private const val MAX_BUFFER_MS = 120_000
private const val START_BUFFER_MS = 500
private const val REBUFFER_MS = 1_000

/** Everything that lives as long as the app. Created on the main thread. */
@OptIn(UnstableApi::class)
class AppGraph(
    context: Context,
    io: CoroutineDispatcher = Dispatchers.IO,
) {
    val settings = SettingsStore(context)

    private val storage = context.getExternalFilesDir(null) ?: context.filesDir

    val engine = TorrentEngine(File(storage, "torrent"))

    private val soulseek = SoulseekEngine(File(storage, "soulseek"))

    // The phone's player and the TV's HTTP server read tracks through the same sources.
    private val mediaSources = SoulseekDataSource.Factory(soulseek, TorrentDataSource.Factory(engine))

    val player: ExoPlayer =
        playerBuilder(context)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()

    // Plays the tail of the track that fades out; the audio focus and the session stay with [player].
    private val fader = playerBuilder(context, handleAudioFocus = false).build()

    val scope = MainScope()

    init {
        scope.launch(io) { engine.setSeeding(settings.load().seeding) }
    }

    val stream = StreamController(engine, soulseek, settings, player, scope, io)

    init {
        Crossfader(player, fader, seconds = { settings.load().crossfadeSeconds }, scope)
    }

    private var trackerClient: Pair<ProxySettings?, OkHttpClient>? = null

    private val sources =
        AllSources(
            listOf(Rutor(client = ::trackerClient), TorrentsCsv(client = ::trackerClient)),
            // Knaben stays a fallback: as a main source it outranked Rutor with a one-file image+cue live release.
            fallback = listOf(Knaben(client = ::trackerClient), NnmClub(client = ::trackerClient)),
        )

    val cast =
        CastController(
            player,
            MediaServer { uri, position -> openMedia(mediaSources, uri, position) },
            Discovery(context.getSystemService(NsdManager::class.java), OkHttpClient(), io),
            scope,
        )

    val search = SearchController(sources, soulseek, engine, settings, scope, io)

    // The catalog is not blocked anywhere, so it goes direct, without the tracker proxy.
    private val catalogClient = OkHttpClient()
    val catalog =
        CatalogController(
            listOf(
                MusicBrainz(catalogClient)::searchAlbums,
                ITunes(catalogClient)::searchAlbums,
                Deezer(catalogClient)::searchAlbums,
                Discogs(catalogClient)::searchAlbums,
            ),
            sources,
            stream,
            settings,
            scope,
            io,
        )

    private fun playerBuilder(
        context: Context,
        handleAudioFocus: Boolean = true,
    ) = ExoPlayer
        .Builder(context)
        .setMediaSourceFactory(DefaultMediaSourceFactory(mediaSources).setLoadErrorHandlingPolicy(NoRetryOnStall))
        .setLoadControl(
            DefaultLoadControl
                .Builder()
                .setBufferDurationsMs(MIN_BUFFER_MS, MAX_BUFFER_MS, START_BUFFER_MS, REBUFFER_MS)
                .build(),
        ).setAudioAttributes(
            AudioAttributes
                .Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build(),
            handleAudioFocus,
        )

    // One client per proxy setting, so a changed proxy applies to the next request.
    @Synchronized
    internal fun trackerClient(): OkHttpClient {
        val proxy = settings.load().proxy()
        return trackerClient?.takeIf { it.first == proxy }?.second
            ?: trackerHttpClient(proxy).also { trackerClient = proxy to it }
    }
}

// The player retries a failed read four times: after a user sent nothing for two minutes, that kept
// "Загружаю трек…" up for about nine minutes before the error showed. Asking the same user again does not help.
@OptIn(UnstableApi::class)
private object NoRetryOnStall : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
        when (loadErrorInfo.exception) {
            is SoulseekStalledException -> C.TIME_UNSET
            else -> super.getRetryDelayMsFor(loadErrorInfo)
        }
}
