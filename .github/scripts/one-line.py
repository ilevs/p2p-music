"""Fails unless the on-screen texts given are each on one line: a wrapped label is taller than the shortest of them.
Heights, not widths: a label scrolled partly off the screen reports only its visible width. Usage: one-line.py <text>..."""
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

subprocess.run(["adb", "shell", "uiautomator", "dump", "/sdcard/ui.xml"], check=True, capture_output=True)
xml = subprocess.run(["adb", "shell", "cat", "/sdcard/ui.xml"], check=True, capture_output=True).stdout
nodes = {node.get("text"): node.get("bounds") for node in ET.fromstring(xml).iter("node")}
missing = [text for text in sys.argv[1:] if text not in nodes]
if missing:
    sys.exit(f"No text on screen: {missing}")
heights = {}
for text in sys.argv[1:]:
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", nodes[text]))
    heights[text] = y2 - y1
    print(f"«{text}»: {x2 - x1}x{y2 - y1} px")
wrapped = [text for text, height in heights.items() if height > 1.5 * min(heights.values())]
sys.exit(f"Wrapped: {wrapped}" if wrapped else 0)
