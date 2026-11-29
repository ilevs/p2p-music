package io.github.ilevs.peerlude.catalog

import android.content.SharedPreferences
import androidx.core.content.edit
import io.github.ilevs.peerlude.parseAlbums
import io.github.ilevs.peerlude.toJson
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.util.concurrent.ConcurrentHashMap
import java.util.logging.Logger

// Deezer allows 50 requests in 5 s: a seed costs two (find the artist, then its similar ones).
private const val MAX_SEEDS = 12
private const val SHOWN = 20
private const val SIMILAR_IN_POLL = 6
private const val ATTEMPTS = 3
private const val RETRY_MS = 1_000L
private const val MAX_AGE_MS = 6 * 60 * 60 * 1_000L

// Shows in logcat under the tag "peerlude", next to the catalog's lines.
private val log = Logger.getLogger("peerlude")

data class RecommendState(
    /** Artists for the user, or the chart's while the user has picked and liked nothing. */
    val forYou: List<Artist> = emptyList(),
    val isPersonal: Boolean = false,
    val popularAlbums: List<Album> = emptyList(),
    /** The artists the user picked in the taste poll or in the settings. */
    val favorites: List<Artist> = emptyList(),
    /** True until the user finished or skipped the taste poll once. */
    val needsPoll: Boolean = true,
    /** The poll's artists: the chart, each picked one followed by its similar ones. */
    val pollArtists: List<Artist> = emptyList(),
    /** The poll's search answer, shown instead of [pollArtists] while the poll's search field has text. */
    val found: List<Artist> = emptyList(),
)

/**
 * Recommendations from the likes: the artists of liked albums and the ones picked in the taste poll are the seeds,
 * Deezer's similar artists of all seeds are ranked by [recommend]. The last answer is kept, so it shows at once on
 * the next launch while a new one loads. Network failures keep what is shown.
 */
class RecommendController(
    private val deezer: DeezerArtists,
    private val prefs: SharedPreferences,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
) {
    private val mutableState =
        MutableStateFlow(
            RecommendState(
                forYou = parseArtistList(prefs.getString(FOR_YOU, "[]").orEmpty()),
                isPersonal = prefs.getBoolean(PERSONAL, false),
                popularAlbums = parseAlbums(prefs.getString(POPULAR, "[]").orEmpty()),
                favorites = parseArtistList(prefs.getString(FAVORITES, "[]").orEmpty()),
                needsPoll = !prefs.getBoolean(POLLED, false),
            ),
        )
    val state: StateFlow<RecommendState> = mutableState.asStateFlow()

    // An artist's name as liked albums spell it, to its Deezer artist: the lookup costs a request.
    private val byName = ConcurrentHashMap<String, Artist>()

    /** Loads new recommendations for the [liked] albums and the favorites. */
    fun refresh(liked: List<Album>) {
        // Each launch would cost about 26 requests, on a head unit's mobile data too: the kept answer is enough
        // while the seeds are the same and the chart is fresh.
        val seeds = (liked.map { it.id } + state.value.favorites.map { "${it.id}" }).joinToString(",")
        val age = System.currentTimeMillis() - prefs.getLong(COMPUTED_AT, 0)
        if (seeds == prefs.getString(SEEDS, null) && age in 0 until MAX_AGE_MS) return
        scope.launch {
            val answer = withContext(io) { runCatching { compute(liked) } }
            answer.onSuccess { (forYou, personal, popular) ->
                prefs.edit {
                    putString(FOR_YOU, artistsJson(forYou))
                    putBoolean(PERSONAL, personal)
                    putString(POPULAR, JSONArray(popular.map { it.toJson() }).toString())
                    putString(SEEDS, seeds)
                    putLong(COMPUTED_AT, System.currentTimeMillis())
                }
                mutableState.update { it.copy(forYou = forYou, isPersonal = personal, popularAlbums = popular) }
            }
        }
    }

    private suspend fun compute(liked: List<Album>): Triple<List<Artist>, Boolean, List<Album>> =
        coroutineScope {
            val popular = async { deezer.chartAlbums() }
            val likedNames = liked.map { normalize(it.artist) }.distinct()
            val likedArtists =
                likedNames
                    .take(MAX_SEEDS)
                    .map { name -> async { byName[name] ?: runCatching { deezer.find(name) }.getOrNull() } }
                    .awaitAll()
                    .filterNotNull()
            likedArtists.forEach { byName[normalize(it.name)] = it }
            val seeds = (likedArtists + state.value.favorites).distinctBy { it.id }.take(MAX_SEEDS)
            val forYou =
                if (seeds.isEmpty()) {
                    deezer.chartArtists()
                } else {
                    val related = seeds.map { seed -> async { seed.id to similarTo(seed) } }.awaitAll().toMap()
                    recommend(seeds, related).filterNot { normalize(it.name) in likedNames }
                }
            Triple(forYou.take(SHOWN), seeds.isNotEmpty(), popular.await())
        }

    /** Fills the poll with the chart's artists, the favorites first, when it has none yet. */
    fun startPoll() {
        if (state.value.pollArtists.isNotEmpty()) return
        mutableState.update { it.copy(pollArtists = it.favorites) }
        scope.launch {
            val chart = withContext(io) { retrying { deezer.chartArtists() }.orEmpty() }
            mutableState.update { s -> s.copy(pollArtists = (s.pollArtists + chart).distinctBy { it.id }) }
        }
    }

    /** The poll's search; a blank [query] goes back to the poll's own artists. */
    fun searchPoll(query: String) {
        if (query.isBlank()) {
            mutableState.update { it.copy(found = emptyList()) }
            return
        }
        scope.launch {
            val found = withContext(io) { retrying { deezer.search(query) }.orEmpty() }
            mutableState.update { it.copy(found = found) }
        }
    }

    /** Picks [artist], or unpicks it; a picked artist brings its similar ones into the poll right after it. */
    fun toggle(artist: Artist) {
        val picked = state.value.favorites.none { it.id == artist.id }
        val others = state.value.favorites.filterNot { it.id == artist.id }
        saveFavorites(if (picked) others + artist else others)
        if (!picked) return
        // A found artist joins the poll's list, so it stays in sight once the search is cleared.
        mutableState.update { it.copy(pollArtists = expandAfter(it.pollArtists, artist, listOf(artist))) }
        scope.launch {
            val similar = withContext(io) { similarTo(artist) }.take(SIMILAR_IN_POLL)
            mutableState.update { it.copy(pollArtists = expandAfter(it.pollArtists, artist, similar)) }
        }
    }

    /** Ends the poll, done or skipped, and recommends for what was picked. */
    fun finishPoll(liked: List<Album>) {
        prefs.edit { putBoolean(POLLED, true) }
        mutableState.update { it.copy(needsPoll = false, found = emptyList()) }
        refresh(liked)
    }

    // One artist's similar ones failing leaves the others' recommendations.
    private fun similarTo(artist: Artist): List<Artist> =
        runCatching { deezer.related(artist.id) }.getOrDefault(emptyList())

    private fun saveFavorites(favorites: List<Artist>) {
        prefs.edit { putString(FAVORITES, artistsJson(favorites)) }
        mutableState.update { it.copy(favorites = favorites) }
    }

    // Deezer at times answers a burst of requests with "Quota limit exceeded"; the poll is shown once, so try again.
    private suspend fun <T> retrying(block: () -> T): T? {
        repeat(ATTEMPTS) { attempt ->
            runCatching(block)
                .onSuccess { return it }
                .onFailure { log.warning("Deezer, attempt ${attempt + 1}: ${it.message ?: it}") }
            delay(RETRY_MS)
        }
        return null
    }

    private companion object {
        const val FOR_YOU = "for_you"
        const val PERSONAL = "for_you_personal"
        const val POPULAR = "popular_albums"
        const val FAVORITES = "favorite_artists"
        const val POLLED = "taste_polled"
        const val SEEDS = "for_you_seeds"
        const val COMPUTED_AT = "for_you_at"
    }
}
