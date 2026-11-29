package io.github.ilevs.p2pmusic.cast

import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import java.util.logging.Logger
import kotlin.math.abs

private const val SYNC_INTERVAL_MS = 2_000L
private const val MAX_DRIFT_MS = 3_000L

// A TV reports the previous track's position for a moment after a new one is loaded.
private const val SETTLE_MS = 4_000L

/** The key of a queue item's file name in its metadata extras; the extension tells the TV the format. */
const val FILE_NAME_EXTRA = "file_name"

private val log = Logger.getLogger("p2pmusic")

// Our own table: Android's MIME map lacks audio/flac before Android 9, and TVs need an exact type.
private val MIME_TYPES =
    mapOf(
        "flac" to "audio/flac",
        "mp3" to "audio/mpeg",
        "m4a" to "audio/mp4",
        "aac" to "audio/aac",
        "ogg" to "audio/ogg",
        "opus" to "audio/ogg",
        "wav" to "audio/wav",
    )

/**
 * Plays the queue on a TV. The phone's player keeps running muted: it still downloads the torrent, moves through
 * the queue and drives the notification, the car and the UI. Each of its tracks, pauses and seeks goes to the TV,
 * and the TV's position pulls the phone's back when they drift apart.
 */
class CastController(
    private val player: Player,
    private val server: MediaServer,
    private val discovery: Discovery,
    private val scope: CoroutineScope,
) {
    private val mutableDevices = MutableStateFlow<List<Renderer>>(emptyList())
    val devices: StateFlow<List<Renderer>> = mutableDevices.asStateFlow()
    private val mutableSearching = MutableStateFlow(false)
    val isSearching: StateFlow<Boolean> = mutableSearching.asStateFlow()
    private val mutableActive = MutableStateFlow<Renderer?>(null)

    /** The TV that plays now, or null for the phone. */
    val active: StateFlow<Renderer?> = mutableActive.asStateFlow()

    // One TV command at a time, in the order the player made them.
    private val remote = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private var syncJob: Job? = null
    private var loadedAt = 0L
    private var loadedFrom = 0L
    private var isSounding = false
    private var isSyncing = false

    init {
        player.addListener(
            object : Player.Listener {
                override fun onMediaItemTransition(
                    mediaItem: MediaItem?,
                    reason: Int,
                ) = load()

                override fun onPlayWhenReadyChanged(
                    playWhenReady: Boolean,
                    reason: Int,
                ) = command { if (playWhenReady) play() else pause() }

                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int,
                ) {
                    val isSeekInTrack = oldPosition.mediaItemIndex == newPosition.mediaItemIndex
                    if (reason == Player.DISCONTINUITY_REASON_SEEK && isSeekInTrack && !isSyncing) {
                        command { seek(newPosition.positionMs) }
                    }
                }
            },
        )
    }

    fun search() {
        if (mutableSearching.value) return
        mutableSearching.value = true
        scope.launch {
            mutableDevices.value = discovery.find()
            mutableSearching.value = false
        }
    }

    fun connect(renderer: Renderer) {
        disconnect()
        mutableActive.value = renderer
        player.volume = 0f
        load()
        syncJob = scope.launch { sync(renderer) }
    }

    fun disconnect() {
        val renderer = mutableActive.value ?: return
        mutableActive.value = null
        syncJob?.cancel()
        player.volume = 1f
        scope.launch { withContext(remote) { renderer.close() } }
    }

    internal fun load() {
        val renderer = mutableActive.value ?: return
        val item = player.currentMediaItem ?: return
        val metadata = item.mediaMetadata
        val extension =
            metadata.extras
                ?.getString(FILE_NAME_EXTRA)
                ?.substringAfterLast('.', "")
                ?.lowercase()
                .orEmpty()
        val position = player.currentPosition
        loadedAt = SystemClock.elapsedRealtime()
        loadedFrom = position
        isSounding = false
        command {
            val url = server.publish(item.mediaId, mime(extension), extension, localAddressFacing(host))
            val media =
                CastMedia(
                    url = url,
                    mime = mime(extension),
                    extension = extension,
                    title = metadata.title?.toString().orEmpty(),
                    album = metadata.albumTitle?.toString(),
                    coverUrl = metadata.artworkUri?.toString(),
                )
            load(media, position)
        }
    }

    private suspend fun sync(renderer: Renderer) {
        while (currentCoroutineContext().isActive) {
            delay(SYNC_INTERVAL_MS)
            val position = withContext(remote) { runCatching { renderer.positionMs() }.getOrNull() } ?: continue
            val sinceLoad = SystemClock.elapsedRealtime() - loadedAt
            if (!isSounding && position > loadedFrom) {
                isSounding = true
                log.info("cast_to_sound_ms=$sinceLoad on ${renderer.kind}")
            }
            // shortcut: a pause from the TV's own remote is not mirrored, the phone just keeps snapping back;
            // read the TV's play state too if that bothers anyone.
            val isDrifting = abs(player.currentPosition - position) > MAX_DRIFT_MS
            if (sinceLoad > SETTLE_MS && player.playWhenReady && isDrifting) {
                isSyncing = true
                player.seekTo(position)
                isSyncing = false
            }
        }
    }

    internal fun command(block: Renderer.() -> Unit) {
        val renderer = mutableActive.value ?: return
        scope.launch {
            withContext(remote) { runCatching { renderer.block() } }.onFailure { log.warning("cast: $it") }
        }
    }
}

internal fun mime(extension: String): String = MIME_TYPES[extension] ?: "audio/mpeg"
