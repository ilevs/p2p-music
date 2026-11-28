"""Second probe: liveness of the hits (magnet metadata time via libtorrent), sample titles, fixed metadata probes."""

import json
import re
import statistics
import sys
import threading
import time
import urllib.parse

sys.path.insert(0, "tools")
from source_probe import ALBUMS, LOSSLESS, fetch, norm, q  # noqa: E402

import libtorrent as lt  # noqa: E402

MB_UA = {"User-Agent": "Peerlude/0.1 ( https://github.com/ilevs/p2p-music )"}
HASH = re.compile(r"btih:([0-9a-fA-F]{40}|[A-Za-z2-7]{32})")
lock = threading.Lock()


def p(*a):
    with lock:
        print(*a)
        sys.stdout.flush()


def rutor(query):
    text, st, ms = fetch(f"https://rutor.info/search/0/2/300/0/{q(query)}")
    rows = []
    for r in re.findall(r'<tr class="(?:gai|tum)">(.*?)</tr>', text or "", re.S):
        t = re.search(r'<a href="/torrent/\d+/[^"]*">([^<]+)</a>', r)
        s = re.search(r'class="green"><img[^>]*>&nbsp;(\d+)', r)
        m = re.search(r'href="(magnet:[^"]+)"', r)
        if t:
            rows.append((t.group(1), int(s.group(1)) if s else 0, m.group(1).replace("&amp;", "&") if m else ""))
    return rows, st, ms


def nnm(query):
    text, st, ms = fetch(f"https://nnmclub.to/forum/tracker.php?nm={q(query)}", enc="cp1251")
    found = re.findall(r'class="genmed topictitle"[^>]*href="viewtopic\.php\?t=(\d+)"[^>]*><b>(.*?)</b>', text or "",
                       re.S)
    return [(title, 0, "nnm:" + tid) for tid, title in found], st, ms


def nnm_magnet(tid):
    text, _, _ = fetch(f"https://nnmclub.to/forum/viewtopic.php?t={tid}", enc="cp1251")
    m = re.search(r'href="(magnet:[^"]+)"', text or "")
    return m.group(1).replace("&amp;", "&") if m else ""


def knaben(query):
    body = {"search_type": "100%", "search_field": "title", "query": query, "categories": [1000000],
            "order_by": "seeders", "order_direction": "desc", "size": 50, "hide_xxx": True}
    text, st, ms = fetch("https://api.knaben.org/v1", json.dumps(body).encode(), {"Content-Type": "application/json"})
    hits = json.loads(text).get("hits", []) if st.startswith("2") else []
    return [(h.get("title", ""), h.get("seeders") or 0, f"magnet:?xt=urn:btih:{h['hash']}" if h.get("hash") else "")
            for h in hits], st, ms


def torrents_csv(query):
    text, st, ms = fetch(f"https://torrents-csv.com/service/search?q={q(query)}&size=50")
    rows = json.loads(text).get("torrents", []) if st.startswith("2") else []
    return [(r.get("name", ""), r.get("seeders") or 0, f"magnet:?xt=urn:btih:{r['infohash']}") for r in rows], st, ms


def bt4g(query):
    text, st, ms = fetch(f"https://bt4gprx.com/search?q={q(query)}&category=audio&page=rss")
    items = re.findall(r"<item>(.*?)</item>", text or "", re.S)
    if items and query.startswith("Кино"):
        p("SAMPLE bt4g item:", items[0][:600].replace("\n", " "))
    rows = []
    for it in items:
        t = re.search(r"<title>(?:<!\[CDATA\[)?(.*?)(?:\]\]>)?</title>", it, re.S)
        h = HASH.search(it)
        rows.append((t.group(1) if t else "", 0, f"magnet:?xt=urn:btih:{h.group(1)}" if h else ""))
    return rows, st, ms


CONTENT = {"rutor": rutor, "nnm_club": nnm, "knaben": knaben, "torrents_csv": torrents_csv, "bt4g": bt4g}


def meta_json(url, path, field, headers=None):
    text, st, ms = fetch(url, headers=headers)
    rows = []
    if st.startswith("2"):
        data = json.loads(text)
        for k in path:
            data = data.get(k, []) if isinstance(data, dict) else []
        rows = [str(d.get(field, "")) for d in (data or []) if isinstance(d, dict)]
    return rows, st, ms


META = {
    "musicbrainz": lambda a, t: meta_json(
        f"https://musicbrainz.org/ws/2/release-group?query={q(a + ' ' + t)}&limit=25&fmt=json",
        ["release-groups"], "title", MB_UA),
    "discogs_nokey": lambda a, t: meta_json(
        f"https://api.discogs.com/database/search?q={q(a + ' ' + t)}&type=master", ["results"], "title", MB_UA),
    "discogs_release_nokey": lambda a, t: meta_json(
        f"https://api.discogs.com/database/search?q={q(a + ' ' + t)}&type=release", ["results"], "title", MB_UA),
    "wikidata": lambda a, t: meta_json(
        f"https://www.wikidata.org/w/api.php?action=wbsearchentities&search={q(t)}&language=ru&uselang=ru&type=item"
        f"&limit=20&format=json", ["search"], "label", MB_UA),
    "theaudiodb": lambda a, t: meta_json(
        f"https://www.theaudiodb.com/api/v1/json/123/searchalbum.php?s={q(a)}&a={q(t)}", ["album"], "strAlbum"),
}


def bandcamp_debug():
    body = json.dumps({"search_text": "Molchat Doma", "search_filter": "a", "full_page": False, "fan_id": None})
    text, st, ms = fetch("https://bandcamp.com/api/bcsearch_public_api/1/autocomplete_elastic", body.encode(),
                         {"Content-Type": "application/json"})
    p("SAMPLE bandcamp:", st, round(ms), (text or "")[:300].replace("\n", " "))
    text, st, ms = fetch(f"https://bandcamp.com/search?q={q('Molchat Doma Этажи')}&item_type=a")
    p("SAMPLE bandcamp html:", st, round(ms), len(re.findall(r'class="searchresult', text or "")), "results")
    text, st, ms = fetch(f"https://btdig.com/search?q={q('Pink Floyd Dark Side of the Moon')}")
    p("SAMPLE btdig:", st, round(ms), re.sub(r"\s+", " ", (text or ""))[:400])
    text, st, ms = fetch(f"https://bitsearch.to/search?q={q('Pink Floyd Dark Side of the Moon')}")
    m = re.search(r"btih:", text or "")
    p("SAMPLE bitsearch:", st, round(ms), "has magnets" if m else "no magnets")


def run_meta(name, search, out):
    hits, times, st_count = 0, [], {}
    for artist, title in ALBUMS:
        if not title:
            continue
        rows, st, ms = search(artist, title)
        st_count[st] = st_count.get(st, 0) + 1
        if st.startswith("2"):
            times.append(ms)
        hit = any(norm(title) in norm(r) for r in rows)
        hits += hit
        if not hit:
            p(f"MISS meta {name}: {artist} / {title} ({st}, {len(rows)} rows)")
        time.sleep(1.2)
    out[name] = (hits, round(statistics.median(times)) if times else -1, st_count)


def main():
    meta_out = {}
    meta_threads = []  # catalogs measured in run 3
    for t in meta_threads:
        t.start()

    ses = lt.session({"listen_interfaces": "0.0.0.0:6881,[::]:6881", "enable_dht": True,
                      "alert_mask": lt.alert.category_t.status_notification,
                      "active_downloads": -1, "active_limit": -1, "active_dht_limit": -1, "active_tracker_limit": -1})
    for node in ["router.bittorrent.com:6881", "dht.transmissionbt.com:6881", "router.utorrent.com:6881"]:
        host, port = node.split(":")
        ses.add_dht_router(host, int(port))
    picks = {}  # (source, album) -> (title, seeds, magnet)
    stats = {}
    for name, search in CONTENT.items():
        hits, times, lossless = 0, [], 0
        for artist, title in ALBUMS:
            if not title:
                continue
            rows, st, ms = search(f"{artist} {title}")
            if st.startswith("2"):
                times.append(ms)
            matched = [r for r in rows if norm(title) in norm(r[0])]
            if matched:
                hits += 1
                lossless += any(LOSSLESS.search(r[0]) for r in matched)
                best = max(matched, key=lambda r: r[1])
                picks[(name, title)] = best
                p(f"HIT {name}: {artist} / {title} -> {norm(best[0])[:90]} (seeds {best[1]}, {len(matched)} matched)")
            time.sleep(2.5 if name == "bt4g" else 1.1)
        stats[name] = (hits, round(statistics.median(times)) if times else -1, lossless)

    started = {}
    for key, (_, _, magnet) in picks.items():
        if magnet.startswith("nnm:"):
            magnet = nnm_magnet(magnet[4:])
            time.sleep(1)
        if not magnet:
            continue
        params = lt.parse_magnet_uri(magnet)
        params.save_path = "/tmp/probe"
        params.flags &= ~(lt.torrent_flags.auto_managed | lt.torrent_flags.paused)
        handle = ses.add_torrent(params)
        started[key] = (handle, time.monotonic())
    p(f"metadata: {len(started)} magnets added at once")
    time.sleep(20)
    p("dht nodes after 20 s:", ses.status().dht_nodes, "peers:", sum(h.status().num_peers for h, _ in started.values()))
    done = {}
    deadline = time.monotonic() + 90
    while time.monotonic() < deadline and len(done) < len(started):
        for key, (h, t0) in started.items():
            if key not in done and h.status().has_metadata:
                s = h.status()
                done[key] = (time.monotonic() - t0, s.num_peers)
        time.sleep(0.2)
    time.sleep(10)  # let peer counts settle for the ones that have metadata
    for name, (hits, med, lossless) in stats.items():
        keys = [k for k in started if k[0] == name]
        alive = [done[k][0] for k in keys if k in done]
        peers = [started[k][0].status().num_peers for k in keys]
        seeds = [started[k][0].status().list_seeds for k in keys]
        mt = round(statistics.median(alive), 1) if alive else "-"
        print(f"METRIC probe2_found_{name}={hits}/16")
        print(f"METRIC probe2_metadata_60s_{name}={len(alive)}/{len(keys)}")
        print(f"ROW2 {name}|hits {hits}/16|search median {med} ms|lossless {lossless}|metadata in 60 s "
              f"{len(alive)}/{len(keys)}|median metadata {mt} s|median peers {statistics.median(peers) if peers else '-'}"
              f"|median tracker seeds {statistics.median(seeds) if seeds else '-'}")
    for k in started:
        if k not in done:
            print(f"DEAD {k[0]}: {k[1]} -> {norm(picks[k][0])[:80]}")
    for t in meta_threads:
        t.join()
    for name, (hits, med, st) in meta_out.items():
        print(f"ROW2 meta {name}|hits {hits}/16|median {med} ms|status {st}")


main()
