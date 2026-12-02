"""Writes a three-track album (WAV, 1:00, 1:30 and 2:00: silence, and rain for the player's waveform to show) and its .torrent; prints the info hash.

Usage: make-test-torrent.py <out dir> [<album> <track>=<seconds>...]. Creates <out>/data/<album>/<tracks> and
<out>/<hash>.torrent.
"""
import hashlib
import math
import os
import random
import struct
import sys

ALBUM = "Тестовый альбом"
# Pieces span track boundaries, as in real albums.
TRACKS = {"01 Тишина.wav": 60, "02 Ветер.wav": 90, "03 Дождь.wav": 120}
PIECE = 16384


def bencode(value):
    if isinstance(value, int):
        return b"i%de" % value
    if isinstance(value, str):
        value = value.encode()
    if isinstance(value, bytes):
        return b"%d:%s" % (len(value), value)
    if isinstance(value, list):
        return b"l" + b"".join(bencode(v) for v in value) + b"e"
    keys = sorted(value, key=lambda k: k.encode())
    return b"d" + b"".join(bencode(k) + bencode(value[k]) for k in keys) + b"e"


def wav(seconds=60, rate=8000):
    if seconds < 120:
        frames = b"\0\0" * rate * seconds
    else:
        # Rain in waves: noise whose loudness rises and falls, so the full player's waveform has a shape.
        rng = random.Random(seconds)
        n = rate * seconds
        frames = b"".join(
            struct.pack("<h", int(rng.uniform(-1, 1) * 20000 * abs(math.sin(i * math.pi * 5 / n)))) for i in range(n)
        )
    header = b"RIFF" + struct.pack("<I", 36 + len(frames)) + b"WAVEfmt "
    header += struct.pack("<IHHIIHH", 16, 1, 1, rate, rate * 2, 2, 16) + b"data" + struct.pack("<I", len(frames))
    return header + frames


out = sys.argv[1]
if len(sys.argv) > 2:
    ALBUM = sys.argv[2]
    TRACKS = {track: int(seconds) for track, seconds in (arg.rsplit("=", 1) for arg in sys.argv[3:])}
os.makedirs(os.path.join(out, "data", ALBUM), exist_ok=True)
bodies = {track: wav(seconds) for track, seconds in TRACKS.items()}
for track, body in bodies.items():
    with open(os.path.join(out, "data", ALBUM, track), "wb") as f:
        f.write(body)
data = b"".join(bodies.values())
pieces = b"".join(hashlib.sha1(data[i:i + PIECE]).digest() for i in range(0, len(data), PIECE))
files = [{"length": len(body), "path": [track]} for track, body in bodies.items()]
info = {"name": ALBUM, "piece length": PIECE, "pieces": pieces, "files": files}
info_hash = hashlib.sha1(bencode(info)).hexdigest()
with open(os.path.join(out, info_hash + ".torrent"), "wb") as f:
    f.write(bencode({"info": info}))
print(info_hash)
