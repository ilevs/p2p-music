# Music sources for Peerlude: what there is and what to add

Date: 2026-11-29. Selection rule: only sources with public data and no user login. The one exception is Soulseek.
Sources are judged by their coverage across countries, the underground included.

## How it was measured

All requests ran from GitHub Actions (a server in the US), branch `claude/project-thread-swh6bv`, workflow "Source
probe", runs 1–8. The scripts and the workflow are in the history of branch `claude/project-thread-swh6bv` (commits
"Probe …") and in the project files `sources/probes/`. A query is built as in the app, "artist album". A hit is a
result whose title contains the album title.

Three album sets were used:
- **RU+West, 16 albums**: Кино, Сплин, Земфира, Би-2, КиШ, Аквариум, Pink Floyd, Radiohead, Massive Attack, Daft
  Punk, Burial, Molchat Doma, Слава КПСС, Oxxxymiron, Монеточка, Скриптонит.
- **Intl, 18 albums**: Taylor Swift, Adele, Kendrick Lamar, Beyoncé, Bad Bunny, Rosalía, Shakira, Stromae, Måneskin,
  Rammstein, BTS, BLACKPINK, Utada Hikaru, YOASOBI, Burna Boy, Fela Kuti, Tarkan, Caetano Veloso.
- **Underground, 14 albums**: Have a Nice Life, Grouper, Duster, Mount Eerie, Lingua Ignota, Machine Girl, Sewerslvt,
  Sematary, Haru Nemuri, Буерак, Shortparis, Кровосток, Аигел, Molchat Doma.

**Liveness** was checked like this: the best hit for each album was opened as a magnet in libtorrent, waiting up to
90 seconds for metadata. The time the metadata took is not precise in this measurement: the check started 20 s after
adding. So only the count of live ones is given. The real time from tap to sound in the app is measured by
install-check; this measurement does not replace it.

## In the code now

| What | Role | Login |
|---|---|---|
| Rutor | main tracker | no |
| RuTracker | main tracker, removed in PR 58 | yes, behind Cloudflare |
| Knaben | fallback, searched only if the trackers found nothing | no |
| NNM-Club | fallback | not for search, needed for .torrent |
| Soulseek | fallback, if the trackers did not find the album | yes (the exception to the rule) |
| MusicBrainz + iTunes RU + Deezer | album catalog, results merged | no |

## Content sources (torrents)

| Source | Country | RU+West | Intl | Underground | Answer | Live releases | Note |
|---|---|---|---|---|---|---|---|
| **torrents-csv** | international, DHT index | 7/16 | **13/18** | 2/14 | 0.3–0.4 s | **7/7** | open JSON API, gives infohash and seeds, no Cloudflare |
| **Knaben** (already in the code) | aggregator of TPB/1337x/RuTracker | 5/16 | **14/18** | 4/14 | 0.2 s | **5/5** | 14 of 14 intl hits lossless, but now searched only as a fallback |
| Rutor (already in the code) | RU | 10/16 | 9/18 | 1/14 | 0.4 s | 6/10 | |
| NNM-Club (already in the code) | RU | 12/16 | 9/18 | 2/14 | 0.4 s | 2/11 | Russian swarms, barely answer from the US |
| bt4g | international, DHT index | **14/16** | 14/18 | not measured (429) | 0.2 s | **2/14** | finds everything, but nearly all of it is dead; answers 429 after 15 requests |
| bitsearch | international, DHT index | 7/16 | 9/18 | 2/14 | 0.75 s | not measured | half the requests get 429 |
| therarbg | international | 4/16 | 5/18 | 2/14 | 0.2 s | not measured | |
| archive.org | international, legal | 8/16 | 8/18 | 5/14 | 0.3–0.9 s | not measured | every item has a torrent; strong in netlabels and live recordings, many random uploads |
| nyaa | JP | 0/16 | 4/18 | 0/14 | 0.4 s | not measured | Japanese music and anime |
| tokyotosho | JP | — | 2/18 | 0/14 | 1.5–2 s | not measured | slow |
| torrentdownloads, limetorrents | international | — | 17/18, 8/18 | 14/14, 14/14 | 0.3–0.9 s | not measured | **result not verified**: the parser is generic and may have counted "related searches" links. limetorrents often times out |
| oxtorrent | FR | — | 4/18 | 0/14 | 0.1 s | | |
| TPB API (apibay) | international | 3/16 | — | — | 20 s, timeouts | | barely answers |

**Unreachable or closed**:
- Behind Cloudflare: 1337x and its mirrors, ext.to, torlock, rargb, yourbittorrent, comando (BR).
- Connection refused: Kinozal.
- Does not open because of a certificate (TLS) error: underverse.
- Domain for sale: torrent9 (FR).
- Not working: dontorrent, mejortorrent (ES), ilcorsaronero (IT), torrentgalaxy and tgx.
- Domain taken over by another site: idope.
- JavaScript check: btsow (CN).
- Not found at its address: megapeer.
- `api.rutracker.cc` still answers "Temporarily disabled".

**DHT search without a tracker.** The DHT cannot be searched by words, only by hash. Searching by title needs an
index collected over weeks (BEP 51), which is a server's job, not a phone's. bt4g, torrents-csv and bitsearch are
exactly such ready-made indexes. The app already uses the DHT itself to find peers for a magnet.

**Soulseek** was not in this measurement: it needs an account, and CI logs in only in install-check. From earlier
measurements: search 3–5 s, sound 40–127 s after a tap on a folder. For the underground it is probably stronger than
any tracker, but that is not measured.

## Metadata sources (album catalogs)

| Catalog | Country | RU+West | Intl | Underground | Answer | Key | Note |
|---|---|---|---|---|---|---|---|
| **Deezer** (already in the code) | FR, worldwide | 16/16 | 17/18 | **14/14** | 0.3 s | no | best on every set |
| **Discogs** | worldwide | 12–14/16 | **17/18** | **13/14** | 0.15–0.2 s | **not needed** | knows the underground, labels and formats best. Without a key the limit is about 25 requests a minute; bursts got 429 |
| **NetEase Cloud Music** | CN | — | 17/18 | 11/14 | 1.0–1.2 s | no | strong in Asia |
| TheAudioDB | worldwide | 12/16 | 12/18 | 9/14 | 0.15 s | public test key "123" | |
| iTunes (US/JP/BR/IN/KR) | per country | 12/16 (RU) | 7–9/18 | 0–1/14 | 0.2 s | no | often got 429 and 403 from CI, so the numbers are low. 0 in KR |
| MusicBrainz (already in the code) | worldwide, open | 7/16 (half 503) | 8/18 (half 503) | 6/14 (half 503) | 0.45 s | no | GitHub runners hit the rate limit. The last fair measurement in CI: 14–15/17 |
| Wikidata | worldwide, open | 15/16 by album title | 0 for "artist + album" | 0 | 0.1–0.2 s | no | searches only by the exact title |
| JioSaavn | IN | — | 5/18 | 2/14 | 0.3 s | no | |
| Naver VIBE (KR), Anghami (MENA) | | — | 17/18, 18/18 | 14/14, 14/14 | 0.3–0.8 s | no | **result not verified**: they answer, but the answer was not parsed, only searched for a string in the page |
| Bandcamp | worldwide, indie | — | 0 | 0 | 0.1 s | no | the JSON API returns an HTML stub; search found no results. Needs a separate look, "not measured" for now |
| Audius | decentralized | — | 0 | 0 | 0.2 s | no | mostly single tracks there, no albums |
| Mixcloud | worldwide | — | — | 1/14 | 0.4 s | no | DJ mixes, not albums |
| Melon (KR) | | — | 0 | 0 | 1.7 s | | redirects to the mobile site |
| Boomplay (Africa) | | — | 0 | 0 | | | behind Cloudflare |
| Yandex Music | RU | 0 (451 from the US) | | | | no | region-locked, may work from Russia, not checked |
| Jamendo, Last.fm | worldwide | | | | | free app key needed | no user login needed; ilia decides |
| Spotify, Tidal, Qobuz, SoundCloud | | | | | | developer token needed | do not fit the rule |

## Recommendation

**Content, in order:**
1. **Add torrents-csv** as a main source next to Rutor, not a fallback. It searches international music well
   (13/18), all its hits are live (7/7), it has an open JSON API and no Cloudflare. The code is small, modeled on
   Knaben.
2. **Reconsider Knaben's role.** On international music it gets 14/18, all lossless and all live. Now it is only a
   fallback, because on 2026-11-28 its results tripled the time to sound (from 6–10 to 24–39 s), but back then it
   picked slow RuTracker releases. `album_tap_to_sound_s` must be measured again with it among the main sources, now
   without RuTracker.
3. Add archive.org later for the underground and netlabels.
4. Do not add bt4g now: the best coverage, but only 2 of 14 releases are alive, plus the rate limit. It can come back
   as the last fallback with a liveness filter.

**Metadata, in order:**
1. **Add Discogs**: the best after Deezer, especially in the underground (13/14), no key needed. It needs to stay
   within about 25 requests a minute; a cache and one request at a time are enough.
2. **Add NetEase** for Asian music.
3. Wikidata and TheAudioDB are not worth adding: they only repeat what Deezer and Discogs already give.

**ilia's decision (2026-11-29):** services with a free app key (Last.fm, Jamendo) are not taken for now; come back to
them if the catalogs' coverage falls short.

## Not checked

- All numbers come from the US. From Russia Deezer or iTunes may not work, while Yandex Music, on the contrary, may.
- Rows marked "not verified" need a real parser before drawing conclusions.
- Soulseek and the time to sound were not measured here.
- Numbers from a single run are noisy, and 429s from bt4g, bitsearch and iTunes lower their results.
