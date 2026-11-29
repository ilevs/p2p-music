"""Prints a digest of the cover on the player bar, so a check can tell whether the cover changed. Usage: cover.py"""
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
bar = next((n for n in ET.fromstring(xml).iter("node") if n.get("content-desc") == "Открыть плеер"), None)
if bar is None:
    print("No player bar")
    sys.exit(1)
x1, y1, x2, y2 = map(int, re.findall(r"\d+", bar.get("bounds")))
raw = subprocess.run(["adb", "exec-out", "screencap"], check=True, capture_output=True).stdout
# The bar is 48 dp high: 8 dp of padding, then the 40 dp cover from 8 to 48 dp; this 24 dp square is cover only.
side = y2 - y1
print(hashlib.sha1(square(raw, x1 + side // 2, y1 + side // 4, side // 2)).hexdigest())
