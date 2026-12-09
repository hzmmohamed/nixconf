#!/usr/bin/env python3
"""Contrast of the pairs the kb-learn-look frames use, from design/tokens/kb/tokens.json (light and dark).
color-mix(in srgb, A p%, B) is mixed on the gamma-encoded channels, as browsers do. Prints an HTML table."""
import json
import pathlib
import re
import sys

tok = json.loads(pathlib.Path(sys.argv[1]).read_text())
kebab = lambda k: re.sub(r"([A-Z])", lambda m: "-" + m.group(1).lower(), k)


def pal(mode):
    d = {kebab(k): v for k, v in tok[mode].items()}
    d |= {f"data-{n}": v for n, v in enumerate(tok["data"][mode], 1)}
    return d


rgb = lambda h: [int(h[i:i + 2], 16) / 255 for i in (1, 3, 5)]
mix = lambda a, p, b: [x * p + y * (1 - p) for x, y in zip(a, b)]
lum = lambda c: sum(w * (x / 12.92 if x <= 0.04045 else ((x + 0.055) / 1.055) ** 2.4) for w, x in zip((0.2126, 0.7152, 0.0722), c))


def ratio(a, b):
    la, lb = sorted((lum(a), lum(b)), reverse=True)
    return (la + 0.05) / (lb + 0.05)


PAIRS = [  # label, text, background (token or (token, pct, token)), need
    ("Reply text on the talk column", "fg", "surface-container-low", 4.5),
    ("Your bubble text", "fg", "surface-container", 4.5),
    ("Meta and counts on the ground", "fg-muted", "surface", 4.5),
    ("Meta on the talk column", "fg-muted", "surface-container-low", 4.5),
    ("Chosen question on its wash", "fg", ("accent", .11, "surface-container-low"), 4.5),
    ("Count on the chosen wash", "fg-muted", ("accent", .11, "surface-container-low"), 4.5),
    ("Chip label on its wash", "accent-text", ("accent", .10, "surface-container-low"), 4.5),
    ("Chip edge when hovered or focused", "accent", ("accent", .10, "surface-container-low"), 3.0),
    ("Tab label off (1B)", "fg-muted", "surface-container-high", 4.5),
    ("Relation card (inverse)", "on-inverse-surface", "inverse-surface", 4.5),
    ("3C chip text on a hue wash (Figure)", "fg", ("data-7", .13, "surface-container-low"), 4.5),
    ("3C chip text on a hue wash (Sequence)", "fg", ("data-1", .13, "surface-container-low"), 4.5),
    ("3C question dot vs ground (Sequence)", "data-1", "surface", 3.0),
    ("Focus ring vs the column", "focus", "surface-container-low", 3.0),
    ("Hollow dot (fg-muted) vs ground", "fg-muted", "surface", 3.0),
]
rows = []
for label, fg, bg, need in PAIRS:
    cells = []
    for mode in ("light", "dark"):
        P = pal(mode)
        b = mix(rgb(P[bg[0]]), bg[1], rgb(P[bg[2]])) if isinstance(bg, tuple) else rgb(P[bg])
        r = ratio(rgb(P[fg]), b)
        cells.append((r, r >= need))
    rows.append((label, need, cells))
print("<table><tr><th>Pair</th><th>Needs</th><th>Light</th><th>Dark</th></tr>" + "".join(
    f"<tr><td>{l}</td><td>{n}:1</td>" + "".join(f"<td>{r:.1f}{'' if ok else ' ✗'}</td>" for r, ok in c) + "</tr>" for l, n, c in rows) + "</table>")
fails = [l for l, _, c in rows if not all(ok for _, ok in c)]
print(f"<p>{len(rows) - len(fails)} of {len(rows)} pairs pass in both modes." + (f" Fails: {', '.join(fails)}." if fails else "") + "</p>")
