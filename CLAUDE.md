@AGENTS.md

# Project rules

- Talk to the owner in Russian. Everything in the repository is English, except localization (see "Repository language" in AGENTS.md).
- Architecture: one `:app` module split into packages (`engine`, `playback`, `search`, `catalog`, `library`, `ui`), manual wiring in `AppGraph`, no DI framework. libtorrent4j downloads, Media3 plays, `TorrentDataSource` connects them.
- The app runs standalone on a phone or a car head unit: no servers, no Google Play Services. minSdk 26 (Android 8.1 head units), native libs for arm64-v8a, armeabi-v7a, x86 and x86_64.
- Sources of releases are only those that need no account and serve public data: a new tracker is added only if its search and its magnet or .torrent open without a login, a captcha or a browser check (today Rutor, Knaben, NNM-Club, torrents-csv, and the public Jackett definitions in `app/src/main/assets/cardigann`, run by `search/Cardigann.kt`). The one exception is Soulseek, whose account the app creates itself at the first login. RuTracker was removed on 2026-11-28 for this reason.
- Languages: English and Russian; the app follows the system language (or the per-app language on Android 13+). Every text the user sees is a string resource: English in `res/values/strings.xml` (the default), Russian in `res/values-ru/strings.xml`, never a literal in Kotlin. Compose reads it with `stringResource`, code without a Context with `text(R.string.x, args)`. Lint fails on a string missing from either file. A new language is one more `values-xx/strings.xml`. `install-check.sh` switches the emulator to Russian and repeats the path to sound in English; `tv-check.sh` runs in English (the TV image has no adb root).
- Linters fail the build: ktlint, detekt with all rules, Android Lint with warnings as errors, Kotlin warnings as errors. Fix the code, do not suppress, unless a rule is clearly wrong for one line, and then say why next to the suppression.
- Every merged PR to `main` publishes a release APK through `.github/workflows/release.yml`.

# Metrics

Development is driven by numbers, not by impressions.

- The metrics follow the user's whole path, from opening the app to listening to tracks: every step has its time (launch to UI, search to albums, album tap to sound, switching to another album, and the parts under them such as magnet metadata), the path has one total (`launch_to_sound_s`), and it must pass on every emulator level.
- CI measures them on every PR. A test or script prints `METRIC name=value`, and the job writes these lines to its summary. A new metric is one more such line, not a new tool.
- A change made for speed or reliability names its metric and reports the number before and after, in the PR and to the owner. No number, no claim: say "not measured" instead.
- A new step on the user's path (next track, seek, resume, the car) adds its own metric in the same PR.
- Recommendations: `RecQualityLiveTest` (CI job "Recommendation quality") prints the `rec_*` and `vibe_replay_*` metrics on public ListenBrainz histories; a change to recommendations or the vibe reports them before and after, and updates the table in README "Recommendation quality".
- A metric that got worse blocks the merge until it is explained or fixed. Live numbers are noisy: compare several runs before calling a small difference a result.
