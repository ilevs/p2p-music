"""A tiny Cardigann runner: search paths, inputs, row and title selectors of Jackett's public music definitions,
over the three album sets. No filters, no login, no JS. Research only."""

import glob
import re
import statistics
import sys
import threading
import time
import urllib.parse

import yaml
from bs4 import BeautifulSoup

sys.path.insert(0, "tools")
from source_probe import fetch, norm  # noqa: E402
from tracker_probe2 import SETS, hit  # noqa: E402

lock = threading.Lock()


def render(tmpl, kw, cfg):
    s = str(tmpl)
    truthy = lambda e: (".Keywords" in e or ".Query.Keywords" in e) and bool(kw) or (  # noqa: E731
        ".Config." in e and bool(cfg.get(e.split(".Config.")[1].split()[0])))
    for _ in range(6):  # innermost if/else/end first
        s = re.sub(r"\{\{\s*if\s+([^}]*)\}\}((?:(?!\{\{\s*if).)*?)(?:\{\{\s*else\s*\}\}((?:(?!\{\{\s*if).)*?))?"
                   r"\{\{\s*end\s*\}\}", lambda m: m.group(2) if truthy(m.group(1)) else (m.group(3) or ""), s,
                   flags=re.S)
    s = re.sub(r"\{\{\s*re_replace\s+\.(?:Query\.)?Keywords[^}]*\}\}", kw, s)
    s = re.sub(r"\{\{\s*\.(?:Query\.)?Keywords\s*\}\}", kw, s)
    s = re.sub(r"\{\{\s*\.Config\.(\w+)\s*\}\}", lambda m: str(cfg.get(m.group(1), "")), s)
    s = re.sub(r"\{\{\s*join\s+\.Categories[^}]*\}\}", "", s)
    s = re.sub(r"\{\{\s*range[^}]*\}\}.*?\{\{\s*end\s*\}\}", "", s, flags=re.S)
    return re.sub(r"\{\{[^}]*\}\}", "", s)


def run(d, set_name, albums):
    cfg = {x.get("name"): x.get("default") for x in d.get("settings", []) or [] if isinstance(x, dict)}
    search = d.get("search", {})
    path = (search.get("paths") or [{}])[0]
    base = d["links"][0].rstrip("/") + "/"
    enc = d.get("encoding", "UTF-8").lower().replace("windows-", "cp")
    resp_json = (path.get("response") or {}).get("type") == "json"
    found, times, sts, sample = 0, [], {}, ""
    for artist, album in albums:
        kw = f"{artist} {album}"
        url = base + render(path.get("path", ""), urllib.parse.quote(kw), cfg).lstrip("/")
        inputs = {k: render(v, kw, cfg) for k, v in (search.get("inputs") or {}).items() if k != "$raw"}
        raw = render((search.get("inputs") or {}).get("$raw", ""), kw, cfg)
        q = urllib.parse.urlencode({k: v for k, v in inputs.items() if v != ""}, encoding=enc if "cp" in enc else
                                   "utf-8")
        if q or raw:
            url += ("&" if "?" in url else "?") + "&".join(x for x in [q, raw] if x)
        if path.get("method", "get").lower() == "post":
            text, st, ms = fetch(base + render(path.get("path", ""), kw, cfg).lstrip("/"), q.encode(), {
                "Content-Type": "application/x-www-form-urlencoded"}, enc if "cp" in enc else "utf-8")
        else:
            text, st, ms = fetch(url, enc=enc if "cp" in enc else "utf-8")
        sts[st] = sts.get(st, 0) + 1
        titles = []
        if text and st.startswith("2"):
            times.append(ms)
            try:
                if resp_json:
                    titles = re.findall(r'"(?:name|title)"\s*:\s*"([^"]+)"', text)
                else:
                    soup = BeautifulSoup(text, "html.parser")
                    sel = search["rows"]["selector"]
                    tsel = d["search"]["fields"]["title"]
                    for row in soup.select(re.sub(r":contains\([^)]*\)|:has\([^)]*\)", "", sel))[:100]:
                        el = row.select_one(tsel["selector"]) if tsel.get("selector") else row
                        if el is not None:
                            titles.append(el.get(tsel["attribute"], "") if tsel.get("attribute") else el.get_text(" "))
            except Exception as e:  # noqa: BLE001 - a probe reports parser gaps
                sts["parse " + type(e).__name__] = sts.get("parse " + type(e).__name__, 0) + 1
        good = [t for t in titles if hit(t, artist, album)]
        found += bool(good)
        sample = sample or (good[0][:80] if good else "")
        time.sleep(1)
    med = round(statistics.median(times)) if times else -1
    with lock:
        print(f"JCOV {set_name} {d['id']}|{d.get('language')}|hits {found}/{len(albums)}|median {med} ms|status {sts}"
              f"|e.g. {sample!r}")
        sys.stdout.flush()


defs = []
for p in sorted(glob.glob("jackett/src/Jackett.Common/Definitions/*.yml")):
    try:
        d = yaml.safe_load(open(p, encoding="utf-8"))
    except Exception:  # noqa: BLE001
        continue
    cats = d.get("caps", {}).get("categorymappings", []) or []
    if d.get("type") == "public" and any(str(c.get("cat", "")).startswith("Audio") for c in cats) and d.get("links"):
        defs.append(d)
threads = [threading.Thread(target=run, args=(d, s, SETS[s])) for d in defs for s in SETS]
for t in threads:
    t.start()
for t in threads:
    t.join()
