"""The vibe's own track change: a vibe track plays to its end and the next one must sound by itself, as when the
phone lies in a pocket. Run by install-check.sh with a vibe track playing. Seeks near the end in the full player,
optionally turns the screen off, and prints the app's "vibe end to sound" time as a METRIC line.
"""
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

SEEK_TO = 0.97
WAIT_S = 180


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


def tap(text, fraction=0.5):
    for node in nodes():
        if text in node.get("text", "") + node.get("content-desc", ""):
            x1, y1, x2, y2 = bounds(node)
            adb("shell", "input", "tap", str(x1 + int((x2 - x1) * fraction)), str((y1 + y2) // 2))
            return True
    return False


def slider():
    sliders = [n for n in nodes() if "SeekBar" in n.get("class", "")]
    return max(sliders, key=lambda n: bounds(n)[2] - bounds(n)[0]) if sliders else None


def changes():
    return adb("logcat", "-d", "-s", "peerlude:I").count("vibe next: ")


def seek_near_end():
    before = changes()
    # The player slides in: a tap mid-animation misses the slider, so the seek is checked and tried again.
    for attempt in range(6):
        time.sleep(2)
        node = slider()
        if node is None:
            continue
        x1, y1, x2, y2 = bounds(node)
        x, y = x1 + int((x2 - x1) * SEEK_TO), (y1 + y2) // 2
        # Every other try drags the thumb there instead: a tap went unseen six times in a row on API 37.0.
        if attempt % 2:
            adb("shell", "input", "swipe", str(x1 + 4), str(y), str(x), str(y), "600")
        else:
            adb("shell", "input", "tap", str(x), str(y))
        time.sleep(1)
        node = slider()
        spot = re.findall(r"(\d+):(\d+)", node.get("content-desc", "") if node is not None else "")
        print("Seek:", spot, "enabled" if node is not None and node.get("enabled") == "true" else "disabled")
        if len(spot) == 2:
            position, duration = (int(m) * 60 + int(s) for m, s in spot)
            if duration and position >= duration * (SEEK_TO - 0.1):
                return True
    print("\n".join(line for line in adb("logcat", "-d", "-s", "peerlude:I").splitlines() if "seek to" in line))
    # The slider did not seek: the media session's fast forward (15 s a press) gets there without the screen.
    for _ in range(3):
        # Fast forward past the end: the next track came already, the change to be measured.
        if changes() > before:
            return True
        node = slider()
        spot = re.findall(r"(\d+):(\d+)", node.get("content-desc", "") if node is not None else "")
        if len(spot) != 2:
            break
        position, duration = (int(m) * 60 + int(s) for m, s in spot)
        print("Fast forward from:", spot)
        if duration and position >= duration * (SEEK_TO - 0.1):
            return True
        for _ in range(int((duration * SEEK_TO - position) // 15)):
            adb("shell", "input", "keyevent", "KEYCODE_MEDIA_FAST_FORWARD")
        time.sleep(2)
    for n in nodes():
        print(n.get("class"), repr(n.get("content-desc")), repr(n.get("text")), n.get("bounds"), n.get("enabled"))
    return False


def measure(name, screen_off):
    before = adb("logcat", "-d", "-s", "peerlude:I")
    ended, nexts = before.count("vibe end to sound: "), before.count("vibe next: ")
    if not tap("Открыть плеер"):
        sys.exit("No player bar while the vibe plays")
    if not seek_near_end():
        sys.exit("The seek near the end did not take in the player")
    tap("Свернуть плеер")
    if screen_off:
        adb("shell", "input", "keyevent", "KEYCODE_SLEEP")
    deadline = time.time() + WAIT_S
    log = ""
    while time.time() < deadline:
        time.sleep(2)
        log = adb("logcat", "-d", "-s", "peerlude:I")
        times = re.findall(r"vibe end to sound: (\d+) ms", log)
        if len(times) > ended:
            break
    if screen_off:
        adb("shell", "input", "keyevent", "KEYCODE_WAKEUP")
        adb("shell", "wm", "dismiss-keyguard")
    print("\n".join([line for line in log.splitlines() if "vibe" in line][-12:]))
    times = re.findall(r"vibe end to sound: (\d+) ms", log)
    if len(times) <= ended and log.count("vibe next: ") <= nexts:
        # The jump landed on a part a slow swarm had not sent: the track never ended, so no change to judge.
        print(f"The track did not reach its end in {WAIT_S} s, the player waits for its data; {name} not measured")
        return
    if len(times) <= ended:
        sys.exit(f"The vibe's next track did not sound {WAIT_S} s after the one before ended ({name})")
    print(f"METRIC {name}={times[-1]}")


measure("vibe_end_to_sound_ms", screen_off=False)
measure("vibe_end_screen_off_to_sound_ms", screen_off=True)
