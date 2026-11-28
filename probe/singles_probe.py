"""Probe: can catalog singles be found as files inside tracker releases (albums, discographies)?

Compares the app's current album-level pick (replica of rankTorrents + albumFiles) with a track-level
matcher over the file lists of the artist's releases. Stdlib only. Prints METRIC lines and writes probe.json.
"""
import json, re, sys, time, unicodedata, urllib.parse, urllib.request

ARTISTS = ["Баста", "Макс Корж", "Zivert", "Монеточка", "Скриптонит", "Слава КПСС", "Сплин", "Би-2",
           "Земфира", "Ленинград", "Кино", "Radiohead", "Daft Punk", "Imagine Dragons", "Coldplay",
           "The Weeknd", "Burial", "Molchat Doma",
           # international and underground, added after RuTracker was dropped from the app
           "Aphex Twin", "Boards of Canada", "Kendrick Lamar", "Billie Eilish", "Fontaines D.C.",
           "Death Grips", "Ploho", "Буерак"]
SINGLES_PER_ARTIST = 3
RELEASES_PER_ARTIST = 8
UA = {"User-Agent": "Mozilla/5.0 (probe)"}
AUDIO = (".mp3", ".flac", ".ogg", ".opus", ".m4a", ".aac", ".wav", ".ape", ".wv", ".alac")

def get(url, data=None, headers=None, tries=2):
    for i in range(tries):
        try:
            req = urllib.request.Request(url, data=data, headers={**UA, **(headers or {})})
            with urllib.request.urlopen(req, timeout=12) as r:
                return r.read()
        except Exception as e:
            err = e
            time.sleep(1 + i)
    raise err

def deezer(path):
    time.sleep(0.15)
    j = json.loads(get("https://api.deezer.com/" + path))
    if "error" in j: raise IOError(str(j["error"]))
    return j

# ---------- normalization (same as the app's normalize) ----------
NONWORD = re.compile(r"[^\w]+", re.U)
def normalize(t):
    t = t.lower().replace("ё", "е")
    t = NONWORD.sub(" ", t).replace("_", " ")
    return " " + " ".join(t.split()) + " "

TR = dict(zip("абвгдезийклмнопрстуфхцы", "abvgdezijklmnoprstufhcy"))
TR.update({"ж": "zh", "ч": "ch", "ш": "sh", "щ": "sch", "ю": "yu", "я": "ya", "ь": "", "ъ": "", "э": "e", "е": "e"})
def translit(t):
    return "".join(TR.get(c, c) for c in t)

def key(t):
    """Title key for the track matcher: no brackets, no feat., translit, no accents."""
    t = t.lower().replace("ё", "е")
    t = re.sub(r"\s*[\(\[][^)\]]*[\)\]]", " ", t)
    t = re.sub(r"\s(feat|ft|featuring|prod)\.?\s.*$", " ", t)
    t = unicodedata.normalize("NFKD", t)
    t = "".join(c for c in t if not unicodedata.combining(c))
    return normalize(translit(t)).strip()

VERSION = re.compile(r"remix|rmx|live|instrumental|minus|минус|karaoke|acoustic|акустик|demo|edit|version|mix\b|cover", re.I)
EDITION = re.compile(r"(\s*(\([^()]*\)|\[[^\[\]]*]|\s-\s(EP|Single)))+$")
def store_title(t):
    return EDITION.sub("", t) or t

# ---------- bencode ----------
def bdecode(b, i=0):
    c = b[i:i+1]
    if c == b"i":
        e = b.index(b"e", i); return int(b[i+1:e]), e + 1
    if c == b"l":
        i += 1; out = []
        while b[i:i+1] != b"e":
            v, i = bdecode(b, i); out.append(v)
        return out, i + 1
    if c == b"d":
        i += 1; out = {}
        while b[i:i+1] != b"e":
            k, i = bdecode(b, i); v, i = bdecode(b, i); out[k] = v
        return out, i + 1
    colon = b.index(b":", i); n = int(b[i:colon]); s = colon + 1
    return b[s:s+n], s + n

def dec(x):
    for enc in ("utf-8", "cp1251"):
        try: return x.decode(enc)
        except Exception: pass
    return x.decode("utf-8", "replace")

def torrent_files(raw):
    meta, _ = bdecode(raw)
    info = meta[b"info"]
    name = dec(info.get(b"name.utf-8", info[b"name"]))
    if b"files" not in info:
        return name, [(name, info[b"length"])]
    files = []
    for f in info[b"files"]:
        parts = f.get(b"path.utf-8", f[b"path"])
        files.append((name + "/" + "/".join(dec(p) for p in parts), f[b"length"]))
    return name, files

# ---------- trackers ----------
def rutor_search(q):
    html = get("https://rutor.info/search/0/2/300/0/" + urllib.parse.quote(q)).decode("utf-8", "replace")
    out = []
    for row in re.findall(r'<tr class="(?:gai|tum)">(.*?)</tr>', html, re.S):
        m = re.search(r'<a href="/torrent/(\d+)/[^"]*">(.*?)</a>', row)
        if not m: continue
        seeds = re.search(r'<span class="green">.*?(\d+)\s*</span>', row, re.S)
        out.append({"src": "rutor", "id": m.group(1), "title": re.sub("<.*?>", "", m.group(2)),
                    "seeds": int(seeds.group(1)) if seeds else 0})
    return out

def knaben_search(q):
    body = json.dumps({"search_type": "100%", "search_field": "title", "query": q, "categories": [1000000],
                       "order_by": "seeders", "order_direction": "desc", "size": 100, "hide_unsafe": False,
                       "hide_xxx": True}).encode()
    j = json.loads(get("https://api.knaben.org/v1", data=body, headers={"Content-Type": "application/json"}))
    return [{"src": "knaben", "id": h["link"], "title": h.get("title", ""), "seeds": h.get("seeders") or 0,
             "hash": h.get("hash") or "", "tracker": (h.get("tracker") or "").lower()}
            for h in j.get("hits", []) if h.get("link")]

def csv_search(q):
    j = json.loads(get("https://torrents-csv.com/service/search?q=" + urllib.parse.quote(q) + "&size=50"))
    return [{"src": "tcsv", "id": t["infohash"], "title": t.get("name", ""), "seeds": t.get("seeders") or 0,
             "hash": t["infohash"]} for t in j.get("torrents", []) if t.get("infohash")]

NNM_FORUMS = """313 1291 680 1149 429 681 330 1256 1285 370 1260 371 1261 375 1259 374 1257 373 1258 372
    1160 876 1255 376 326 1352 359 358 1353 1188 1189 328 1370 1180 1181 364 363 1179 879 322
    1350 962 333 1356 965 336 1362 337 338 1351 963 334 1357 961 332 325 1354 1355 1165 1166
    1168 1167 1162 352 1164 1163 1161 353 324 1327 1328 1325 1326 1365 1366 1323 1324 976 346
    1363 977 345 349 1243 347 979 673 671 1224 1225 1367 980 672 1316 1317 1364 981 344 1368
    983 984 982 348 674 323 1369 1187 339 1186 340 1185 341 329 1361 369 368 1218 365 1217 366
    1215 1216 1213 367 331 1358 1157 711 1159 378 1359 1158 379 380 1178 1360 361 360 327 1184
    824 1182 354 877 1183 1190 917""".split()

def nnm_search(q):
    url = "https://nnmclub.to/forum/tracker.php?" + "&".join("f[]=" + f for f in NNM_FORUMS) + "&nm=" + urllib.parse.quote(q)
    html = get(url).decode("cp1251", "replace")
    out = []
    for row in re.findall(r'<tr class="prow[12]">(.*?)</tr>', html, re.S):
        m = re.search(r'<a[^>]*class="[^"]*topictitle[^"]*"[^>]*href="viewtopic\.php\?t=(\d+)"[^>]*>(.*?)</a>', row, re.S) \
            or re.search(r'<a[^>]*href="viewtopic\.php\?t=(\d+)"[^>]*class="[^"]*topictitle[^"]*"[^>]*>(.*?)</a>', row, re.S)
        if not m: continue
        seeds = re.search(r'class="seedmed"[^>]*>(?:<b>)?\s*(\d+)', row)
        out.append({"src": "nnm", "id": m.group(1), "title": re.sub("<.*?>", "", m.group(2)),
                    "seeds": int(seeds.group(1)) if seeds else 0})
    return out

def nnm_hash(r):
    if "hash" not in r:
        try:
            html = get("https://nnmclub.to/forum/viewtopic.php?t=" + r["id"]).decode("cp1251", "replace")
            m = re.search(r'magnet:\?xt=urn:btih:([0-9A-Za-z]+)', html)
            r["hash"] = m.group(1) if m else ""
        except Exception: r["hash"] = ""
    return r["hash"]

def search(q):
    t = time.time(); res = []
    for f in (rutor_search, knaben_search, csv_search, nnm_search):
        try: res += f(q)
        except Exception as e: print(f"search fail {f.__name__} {q}: {e}", file=sys.stderr)
    return res, time.time() - t

TORRENTS = {}
import libtorrent as lt
SES = lt.session({"listen_interfaces": "0.0.0.0:6881,[::]:6881", "enable_dht": True,
                  "announce_to_all_trackers": True, "alert_mask": 0})
TRACKERS = ["udp://tracker.opentrackr.org:1337/announce", "udp://open.stealth.si:80/announce",
            "udp://tracker.torrent.eu.org:451/announce", "udp://exodus.desync.com:6969/announce",
            "http://retracker.local/announce", "http://bt.t-ru.org/ann", "http://bt2.t-ru.org/ann",
            "http://bt3.t-ru.org/ann", "http://bt4.t-ru.org/ann"]
MAGNET_WAIT_S = 25

def prefetch(results):
    """Fetches the metadata of every Knaben result by magnet at once, as the app would (its .torrent link fails)."""
    todo = {}; same = {}
    for r in results:
        k = (r["src"], r["id"])
        if r["src"] == "rutor" or k in TORRENTS: continue
        if r["src"] == "nnm": nnm_hash(r)
        if not r.get("hash"): continue
        if r["hash"].lower() in same: same[r["hash"].lower()].append(k); continue
        same[r["hash"].lower()] = []
        uri = "magnet:?xt=urn:btih:" + r["hash"] + "".join("&tr=" + urllib.parse.quote(t) for t in TRACKERS)
        params = lt.parse_magnet_uri(uri); params.save_path = "/tmp/probe-dl"
        params.flags |= lt.torrent_flags.upload_mode
        todo[k] = (SES.add_torrent(params), time.time(), r["hash"].lower())
    deadline = time.time() + MAGNET_WAIT_S
    while todo and time.time() < deadline:
        for k, (h, t0, ih) in list(todo.items()):
            try: ready = h.status().has_metadata
            except RuntimeError: ready = False
            if ready:
                ti = h.torrent_file(); fs = ti.files()
                files = [(fs.file_path(i).replace("\\", "/"), fs.file_size(i)) for i in range(fs.num_files())]
                TORRENTS[k] = ((ti.name(), files), time.time() - t0); MAGNETS.append(time.time() - t0)
                for k2 in same[ih]: TORRENTS[k2] = TORRENTS[k]
                try: SES.remove_torrent(h)
                except RuntimeError: pass
                del todo[k]
        time.sleep(0.3)
    for k, (h, _, ih) in todo.items():
        TORRENTS[k] = (None, 0); FAILS.append(1)
        for k2 in same[ih]: TORRENTS[k2] = (None, 0)
        try: SES.remove_torrent(h)
        except RuntimeError: pass
MAGNETS = []
FAILS = []
def files_of(r):
    k = (r["src"], r["id"])
    if k not in TORRENTS:
        try:
            url = "https://d.rutor.info/download/" + r["id"] if r["src"] == "rutor" else r["id"]
            if r["src"] != "rutor":
                prefetch([r])
                if k not in TORRENTS: raise IOError("no magnet")
                if k in TORRENTS: return TORRENTS[k][0]
                time.sleep(3)
            t = time.time()
            try: raw = get(url)
            except Exception as e:
                if "429" not in str(e): raise
                time.sleep(20); t = time.time(); raw = get(url)
            TORRENTS[k] = (torrent_files(raw), time.time() - t)
        except Exception as e:
            TORRENTS[k] = (None, 0); FAILS.append(1); print(f"torrent fail {r['title']}: {e}", file=sys.stderr)
    return TORRENTS[k][0]

COLLECTION = re.compile(r"дискограф|discograph|сборник|collection|антолог|antholog|альбомы|albums|\d{4}\s*[-–]\s*\d{4}", re.I)

def rank(artist, title, results):
    a = normalize(artist)
    ok = [r for r in results if r["seeds"] > 0 and a in normalize(r["title"])]
    return sorted(ok, key=lambda r: (normalize(title) in normalize(r["title"]), bool(COLLECTION.search(r["title"])), r["seeds"]), reverse=True)

def current_app(artist, title, exact, wide):
    """Replica of CatalogController.openRelease + albumFiles: files it would list, or None."""
    seen = set(); picks = []
    for r in rank(artist, title, exact) + rank(artist, title, [w for w in wide if (w["src"], w["id"]) not in {(e["src"], e["id"]) for e in exact}]):
        if (r["src"], r["id"]) in seen: continue
        seen.add((r["src"], r["id"])); picks.append(r)
    for r in picks[:6]:
        tf = files_of(r)
        if not tf: continue
        name, files = tf
        audio = [p for p, _ in files if p.lower().endswith(AUDIO)]
        t = normalize(title)
        hit = [p for p in audio if t in normalize(p)] or (audio if t in normalize(name) else [])
        if hit: return r, hit
    return None, None

TRACKNO = re.compile(r"^\s*(?:cd\s*\d+\s*[-_. ]+)?(?:\d{1,2}[-.])?\d{1,3}\s*[-_.)\]]*\s*")
def file_title(path, artist):
    base = path.rsplit("/", 1)[-1]
    base = base.rsplit(".", 1)[0]
    base = TRACKNO.sub("", base)
    # "Artist - Title" or "Title"
    parts = re.split(r"\s+[-–—]\s+", base)
    if len(parts) > 1 and key(parts[0]) and (key(parts[0]) in key(artist) or key(artist) in key(parts[0])):
        base = " - ".join(parts[1:])
    elif len(parts) > 1 and TRACKNO.match(parts[0]) and not TRACKNO.sub("", parts[0]):
        base = " - ".join(parts[1:])
    return base

def track_match(artist, title, releases):
    """Track-level matcher: best audio file over all file lists whose title key equals the catalog's."""
    want = key(title); want_version = bool(VERSION.search(title))
    best = None
    for r, (name, files) in releases:
        for p, size in files:
            if not p.lower().endswith(AUDIO): continue
            ft = file_title(p, artist)
            if key(ft) != want: continue
            if VERSION.search(ft) and not want_version: continue
            score = (p.lower().endswith(".flac"), r["seeds"])
            if best is None or score > best[0]: best = (score, r, p)
    return best

def facts():
    """Checks of catalog API facts the design relies on, and timings of the searches a typed search would make."""
    def timed(name, url, data=None, headers=None):
        t = time.time()
        try:
            body = get(url, data, headers); ok = True
        except Exception as e:
            body = str(e).encode(); ok = False
        print(f"METRIC catalog_{name}_ms={int((time.time() - t) * 1000)}" + ("" if ok else " FAILED"))
        return body
    q = urllib.parse.quote("глюкоза")
    timed("deezer_search_artist", f"https://api.deezer.com/search/artist?q={q}&limit=10")
    timed("deezer_search_track", f"https://api.deezer.com/search/track?q={q}&limit=25")
    timed("deezer_search_album", f"https://api.deezer.com/search/album?q={q}&limit=25")
    timed("itunes_search_artist", f"https://itunes.apple.com/search?term={q}&country=RU&media=music&entity=musicArtist&limit=10")
    timed("itunes_search_song", f"https://itunes.apple.com/search?term={q}&country=RU&media=music&entity=song&limit=25")
    mb = {"User-Agent": "P2PMusic/0.1 ( https://github.com/ilevs/p2p-music )"}
    timed("mb_search_artist", f"https://musicbrainz.org/ws/2/artist?query={q}&limit=10&fmt=json", headers=mb); time.sleep(1.1)
    timed("mb_search_recording", f"https://musicbrainz.org/ws/2/recording?query={q}&limit=25&fmt=json", headers=mb); time.sleep(1.1)
    # Deezer facts
    tr = json.loads(get("https://api.deezer.com/search/track?q=" + urllib.parse.quote("Radiohead Creep") + "&limit=1"))["data"][0]
    full = json.loads(get(f"https://api.deezer.com/track/{tr['id']}"))
    print("FACT deezer /track has isrc:", "isrc" in full, full.get("isrc"), "duration:", full.get("duration"))
    alb = json.loads(get(f"https://api.deezer.com/album/{full['album']['id']}"))
    print("FACT deezer /album keys:", sorted(alb.keys()))
    t0 = alb["tracks"]["data"][0]
    print("FACT deezer /album tracks item keys:", sorted(t0.keys()))
    t1 = json.loads(get(f"https://api.deezer.com/album/{full['album']['id']}/tracks"))["data"][0]
    print("FACT deezer /album/{id}/tracks item keys:", sorted(t1.keys()))
    byisrc = json.loads(get(f"https://api.deezer.com/track/isrc:{full.get('isrc')}"))
    print("FACT deezer /track/isrc: works:", byisrc.get("id"), byisrc.get("title"))
    a = json.loads(get("https://api.deezer.com/search/artist?q=Radiohead&limit=1"))["data"][0]
    albs = json.loads(get(f"https://api.deezer.com/artist/{a['id']}/albums?limit=200"))["data"]
    print("FACT deezer artist albums record_type values:", sorted({x.get("record_type") for x in albs}), "n=", len(albs))
    j = json.loads(get(f"https://musicbrainz.org/ws/2/isrc/{full.get('isrc')}?inc=releases+release-groups&fmt=json", headers=mb))
    rgs = {rg["title"] + "/" + str(rg.get("primary-type")) for r in j.get("recordings", []) for rel in r.get("releases", []) for rg in [rel.get("release-group", {})]}
    print("FACT mb isrc lookup recordings:", len(j.get("recordings", [])), "release groups:", sorted(rgs)[:15])
    it = json.loads(get("https://itunes.apple.com/search?term=" + urllib.parse.quote("Radiohead Creep") + "&entity=song&limit=1"))["results"][0]
    print("FACT itunes song keys:", sorted(it.keys()))

NEW_ARTISTS = {"Aphex Twin", "Boards of Canada", "Kendrick Lamar", "Billie Eilish", "Fontaines D.C.", "Death Grips", "Ploho", "Буерак"}
SUBSETS = {
    "rutor": lambda r: r["src"] == "rutor",
    "knaben": lambda r: r["src"] == "knaben",
    "knaben_no_rutracker": lambda r: r["src"] == "knaben" and "rutracker" not in r.get("tracker", ""),
    "tcsv": lambda r: r["src"] == "tcsv",
    "nnm": lambda r: r["src"] == "nnm",
    "all_no_rutracker": lambda r: not (r["src"] == "knaben" and "rutracker" in r.get("tracker", "")),
}

def main():
    try: facts()
    except Exception as e: print("facts failed:", e)
    rows = []; stats = {}
    for artist in ARTISTS:
        print("artist", artist, time.strftime("%H:%M:%S"))
        try:
            a = deezer("search/artist?q=" + urllib.parse.quote(artist))["data"][0]
            albums = deezer(f"artist/{a['id']}/albums?limit=200")["data"]
        except Exception as e:
            print("deezer fail", artist, e, file=sys.stderr); continue
        singles = [x for x in albums if x.get("record_type") == "single"][:SINGLES_PER_ARTIST]
        full = [x for x in albums if x.get("record_type") in ("album", "ep")]
        album_isrc, album_keys, key_album = set(), set(), {}
        for x in full[:25]:
            try:
                for t in deezer(f"album/{x['id']}/tracks?limit=100")["data"]:
                    album_isrc.add(t.get("isrc")); album_keys.add((key(t["title"]), round(t.get("duration", 0) / 5)))
                    key_album.setdefault(key(t["title"]), store_title(x["title"]))
            except Exception as e:
                print("deezer album fail", e, file=sys.stderr)
        wide, wide_s = search(artist)
        print("  wide by source:", {src: sum(1 for w in wide if w["src"] == src) for src in ("rutor", "knaben", "tcsv", "nnm")})
        rel = []
        prefetch(rank(artist, "", wide)[:RELEASES_PER_ARTIST])
        for r in rank(artist, "", wide)[:RELEASES_PER_ARTIST]:
            tf = files_of(r)
            if tf: rel.append((r, tf))
        print("  releases:", [ (r["src"] + ("/" + r["tracker"] if r.get("tracker") else ""), r["title"][:60], len(tf[1])) for r, tf in rel])
        stats[artist] = {"wide_found": len(wide), "releases_listed": len(rel), "wide_search_s": round(wide_s, 2)}
        for s in singles:
            try: tracks = deezer(f"album/{s['id']}/tracks")["data"]
            except Exception: continue
            for t in tracks[:1]:  # the single's lead track
                title = store_title(s["title"])
                exact, _ = search(f"{artist} {title}")
                prefetch(rank(artist, title, exact)[:6] + rank(artist, title, [w for w in wide])[:6])
                t0 = time.perf_counter(); cur_r, cur_files = current_app(artist, title, exact, wide); cur_ms = (time.perf_counter() - t0) * 1000
                extra = []
                for r in rank(artist, title, exact)[:6]:
                    tf = files_of(r)
                    if tf: extra.append((r, tf))
                m0 = track_match(artist, t["title"], rel + extra)
                via = key_album.get(key(t["title"]))
                if not m0 and via:
                    found, _ = search(f"{artist} {via}")
                    for r in rank(artist, via, found)[:3]:
                        tf = files_of(r)
                        if tf: extra.append((r, tf))
                pool = rel + extra
                by_src = {name: bool(track_match(artist, t["title"], [x for x in pool if keep(x[0])]))
                          for name, keep in SUBSETS.items()}
                t0 = time.perf_counter(); m = track_match(artist, t["title"], rel + extra); match_ms = (time.perf_counter() - t0) * 1000
                on_album = t.get("isrc") in album_isrc
                on_album_title = (key(t["title"]), round(t.get("duration", 0) / 5)) in album_keys
                cur_exact = bool(cur_files) and any(key(file_title(p, artist)) == key(t["title"]) for p in cur_files)
                rows.append({"artist": artist, "single": s["title"], "track": t["title"], "isrc": t.get("isrc"),
                             "duration": t.get("duration"), "single_on_album_isrc": on_album,
                             "single_on_album_title_dur": on_album_title,
                             "current_release": cur_r and cur_r["title"], "current_files": (cur_files or [])[:3],
                             "current_n_files": len(cur_files or []), "current_exact_file": cur_exact,
                             "track_release": m and m[1]["title"], "track_file": m and m[2],
                             "match_ms": round(match_ms, 2), "via_album": via, "by_src": by_src, "artist_group": "new" if artist in NEW_ARTISTS else "old", "plain": not VERSION.search(t["title"])})
                if not m:
                    want = set(key(t["title"]).split())
                    near = [p for _, (_, fl) in rel + extra for p, _ in fl if p.lower().endswith(AUDIO) and want and want <= set(key(file_title(p, artist)).split())][:2]
                    if near: print("  near:", near)
                json.dump({"rows": rows, "stats": stats}, open("probe.json", "w"), ensure_ascii=False, indent=1)
                print(f"{artist} | {t['title']} | src={[k for k, v in by_src.items() if v]} | onAlbum={on_album or on_album_title} | current={'%d files' % len(cur_files) if cur_files else '-'} exact={cur_exact} | track={m[2] if m else '-'}")
    n = len(rows)
    def share(f): return f"{sum(1 for r in rows if f(r))}/{n}"
    print(f"METRIC singles_total={n}")
    print(f"METRIC singles_on_catalog_album_isrc={share(lambda r: r['single_on_album_isrc'])}")
    print(f"METRIC singles_on_catalog_album_any={share(lambda r: r['single_on_album_isrc'] or r['single_on_album_title_dur'])}")
    print(f"METRIC singles_found_current={share(lambda r: r['current_n_files'] > 0)}")
    print(f"METRIC singles_found_current_exact_file={share(lambda r: r['current_exact_file'])}")
    print(f"METRIC singles_found_track_matcher={share(lambda r: r['track_file'])}")
    plain = [r for r in rows if r["plain"]]
    print(f"METRIC singles_plain_total={len(plain)}")
    print(f"METRIC singles_plain_found_current={sum(1 for r in plain if r['current_n_files'] > 0)}/{len(plain)}")
    print(f"METRIC singles_plain_found_track_matcher={sum(1 for r in plain if r['track_file'])}/{len(plain)}")
    print(f"METRIC singles_with_catalog_album_title={sum(1 for r in rows if r['via_album'])}/{n}")
    for name in SUBSETS:
        print(f"METRIC singles_found_track_matcher_{name}={sum(1 for r in rows if r['by_src'][name])}/{n}")
    for g in ("old", "new"):
        gr = [r for r in rows if r["artist_group"] == g]
        print(f"METRIC singles_found_{g}_artists_all={sum(1 for r in gr if r['track_file'])}/{len(gr)} no_rutracker={sum(1 for r in gr if r['by_src']['all_no_rutracker'])}/{len(gr)} current={sum(1 for r in gr if r['current_n_files'] > 0)}/{len(gr)}")
    ms = sorted(r["match_ms"] for r in rows)
    if ms: print(f"METRIC track_match_median_ms={ms[len(ms)//2]} max_ms={ms[-1]}")
    print(f"METRIC torrent_fetch_failures={len(FAILS)}")
    mm = sorted(MAGNETS)
    if mm: print(f"METRIC magnet_metadata_median_s={mm[len(mm)//2]:.2f} n={len(mm)}")
    tt = sorted(v[1] for v in TORRENTS.values() if v[0])
    if tt: print(f"METRIC torrent_file_median_s={tt[len(tt)//2]:.2f} n={len(tt)}")
    nf = sorted(len(v[0][1]) for v in TORRENTS.values() if v[0])
    if nf: print(f"METRIC files_per_release_median={nf[len(nf)//2]} max={nf[-1]}")
    json.dump({"rows": rows, "stats": stats}, open("probe.json", "w"), ensure_ascii=False, indent=1)

if __name__ == "__main__":
    sys.stdout.reconfigure(line_buffering=True)
    main()
