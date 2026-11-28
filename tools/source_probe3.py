"""Third probe: torrent sources from many countries, on an international album set. Generic anchor-text hits."""

import json
import os
import re
import statistics
import sys
import threading
import time

sys.path.insert(0, "tools")
from source_probe import LOSSLESS, fetch, norm, q  # noqa: E402

ALBUMS = [
    ("Taylor Swift", "1989"), ("Adele", "21"), ("Kendrick Lamar", "DAMN"), ("Beyonce", "Lemonade"),
    ("Bad Bunny", "Un Verano Sin Ti"), ("Rosalia", "Motomami"), ("Shakira", "Laundry Service"),
    ("Stromae", "Racine carree"), ("Maneskin", "Teatro d'ira"), ("Rammstein", "Mutter"),
    ("BTS", "Map of the Soul"), ("BLACKPINK", "The Album"), ("Utada Hikaru", "First Love"),
    ("YOASOBI", "THE BOOK"), ("Burna Boy", "African Giant"), ("Fela Kuti", "Zombie"), ("Tarkan", "Karma"),
    ("Caetano Veloso", "Transa"),
]
UNDERGROUND = [
    ("Have a Nice Life", "Deathconsciousness"), ("Grouper", "Dragging a Dead Deer Up a Hill"),
    ("Duster", "Stratosphere"), ("Mount Eerie", "A Crow Looked at Me"), ("Lingua Ignota", "Caligula"),
    ("Machine Girl", "WLFGRL"), ("Sewerslvt", "Draining Love Story"), ("Sematary", "Rainbow Bridge"),
    ("Haru Nemuri", "Shunka Ryougen"), ("Буерак", "Танцы по расчёту"), ("Shortparis", "Так закалялась сталь"),
    ("Кровосток", "Река"), ("Аигел", "1190"), ("Molchat Doma", "Этажи"),
]
SET = os.environ.get("SET", "intl")
if SET == "underground":
    ALBUMS = UNDERGROUND
lock = threading.Lock()


def anchors(text):
    return [a for a in re.findall(r"<a\b[^>]*>(.*?)</a>", text, re.S)]


def rss_titles(text):
    return re.findall(r"<item>.*?<title>(?:<!\[CDATA\[)?(.*?)(?:\]\]>)?</title>", text, re.S)


def json_titles(path, field):
    def parse(text):
        data = json.loads(text)
        for k in path:
            data = data.get(k, []) if isinstance(data, dict) else []
        return [str(d.get(field, "")) for d in data if isinstance(d, dict)]
    return parse


def knaben(query):
    body = {"search_type": "100%", "search_field": "title", "query": query, "categories": [1000000],
            "order_by": "seeders", "order_direction": "desc", "size": 50, "hide_xxx": True}
    return "https://api.knaben.org/v1", json.dumps(body).encode(), {"Content-Type": "application/json"}


def g(template):
    return lambda query: (template.format(q=q(query), p=q(query).replace("%20", "+"),
                                          d=q(query).replace("%20", "-")), None, None)


# name, region, request, parser (None = anchors)
SOURCES = [
    ("knaben", "intl (agg.)", knaben, json_titles(["hits"], "title")),
    ("torrents_csv", "intl (DHT)", g("https://torrents-csv.com/service/search?q={q}&size=50"),
     json_titles(["torrents"], "name")),
    ("bt4g", "intl (DHT)", g("https://bt4gprx.com/search?q={q}&category=audio&page=rss"), rss_titles),
    ("bitsearch", "intl (DHT)", g("https://bitsearch.to/search?q={q}&category=7"), None),
    ("rutor", "RU", g("https://rutor.info/search/0/2/300/0/{q}"), None),
    ("nnm_club", "RU", g("https://nnmclub.to/forum/tracker.php?nm={q}"), None),
    ("nyaa", "JP", g("https://nyaa.si/?page=rss&c=2_0&q={q}"), rss_titles),
    ("tokyotosho", "JP", g("https://www.tokyotosho.info/rss.php?terms={p}&type=2"), rss_titles),
    ("torrentgalaxy", "intl", g("https://torrentgalaxy.one/get-posts/keywords:{p}:category:Music/"), None),
    ("tgx_rs", "intl", g("https://tgx.rs/torrents.php?search={p}&c22=1&c26=1&c23=1&c25=1"), None),
    ("ext_to", "intl", g("https://ext.to/search/?q={p}&c=music"), None),
    ("torlock", "intl", g("https://www.torlock.com/music/torrents/{d}.html"), None),
    ("torrentdownloads", "intl", g("https://www.torrentdownloads.pro/search/?search={p}"), None),
    ("yourbittorrent", "intl", g("https://yourbittorrent.com/?q={p}&c=music"), None),
    ("glodls", "intl", g("https://glodls.to/search_results.php?search={p}&cat=22"), None),
    ("rargb", "intl", g("https://rargb.to/search/?search={p}&category[]=music"), None),
    ("therarbg", "intl", g("https://therarbg.to/get-posts/keywords:{p}:category:Music/"), None),
    ("x1337x", "intl", g("https://x1337x.ws/category-search/{p}/Music/1/"), None),
    ("limetorrents", "intl", g("https://www.limetorrents.fun/search/music/{d}/"), None),
    ("idope", "intl (DHT)", g("https://idope.hair/search/{d}/"), None),
    ("btsow", "CN (DHT)", g("https://btsow.lol/search/{q}"), None),
    ("ilcorsaronero", "IT", g("https://ilcorsaronero.link/search?q={p}&cat=musica"), None),
    ("oxtorrent", "FR", g("https://www.oxtorrent.co/recherche/{d}"), None),
    ("torrent9", "FR", g("https://www.torrent9.fm/recherche/{d}"), None),
    ("dontorrent", "ES", g("https://dontorrent.lighting/buscar/{q}"), None),
    ("mejortorrent", "ES", g("https://www3.mejortorrent.rip/busqueda?q={p}"), None),
    ("comando", "BR", g("https://comando.la/?s={p}"), None),
    ("archive_org", "intl (legal)", g("https://archive.org/advancedsearch.php?q={q}%20AND%20mediatype%3Aaudio"
                                      "&fl%5B%5D=title&rows=50&output=json"), json_titles(["response", "docs"], "title")),
]


def probe(name, region, request, parse):
    hits, times, st_count, lossless, first_body = 0, [], {}, 0, ""
    for artist, album in ALBUMS:
        query = f"{artist} {album}"
        url, data, headers = request(query)
        text, st, ms = fetch(url, data, headers, "cp1251" if name == "nnm_club" else "utf-8")
        st_count[st] = st_count.get(st, 0) + 1
        titles = []
        if text is not None and st.startswith("2"):
            times.append(ms)
            first_body = first_body or re.sub(r"\s+", " ", re.sub(r"<[^>]+>", " ", text))[:160]
            try:
                titles = parse(text) if parse else anchors(text)
            except Exception as e:  # noqa: BLE001
                st_count["parse"] = st_count.get("parse", 0) + 1
        a, t = norm(artist), norm(album)
        # Hit: a title naming both artist and album, and not just the echoed query.
        matched = [x for x in titles if a in norm(x) and t in norm(x) and norm(x) != norm(query)]
        hits += bool(matched)
        lossless += any(LOSSLESS.search(x) for x in matched)
        time.sleep(1.5)
    med = round(statistics.median(times)) if times else -1
    with lock:
        print(f"METRIC probe3_{SET}_found_{name}={hits}/{len(ALBUMS)}")
        print(f"ROW3 {SET} {name}|{region}|hits {hits}/{len(ALBUMS)}|median {med} ms|lossless {lossless}|status {st_count}"
              f"|page: {first_body!r}")
        sys.stdout.flush()


threads = [threading.Thread(target=probe, args=s) for s in SOURCES]
for th in threads:
    th.start()
for th in threads:
    th.join()


def meta(path, field):
    return json_titles(path, field)


def itunes(country):
    return g("https://itunes.apple.com/search?term={q}&country=" + country + "&media=music&entity=album&limit=25")


META = [
    ("deezer", "FR/global", g("https://api.deezer.com/search/album?q={q}&limit=25"), meta(["data"], "title")),
    ("itunes_us", "US", itunes("US"), meta(["results"], "collectionName")),
    ("itunes_jp", "JP", itunes("JP"), meta(["results"], "collectionName")),
    ("itunes_br", "BR", itunes("BR"), meta(["results"], "collectionName")),
    ("itunes_kr", "KR", itunes("KR"), meta(["results"], "collectionName")),
    ("itunes_in", "IN", itunes("IN"), meta(["results"], "collectionName")),
    ("musicbrainz", "global (open)", lambda s: (f"https://musicbrainz.org/ws/2/release-group?query={q(s)}&limit=25"
                                                 "&fmt=json", None,
                                                 {"User-Agent": "Peerlude/0.1 ( https://github.com/ilevs/p2p-music )"}),
     meta(["release-groups"], "title")),
    ("discogs_nokey", "global", lambda s: (f"https://api.discogs.com/database/search?q={q(s)}&type=master", None,
                                           {"User-Agent": "Peerlude/0.1"}), meta(["results"], "title")),
    ("wikidata", "global (open)", lambda s: (f"https://www.wikidata.org/w/api.php?action=wbsearchentities&search="
                                             f"{q(s)}&language=en&type=item&limit=20&format=json", None,
                                             {"User-Agent": "Peerlude/0.1 ( https://github.com/ilevs/p2p-music )"}),
     meta(["search"], "label")),
    ("audius", "global (decentral.)", g("https://api.audius.co/v1/playlists/search?query={q}&app_name=peerlude"),
     meta(["data"], "playlist_name")),
    ("netease", "CN", g("https://music.163.com/api/search/get?s={q}&type=10&limit=20"),
     meta(["result", "albums"], "name")),
    ("jiosaavn", "IN", g("https://www.jiosaavn.com/api.php?__call=search.getAlbumResults&q={q}&_format=json"
                         "&_marker=0&api_version=4&ctx=web6dot0&n=20"), meta(["results"], "title")),
    ("naver_vibe", "KR", g("https://apis.naver.com/vibeWeb/musicapiweb/v4/search/album?query={q}&start=1&display=20"),
     None),
    ("melon", "KR", g("https://www.melon.com/search/album/index.htm?q={q}"), None),
    ("bandcamp_html", "global (indie)", g("https://bandcamp.com/search?q={p}&item_type=a"), None),
    ("boomplay", "Africa", g("https://www.boomplay.com/search/default/{q}"), None),
    ("anghami", "MENA", g("https://www.anghami.com/search/{q}"), None),
    ("theaudiodb", "global", None, None),
    ("mixcloud", "global (DJ mixes)", g("https://api.mixcloud.com/search/?q={q}&type=cloudcast"), meta(["data"], "name")),
    ("jamendo_nokey", "global (free)", g("https://api.jamendo.com/v3.0/albums/?format=json&namesearch={q}"),
     meta(["results"], "name")),
]


def probe_meta(name, region, request, parse):
    hits, times, st_count, first = 0, [], {}, ""
    for artist, album in ALBUMS:
        if name == "theaudiodb":
            url, data, headers = (f"https://www.theaudiodb.com/api/v1/json/123/searchalbum.php?s={q(artist)}"
                                  f"&a={q(album)}"), None, None
            parse = meta(["album"], "strAlbum")
        else:
            url, data, headers = request(f"{artist} {album}")
        text, st, ms = fetch(url, data, headers)
        st_count[st] = st_count.get(st, 0) + 1
        titles = []
        if text is not None and st.startswith("2"):
            times.append(ms)
            first = first or re.sub(r"\s+", " ", text)[:160]
            try:
                # No parser: the album title anywhere in the page, outside the echoed query.
                titles = parse(text) if parse else [text.replace(q(f"{artist} {album}"), "")]
            except Exception:  # noqa: BLE001
                st_count["parse"] = st_count.get("parse", 0) + 1
        hits += any(norm(album) in norm(x) for x in titles if x)
        time.sleep(1.2)
    med = round(statistics.median(times)) if times else -1
    with lock:
        print(f"METRIC probe3_{SET}_meta_found_{name}={hits}/{len(ALBUMS)}")
        print(f"ROW3 {SET} meta {name}|{region}|hits {hits}/{len(ALBUMS)}|median {med} ms|status {st_count}|page: {first!r}")
        sys.stdout.flush()


threads = [threading.Thread(target=probe_meta, args=s) for s in META]
for th in threads:
    th.start()
for th in threads:
    th.join()
