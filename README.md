<div align="center">

<img src="docs/logo.svg" width="128" alt="Peerlude logo">

<h1>Peerlude</h1>

<p><b>A Spotify-style music player for Android that streams albums straight from BitTorrent and Soulseek.</b><br>
Search an artist, open an album, tap a track: it plays while it downloads.</p>

[![Latest release](https://img.shields.io/github/v/release/ilevs/peerlude?label=release&sort=semver)](https://github.com/ilevs/peerlude/releases/latest)
[![Release build](https://img.shields.io/github/actions/workflow/status/ilevs/peerlude/release.yml?branch=main&label=build)](https://github.com/ilevs/peerlude/actions/workflows/release.yml)
[![License: GPL-3.0](https://img.shields.io/badge/license-GPL--3.0--or--later-blue)](#license)
[![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)](#download)
[![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?logo=kotlin&logoColor=white)](#tech-stack)
[![Help wanted: recommendations](https://img.shields.io/badge/help%20wanted-recommendations-FF8C00)](#recommendation-quality)

<img src="docs/screenshots/vibe.png" width="200" alt="My vibe: one button plays an endless stream of tracks for your mood">
<img src="docs/screenshots/search.png" width="200" alt="Search home: new releases and albums for you">
<img src="docs/screenshots/album.png" width="200" alt="An album's track list with the playing track highlighted">
<br>
<img src="docs/screenshots/player.png" width="200" alt="Full-screen player with the track's waveform as the seek bar">
<img src="docs/screenshots/artist.png" width="200" alt="An artist's page with their albums">
<img src="docs/screenshots/library.png" width="200" alt="Library: liked artists, albums and tracks, and listening history">

</div>

## About

Peerlude aims to feel as if your music were stored on the phone, while the files come from
peer-to-peer networks. There is no Peerlude server, account or subscription: the app talks to
public catalogs, public torrent indexes and the swarm directly, on a phone or on a car head unit.

## Features

- **Catalog first.** Albums, years and covers come from MusicBrainz (with Cover Art Archive), iTunes and Deezer, merged into one list.
- **Picks the release for you.** For each album Peerlude searches Rutor, NNM-Club and Knaben, checks that the torrent really holds that album, and prefetches the likeliest releases of the top results while you look at the list.
- **Plays while it downloads.** libtorrent fetches the pieces of the tapped track first and queues the rest of the album, so the next track is ready in time. Seeking works on parts that are not downloaded yet.
- **Soulseek fallback.** When no torrent has the album, Peerlude searches Soulseek and races several users for the same folder.
- **Player and discovery.** A player bar with like and pause, a full-screen player with synced lyrics from lrclib.net and the track's waveform as the seek bar, crossfade, artist pages, and artists recommended from your likes.
- **My vibe.** One button plays an endless stream of tracks picked by activity, mood and language; it learns from skips and dislikes and works offline on tracks already on the device.
- **Library.** "My albums" holds the albums you like; everything you open goes to the listening history and plays again offline from the cache. The library can be saved to and loaded from a file.
- **Android TV.** Shows up in the TV launcher and the whole path, from search to playback, works with the remote.
- **Background and car.** Media3 playback service with media buttons, notification controls and Android Auto browsing. The APK also installs directly on head units without Google Play Services (x86 and ARM).
- **Your network, your choice.** Seeding is on by default and can be switched off on metered connections. An optional SOCKS5 or HTTP proxy (a pasted socks5:// or http:// link fills it in) is used for tracker requests only, so the music itself keeps full speed.
- **English and Russian.** The interface follows the system language (or the per-app language on Android 13+), English by default.
- **Private by design.** No Google Play Services, no analytics, no ads.

## Download

Every merge to `main` publishes a signed APK on the [Releases](https://github.com/ilevs/peerlude/releases/latest) page.

| File | For |
|---|---|
| `peerlude-<version>-arm64-v8a.apk` | Most phones from the last years |
| `peerlude-<version>-armeabi-v7a.apk` | Older 32-bit ARM devices |
| `peerlude-<version>-x86.apk`, `-x86_64.apk` | Intel head units (for example Android 8.1 units) and emulators |
| `peerlude-<version>.apk` | Universal, all of the above in one larger file |

Requires Android 8.0 (API 26) or newer. An F-Droid release is being prepared.

## How it works

```mermaid
flowchart LR
    subgraph catalogs [Album catalogs]
        MB[MusicBrainz]
        IT[iTunes]
        DZ[Deezer]
        DC[Discogs]
    end
    subgraph indexes [Torrent indexes]
        RT[Rutor]
        NNM[NNM-Club]
        KN[Knaben]
        TC[torrents-csv]
    end
    SLSK[(Soulseek)]
    SWARM[(BitTorrent swarm)]

    catalogs -- albums and tracks --> CAT[catalog]
    CAT --> PICK[search + album picker]
    indexes -- releases --> PICK
    PICK -- magnet --> TE[TorrentEngine<br/>libtorrent4j]
    PICK -. no release .-> SE[SoulseekEngine<br/>Rust client]
    SWARM <--> TE
    SLSK <--> SE
    TE -- pieces by deadline --> TDS[TorrentDataSource]
    SE -- bytes --> SDS[SoulseekDataSource]
    TDS --> PLAYER[Media3 ExoPlayer]
    SDS --> PLAYER
```

The player asks a custom Media3 `DataSource` for bytes; the data source sets piece deadlines in
libtorrent (or reads from the Soulseek transfer) and blocks only until the requested range arrives.

## Sources

Peerlude uses only sources whose data is public and that need no account. Soulseek is the one
exception: it needs a login, which the app creates on first use.

| Kind | Services |
|---|---|
| Album catalogs | MusicBrainz + Cover Art Archive, iTunes Search API, Deezer API, Discogs |
| Torrent indexes | Rutor, NNM-Club, Knaben, torrents-csv, and public trackers described by [Jackett](https://github.com/Jackett/Jackett) definitions ([app/src/main/assets/cardigann](app/src/main/assets/cardigann)) |
| Lyrics | lrclib.net |
| Peer networks | BitTorrent (DHT and trackers), Soulseek |

## Recommendation quality

My vibe and "For you" are judged by numbers, not by impressions, and **you are welcome to move them**.
Every pull request runs `RecQualityLiveTest` (CI job "Recommendation quality") on real listeners' public
histories from [ListenBrainz](https://listenbrainz.org) (CC0 data, no account). The listeners are the top
fans of artists from many countries and from the underground: Кино, Björk, Fela Kuti, Caetano Veloso,
宇多田ヒカル, Bad Bunny, Tinariwen, Have a Nice Life, Grouper and others.

For each listener the top 5 artists play the favorites the taste poll would give, the rest of their top 100
is hidden. Then:

- **Offline ranking.** How many hidden artists the first 20 recommendations find: hit rate, recall and NDCG.
- **Vibe replay.** My vibe plays 50 tracks with the app's own code. The simulated listener hears an artist of
  their history to the end and skips any other one in the first seconds, so the replay shows whether the vibe
  learns within a session.

| Metric | What it says | Before | Now |
|---|---|---:|---:|
| `vibe_replay_liked_share_first20` | Share of the first 20 vibe tracks in the listener's taste | 0.21 | **0.76** |
| `vibe_replay_liked_share_later` | The same for tracks 21–50, after learning | 0.21 | **0.97** |
| `vibe_replay_discovery_share` | Tracks by artists the listener likes but did not pick as favorites | 0.14 | **0.27** |
| `rec_foryou_recall_20` | Hidden artists found by "For you" (Deezer related artists) | 0.23 | 0.23 |
| `rec_foryou_ndcg_20` | The same, weighted by rank | 0.26 | 0.26 |
| `rec_foryou_coverage` | Distinct artists over all listeners' lists (1 = nobody gets the same) | 0.82 | 0.81 |
| `rec_similar_recall_20` | Hidden artists found by the vibe's ListenBrainz similar artists (least known first, for the underground) | 0.16 | 0.13 |

39 listeners, December 2026. The live services change, so differences of a few hundredths are noise: compare
several runs. On the phone the debug screen (Settings → Debug) shows the same signals from real listening:
tracks heard to the end, skipped early and later, dislikes and newly discovered artists. They never leave the
device.

**Ideas we would love help with:** better "For you" recall without losing underground artists, audio
similarity on the device (bliss-rs or EfficientAT), using the time of day and
the vibe's mood, a fairer listener model for the replay. Open a pull request: CI prints the numbers for your
change next to the current ones. Run it locally with

```bash
REC_QUALITY=true ./gradlew testDebugUnitTest --tests '*RecQualityLiveTest'
```

## Roadmap

Work in progress, not in `main` yet:

- F-Droid release

## Build from source

Requirements: JDK 17, Android SDK (compileSdk 36), Android NDK, Rust with
[cargo-ndk](https://github.com/bbqsrc/cargo-ndk) for the Soulseek client in `native/soulseek`.

```bash
git clone https://github.com/ilevs/peerlude.git
cd peerlude
./gradlew assembleDebug
```

## Development

The project is one `:app` module split into packages: `engine`, `playback`, `search`, `catalog`,
`library`, `ui`, wired by hand in `AppGraph` with no DI framework. Project rules for people and
coding agents live in [CLAUDE.md](CLAUDE.md) and [AGENTS.md](AGENTS.md).

### Tech stack

Kotlin 2.0, Jetpack Compose with Material 3, Media3 (ExoPlayer, MediaLibraryService),
[libtorrent4j](https://github.com/aldenml/libtorrent4j), OkHttp, jsoup, and a Rust Soulseek client built on
[soulseek-rs-lib](https://crates.io/crates/soulseek-rs-lib).

### Checks

Every warning fails the build.

| Tool | Setup |
|---|---|
| ktlint 1.5 | `ktlint_official` style with experimental rules (`.editorconfig`) |
| detekt 1.23 | `allRules = true`, `maxIssues: 0`, plus Compose rules (`config/detekt/detekt.yml`) |
| Android Lint | `checkAllWarnings`, `warningsAsErrors` |
| Kotlin compiler | `allWarningsAsErrors`, `progressiveMode` |

```bash
./gradlew ktlintCheck detekt lintDebug testDebugUnitTest assembleDebug
./gradlew ktlintFormat   # fix style automatically
```

### CI and metrics

- `ci.yml` runs all checks on every pull request.
- `install-check.yml` installs the release APK on emulators from Android 8.1 to Android 17
  (including 16 KB memory pages) and walks the real user path: search, open an album, tap a
  track, hear sound. Each step prints `METRIC name=value` lines (for example `launch_to_sound_s`)
  into the job summary, and a change made for speed reports its numbers before and after.
  Its `chaos` job lets Android's monkey tap the app at random on Android 8.1 and 17 and counts
  crashes, ANRs and a stuck screen (`chaos_crashes`, `chaos_anrs`, `chaos_stuck_ui`).
  Then `chaos.py` plays an impatient user on two local albums (bursts of taps, the other album
  while one plays, back, home, rotation, a killed app) and checks that the last pick plays and
  nothing unrelated cuts the track (`chaos_user_wrong_pick`, `chaos_user_cut_tracks`, ...).
- `release.yml` publishes a GitHub Release `v0.1.<run number>` on every push to `main`.

<details>
<summary>Release signing</summary>

Without secrets the release APK is signed with the debug key (installable, not publishable).
For real signing add these in *Settings → Secrets and variables → Actions*:

| Secret | Value |
|---|---|
| `ANDROID_KEYSTORE_BASE64` | `base64 -w0 release.jks` |
| `ANDROID_KEYSTORE_PASSWORD` | keystore password |
| `ANDROID_KEY_ALIAS` | key alias |
| `ANDROID_KEY_PASSWORD` | key password |

```bash
keytool -genkeypair -v -keystore release.jks -keyalg RSA -keysize 4096 \
  -validity 10000 -alias peerlude
```

</details>

## Disclaimer

Peerlude hosts no content and is not affiliated with any of the services it searches. It is a
client for public catalogs and peer-to-peer networks. You are responsible for what you download
and share, and for following the copyright law of your country.

## License

Peerlude is free software, released under the
[GNU General Public License v3.0 or later](https://www.gnu.org/licenses/gpl-3.0.html).
