"""Fails unless each on-screen text given is on one line: a label wrapped a letter or two per line is narrower than
tall, a one-line one is several times wider. Usage: one-line.py <text>..."""
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

subprocess.run(["adb", "shell", "uiautomator", "dump", "/sdcard/ui.xml"], check=True, capture_output=True)
xml = subprocess.run(["adb", "shell", "cat", "/sdcard/ui.xml"], check=True, capture_output=True).stdout
nodes = {node.get("text"): node.get("bounds") for node in ET.fromstring(xml).iter("node")}
failed = False
for text in sys.argv[1:]:
    if text not in nodes:
        print(f"No text «{text}» on screen")
        failed = True
        continue
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", nodes[text]))
    print(f"«{text}»: {x2 - x1}x{y2 - y1} px")
    if x2 - x1 < 2 * (y2 - y1):
        print(f"«{text}» wraps")
        failed = True
sys.exit(1 if failed else 0)
