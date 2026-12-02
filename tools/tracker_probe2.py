"""Tracker probe 2, 2026-12-02: coverage of new candidates, RuTracker Atom feeds, and whether the ngosang tracker
lists speed up magnet metadata. Research only."""

import json
import re
import statistics
import sys
import threading
import time
import urllib.parse

sys.path.insert(0, "tools")
import source_probe as sp  # noqa: E402
from source_probe import fetch, norm  # noqa: E402

RU_WEST = [a for a in sp.ALBUMS if a[1]]
INTL = [("Taylor Swift", "1989"), ("Adele", "21"), ("Kendrick Lamar", "DAMN"), ("Beyonce", "Lemonade"),
        ("Bad Bunny", "Un Verano Sin Ti"), ("Rosalia", "Motomami"), ("Shakira", "Laundry Service"),
        ("Stromae", "Racine carree"), ("Maneskin", "Teatro d'ira"), ("Rammstein", "Mutter"),
        ("BTS", "Map of the Soul"), ("BLACKPINK", "The Album"), ("Utada Hikaru", "First Love"),
        ("YOASOBI", "THE BOOK"), ("Burna Boy", "African Giant"), ("Fela Kuti", "Zombie"), ("Tarkan", "Karma"),
        ("Caetano Veloso", "Transa")]
UNDER = [("Have a Nice Life", "Deathconsciousness"), ("Grouper", "Dragging a Dead Deer Up a Hill"),
         ("Duster", "Stratosphere"), ("Mount Eerie", "A Crow Looked at Me"), ("Lingua Ignota", "Caligula"),
         ("Machine Girl", "WLFGRL"), ("Sewerslvt", "Draining Love Story"), ("Sematary", "Rainbow Bridge"),
         ("Haru Nemuri", "Shunka Ryougen"), ("Буерак", "Танцы по расчёту"), ("Shortparis", "Так закалялась сталь"),
         ("Кровосток", "Река"), ("Аигел", "1190"), ("Molchat Doma", "Этажи")]
SETS = {"ru_west": RU_WEST, "intl": INTL, "under": UNDER}
APP_TRACKERS = ["udp://tracker.opentrackr.org:1337/announce", "udp://open.stealth.si:80/announce",
                "udp://tracker.torrent.eu.org:451/announce"]
lock = threading.Lock()
SAMPLES = []  # (source, title, magnet as the app builds it)


def say(*a):
    with lock:
        print(*a)
        sys.stdout.flush()


def hit(title, artist, album):
    n = norm(title)
    return norm(artist) in n and norm(album) in n and n != norm(f"{artist} {album}")


def knaben(query):
    body = {"search_type": "100%", "search_field": "title", "query": query, "categories": [1000000],
            "order_by": "seeders", "order_direction": "desc", "size": 50, "hide_xxx": True}
    text, st, ms = fetch("https://api.knaben.org/v1", json.dumps(body).encode(), {"Content-Type": "application/json"})
    rows = []
    if text and st.startswith("2"):
        for h in json.loads(text).get("hits", []):
            mag = f"magnet:?xt=urn:btih:{h['hash']}" if h.get("hash") else ""
            rows.append((h.get("title", ""), h.get("seeders"), mag, h.get("tracker")))
    return rows, st, ms


def tcsv(query):
    text, st, ms = fetch(f"https://torrents-csv.com/service/search?q={urllib.parse.quote(query)}&size=50")
    rows = []
    if text and st.startswith("2"):
        tr = "".join("&tr=" + urllib.parse.quote(t, safe="") for t in APP_TRACKERS)
        rows = [(t["name"], t.get("seeders"), f"magnet:?xt=urn:btih:{t['infohash']}{tr}", "torrents-csv")
                for t in json.loads(text).get("torrents", [])]
    return rows, st, ms


def rutor(query):
    text, st, ms = fetch(f"https://rutor.info/search/0/2/300/0/{urllib.parse.quote(query)}")
    rows = []
    for r in re.findall(r'<tr class="(?:gai|tum)">(.*?)</tr>', text or "", re.S):
        t = re.search(r'<a href="/torrent/\d+/[^"]*">([^<]+)</a>', r)
        m = re.search(r'href="(magnet:[^"]+)"', r)
        s = re.search(r'class="green"><img[^>]*>&nbsp;(\d+)', r)
        if t:
            rows.append((t.group(1), int(s.group(1)) if s else None, m.group(1).replace("&amp;", "&") if m else "",
                         "rutor"))
    return rows, st, ms


def megapeer(query):
    text, st, ms = fetch("https://megapeer.vip/browse.php?search=" + urllib.parse.quote(query, encoding="cp1251"),
                         enc="cp1251")
    rows = [(t, None, "", "megapeer") for t in re.findall(r'href="/torrent/\d+/[^"]*"[^>]*>(.*?)</a>', text or "",
                                                         re.S)]
    if not rows:
        rows = [(t, None, "", "megapeer") for t in re.findall(r"<a\b[^>]*>(.*?)</a>", text or "", re.S)]
    return rows, st, ms


def bitsearch(query):
    text, st, ms = fetch("https://bitsearch.to/search?q=" + urllib.parse.quote_plus(query))
    rows = []
    for block in re.split(r"<li\b|<div class=\"card", text or "")[1:]:
        t = re.search(r'href="/torrent/[^"]+"[^>]*>(.*?)</a>', block, re.S) or re.search(
            r'href="/torrents?/[^"]+"[^>]*>(.*?)</a>', block, re.S)
        m = re.search(r'(magnet:\?[^"\']+)', block) or re.search(r'([0-9a-fA-F]{40})', block)
        if t:
            mag = m.group(1) if m else ""
            if mag and not mag.startswith("magnet"):
                mag = "magnet:?xt=urn:btih:" + mag
            rows.append((t.group(1), None, mag.replace("&amp;", "&"), "bitsearch"))
    if not rows:
        rows = [(t, None, "", "bitsearch") for t in re.findall(r"<a\b[^>]*>(.*?)</a>", text or "", re.S)]
    return rows, st, ms


def nnm(query):
    text, st, ms = fetch("https://nnmclub.to/forum/tracker.php?nm=" + urllib.parse.quote(query), enc="cp1251")
    rows = [(t, None, "nnm:" + i, "nnm") for i, t in re.findall(
        r'class="genmed topictitle"[^>]*href="viewtopic\.php\?t=(\d+)"[^>]*><b>(.*?)</b>', text or "")]
    return rows, st, ms


SOURCES = {"rutor": rutor, "torrents_csv": tcsv, "knaben": knaben, "nnm": nnm, "megapeer": megapeer,
           "bitsearch": bitsearch}
DUMPED = set()


def coverage(name, fn, set_name, albums):
    found, times, sts, loss, trackers = 0, [], {}, 0, {}
    for artist, album in albums:
        rows, st, ms = fn(f"{artist} {album}")
        sts[st] = sts.get(st, 0) + 1
        if st.startswith("2"):
            times.append(ms)
        good = [r for r in rows if hit(r[0], artist, album)]
        found += bool(good)
        loss += any(sp.LOSSLESS.search(r[0]) for r in good)
        for r in good:
            trackers[r[3]] = trackers.get(r[3], 0) + 1
        good_m = sorted([r for r in good if r[2]], key=lambda r: -(r[1] or 0))
        if good_m and len([s for s in SAMPLES if s[0] == name]) < 8:
            SAMPLES.append((name, norm(good_m[0][0])[:60], good_m[0][2]))
        if name in ("megapeer", "bitsearch") and good and name not in DUMPED:
            DUMPED.add(name)
            text, _, _ = fetch("https://megapeer.vip/browse.php?search=" + urllib.parse.quote(f"{artist} {album}",
                                                                                                 encoding="cp1251")
                               if name == "megapeer" else "https://bitsearch.to/search?q="
                               + urllib.parse.quote_plus(f"{artist} {album}"), enc="cp1251" if name == "megapeer"
                               else "utf-8")
            i = (text or "").find("magnet:") if name == "bitsearch" else (text or "").find(album.split()[0])
            say(f"DUMP {name}", repr((text or "")[max(0, i - 1500):i + 1500]))
        time.sleep(1.2)
    med = round(statistics.median(times)) if times else -1
    say(f"METRIC probe5_{set_name}_found_{name}={found}/{len(albums)}")
    say(f"ROW5 {set_name} {name}|hits {found}/{len(albums)}|lossless {loss}|median {med} ms|status {sts}|by {trackers}")


def atom_feeds():
    text, st, _ = fetch("https://api.rutracker.cc/v1/static/cat_forum_tree")
    data = json.loads(text)["result"]
    cats = data["c"]
    music_cats = [c for c, t in cats.items() if re.search(r"музык|Music|джаз|рок|поп|электрон|Rock|Jazz|Pop", t, re.I)]
    forums = set()
    for c in music_cats:
        for f, subs in data["tree"].get(c, {}).items():
            forums.add(f)
            forums.update(map(str, subs))
    say("ATOM music categories", [cats[c] for c in music_cats], "forums", len(forums))
    total, mags, newest, oldest = 0, 0, [], []
    for f in sorted(forums)[:400]:
        t, st, _ = fetch(f"https://feed.rutracker.cc/atom/f/{f}.atom")
        e = re.findall(r"<entry>(.*?)</entry>", t or "", re.S)
        total += len(e)
        mags += len(re.findall(r"magnet:\?xt=urn:btih:", t or ""))
        ds = re.findall(r"<updated>([^<]+)</updated>", t or "")[1:]
        if ds:
            newest.append(max(ds))
            oldest.append(min(ds))
        time.sleep(0.2)
    say(f"ATOM forums {len(forums)} entries {total} magnets {mags} oldest-entry-median "
        f"{sorted(oldest)[len(oldest) // 2] if oldest else '-'}")
    t, _, _ = fetch("https://feed.rutracker.cc/atom/f/1726.atom")
    say("ATOM sample", repr((t or "")[:1500]))
    pvc, st, ms = fetch("https://api.rutracker.cc/v1/static/pvc/f/1726")
    say("PVC 1726", st, round(ms), "topics", len(json.loads(pvc)["result"]) if pvc else 0)


def rutracker_extra():
    body = {"search_type": "100%", "search_field": "title", "query": "Кино Группа крови", "size": 50}
    text, st, _ = fetch("https://api.knaben.org/v1", json.dumps(body).encode(), {"Content-Type": "application/json"})
    hits = json.loads(text).get("hits", []) if text and st.startswith("2") else []
    say("KNABEN any-category trackers", {h.get("tracker") for h in hits}, len(hits))
    pvc = json.loads(fetch("https://api.rutracker.cc/v1/static/pvc/f/1726")[0])["result"]
    top = sorted(pvc.items(), key=lambda kv: -(kv[1][1] or 0))[:20]
    found = 0
    for topic, row in top:
        h = row[7]
        t, st, _ = fetch(f"https://torrents-csv.com/service/search?q={h}&size=5")
        names = [x["name"] for x in json.loads(t).get("torrents", [])] if t and st.startswith("2") else []
        found += bool(names)
        say(f"RTHASH {topic} seeds {row[1]} size {row[3]} -> torrents-csv {names[:1]}")
        time.sleep(0.5)
    say(f"RTHASH in torrents-csv {found}/{len(top)}")
    tree = json.loads(fetch("https://api.rutracker.cc/v1/static/cat_forum_tree")[0])["result"]
    names = tree["f"]
    say("RTFORUMS total", len(names), [(f, n) for f, n in names.items() if re.search(r"архив|xml|баз", n, re.I)][:20])
    t0 = time.monotonic()
    for f in names:
        if time.monotonic() - t0 > 600:
            say("RTDUMP not found in 10 min")
            break
        text, st, _ = fetch(f"https://api.rutracker.cc/v1/static/pvc/f/{f}")
        if text and '"5591249"' in text:
            say("RTDUMP forum", f, names[f], json.loads(text)["result"]["5591249"])
            break
        time.sleep(0.1)


def nnm_magnet(topic):
    t, _, _ = fetch(f"https://nnmclub.to/forum/viewtopic.php?t={topic}", enc="cp1251")
    m = re.search(r'href="(magnet:[^"]+)"', t or "")
    d = re.search(r"download\.php\?id=(\d+)", t or "")
    tor = None
    if d:
        body, st, _ = fetch(f"https://nnmclub.to/forum/download.php?id={d.group(1)}", enc="latin-1")
        tor = st + (" bencode" if body and body.startswith("d8:announce") else " not-a-torrent")
    say(f"NNM topic {topic} magnet {bool(m)} torrent {tor}")
    return m.group(1).replace("&amp;", "&") if m else ""


def liveness():
    import libtorrent as lt
    lists = {}
    for name in ["best", "all"]:
        txt, st, _ = fetch(f"https://raw.githubusercontent.com/ngosang/trackerslist/master/trackers_{name}.txt")
        lists[name] = [x.strip() for x in (txt or "").splitlines() if x.strip()]
        say(f"TRACKERS {name} {len(lists[name])}")
    samples = []
    for src, title, mag in SAMPLES:
        if mag.startswith("nnm:"):
            mag = nnm_magnet(mag[4:])
        if mag:
            samples.append((src, title, mag))
    variants = {"app": [], "best": lists["best"], "all": lists["all"]}
    results = {v: {} for v in variants}

    def run(variant, extra):
        ses = lt.session({"listen_interfaces": "0.0.0.0:6881", "enable_dht": True, "announce_to_all_trackers": True,
                          "announce_to_all_tiers": True, "alert_mask": 0, "active_downloads": -1, "active_limit": -1,
                          "active_dht_limit": -1, "active_tracker_limit": -1})
        for node in ["router.bittorrent.com:6881", "dht.transmissionbt.com:6881", "router.utorrent.com:6881"]:
            ses.add_dht_router(node.split(":")[0], 6881)
        start = time.monotonic()
        handles = []
        for i, (_, _, mag) in enumerate(samples):
            m = mag + "".join("&tr=" + urllib.parse.quote(t, safe="") for t in extra)
            p = lt.parse_magnet_uri(m)
            p.save_path = f"/tmp/lt/{variant}/{i}"
            p.flags &= ~(lt.torrent_flags.auto_managed | lt.torrent_flags.paused)
            p.flags |= lt.torrent_flags.upload_mode
            handles.append(ses.add_torrent(p))
        while time.monotonic() - start < 60:
            for i, h in enumerate(handles):
                s = h.status()
                if i not in results[variant] and s.has_metadata:
                    results[variant][i] = (round(time.monotonic() - start, 1), s.num_peers, s.list_seeds)
            time.sleep(0.5)
        for i, h in enumerate(handles):
            s = h.status()
            results[variant].setdefault(i, (None, s.num_peers, s.list_seeds))
        del ses

    # Variants one after another so they do not share the uplink; DHT warms up in the first, so it runs twice.
    for v in ["app", "best", "all", "app", "best", "all"]:
        results[v] = {}
        run(v, variants[v])
        ok = [r[0] for r in results[v].values() if r[0] is not None]
        say(f"LIVE {v}|metadata {len(ok)}/{len(samples)}|median {statistics.median(ok) if ok else '-'} s")
        for i, (src, title, _) in enumerate(samples):
            say(f"LIVE1 {v}|{src}|{title}|{results[v][i]}")


if __name__ == "__main__":
    mode = sys.argv[1]
    if mode == "atom":
        rutracker_extra()
    else:
        threads = [threading.Thread(target=coverage, args=(n, f, s, SETS[s])) for n, f in SOURCES.items()
                   for s in SETS]
        for th in threads:
            th.start()
        for th in threads:
            th.join()
        liveness()
