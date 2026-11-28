"""Probe of candidate music sources: answer time, results, album hits. Prints METRIC/ROW lines. Research only."""

import gzip
import html
import json
import re
import statistics
import sys
import threading
import time
import urllib.parse
import urllib.request

ALBUMS = [
    ("Кино", "Группа крови"), ("Сплин", "Гранатовый альбом"), ("Земфира", "Прости меня моя любовь"),
    ("Би-2", "Мяу кисс ми"), ("Король и Шут", "Акустический альбом"), ("Аквариум", "Радио Африка"),
    ("Pink Floyd", "The Dark Side of the Moon"), ("Radiohead", "OK Computer"), ("Massive Attack", "Mezzanine"),
    ("Daft Punk", "Discovery"), ("Burial", "Untrue"), ("Molchat Doma", "Этажи"),
    ("Слава КПСС", "Трудно быть с Богом"), ("Oxxxymiron", "Красота и уродство"),
    ("Монеточка", "Раскраски для взрослых"), ("Скриптонит", "Уроборос"), ("Джон Гарик", ""),
]
UA = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36"
LOSSLESS = re.compile(r"flac|\bape\b|\bwav\b|alac|lossless|24[- ]?bit|hi-?res", re.I)
q = urllib.parse.quote
out_lock = threading.Lock()


def norm(s):
    s = html.unescape(re.sub(r"<[^>]+>", " ", s)).lower().replace("ё", "е")
    return re.sub(r"[^\w]+", " ", s).strip()


def fetch(url, data=None, headers=None, enc="utf-8"):
    h = {"User-Agent": UA, "Accept-Encoding": "gzip", "Accept-Language": "ru,en;q=0.8"}
    h.update(headers or {})
    req = urllib.request.Request(url, data=data, headers=h)
    t = time.monotonic()
    try:
        with urllib.request.urlopen(req, timeout=20) as r:
            body, status, hdr = r.read(), r.status, r.headers
    except urllib.error.HTTPError as e:
        body, status, hdr = e.read(), e.code, e.headers
    except Exception as e:  # noqa: BLE001 - a probe reports every failure
        return None, f"ERR {type(e).__name__}: {e}"[:120], (time.monotonic() - t) * 1000
    ms = (time.monotonic() - t) * 1000
    if hdr.get("Content-Encoding") == "gzip":
        body = gzip.decompress(body)
    text = body.decode(enc, "replace")
    cf = hdr.get("cf-mitigated") or ("Just a moment" in text[:5000] and "challenge" in text)
    return text, f"{status}{' CF' if cf else ''}", ms


def rx(pattern, flags=re.S):
    return lambda text: [(t, None) for t in re.findall(pattern, text, flags)]


def rows_json(path, title, seeds=None):
    def parse(text):
        data = json.loads(text)
        for key in path:
            data = data.get(key, []) if isinstance(data, dict) else []
        return [(str(d.get(title, "")), d.get(seeds) if seeds else None) for d in data if isinstance(d, dict)]
    return parse


def rss(text):
    items = re.findall(r"<item>(.*?)</item>", text, re.S)
    out = []
    for it in items:
        t = re.search(r"<title>(?:<!\[CDATA\[)?(.*?)(?:\]\]>)?</title>", it, re.S)
        s = re.search(r"<nyaa:seeders>(\d+)", it)
        out.append((t.group(1) if t else "", int(s.group(1)) if s else None))
    return out


def rutor(text):
    rows = re.findall(r'<tr class="(?:gai|tum)">(.*?)</tr>', text, re.S)
    out = []
    for r in rows:
        t = re.search(r'<a href="/torrent/\d+/[^"]*">([^<]+)</a>', r)
        s = re.search(r'class="green"><img[^>]*>&nbsp;(\d+)', r)
        if t:
            out.append((t.group(1), int(s.group(1)) if s else None))
    return out


def knaben_req(query):
    body = {"search_type": "100%", "search_field": "title", "query": query, "categories": [1000000],
            "order_by": "seeders", "order_direction": "desc", "size": 50, "hide_xxx": True}
    return "https://api.knaben.org/v1", json.dumps(body).encode(), {"Content-Type": "application/json"}


def bandcamp_req(query):
    body = {"search_text": query, "search_filter": "a", "full_page": False, "fan_id": None}
    return ("https://bandcamp.com/api/bcsearch_public_api/1/autocomplete_elastic", json.dumps(body).encode(),
            {"Content-Type": "application/json"})


def get(template):
    return lambda query: (template.format(q=q(query), q1251=q(query, encoding="cp1251")), None, None)


# name, group, request(query) -> (url, data, headers), parser, encoding, needs-login note
CONTENT = [
    ("rutor", get("https://rutor.info/search/0/2/300/0/{q}"), rutor, "utf-8"),
    ("nnm_club", get("https://nnmclub.to/forum/tracker.php?nm={q}"),
     rx(r'class="genmed topictitle"[^>]*href="viewtopic\.php\?t=\d+"[^>]*><b>(.*?)</b>'), "cp1251"),
    ("knaben", knaben_req, rows_json(["hits"], "title", "seeders"), "utf-8"),
    ("apibay_tpb", get("https://apibay.org/q.php?q={q}&cat=100"), rows_json([], "name", "seeders"), "utf-8"),
    ("torrents_csv", get("https://torrents-csv.com/service/search?q={q}&size=50"),
     rows_json(["torrents"], "name", "seeders"), "utf-8"),
    ("bitsearch", get("https://bitsearch.to/search?q={q}&category=7"), rx(r'href="/torrent/[^"]+"[^>]*>(.*?)</a>'),
     "utf-8"),
    ("btdig", get("https://btdig.com/search?q={q}"), rx(r'class="torrent_name"[^>]*>\s*<a[^>]*>(.*?)</a>'), "utf-8"),
    ("bt4g", get("https://bt4gprx.com/search?q={q}&category=audio&page=rss"), rss, "utf-8"),
    ("nyaa", get("https://nyaa.si/?page=rss&c=2_0&q={q}"), rss, "utf-8"),
    ("limetorrents", get("https://www.limetorrents.lol/search/music/{q}/"),
     rx(r'class="tt-name"><a[^>]*></a><a href="[^"]*">([^<]+)</a>'), "utf-8"),
    ("1337x", get("https://1337x.to/category-search/{q}/Music/1/"), rx(r'href="/torrent/\d+/[^"]*/">([^<]+)</a>'),
     "utf-8"),
    ("therarbg", get("https://therarbg.to/get-posts/keywords:{q}:category:Music/"),
     rx(r'href="/post-detail/[^"]*"[^>]*>(.*?)</a>'), "utf-8"),
    ("megapeer", get("https://megapeer.vip/browse.php?search={q1251}"),
     rx(r'href="/torrent/\d+/[^"]*"[^>]*>(.*?)</a>'), "cp1251"),
    ("kinozal", get("https://kinozal.tv/browse.php?s={q1251}"), rx(r'href="/details\.php\?id=\d+"[^>]*>([^<]+)<'),
     "cp1251"),
    ("underverse", get("https://underverse.su/tracker.php?nm={q}"), rx(r'href="viewtopic\.php\?t=\d+"[^>]*>(.*?)</a>'),
     "utf-8"),
    ("archive_org", get("https://archive.org/advancedsearch.php?q={q}%20AND%20mediatype%3Aaudio&fl%5B%5D=title"
                        "&rows=50&output=json"), rows_json(["response", "docs"], "title"), "utf-8"),
]

META = [
    ("musicbrainz", get("https://musicbrainz.org/ws/2/release-group?query={q}&limit=25&fmt=json"),
     rows_json(["release-groups"], "title"), "utf-8"),
    ("itunes_ru", get("https://itunes.apple.com/search?term={q}&country=RU&media=music&entity=album&limit=25"),
     rows_json(["results"], "collectionName"), "utf-8"),
    ("deezer", get("https://api.deezer.com/search/album?q={q}&limit=25"), rows_json(["data"], "title"), "utf-8"),
    ("yandex_music", get("https://api.music.yandex.net/search?text={q}&type=album&page=0"),
     rows_json(["result", "albums", "results"], "title"), "utf-8"),
    ("bandcamp", bandcamp_req, rows_json(["auto", "results"], "name"), "utf-8"),
    ("theaudiodb", lambda query: (None, None, None), None, "utf-8"),  # by artist+album, set below
    ("discogs_nokey", get("https://api.discogs.com/database/search?q={q}&type=master"),
     rows_json(["results"], "title"), "utf-8"),
    ("lastfm_nokey", get("https://ws.audioscrobbler.com/2.0/?method=album.search&album={q}&format=json"),
     rows_json(["results", "albummatches", "album"], "name"), "utf-8"),
    ("spotify_nokey", get("https://api.spotify.com/v1/search?q={q}&type=album"),
     rows_json(["albums", "items"], "name"), "utf-8"),
    ("wikidata", get("https://www.wikidata.org/w/api.php?action=wbsearchentities&search={q}&language=ru&uselang=ru"
                     "&type=item&limit=20&format=json"), rows_json(["search"], "label"), "utf-8"),
]


def probe(name, request, parse, enc, albums, metadata):
    times, hits, counts, statuses, seeds, lossless = [], 0, [], {}, [], 0
    for artist, album in albums:
        query = f"{artist} {album}".strip()
        if name == "theaudiodb":
            url, data, headers = (f"https://www.theaudiodb.com/api/v1/json/123/searchalbum.php?s={q(artist)}"
                                  f"&a={q(album)}"), None, None
            parse = rows_json(["album"], "strAlbum")
        elif metadata and name == "wikidata":
            url, data, headers = request(album or artist)
        else:
            url, data, headers = request(query)
        text, status, ms = fetch(url, data, headers, enc)
        statuses[status] = statuses.get(status, 0) + 1
        rows = []
        if text is not None and status.startswith("2"):
            times.append(ms)
            try:
                rows = parse(text)
            except Exception as e:  # noqa: BLE001
                statuses[f"parse:{type(e).__name__}"] = statuses.get(f"parse:{type(e).__name__}", 0) + 1
        target = norm(album or artist)
        matched = [r for r in rows if target and target in norm(r[0])]
        if album:
            hits += bool(matched)
        else:
            print(f"ARTIST {name} «{artist}»: {len(matched)} of {len(rows)}: {[norm(r[0])[:60] for r in matched[:5]]}")
        counts.append(len(rows))
        seeds += [r[1] for r in matched if isinstance(r[1], int)]
        lossless += any(LOSSLESS.search(r[0]) for r in matched)
        if not matched and album:
            with out_lock:
                print(f"MISS {name}: {query} ({status}, {len(rows)} rows)")
        time.sleep(1.1)
    n = sum(1 for a in albums if a[1])
    med = round(statistics.median(times)) if times else -1
    best = statistics.median(seeds) if seeds else "-"
    with out_lock:
        print(f"METRIC probe_found_{name}={hits}/{n}")
        print(f"METRIC probe_median_ms_{name}={med}")
        print(f"ROW {name}|hits {hits}/{n}|median {med} ms|rows/query {statistics.median(counts) if counts else 0}"
              f"|lossless albums {lossless}|median seeds of hits {best}|status {statuses}")
        sys.stdout.flush()


def main():
    threads = [threading.Thread(target=probe, args=(*s, ALBUMS, False)) for s in CONTENT]
    threads += [threading.Thread(target=probe, args=(*s, ALBUMS, True)) for s in META]
    for t in threads:
        t.start()
    for t in threads:
        t.join()
    text, status, ms = fetch("https://api.rutracker.cc/v1/get_tor_topic_data?by=topic_id&val=6191486")
    print(f"ROW rutracker_api|status {status}|{round(ms)} ms|{(text or '')[:200]!r}")


if __name__ == "__main__":
    main()
