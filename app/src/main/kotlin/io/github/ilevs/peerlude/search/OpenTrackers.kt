package io.github.ilevs.peerlude.search

import okhttp3.OkHttpClient
import okhttp3.Request

// The three mirrors ngosang/trackerslist names for its lists.
private val MIRRORS =
    listOf(
        "https://raw.githubusercontent.com/ngosang/trackerslist/master/trackers_best.txt",
        "https://ngosang.github.io/trackerslist/trackers_best.txt",
        "https://cdn.jsdelivr.net/gh/ngosang/trackerslist@master/trackers_best.txt",
    )
private val TRACKER_URL = Regex("""(udp|https?|wss?)://[\w.-]+(:\d{1,5})?(/[\w./-]*)?""")
private const val MIN_TRACKERS = 5
private const val MAX_TRACKERS = 200

/** The trackers in a trackers_best.txt; null unless every line is a tracker address and the count looks sane. */
fun parseTrackerList(text: String): List<String>? =
    text
        .lines()
        .map(String::trim)
        .filter(String::isNotEmpty)
        .takeIf { lines -> lines.size in MIN_TRACKERS..MAX_TRACKERS && lines.all(TRACKER_URL::matches) }

/** The current ngosang trackers_best.txt from the first mirror that gives a valid one; null when none does. */
fun fetchBestTrackers(client: OkHttpClient): List<String>? =
    MIRRORS.firstNotNullOfOrNull { url ->
        runCatching {
            client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (response.isSuccessful) parseTrackerList(checkNotNull(response.body).string()) else null
            }
        }.getOrNull()
    }
