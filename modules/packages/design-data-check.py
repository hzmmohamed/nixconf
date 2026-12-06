"""design-data-check: the chart palette's contract (spec §5.3).

    design-data-check.py PALETTE.json DATA.json    exit 1 listing failures

PALETTE.json holds the surfaces (`surface`, `surfaceContainerLow`); DATA.json
is {"data": [7 hex], "none": hex, "unknown": hex, "inks": [hex, ...]?}, with
`inks` optional. Either file may instead be {"light": {...}, "dark": {...}}
(then both must be), and each mode is checked against its own surfaces.
Written by modules/checks.nix (design-contrast) from modules/theme.nix
`dataPalette`. Rules:

  - each of the 7 marks and `none`: >= 3.0:1 (WCAG) on surface and
    surfaceContainerLow;
  - each adjacent pair (1/2 ... 6/7) and the wrap-around pair (7/1): OKLab
    distance >= 0.08 in full colour and under simulated deuteranopia and
    protanopia (Machado, Oliveira & Fernandes 2009, severity 1.0);
  - `none` and `unknown` are neutrals (OKLCH chroma <= 0.04), and `unknown`
    is >= 0.08 from `none`;
  - with `inks`: slot 1's OKLCH hue is >= 30 degrees from every ink's.

Stdlib only; colours come from the inputs, none are built in.
"""

import json
import math
import sys

MARKS = 7
MIN_CONTRAST = 3.0
MIN_DELTA_E = 0.08
MAX_NEUTRAL_CHROMA = 0.04
MIN_INK_HUE = 30.0
SURFACES = ("surface", "surfaceContainerLow")

# Machado et al. 2009, severity 1.0, applied to linear sRGB.
PROTANOPIA = (
    (0.152286, 1.052583, -0.204868),
    (0.114503, 0.786281, 0.099216),
    (-0.003882, -0.048116, 1.051998),
)
DEUTERANOPIA = (
    (0.367322, 0.860646, -0.227968),
    (0.280085, 0.672501, 0.047413),
    (-0.011820, 0.042940, 0.968881),
)
VISIONS = (("full colour", None), ("deuteranopia", DEUTERANOPIA), ("protanopia", PROTANOPIA))


# --- colour maths (sRGB, opaque; as modules/nixos/extra/theme-palette.py) ---
def to_rgb(h):
    h = h.lstrip("#")
    return [int(h[i:i + 2], 16) for i in (0, 2, 4)]


def to_hex(rgb):
    return "#" + "".join("%02x" % max(0, min(255, int(round(c)))) for c in rgb)


def _lin(c):
    c /= 255.0
    return c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4


def _delin(c):
    c = c * 12.92 if c <= 0.0031308 else 1.055 * c ** (1 / 2.4) - 0.055
    return c * 255.0


def luminance(h):
    r, g, b = (_lin(c) for c in to_rgb(h))
    return 0.2126 * r + 0.7152 * g + 0.0722 * b


def contrast(a, b):
    la, lb = sorted((luminance(a), luminance(b)), reverse=True)
    return (la + 0.05) / (lb + 0.05)


def _cbrt(x):
    return math.copysign(abs(x) ** (1 / 3), x)


def to_oklab(h):
    r, g, b = (_lin(c) for c in to_rgb(h))
    l_ = _cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
    m_ = _cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
    s_ = _cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
    return (0.2104542553 * l_ + 0.7936177850 * m_ - 0.0040720468 * s_,
            1.9779984951 * l_ - 2.4285922050 * m_ + 0.4505937099 * s_,
            0.0259040371 * l_ + 0.7827717662 * m_ - 0.8086757660 * s_)


def to_oklch(h):
    L, A, B = to_oklab(h)
    return L, math.hypot(A, B), math.degrees(math.atan2(B, A)) % 360


def delta_e(a, b):
    return math.dist(to_oklab(a), to_oklab(b))


def simulate(h, matrix):
    """h as seen with the colour-vision deficiency `matrix` (None: as-is)."""
    if matrix is None:
        return h.lower()
    lin = [_lin(c) for c in to_rgb(h)]
    out = [sum(m * c for m, c in zip(row, lin)) for row in matrix]
    return to_hex([_delin(max(0.0, min(1.0, c))) for c in out])


def hue_distance(a, b):
    d = abs(a - b) % 360
    return min(d, 360 - d)


# --- the contract ------------------------------------------------------------
def check(palette, data):
    """Return the contract's failures for one mode, as readable lines."""
    bad = []
    marks = [m.lower() for m in data.get("data", [])]
    if len(marks) != MARKS:
        bad.append("expected %d marks, got %d" % (MARKS, len(marks)))
    none, unknown = data["none"].lower(), data["unknown"].lower()

    for name, colour in [("slot %d" % (i + 1), m) for i, m in enumerate(marks)] + [("none", none)]:
        for s in SURFACES:
            c = contrast(colour, palette[s])
            if c < MIN_CONTRAST - 1e-9:
                bad.append("%s %s: %.2f:1 on %s (%s), needs %.1f"
                           % (name, colour, c, s, palette[s], MIN_CONTRAST))

    pairs = [(i, i + 1) for i in range(len(marks) - 1)]
    if len(marks) > 2:
        pairs.append((len(marks) - 1, 0))
    for i, j in pairs:
        a, b = marks[i], marks[j]
        for vision, matrix in VISIONS:
            d = delta_e(simulate(a, matrix), simulate(b, matrix))
            if d < MIN_DELTA_E - 1e-9:
                bad.append("slots %d/%d %s %s: OKLab dE %.3f in %s, needs %.2f"
                           % (i + 1, j + 1, a, b, d, vision, MIN_DELTA_E))

    for name, colour in (("none", none), ("unknown", unknown)):
        chroma = to_oklch(colour)[1]
        if chroma > MAX_NEUTRAL_CHROMA + 1e-9:
            bad.append("%s %s: chroma %.3f, must be a neutral (<= %.2f)"
                       % (name, colour, chroma, MAX_NEUTRAL_CHROMA))
    d = delta_e(none, unknown)
    if d < MIN_DELTA_E - 1e-9:
        bad.append("unknown %s: OKLab dE %.3f from none %s, needs %.2f"
                   % (unknown, d, none, MIN_DELTA_E))

    if marks:
        h1 = to_oklch(marks[0])[2]
        for ink in data.get("inks", []):
            hi = to_oklch(ink)[2]
            d = hue_distance(h1, hi)
            if d < MIN_INK_HUE - 1e-9:
                bad.append("slot 1 %s: hue %.0f is %.0f deg from ink %s (%.0f), needs %.0f"
                           % (marks[0], h1, d, ink.lower(), hi, MIN_INK_HUE))
    return bad


def _modes(palette, data):
    split = all(k in palette for k in ("light", "dark"))
    if split != all(k in data for k in ("light", "dark")):
        raise SystemExit("design-data-check: both files must be split by mode, or neither")
    if split:
        return [(m, palette[m], data[m]) for m in ("light", "dark")]
    return [("", palette, data)]


def main(argv):
    if len(argv) != 3:
        print(__doc__.splitlines()[2].strip(), file=sys.stderr)
        return 2
    with open(argv[1]) as f:
        palette = json.load(f)
    with open(argv[2]) as f:
        data = json.load(f)
    failed = False
    for mode, p, d in _modes(palette, data):
        prefix = "%s: " % mode if mode else ""
        for line in check(p, d):
            print(prefix + line)
            failed = True
    if not failed:
        print("ok: %s" % argv[2])
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
