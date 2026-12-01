#!/usr/bin/env python3
"""Thumbnails of each variant's key frame, for the chat decision card.

    python3 thumbs.py design/<feature>/<feature>.html [width=520]

Writes design/<feature>/thumbs/<id>.png (the frame marked data-key, cropped to
its data-crop when it has one) and prints an <img> tag per variant with an
absolute path. Needs a Chromium on PATH (chromium, chromium-browser,
google-chrome); without one it exits 3 and the card goes out without images.
"""
import pathlib
import re
import shutil
import subprocess
import sys


def main() -> int:
    if len(sys.argv) < 2:
        print(__doc__)
        return 2
    page = pathlib.Path(sys.argv[1]).resolve()
    width = int(sys.argv[2]) if len(sys.argv) > 2 else 520
    browser = next((b for b in ("chromium", "chromium-browser", "google-chrome", "google-chrome-stable") if shutil.which(b)), None)
    if not browser:
        print("no Chromium on PATH: send the card without thumbnails")
        return 3
    src = page.read_text(encoding="utf8")
    out = page.parent / "thumbs"
    out.mkdir(exist_ok=True)
    total = 0
    for sec in re.findall(r'<section class="rv-view"[^>]*data-decision="[^"]+"[\s\S]*?</section>', src):
        vid = re.search(r'id="([^"]+)"', sec).group(1)
        key = re.search(r'<div class="rv-frame"[^>]*data-key[^>]*>', sec)
        if not key:
            continue
        w, h = (int(re.search(rf'data-{a}="(\d+)"', key.group(0)).group(1)) for a in ("w", "h"))
        crop = re.search(r'data-crop="([\d.,\s]+)"', key.group(0))
        if crop:
            _, _, w, h = (float(v) for v in crop.group(1).split(","))
        height = round(width * h / w)
        png = out / f"{vid}.png"
        subprocess.run(
            [browser, "--headless", "--no-sandbox", "--hide-scrollbars", f"--window-size={width},{height}",
             "--virtual-time-budget=2000", f"--screenshot={png}", f"{page.as_uri()}#frame/{vid}"],
            check=True, capture_output=True, timeout=60)
        total += png.stat().st_size
        print(f'<img src="{png}" alt="{vid}" width="{width}" height="{height}">')
    print(f"{total // 1024} KB in {out}" + (" — over 350 KB: lower the width or crop" if total > 350_000 else ""), file=sys.stderr)
    return 0


if __name__ == "__main__":
    sys.exit(main())
