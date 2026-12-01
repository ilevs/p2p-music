# Tracks instead of albums: model, matching to releases, search by level

Design, 2026-11-28; ilia's answers to the questions on 2026-11-29 (section 10). Measured with the script
`probe/singles_probe.py` in the history of branch `claude/project-thread-vrkla3` (runs in GitHub Actions); step 1
of the plan is `catalog/TrackMatch.kt`.
Marks: **[measured]** checked on live data, **[docs]** read in documentation, **[assumption]** not checked.

## 1. Summary

- Today the unit of picking is the album: the catalog release is looked up among torrents by title, and a single
  is almost always "not found", because few torrents hold singles and the track sits inside an album, a
  compilation or a discography.
- Proposal: make the unit the **recording (track)**, and treat a release as a **file tree** that is parsed once
  and stored in an index on the device. A single, an album and a discography are then the same thing: a set of
  catalog tracks, each matched to a file in some release.
- The model is based on **MusicBrainz** (artist, release group with a type, release, medium, track, recording);
  the recording key is the **ISRC**, and without an ISRC the normalized title plus the duration.
- Matching by file names alone, from the torrent metadata, without downloading audio, takes **4–8 ms median, up to
  51 ms worst case** even in a Python script without an index, over all of an artist's releases (up to 3525 files
  in one) **[measured]**. The only waits are the tracker search and the file list: .torrent 0.6–2.7 s, magnet
  2.7–3.6 s median **[measured]**. This is done ahead of time and cached.
- Latest measurement (after the decision to remove RuTracker): 78 singles from Deezer, 26 artists, 8 of them
  Western and underground. Sources Rutor, NNM-Club, Knaben, torrents-csv. Track matching found a file for
  **50 of 78**. Without the RuTracker releases that Knaben serves from its index, **31 of 78** remain
  **[measured]**. By source without RuTracker: torrents-csv 15, NNM-Club 12, Knaben 10, Rutor 9 (one hit can be in
  several sources).
- The current logic found 42 of 78 on the same releases. But the app asks Knaben only when Rutor found nothing, so
  in practice it never reaches most of these releases **[estimate from the log]**. The main gain comes not from a
  clever algorithm but from searching an artist's releases (especially discographies with a "Singles" folder) in
  all sources and parsing them whole.
- Misses are of two kinds. First: fresh 2024–2025 singles not yet in the releases found (Макс Корж, Скриптонит,
  Zivert, Burial). Second: Russian underground, Ploho and Буерак, 0 of 6 in all sources **[measured]**. That is a
  question of sources (Soulseek), not of matching. Soulseek was not in the measurement: it needs a login.
- Of 34 found, 5 are certainly another version (a remix instead of the original, an instrumental, a "guitar
  version") and 5 more are disputable ("Single Version" against the album one) **[measured, checked by hand]**. So
  the version rule must be stricter than in the prototype (section 5).
- Search splits into levels, as on your screenshots: Top, Artists, Albums (marked "single", "EP"), Tracks, plus
  our "Releases" tab.

## 2. What happens now and why singles are not found

The current path (`CatalogController.openRelease`, `AlbumPicker.kt`):

1. The catalog (MusicBrainz + Deezer + iTunes) gives an album: artist and title; for Deezer and iTunes
   " - Single" is cut off (`storeTitle`).
2. Trackers search for "artist title", then "artist".
3. Up to 6 releases whose title contains the artist are opened one by one; a release fits if its title or a file
   path contains the album title (`albumFiles`).

For a single this sometimes works by chance: the single's title matches a file name in a discography. But releases
are ranked by the album title, which a discography's title lacks, only 6 are tried, and a "substring of the path"
match also gives false hits (the single "Intro" matches any "Intro").

## 3. Which standard to take

| Candidate | What it is | Does it fit |
|---|---|---|
| **MusicBrainz model** **[docs]** | Artist; Release group (an abstract album, single or EP with one type); Release (a specific edition); Medium (a disc); Track (a position on a disc, points to exactly one recording); Recording (a specific sound recording, "distinct audio"); Work (a composition) | **Yes, as the base.** Already used in the catalog; it separates "what sounds" (the recording) from "where it lies" (the track on a release's disc), which is exactly our task: one recording lies in a single, an album and a discography |
| ISRC **[docs]** | Recording code; in MusicBrainz it belongs to the recording, not the track | **Yes, as the key.** Deezer gives the ISRC in `/album/{id}/tracks` and `/track/{id}`, and has a search `/track/isrc:XXX` **[measured]**. iTunes does not give ISRCs **[docs]** |
| Picard tags (ID3v2 / Vorbis) **[docs]** | `TSRC`/`ISRC`, `MUSICBRAINZ_TRACKID` (the recording id), `MUSICBRAINZ_ALBUMID`, `MUSICBRAINZ_RELEASEGROUPID`, `TRCK`/`TRACKNUMBER`, `TPOS`/`DISCNUMBER` | **Later, as confirmation.** Tags live inside the file and are visible only after its start is downloaded; for Soulseek and for files already downloaded they are the most reliable proof |
| AcoustID / Chromaprint **[docs]** | Audio fingerprint; needs ~120 s of decoded audio, an app key, 3 requests/s, and from 2027-01-01 a user key too | **Not for search.** Needs the audio downloaded and decoded, and an external server. Can be kept for disputed cases later |
| DDEX ERN **[docs]** | The format labels use to deliver releases to stores (B2B) | No: not for a client app |
| schema.org MusicRecording **[docs]** | Web page markup: `isrcCode`, `inAlbum`, `duration` | No, only as a vocabulary of names |

**The minimum the app takes** (without its own copy of the MusicBrainz database):

```
Artist        catalog id, name, aliases (for transliteration)
Album         = release group: id, artist, title, year, type (album | single | ep | compilation)
Track         = recording + position: title, artist(s), duration, ISRC?, number, disc
TrackKey      ISRC, or without it (artist key, title key, duration ±3 s)
```

How to merge the three catalogs **[measured on Deezer, docs for the others]**:
- Deezer: `record_type` = album / ep / single (Radiohead has all three); the track list has `isrc`, `duration`,
  `track_position`, `disk_number`, `title_short` and a separate `title_version` ("Remix", "Live" and so on, no
  need to dig it out of the title).
- MusicBrainz: `primary-type` on the release group, ISRC on the recording; a recording search by ISRC
  `/ws/2/isrc/…` with `inc=releases+release-groups` gives every album holding the recording. The limit is 1
  request/s, and during the run it answered 503 **[measured]**, so MusicBrainz is only a supplement.
- iTunes: no ISRC; merged by title and `trackTimeMillis`.
- Merging: the same ISRC means one recording; without an ISRC, the same artist key, title key and a duration
  within 3 s.

## 4. How to model a release

A release (a torrent or a Soulseek user's folder) is a tree of paths with sizes. The file list is in the torrent
metadata before any audio is downloaded. Parsing of each audio file:

```
"Земфира/02. Синглы и мини альбомы/2018 - Джозеф/01 - Джозеф.mp3"
  folders: artist "Земфира" · section "Синглы и мини альбомы" (singles and EPs) · year 2018 · album "Джозеф"
  file:    number 01 · title "Джозеф" · format mp3 · size
```

Parsing rules:
- Track and disc number: `01`, `01.`, `1-03`, `CD2/…`, `Disc 2/…`.
- "Artist - Title" in a file name: the prefix is cut off if it matches the artist. In compilations ("Баста,
  Zivert - неболей") the artists go to a separate field.
- Album folder: "2018 - Джозеф", "Artist - Album (2018) [FLAC]"; the year and format in brackets are picked out.
- Title key: lower case, ё→е, no diacritics, Cyrillic transliterated to Latin on both sides (Molchat Doma "Ty Zhe
  Ne Znaesh" and "Ты же не знаешь" give one key), without "feat./ft./prod.", the contents of brackets kept apart.
- Versions: remix, live, instrumental, backing track, acoustic, demo, radio edit count as **another recording** if
  the catalog title lacks them. "Remastered", "Deluxe" and the edition year count as the same recording.
- Cue + one image (FLAC/APE + .cue): the file list holds one big file. The .cue itself has to be downloaded
  (kilobytes, one piece), then `TRACK nn`, `TITLE`, `INDEX 01 mm:ss:ff` (75 frames per second **[docs]**) are read
  and a time range is played. The sample has such releases (Burial, Coldplay "image+.cue") **[measured]**. This is
  a separate step of the plan.

Release sizes **[measured, 240 releases]**: median 91 files, the largest 3525 files. An example of a good
discography: `БИ-2/3) Синглы, макси-синглы, EP`s/27.1) 2025 - Танцуй (feat. Л. Вайкуле) [M2™]/01. Танцуй (feat. Л. Вайкуле).flac`.

## 5. Matching algorithm

A tap on a track (or opening an album) must not wait for the network, so the work splits into "ahead of time" and
"on tap".

**Ahead of time, as soon as search results appear rather than on tap (confirmed by ilia on 2026-11-29), in
parallel and independently for each artist and album on screen:**
1. Catalog: the album's tracks with ISRCs and durations (Deezer, one request, ~0.35 s **[measured]**). For a
   single also: which albums of the same artist hold this recording (by ISRC or by key and duration). 15 of 54
   singles are such (11 by ISRC) **[measured]**; that album's title is added to the tracker queries, because
   trackers name releases after albums.
2. Trackers: "artist" (discographies and compilations are there), "artist album", and for a single also "artist
   track".
3. File lists of the best releases from **all** sources, not only from fallbacks after an empty answer (by seeds;
   .torrent 0.6–2.7 s, magnet 2.7–3.6 s median **[measured]**, all of an artist's releases in parallel), parsing,
   writing to the index. Knaben's .torrent link via RuTracker answered 500 and 429, while the metadata came by
   magnet **[measured]**: so magnet only.

**Index on the device:** for each artist `title key → [(infohash, file index, path, size, format, seeds)]`. Kept on
disk (it is kilobytes); a release parsed once is not parsed again. The index lives across launches, so going back
to an artist is instant.

**On tap:** a lookup in the index (4–8 ms median in the prototype without an index **[measured]**), then the best
file is chosen:
1. The title key matches exactly, and the artist is in the path or in the release title (the same "no foreign
   album" rule, at the track level).
2. If there are several matches (identical "Intro"s): closer by track number and album folder, a duration from the
   file size that does not contradict the catalog (mp3 320: size/40,000 = seconds; for FLAC only roughly), and the
   version matches both ways: a remix in the catalog does not take the original, the original does not take a
   remix or an instrumental. Version words in two languages ("remix", "ремикс", "instrumental", "инструментальная
   версия", "гитарная версия", "acoustic", "live"…), and Deezer sends the version in a separate field
   `title_version`. The prototype lacked this, hence its 5 errors. ilia's decision (2026-11-29): if there is no
   original but there is a live or remastered one, offer it marked "live" / "remaster" rather than "not found".
3. Among the fitting ones: already downloaded on disk, then a release already open, then more seeds, then the
   format by the setting.
4. The exact duration and tags can be checked from the first piece of the file, which is downloaded anyway to
   start the sound (`prefetchStart`); with a difference over 5 s the next candidate is taken.

If nothing is found: the track is greyed out with the caption "not on the trackers", and Soulseek is searched for
"artist track" (Soulseek folders go through the same parsing).

## 6. Measurement

Set: 26 artists. The first 18: Russian and Western, from Баста and Zivert to Radiohead and Burial. 8 more were added
after the decision to remove RuTracker, for the international audience and the underground: Aphex Twin, Boards of
Canada, Kendrick Lamar, Billie Eilish, Fontaines D.C., Death Grips, Ploho, Буерак. For each, the 3 latest singles from
Deezer and the lead track of each, 78 in all. Sources: Rutor (.torrent), NNM-Club, Knaben and torrents-csv (magnet
through libtorrent, as in the app). Up to 8 releases per artist plus up to 6 for the query "artist track". Run in
GitHub Actions from the US, 2026-11-28, 27 minutes.

| Metric | Current logic (substring of the path, 6 releases) | Track matching |
|---|---|---|
| File found, all 78 singles | 42 searching all sources, fewer the way the app searches | **50** |
| The same without RuTracker releases from the Knaben index | — | **31** |
| First 18 artists: all / without RuTracker | 31 / — | 33 / 18 of 54 |
| 8 Western and underground: all / without RuTracker | 11 / — | 17 / 13 of 24 |
| By source (without RuTracker) | — | torrents-csv 15, NNM-Club 12, Knaben 10, Rutor 9 |
| 64 singles without remixes and versions | 33 | 37 |
| Certainly another version among those found (run on 54) | not labeled | 5 of 34, 5 more disputable |
| Matching time | — | 4 ms median, 49 ms max |
| Release file list | .torrent 2.7 s median (n=146), magnet 3.6 s (n=94), 94 releases did not answer within 25 s | the same, but ahead of time |
| Singles whose recording is on an album of the same artist in Deezer | 24 of 78 (20 by ISRC) | |

**Soulseek [measured, 2026-11-29, the same set of 78 singles, search "artist track", CI account]:** a file with the
track title in its name was found for 61 of 78, with a median answer in 1.0 s. Where the trackers found nothing (28
singles), Soulseek gave 18, but checked by hand about 11 of them are right: Макс Корж (all 3 fresh singles), Ploho
("Напалм", "Плохо с тобой"), Буерак, Слава КПСС "Во все принцы", Burial "Chemz", Kygo "Stars Will Align", "Ma
Meilleure Ennemie". The other 7 are someone else's tracks or DJ versions ("Intro", "Amapiano Edit"), which the strict
matching of step 1 drops. In total, trackers plus Soulseek: about **61 of 78**, and Russian underground is covered
precisely by Soulseek.

The previous run (54 singles, Rutor and Knaben only): by tracks 34, current logic 30, and the way the app searches,
about 9.

Observations **[measured]**:
- The current substring logic finds almost as many on the same releases (42 against 50): the difference is not in
  the algorithm but in which releases are looked at at all. But the substring is imprecise: for "брызги" it gives 7
  files, for "Крым" 2, and finds the single "Обломки чувств" in Noize MC's discography (correct: it is feat.
  Монеточка, but the source must be labeled).
- Discographies with a singles folder exist for almost every Russian artist of the set (Баста "111 синглов", БИ-2,
  Zivert "4 сингла", Ленинград "85 Singles"), but when a single is newer than the release, it is not there.
- A tracker search for an artist answered with "someone else" (Баста/Гуф, ДДТ "featuring Ленинград", After The
  Burial for Burial) is normal: the rule "artist in the path or in the release title" at the file level is a must.
- Western underground is covered by public "complete discography" releases (Death Grips, Boards of Canada): torrents-csv
  and Knaben (not from RuTracker) find them. Russian underground (Ploho, Буерак) was found nowhere.
- A decision needed from you: Knaben also serves RuTracker releases (the magnet works without a login). If they stay,
  we find 50 of 78; if "without RuTracker" means without them too, 31 of 78.
- MusicBrainz answered 503 to the ISRC search from GitHub Actions in three runs of three: it cannot be relied on in
  the path to sound.
- The catalogs answer fast: Deezer 0.3–0.7 s, iTunes 0.02–0.4 s, MusicBrainz 0.5–2.3 s.

Proposed permanent metrics (`METRIC` lines in CI, as CLAUDE.md requires):
- `track_match_found` = share of tracks in the control set for which a file is found (singles, album tracks, tracks
  with feat., Cyrillic and Latin). Separately `single_match_found`.
- `track_match_wrong` = number of wrong files on the labeled set (the expected path is written in the test). Target
  0: a wrong track is worse than an honest "no".
- `track_match_ms` = index lookup time (prototype without an index: 4–8 / 49–51 ms).
- `artist_index_cold_s` = from the artist showing up to the index being ready.
- `single_tap_to_sound_s` on the emulator: from a tap on a single in search to sound.
- `album_tap_to_tracks_s` should fall from ~3 s to the catalog's answer time (~0.4 s), see below.

## 7. Search by level (after the screenshots)

We take the idea of the split; the look stays ours. Tabs above the results: **Top · Artists · Albums · Tracks** (the
"Releases" tab moves to "Debug", decided 2026-11-29). No playlists, podcasts or radio.

Catalog requests per input (in parallel), time of one answer **[measured from the US]**:

| Level | Deezer | iTunes (RU) | MusicBrainz |
|---|---|---|---|
| Artists | `search/artist` 0.35 s | `entity=musicArtist` 0.25 s | `artist` 0.5 s |
| Albums | `search/album` 0.4 s (as now) | `entity=album` (as now) | `release-group` (as now) |
| Tracks | `search/track` 0.34 s | `entity=song` 0.44 s | `recording` 2.1 s, limit 1/s: not called on every input |

"Top": the first card is an exact match of the query with an artist name (taking transliteration into account:
"глюкоза" = "Glukoza"), otherwise with an album title, otherwise with a track. Below it, mixed: two or three
artists, then albums and tracks in the catalog's answer order (Deezer has a `rank` field, popularity), no more than
two of one type in a row. An album row: "Artist · 2026 · single" (the type from `record_type` / `primary-type`).

Navigation: artist → their page (Albums, Singles and EPs, Compilations from `artist/{id}/albums` by `record_type`;
popular tracks from `artist/{id}/top`) → album → tracks. A tap on a track plays it (the rule of PR 48 stays: an album
only opens, sound starts from a track).

Also visible on your screenshots: "Glukoza" and "Глюк'oZa" are two different artists there. Merging such names by
transliteration is risky (different people with similar names); the proposal is not to merge but to show them side
by side **[assumption]**.

How it fits the current tabs: "Albums" becomes a tab of the new search, "Releases" stays as it is (manual release
choice), likes and history (PR 47) do not change, except that a track can be liked too.

Covers (checked in the code on 2026-11-29): today each visible row loads its own cover, in parallel, with a memory
and disk cache (`ui/Cover.kt`), but only once the row is on screen; nothing loads ahead of time and nothing is
measured. In step 4 the covers (and artist photos) of the first results start loading as soon as the catalog
answers, together with the release warm-up, and a metric `search_to_covers_s` appears.

## 8. What changes in the UI and the player

- **An album opens as the catalog's track list at once** (~0.4 s), not after a release is found and opened (~3 s,
  `album_tap_to_tracks_s`). Tracks whose file is still being searched for show a spinner (ilia's request on
  2026-11-29: it shows the track is being searched for); tracks not found are greyed out. An album that exists only
  inside a discography is found the same way as a standalone one.
- **A single** plays a file from an album or a discography. Under the title in the player: "from «Бордерлайн
  (deluxe edition)» · Земфира discography · Rutor". The source drop-down (PR 52) lists all files found for this
  track, from fast to slow.
- **Warm-up** (PR 45) warms not "the album's likely release" but the artist index: the artist search and the file
  lists of the best releases. One discography covers all albums and singles at once.
- The "no foreign album" rule becomes a track-level rule and stricter than now: an exact title key plus the artist,
  not a substring of the path.

## 9. Plan by step

| Step | What | Size | Risk |
|---|---|---|---|
| 1 | Path parsing, keys, matching: pure functions + unit tests on real paths from the measurement + a live test with `track_match_*` metrics | ~300 lines, 1 PR | Low, does not touch the UI |
| 2 | Album tracks from the catalog (Deezer `/album/{id}/tracks`, MusicBrainz release, iTunes lookup), the album opens as a list at once, a file for each track from the index | medium, 1–2 PRs | Medium: changes the album screen and `StreamController`; editions with bonus tracks will not match the catalog |
| 3 | Artist index on disk + warm-up instead of the current one (after PR 45 is merged) | medium | Load on trackers (Knaben answered 429 to frequent .torrent requests **[measured]**), needs pacing and a cache |
| 4 | Search by level: Top / Artists / Albums / Tracks / Releases, artist page | medium–large, 2 PRs | Conflicts with PRs 52, 53 (translation), better after they merge |
| 5 | A single and a track from search play from any release, source caption, a track's source list | small on top of 2–4 | — |
| 6 | Cue + image | medium | Media3 time range inside FLAC/APE; Media3 does not play APE **[assumption]** |
| 7 | Soulseek: search "artist track", the same folder parsing | small | — |

Steps 1 and 2 bring the main benefit; 4 can be done in parallel with 2–3 in another branch.

## 10. Questions for you

1. ~~Open an album at once as the catalog's track list?~~ Answer 2026-11-29: yes, tracks not found greyed out.
2. ~~What to play after a single?~~ Answer 2026-11-29: other singles and the artist's popular tracks.
3. ~~If there is no original but there is a live or remastered one: offer it marked, or "not found"?~~
   Answer 2026-11-29: offer it marked.
4. ~~Keep the "Releases" tab in search or move it to debug?~~ Answer 2026-11-29: move it to "Debug".
5. ~~Keep the RuTracker releases that come through Knaben?~~ Answer 2026-11-29: keep them (50 of 78).

## 11. Not checked

- Whether Deezer and iTunes are reachable from Russia (all measurements are from the US).
- Precision (wrong files) is so far judged only by the name key matching; there is no labeled set yet: that is the
  first task of step 1.
- RuTracker directly and NNM-Club were not in the measurement (NNM has no .torrent without a login).
