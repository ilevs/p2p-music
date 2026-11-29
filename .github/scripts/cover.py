"""Prints a digest of the cover on the player bar, or of the cover of each list row titled <title>, one per line, so a
check can tell covers apart. Usage: cover.py [title...]"""
import hashlib
import re
import struct
import subprocess
import sys
import xml.etree.ElementTree as ET


def square(raw, x1, y1, side):
    """The RGBA bytes of the [side] square at (x1, y1) of a raw screencap: width, height, format, then pixels."""
    width, height = struct.unpack_from("<II", raw)
    # API 30+ adds a colour space to the 12-byte header.
    start = len(raw) - width * height * 4
    return b"".join(raw[start + ((y1 + y) * width + x1) * 4:][: side * 4] for y in range(side))


# Self-check: a 4x2 screen whose pixel n holds bytes n, n, n, n; its 2x2 square at x 1 holds pixels 1, 2, 5, 6.
_raw = struct.pack("<IIII", 4, 2, 1, 0) + bytes(b for n in range(8) for b in [n] * 4)
assert square(_raw, 1, 0, 2) == bytes(b for n in [1, 2, 5, 6] for b in [n] * 4)

subprocess.run(["adb", "shell", "uiautomator", "dump", "/sdcard/ui.xml"], check=True, capture_output=True)
xml = subprocess.run(["adb", "shell", "cat", "/sdcard/ui.xml"], check=True, capture_output=True).stdout
nodes = list(ET.fromstring(xml).iter("node"))
raw = subprocess.run(["adb", "exec-out", "screencap"], check=True, capture_output=True).stdout


def bounds(node):
    return list(map(int, re.findall(r"\d+", node.get("bounds"))))


if len(sys.argv) > 1:
    density = int(re.findall(r"\d+", subprocess.run(["adb", "shell", "wm", "density"], check=True, capture_output=True, text=True).stdout)[-1]) / 160
    for title in sys.argv[1:]:
        row = next((n for n in nodes if n.get("text") == title), None)
        if row is None:
            print("No row " + title)
            sys.exit(1)
        x1, y1, x2, y2 = bounds(row)
        # A row is a 56 dp cover, 12 dp, then the title over its details, both centred: a 16 dp square around the
        # title's middle height, 40 dp left of the title, is inside the cover.
        side = int(16 * density)
        print(hashlib.sha1(square(raw, x1 - int(40 * density) - side // 2, (y1 + y2) // 2 - side // 2, side)).hexdigest())
    sys.exit(0)
bar = next((n for n in nodes if n.get("content-desc") == "Открыть плеер"), None)
if bar is None:
    print("No player bar")
    sys.exit(1)
x1, y1, x2, y2 = bounds(bar)
# The bar is 48 dp high: 8 dp of padding, then the 40 dp cover from 8 to 48 dp; this 24 dp square is cover only.
side = y2 - y1
print(hashlib.sha1(square(raw, x1 + side // 2, y1 + side // 4, side // 2)).hexdigest())
