"""Where track search spends its time: per-catalog latency (cold/warm), hit rate, as-you-type prefixes.

Throwaway research probe for the track-search report; not for main.
"""

import gzip
import http.client
import json
import ssl
import statistics
import sys
import time
import unicodedata
import urllib.parse

UA = "Peerlude/0.1 ( https://github.com/ilevs/p2p-music )"
CTX = ssl.create_default_context()

# (query, expected artist, expected track): international, Russian, underground.
SET = [
    ("pink floyd comfortably numb", "pink floyd", "comfortably numb"),
    ("radiohead airbag", "radiohead", "airbag"),
    ("daft punk one more time", "daft punk", "one more time"),
    ("billie eilish bad guy", "billie eilish", "bad guy"),
    ("kendrick lamar humble", "kendrick lamar", "humble"),
    ("the prodigy firestarter", "prodigy", "firestarter"),
    ("aphex twin xtal", "aphex twin", "xtal"),
    ("burial archangel", "burial", "archangel"),
    ("boards of canada roygbiv", "boards of canada", "roygbiv"),
    ("death grips guillotine", "death grips", "guillotine"),
    ("king gizzard rattlesnake", "king gizzard", "rattlesnake"),
    ("hiatus kaiyote nakamarra", "hiatus kaiyote", "nakamarra"),
    ("sufjan stevens chicago", "sufjan stevens", "chicago"),
    ("molchat doma судно", "molchat doma", "судно"),
    ("кино группа крови", "кино", "группа крови"),
    ("земфира искала", "земфира", "искала"),
    ("макс корж малиновый закат", "макс корж", "малиновый закат"),
    ("oxxxymiron где нас нет", "oxxxymiron", "где нас нет"),
    ("shortparis страшно", "shortparis", "страшно"),
    ("ploho любовь", "ploho", ""),
    ("буерак", "буерак", ""),
    ("скриптонит положение", "скриптонит", "положение"),
    ("little big skibidi", "little big", "skibidi"),
    ("ic3peak смерти больше нет", "ic3peak", "смерти больше нет"),
]

PREFIX_SET = ["radiohead airbag", "кино группа крови", "aphex twin xtal", "shortparis страшно"]


def norm(s):
    s = unicodedata.normalize("NFKD", s.lower()).replace("ё", "е")
    return "".join(c for c in s if c.isalnum() or c == " ")


class Conn:
    """One keep-alive connection per host, like OkHttp's pool."""

    def __init__(self):
        self.pool = {}

    def get(self, url, fresh=False):
        u = urllib.parse.urlsplit(url)
        if fresh or u.netloc not in self.pool:
            if u.netloc in self.pool:
                self.pool[u.netloc].close()
            self.pool[u.netloc] = http.client.HTTPSConnection(u.netloc, timeout=20, context=CTX)
        c = self.pool[u.netloc]
        path = u.path + ("?" + u.query if u.query else "")
        t0 = time.monotonic()
        try:
            c.request("GET", path, headers={"User-Agent": UA, "Accept-Encoding": "gzip"})
            r = c.getresponse()
            ttfb = time.monotonic() - t0
            body = r.read()
            total = time.monotonic() - t0
            raw = len(body)
            if r.getheader("Content-Encoding") == "gzip":
                body = gzip.decompress(body)
            return r.status, ttfb * 1000, total * 1000, raw, body
        except Exception as e:  # noqa: BLE001
            self.pool.pop(u.netloc, None)
            return f"ERR {type(e).__name__}", 0, (time.monotonic() - t0) * 1000, 0, b""


def q(s):
    return urllib.parse.quote(s)


ENDPOINTS = {
    "deezer_track": lambda s: f"https://api.deezer.com/search/track?q={q(s)}&limit=25",
    "deezer_album": lambda s: f"https://api.deezer.com/search/album?q={q(s)}&limit=25",
    "itunes_song_ru": lambda s: f"https://itunes.apple.com/search?term={q(s)}&country=RU&media=music&entity=song&limit=25",
    "itunes_album_ru": lambda s: f"https://itunes.apple.com/search?term={q(s)}&country=RU&media=music&entity=album&limit=25",
    "mb_releasegroup": lambda s: f"https://musicbrainz.org/ws/2/release-group?query={q(s)}&limit=25&fmt=json",
    "mb_recording": lambda s: f"https://musicbrainz.org/ws/2/recording?query={q(s)}&limit=25&fmt=json",
    "discogs_master": lambda s: f"https://api.discogs.com/database/search?q={q(s)}&type=master&per_page=25",
}


def tracks_of(name, body):
    """(artist, title) pairs from a track search answer."""
    try:
        j = json.loads(body)
    except Exception:  # noqa: BLE001
        return []
    if name == "deezer_track":
        return [(t["artist"]["name"], t["title"]) for t in j.get("data", [])]
    if name == "itunes_song_ru":
        return [(t.get("artistName", ""), t.get("trackName", "")) for t in j.get("results", [])]
    if name == "mb_recording":
        return [
            (" ".join(a.get("name", "") for a in t.get("artist-credit", [])), t.get("title", ""))
            for t in j.get("recordings", [])
        ]
    return []


def rank(pairs, artist, title):
    for i, (a, t) in enumerate(pairs):
        if norm(artist) in norm(a) and (not title or norm(title) in norm(t)):
            return i + 1
    return None


def pct(xs, p):
    xs = sorted(xs)
    return xs[min(len(xs) - 1, int(round(p / 100 * (len(xs) - 1))))] if xs else None


def main():
    conn = Conn()
    rows = {n: [] for n in ENDPOINTS}
    hits = {n: [] for n in ("deezer_track", "itunes_song_ru", "mb_recording")}
    last = {}
    for i, (query, artist, title) in enumerate(SET):
        for name, make in ENDPOINTS.items():
            host = urllib.parse.urlsplit(make("x")).netloc
            # MusicBrainz: 1 req/s per address; Discogs: 25/min without a key. Space them as a polite client.
            gap = {"musicbrainz.org": 1.1, "api.discogs.com": 2.5}.get(host, 0)
            wait = gap - (time.monotonic() - last.get(host, 0))
            if wait > 0:
                time.sleep(wait)
            last[host] = time.monotonic()
            status, ttfb, total, raw, body = conn.get(make(query), fresh=(i == 0))
            rows[name].append((query, status, ttfb, total, raw, i == 0))
            if name in hits:
                hits[name].append((query, rank(tracks_of(name, body), artist, title), tracks_of(name, body)[:3]))

    print("## Latency per catalog, warm keep-alive (ms), 24 queries, US runner")
    for name, rs in rows.items():
        ok = [r for r in rs if r[1] == 200 and not r[5]]
        cold = [r for r in rs if r[5]]
        errs = [r[1] for r in rs if r[1] != 200]
        tot = [r[3] for r in ok]
        print(
            f"{name}: ok {len(ok) + sum(1 for r in cold if r[1] == 200)}/{len(rs)}"
            f" median {statistics.median(tot) if tot else None:.0f} p90 {pct(tot, 90):.0f} max {max(tot) if tot else 0:.0f}"
            f" | cold first {cold[0][3]:.0f} ({cold[0][1]}) | bytes median {statistics.median(r[4] for r in ok) if ok else 0:.0f}"
            f" | errors {errs}"
        )
        for r in rs:
            print(f"   {r[0]!r}: {r[1]} ttfb {r[2]:.0f} total {r[3]:.0f} bytes {r[4]}")
        print(f"METRIC probe_{name}_median_ms={statistics.median(tot) if tot else -1:.0f}")

    print("\n## Track found (rank of expected artist+track in top 25)")
    for name, hs in hits.items():
        top1 = sum(1 for h in hs if h[1] == 1)
        top3 = sum(1 for h in hs if h[1] and h[1] <= 3)
        anyr = sum(1 for h in hs if h[1])
        print(f"{name}: top1 {top1}/{len(hs)} top3 {top3}/{len(hs)} any {anyr}/{len(hs)}")
        for h in hs:
            print(f"   {h[0]!r}: rank {h[1]} first {h[2]}")
    union = sum(
        1 for i in range(len(SET)) if any(hits[n][i][1] and hits[n][i][1] <= 3 for n in hits)
    )
    print(f"union top3 {union}/{len(SET)}")

    print("\n## As-you-type prefixes (deezer_track, itunes_song_ru): rank of expected track")
    for full in PREFIX_SET:
        artist, title = next((a, t) for qq, a, t in SET if qq == full)
        for n in (3, 5, 8, 12, len(full)):
            p = full[:n]
            for name in ("deezer_track", "itunes_song_ru"):
                status, _, total, _, body = conn.get(ENDPOINTS[name](p))
                pairs = tracks_of(name, body)
                print(
                    f"   {name} {p!r}: {status} {total:.0f} ms, results {len(pairs)},"
                    f" artist rank {rank(pairs, artist, '')}, track rank {rank(pairs, artist, title)}"
                )

    print("\n## Burst: 10 prefix requests back to back per host (rate limits as you type)")
    for name in ("deezer_track", "itunes_song_ru", "mb_recording", "discogs_master"):
        codes, times = [], []
        for k in range(10):
            status, _, total, _, _ = conn.get(ENDPOINTS[name]("radiohead airbag"[: 3 + k]))
            codes.append(status)
            times.append(total)
        print(f"   {name}: codes {codes} median {statistics.median(times):.0f} ms")
        time.sleep(3)

    print("\n## Catalog sizes (for an on-device index)")
    time.sleep(2)
    for kind in ("recording", "release-group", "artist"):
        status, _, _, _, body = conn.get(f"https://musicbrainz.org/ws/2/{kind}?query=*:*&limit=1&fmt=json")
        try:
            print(f"   musicbrainz {kind}: {json.loads(body).get('count')}")
        except Exception:  # noqa: BLE001
            print(f"   musicbrainz {kind}: {status}")
        time.sleep(1.2)


if __name__ == "__main__":
    sys.exit(main())
