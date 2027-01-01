"""Prints each screenshot as a small base64 JPEG, in numbered pieces short enough for a log line."""
import base64
import io
import pathlib
import sys

from PIL import Image

for path in sorted(pathlib.Path(sys.argv[1]).glob("*.png")):
    image = Image.open(path).convert("RGB")
    image.thumbnail((400, 900))
    out = io.BytesIO()
    image.save(out, "JPEG", quality=55)
    text = base64.b64encode(out.getvalue()).decode()
    pieces = [text[i:i + 4000] for i in range(0, len(text), 4000)]
    for number, piece in enumerate(pieces, 1):
        print(f"SHOT {path.stem} {number}/{len(pieces)} {piece}")
