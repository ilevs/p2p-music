"""The join between two tracks of an album: the silence at an automatic track change, without a crossfade and with
one, as the app logs it ("track gap N ms"). Run by install-check.sh with a track of a torrent album playing.

Seeks near the end of the playing track, waits for the next one to start, and prints METRIC lines. A crossfade
that did not happen (the next track had not come in) is reported, not failed: the join is then the plain one.
"""
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

CROSSFADE_S = 6
MAX_CROSSFADE_S = 12
SEEK_TO = 0.95
WAIT_S = 120


def adb(*args):
    return subprocess.run(["adb", *args], check=False, capture_output=True, text=True).stdout


def nodes():
    adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
    try:
        return list(ET.fromstring(adb("shell", "cat", "/sdcard/ui.xml")).iter("node"))
    except ET.ParseError:
        return []


def bounds(node):
    return list(map(int, re.findall(r"\d+", node.get("bounds"))))


def tap_at(node, fraction):
    x1, y1, x2, y2 = bounds(node)
    adb("shell", "input", "tap", str(x1 + int((x2 - x1) * fraction)), str((y1 + y2) // 2))


def tap(text):
    for node in nodes():
        if text in node.get("text", "") + node.get("content-desc", ""):
            tap_at(node, 0.5)
            return True
    return False


def slider(label=None):
    """The crossfade slider by its [label], scrolling to it, or else the widest slider: the player's position."""
    for _ in range(6):
        everything = nodes()
        # The full player's slider, not the progress line of the bar under it.
        found = [n for n in everything if "SeekBar" in n.get("class", "")] or [
            n for n in everything if "ProgressBar" in n.get("class", "")
        ]
        if label:
            found = [n for n in everything if n.get("content-desc", "") == label]
        if found:
            return max(found, key=lambda n: bounds(n)[2] - bounds(n)[0])
        # Inside the scrolling list: on a small screen a fixed spot can be the player bar under it.
        lists = [n for n in everything if "ScrollView" in n.get("class", "")] or everything[:1]
        if lists:
            x1, y1, x2, y2 = bounds(lists[0])
            x, top, bottom = (x1 + x2) // 2, y1 + (y2 - y1) // 5, y2 - (y2 - y1) // 5
            adb("shell", "input", "swipe", str(x), str(bottom), str(x), str(top), "300")
        time.sleep(1)
    for n in everything:
        print(n.get("class"), repr(n.get("content-desc")), repr(n.get("text")), n.get("bounds"))
    return None


def set_crossfade(seconds):
    # The settings open from the library tab's corner.
    tap("Библиотека")
    if not tap("Настройки"):
        sys.exit("No settings button on the library tab")
    node = slider("Кроссфейд между треками")
    if node is None:
        sys.exit("No crossfade slider in the settings")
    tap_at(node, seconds / MAX_CROSSFADE_S if seconds else 0.0)
    time.sleep(1)
    texts = [n.get("text", "") for n in nodes()]
    print("Crossfade shows:", [t for t in texts if t == "Выключен" or t.endswith(" с")])


def measure(name):
    if not tap("Открыть плеер"):
        sys.exit("No player bar")
    adb("logcat", "-c")
    # The player slides in: bounds read mid-animation miss the slider, so the seek is checked and tried again.
    for _ in range(4):
        time.sleep(2)
        node = slider()
        if node is None:
            sys.exit("No position slider in the player")
        tap_at(node, SEEK_TO)
        time.sleep(1)
        node = slider()
        spot = re.findall(r"(\d+):(\d+)", node.get("content-desc", "") if node is not None else "")
        print("Seek:", node.get("class") if node is not None else None, node.get("bounds") if node is not None else None, spot)
        # A crossfade can take the track over within a second of the seek: that is the change being measured.
        if re.search(r"track gap|crossfade from", adb("logcat", "-d", "-s", "peerlude:I")):
            break
        if len(spot) == 2:
            position, duration = (int(m) * 60 + int(s) for m, s in spot)
            if duration and position >= duration * (SEEK_TO - 0.05):
                break
    deadline = time.time() + WAIT_S
    while time.time() < deadline:
        time.sleep(2)
        log = adb("logcat", "-d", "-s", "peerlude:I")
        gap = re.search(r"track gap (\d+) ms", log)
        if gap:
            print("\n".join(line for line in log.splitlines() if "crossfade" in line or "track gap" in line))
            print(f"METRIC {name}={gap.group(1)}")
            if "crossfade" in name:
                print(f"METRIC crossfade_done={0 if 'crossfade skipped' in log or 'crossfade from' not in log else 1}")
            tap("Свернуть плеер")
            return
    sys.exit(f"No track change {WAIT_S} s after a seek to {SEEK_TO:.0%} of the track")


measure("track_gap_ms")
set_crossfade(CROSSFADE_S)
measure("track_gap_crossfade_ms")
set_crossfade(0)
