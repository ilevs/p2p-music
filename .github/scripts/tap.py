"""Taps the on-screen element whose text contains the argument (or equals it after a leading "="), the first or the n-th (from 0). Usage: tap.py <text> [n]."""
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET



def dump():
    # uiautomator itself can crash on a node that vanishes mid-dump (an NPE in its dumper on API 27): dump again.
    for attempt in range(3):
        if subprocess.run(["adb", "shell", "uiautomator", "dump", "/sdcard/ui.xml"], capture_output=True).returncode == 0:
            return
        time.sleep(1)
    subprocess.run(["adb", "shell", "uiautomator", "dump", "/sdcard/ui.xml"], check=True, capture_output=True)


def tap(text, n=0):
    dump()
    xml = subprocess.run(["adb", "shell", "cat", "/sdcard/ui.xml"], check=True, capture_output=True).stdout
    for node in ET.fromstring(xml).iter("node"):
        label = node.get("text", "") + node.get("content-desc", "")
        if label == text[1:] if text.startswith("=") else text in label:
            if n > 0:
                n -= 1
                continue
            x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
            subprocess.run(["adb", "shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2)], check=True)
            return True
    return False


# Slow CI emulators sometimes show "System UI / Launcher isn't responding" over the app; wait it out.
for _ in range(3):
    if tap(sys.argv[1], int(sys.argv[2]) if len(sys.argv) > 2 else 0):
        sys.exit(0)
    if not tap("Wait"):
        break
print("No element with text: " + sys.argv[1])
sys.exit(1)
