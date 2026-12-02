"""Jackett definitions: public trackers with music, do they answer without Cloudflare. Research only."""

import glob
import re
import sys
import time
import urllib.parse

import yaml

sys.path.insert(0, "tools")
from source_probe import fetch, norm  # noqa: E402

defs = []
for path in sorted(glob.glob("jackett/src/Jackett.Common/Definitions/*.yml")):
    try:
        d = yaml.safe_load(open(path, encoding="utf-8"))
    except Exception as e:  # noqa: BLE001
        print("BADYAML", path, e)
        continue
    cats = d.get("caps", {}).get("categorymappings", []) or []
    music = [c for c in cats if str(c.get("cat", "")).startswith("Audio")]
    defs.append((d.get("id"), d.get("type"), d.get("language"), d.get("links", []), bool(music), d))
types = {}
for _, t, _, _, m, _ in defs:
    types[(t, m)] = types.get((t, m), 0) + 1
print("JACKETT definitions", len(defs), "by (type, has music)", types)
public = [x for x in defs if x[1] == "public" and x[4]]
feats = {}
for *_, d in defs:
    s = yaml.safe_dump(d)
    for f in ["login", "flaresolverr", "jsonpath", "selector", "regexp", "dateparse", "timeago", "andmatch",
              "re_replace", "fuzzytime", "multiline", "querystring", "validfilename", "split", "append"]:
        if f in s:
            feats[f] = feats.get(f, 0) + 1
print("JACKETT features used (definitions)", feats)
q = "Radiohead OK Computer"
for id_, _, lang, links, _, d in public:
    if not links:
        continue
    base = links[0].rstrip("/") + "/"
    paths = d.get("search", {}).get("paths", [{}]) or [{}]
    path = str(paths[0].get("path", ""))
    simple = "{{" not in path
    url = base + (path.lstrip("/") if simple else "")
    if simple:
        inputs = d.get("search", {}).get("inputs", {}) or {}
        qs = {k: (q if "Keywords" in str(v) else v) for k, v in inputs.items() if "{{" not in str(v) or "Keywords" in str(v)}
        url += ("&" if "?" in url else "?") + urllib.parse.urlencode(qs)
    text, st, ms = fetch(url)
    found = bool(text) and norm("ok computer") in norm(text)
    print(f"JROW {id_}|{lang}|{st}|{round(ms)} ms|{'search' if simple else 'home'}|album-in-page {found}|{url[:100]}")
    sys.stdout.flush()
    time.sleep(0.5)
