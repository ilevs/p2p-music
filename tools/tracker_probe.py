"""Tracker probe, 2026-12-02: new no-login trackers, NNM-Club guest magnets, public RuTracker routes. Research only."""

import json
import re
import sys
import time
import urllib.parse

sys.path.insert(0, "tools")
from source_probe import fetch, norm  # noqa: E402

QUERIES = [("Radiohead", "OK Computer"), ("Кино", "Группа крови"), ("Слава КПСС", "Трудно быть с Богом")]


def p(s):
    return urllib.parse.quote_plus(s)


def show(tag, url, data=None, headers=None, enc="utf-8"):
    text, st, ms = fetch(url, data, headers, enc)
    body = text or ""
    mags = len(re.findall(r"magnet:\?xt=urn:btih:", body))
    tors = len(re.findall(r"\.torrent\b|download\.php|dl\.php", body))
    snippet = re.sub(r"\s+", " ", re.sub(r"<[^>]+>", " ", body))[:200]
    print(f"PAGE {tag}|{st}|{round(ms)} ms|{len(body)} B|magnets {mags}|torrent-links {tors}|{snippet!r}")
    sys.stdout.flush()
    return body, st


def album_anchors(body, artist, album):
    a, t = norm(artist), norm(album)
    return [norm(x)[:90] for x in re.findall(r"<a\b[^>]*>(.*?)</a>", body, re.S) if t in norm(x) and a in norm(x)]


CANDIDATES = [
    ("rustorka", "https://rustorka.com/forum/tracker.php?nm={p}", "cp1251"),
    ("tapochek", "https://tapochek.net/tracker.php?nm={p}", "cp1251"),
    ("fast_torrent", "https://fast-torrent.club/search/{p}/1.html", "utf-8"),
    ("megapeer", "https://megapeer.vip/browse.php?search={p}", "cp1251"),
    ("riperam", "https://riperam.org/search.php?keywords={p}", "utf-8"),
    ("toloka_ua", "https://toloka.to/tracker.php?nm={p}", "utf-8"),
    ("kinozal", "https://kinozal.tv/browse.php?s={p}", "cp1251"),
    ("underverse", "https://underverse.su/tracker.php?nm={p}", "utf-8"),
    ("x_torrents", "https://x-torrents.org/browse.php?search={p}", "cp1251"),
    ("bitru", "https://bitru.org/browse.php?s={p}", "utf-8"),
    ("uindex", "https://uindex.org/search.php?search={p}&c=0", "utf-8"),
    ("btdig", "https://btdig.com/search?q={p}", "utf-8"),
    ("magnetdl", "https://www.magnetdl.com/search/?q={p}&m=1", "utf-8"),
    ("torrentproject", "https://torrentproject.cc/?t={p}", "utf-8"),
    ("torrentz2", "https://torrentz2.nz/search?q={p}", "utf-8"),
    ("solidtorrents", "https://solidtorrents.to/search?q={p}", "utf-8"),
    ("torrentdownload_info", "https://www.torrentdownload.info/search?q={p}", "utf-8"),
    ("torrentdownloads", "https://www.torrentdownloads.pro/search/?search={p}", "utf-8"),
    ("limetorrents", "https://www.limetorrents.lol/search/music/{d}/", "utf-8"),
    ("yourbittorrent", "https://yourbittorrent.com/?q={p}&c=music", "utf-8"),
    ("torrent911_fr", "https://www.torrent911.ws/recherche/{d}", "utf-8"),
    ("arenabg_bg", "https://arenabg.com/en/torrents/search:{p}/", "utf-8"),
    ("etree_live", "https://bt.etree.org/?searchzzzz={a}&cat=0", "utf-8"),
    ("dmhy_cn", "https://share.dmhy.org/topics/rss/rss.xml?keyword={p}", "utf-8"),
    ("acgrip_cn", "https://acg.rip/.xml?term={p}", "utf-8"),
    ("anidex", "https://anidex.info/?q={p}", "utf-8"),
    ("coreradio", "https://coreradio.online/index.php?do=search&subaction=search&story={p}", "utf-8"),
    ("mixtapetorrent", "https://www.mixtapetorrent.com/?s={p}", "utf-8"),
    ("music_torrent_net", "https://music-torrent.net/index.php?do=search&subaction=search&story={p}", "utf-8"),
    ("soundpark", "https://sound-park.world/search?q={p}", "utf-8"),
]


def candidates():
    for name, tmpl, enc in CANDIDATES:
        for artist, album in QUERIES:
            query = f"{artist} {album}"
            url = tmpl.format(p=p(query), d=p(query).replace("+", "-"), a=p(artist))
            body, st = show(f"cand {name} {query}", url, enc=enc)
            hits = album_anchors(body, artist, album)
            print(f"HITS {name}|{query}|{st}|{len(hits)}|{hits[:3]}")
            time.sleep(1)


def nnm():
    body, _ = show("nnm search", "https://nnmclub.to/forum/tracker.php?nm=" + p("Кино Группа крови"), enc="cp1251")
    ids = re.findall(r'viewtopic\.php\?t=(\d+)', body)[:3]
    for t in ids:
        topic, _ = show(f"nnm topic {t}", f"https://nnmclub.to/forum/viewtopic.php?t={t}", enc="cp1251")
        dl = re.search(r'download\.php\?id=(\d+)', topic)
        if dl:
            show(f"nnm download {dl.group(1)}", f"https://nnmclub.to/forum/download.php?id={dl.group(1)}", enc="latin-1")


def rutracker():
    knab = {"search_type": "100%", "search_field": "title", "query": "Кино Группа крови", "categories": [1000000],
            "order_by": "seeders", "order_direction": "desc", "size": 50, "hide_xxx": True}
    text, st, _ = fetch("https://api.knaben.org/v1", json.dumps(knab).encode(), {"Content-Type": "application/json"})
    hits = json.loads(text).get("hits", []) if text and st.startswith("2") else []
    print("KNABEN trackers", {h.get("tracker") for h in hits})
    rt = [h for h in hits if "rutracker" in str(h).lower()]
    print("KNABEN rutracker hits", len(rt), [(h.get("title"), h.get("details"), h.get("seeders"), bool(h.get("hash")))
                                             for h in rt[:3]])
    ids = [m for h in rt for m in re.findall(r"t=(\d+)", str(h.get("details")))][:2] or ["5591249"]
    for host in ["rutracker.org", "rutracker.net"]:
        show(f"rt {host} index", f"https://{host}/forum/index.php")
        show(f"rt {host} tracker.php", f"https://{host}/forum/tracker.php?nm=" + p("Кино"))
        for t in ids + ["5591249"]:
            show(f"rt {host} viewtopic {t}", f"https://{host}/forum/viewtopic.php?t={t}", enc="cp1251")
        show(f"rt {host} dl.php", f"https://{host}/forum/dl.php?t={ids[0]}", enc="latin-1")
    for path in ["v1/get_limit", f"v1/get_tor_topic_data?by=topic_id&val={','.join(ids)}",
                 f"v1/get_tor_hash?by=topic_id&val={','.join(ids + ['5591249'])}", "v1/static/cat_forum_tree",
                 "v1/static/pvc/f/1726", f"v1/get_peer_stats?by=topic_id&val={','.join(ids)}"]:
        show(f"rt api {path}", f"https://api.rutracker.cc/{path}")
    for f in ["1726", "2497", "1215"]:  # some music forums
        show(f"rt atom {f}", f"https://feed.rutracker.cc/atom/f/{f}.atom")


if __name__ == "__main__":
    {"cand": candidates, "nnm": nnm, "rt": rutracker}[sys.argv[1]]()
