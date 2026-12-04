"""The listening scenario of ilia (2026-11-28): how soon a user hears album after album of several artists, and
what a quick hop between albums costs, and going back to an album heard before. Run by install-check.sh with the app open and the trackers working.

Prints METRIC lines. A sequential album that gives no sound in time is a miss, counted in scenario_albums_played,
not a failure: the trackers do not hold every album. A quick hop that plays another album than the last tapped
one fails, since the album the user picked must be the one that plays.
"""
import os
import re
import statistics
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

# Latin names: "adb shell input text" types ASCII only.
ARTISTS = ["Radiohead", "Daft Punk", "Massive Attack", "Metallica", "Pink Floyd"]
ALBUMS_PER_ARTIST = int(os.environ.get("SCENARIO_ALBUMS", "3"))
HOPS = 4
HOP_PAUSE_S = 2
SOUND_WAIT_S = 90
LIST_WAIT_S = 30
# Texts of the search screen itself, which can stand right before a row's "artist" line.
PACKAGE = "io.github.ilevs.peerlude"
UI_TEXTS = ["Что послушать?", "Любимый исполнитель", "Альбом, который давно хотели", "Или вставьте ссылку от друга", "Найти", "Топ", "Альбомы", "Исполнители", "Исполнитель", "Раздачи", "Мои альбомы"]


def adb(*args):
    return subprocess.run(["adb", *args], check=False, capture_output=True, text=True).stdout


def pid():
    return adb("shell", "pidof", PACKAGE).strip()


def clear_log():
    # The main buffer only: the crash buffer must keep why the app died, if it did.
    adb("logcat", "-b", "main", "-c")


def check_alive(started):
    """Fails the scenario, saying why, once the app's process is not the one it began with: the screen then shows
    the launcher, and every later tap lands on other apps."""
    now = pid()
    if now == started:
        return
    print(f"::error::The app's process {started} died during the listening scenario (now «{now}»)")
    print(adb("logcat", "-d", "-b", "crash")[-4000:])
    # Every line right before the restart, then the system's verdicts on the process at any time.
    lines = adb("logcat", "-d", "-b", "events,system,main").splitlines()
    restart = next((i for i, line in enumerate(lines) if f"Start proc {now}:" in line), len(lines))
    print("\n".join(lines[max(0, restart - 300):restart]))
    verdicts = re.compile(r"am_kill|am_proc_died|am_crash|am_anr|has died|Killing|lowmemory|lmkd|Force stopping|am_finish_activity|Fatal signal|oom", re.I)
    print("\n".join(line for line in lines if verdicts.search(line) and (PACKAGE in line or str(started) in line)))
    sys.exit(1)


def nodes():
    adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
    try:
        return list(ET.fromstring(adb("shell", "cat", "/sdcard/ui.xml")).iter("node"))
    except ET.ParseError:
        return []


def tap_node(node):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
    adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))


def tap(text, exact=False):
    for node in nodes():
        label = node.get("text", "") + node.get("content-desc", "")
        if (label == text) if exact else (text in label):
            tap_node(node)
            return True
    return False


def album_titles(artist):
    """Titles of the album rows by [artist], top to bottom: each row is a title, then "artist · year"."""
    texts = [t for t in (n.get("text", "") for n in nodes()) if t]
    titles = []
    for before, details in zip(texts, texts[1:]):
        is_details = details == artist or details.startswith(artist + " · ")
        # A row's own "artist · year" line is not the title of the row after it.
        after_details = before.startswith(artist + " · ")
        if is_details and not after_details and before not in UI_TEXTS + titles:
            titles.append(before)
    return titles


def search(artist):
    tap("Поиск", exact=True)
    # The catalog's albums, not the trackers' releases.
    tap("Альбомы", exact=True)
    tap("Строка поиска")
    # The field keeps its text across tabs: delete both ways from the end, as install-check.sh does.
    adb("shell", "input", "keyevent", "123", *["67", "112"] * 60)
    adb("shell", "input", "text", artist.replace(" ", "%s"))
    tap("Найти", exact=True)
    for i in range(LIST_WAIT_S):
        time.sleep(1)
        # MusicBrainz answers 503 at times to the runners' shared addresses: search again, as a user would.
        if i % 15 == 14:
            tap("Найти", exact=True)
        titles = album_titles(artist)
        if titles:
            return titles
    print(f"No album rows by {artist}; texts on screen: {[n.get('text') for n in nodes() if n.get('text')][:40]}")
    adb("shell", "screencap", "-p", "/sdcard/scenario.png")
    subprocess.run(["adb", "pull", "/sdcard/scenario.png", f"screen-scenario-{artist.replace(' ', '-')}.png"], check=False)
    return []


def opened_name(title):
    """The release the app opened for the album [title], from the log, or None."""
    log = adb("logcat", "-d", "-s", "peerlude:I")
    found = re.findall("album «" + re.escape(title) + "»: «(.*)»", log)
    return found[-1] if found else None


def shows(title):
    """Whether the player lists the release opened for the album [title] now."""
    name = opened_name(title)
    shown = re.findall("shows «(.*)»", adb("logcat", "-d", "-s", "peerlude:I"))
    return name is not None and bool(shown) and shown[-1] == name


def first_track():
    """The node of the listed album's first track that plays, or None: one the release lacks is greyed out above."""
    return next((n for n in nodes() if re.match(r"Трек \d+\. ", n.get("content-desc", ""))), None)


def wait_sound(title):
    """Seconds from now until the album [title] is listed, its first track tapped at once and heard; None after
    SOUND_WAIT_S. Nothing plays on an album tap alone (ilia, 2026-11-28), so the scenario taps the track as a user does."""
    start = time.time()
    track = None
    while time.time() - start < SOUND_WAIT_S:
        if track is None and shows(title):
            node = first_track()
            if node is not None:
                track = re.sub(r"^Трек \d+\. ", "", node.get("content-desc"))
                tap_node(node)
        elif track is not None:
            screen = nodes()
            # The playing title shows above the list too, so twice on screen is the one that plays.
            if any(n.get("content-desc") == "Пауза" for n in screen) and [n.get("text") for n in screen].count(track) >= 2:
                return time.time() - start
        time.sleep(1)
    return None


def listen_in_turn(process):
    """Plays ALBUMS_PER_ARTIST albums of each artist in turn; returns the albums that played, by artist."""
    started = time.time()
    times, tried, played = [], 0, {}
    for artist in ARTISTS:
        titles = search(artist)[:ALBUMS_PER_ARTIST]
        print(f"{artist}: {titles}")
        for title in titles:
            tried += 1
            tap("Поиск", exact=True)
            clear_log()
            if not tap(title, exact=True):
                print(f"  no row «{title}»")
                continue
            seconds = wait_sound(title)
            check_alive(process)
            print(f"  «{title}»: " + (f"sound in {seconds:.0f} s, release «{opened_name(title)}»" if seconds else "no sound"))
            if seconds is not None:
                times.append(seconds)
                played.setdefault(artist, []).append(title)
    print(f"METRIC scenario_albums_played={len(times)}/{tried}")
    if times:
        print(f"METRIC scenario_album_tap_to_sound_median_s={statistics.median(times):.0f}")
        print(f"METRIC scenario_album_tap_to_sound_max_s={max(times):.0f}")
    print(f"METRIC scenario_total_s={time.time() - started:.0f}")
    return played


def come_back(played):
    """The user changes their mind: back to an album of an artist heard before, after other artists."""
    artist = next((a for a in ARTISTS[1:] if a in played), None)
    if artist is None:
        print("METRIC return_to_album_sound_s=none")
        return
    title = played[artist][0]
    started = time.time()
    search(artist)
    tap("Поиск", exact=True)
    clear_log()
    tapped = time.time()
    seconds = wait_sound(title) if tap(title, exact=True) else None
    print(f"Back to «{title}»: search {tapped - started:.0f} s")
    print(f"METRIC return_to_album_sound_s={seconds:.0f}" if seconds is not None else "METRIC return_to_album_sound_s=none")


def hop_quickly(played, process):
    """Taps two albums that played, of one artist, back and forth HOPS times HOP_PAUSE_S apart; the last one tapped
    must be the one that plays."""
    artist = next((a for a in ARTISTS if len(played.get(a, [])) >= 2), None)
    if artist is None:
        print("Quick hops: no artist with two albums that played")
        print("METRIC hop_last_album_to_sound_s=none")
        return True
    search(artist)
    titles = [played[artist][i % 2] for i in range(HOPS)]
    clear_log()
    for title in titles:
        tap("Поиск", exact=True)
        if not tap(title, exact=True):
            print(f"Quick hops: no row «{title}» to tap")
        last_tap = time.time()
        time.sleep(HOP_PAUSE_S)
    last = titles[-1]
    # Earlier taps may finish after the last; the album listed at the end must be the last one tapped.
    deadline = time.time() + SOUND_WAIT_S
    while time.time() < deadline and not shows(last):
        time.sleep(1)
    time.sleep(5)
    right = shows(last)
    check_alive(process)
    # From the last tap, as the user feels it.
    seconds = time.time() - last_tap if right and wait_sound(last) is not None else None
    print(adb("logcat", "-d", "-s", "peerlude:I")[-3000:])
    print(f"METRIC hop_last_album_to_sound_s={seconds:.0f}" if seconds is not None else "METRIC hop_last_album_to_sound_s=none")
    if not right:
        print(f"::error::After quick hops the player plays another album than the last tapped «{last}»")
    return right


if __name__ == "__main__":
    app = pid()
    heard = listen_in_turn(app)
    right = hop_quickly(heard, app)
    come_back(heard)
    check_alive(app)
    sys.exit(0 if right else 1)
