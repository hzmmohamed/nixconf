#!/usr/bin/env python3
"""Build design/design-system/{kit.css,design-system.html} (round 1, 2026-12-06).

    python3 design/design-system/build.py

Stdlib only. The proposed palettes are defined here in OKLCH, stepped until
they meet the desktop's contrast contract (docs/plans/2026-11-17-design-system.md
§2.2), and written into kit.css as hex. The page pastes kit.css verbatim.
"""
import math
import pathlib
import re

HERE = pathlib.Path(__file__).resolve().parent
SKILL = pathlib.Path.home() / ".claude/skills/ui-mockups/template.html"


# ---------- colour maths ----------
def _lin(c):
    return c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4


def _gam(c):
    return 12.92 * c if c <= 0.0031308 else 1.055 * c ** (1 / 2.4) - 0.055


def oklch_to_rgb(L, C, h):
    a, b = C * math.cos(math.radians(h)), C * math.sin(math.radians(h))
    l_ = (L + 0.3963377774 * a + 0.2158037573 * b) ** 3
    m_ = (L - 0.1055613458 * a - 0.0638541728 * b) ** 3
    s_ = (L - 0.0894841775 * a - 1.2914855480 * b) ** 3
    return (4.0767416621 * l_ - 3.3077115913 * m_ + 0.2309699292 * s_,
            -1.2684380046 * l_ + 2.6097574011 * m_ - 0.3413193965 * s_,
            -0.0041960863 * l_ - 0.7034186147 * m_ + 1.7076147010 * s_)


def hexof(L, C, h):
    while True:
        rgb = oklch_to_rgb(L, C, h)
        if all(-0.0005 <= v <= 1.0005 for v in rgb) or C <= 0:
            break
        C = max(0, C - 0.004)
    return "#" + "".join(f"{round(255 * _gam(min(1, max(0, v)))):02x}" for v in rgb)


def to_oklch(hx):
    r, g, b = (_lin(int(hx[i:i + 2], 16) / 255) for i in (1, 3, 5))
    l_ = (0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b) ** (1 / 3)
    m_ = (0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b) ** (1 / 3)
    s_ = (0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b) ** (1 / 3)
    L = 0.2104542553 * l_ + 0.7936177850 * m_ - 0.0040720468 * s_
    a = 1.9779984951 * l_ - 2.4285922050 * m_ + 0.4505937099 * s_
    b2 = 0.0259040371 * l_ + 0.7827717662 * m_ - 0.8086757660 * s_
    return L, math.hypot(a, b2), math.degrees(math.atan2(b2, a)) % 360


def lum(hx):
    r, g, b = (_lin(int(hx[i:i + 2], 16) / 255) for i in (1, 3, 5))
    return 0.2126 * r + 0.7152 * g + 0.0722 * b


def contrast(a, b):
    la, lb = sorted((lum(a), lum(b)), reverse=True)
    return (la + 0.05) / (lb + 0.05)


def step(L, C, h, bgs, minimum, dark):
    """Move lightness until the colour passes `minimum` on every background."""
    for _ in range(200):
        hx = hexof(L, C, h)
        if all(contrast(hx, bg) >= minimum for bg in bgs):
            return hx
        L += 0.004 if dark else -0.004
    return hexof(L, C, h)


def mix(fg, bg, pct):
    return "#" + "".join(f"{round(int(fg[i:i+2], 16) * pct + int(bg[i:i+2], 16) * (1 - pct)):02x}" for i in (1, 3, 5))


# ---------- palettes ----------
# Mirrored from modules/theme.nix (palettes.catppuccin, stepped roles) and attn design/DESIGN.md §2.
NOW = {
    "light": dict(ground="#eff1f5", card="#e6e9ef", panel="#e6e9ef", control="#ccd0da", track="#bcc0cc",
                  fg="#4c4f69", fgMuted="#56586d", fgFaint="#7c7f93", outline="#7c7f93", outlineVariant="#bcc0cc",
                  accent="#5768da", accentText="#4c5bcd", onAccent="#eff1f5",
                  error="#ce0436", warning="#af4816", success="#297816", info="#135cea"),
    "dark": dict(ground="#1e1e2e", card="#181825", panel="#181825", control="#313244", track="#45475a",
                 fg="#cdd6f4", fgMuted="#a6adc8", fgFaint="#9399b2", outline="#7f849c", outlineVariant="#45475a",
                 accent="#b4befe", accentText="#b4befe", onAccent="#11111b",
                 error="#f38ba8", warning="#fab387", success="#a6e3a1", info="#89b4fa"),
}
DATA = {"light": ["#1e66f5", "#c2510b", "#2f7d1f", "#b03c90", "#94620f"],
        "dark": ["#89b4fa", "#fab387", "#a6e3a1", "#f5c2e7", "#f9e2af"]}
DATA_NONE = {"light": "#858899", "dark": "#6c7086"}
STATUS = {"error": ("#ce0436", "#f38ba8"), "warning": ("#af4816", "#fab387"),
          "success": ("#297816", "#a6e3a1"), "info": ("#135cea", "#89b4fa")}

# NEW ink per app: (hue, light chroma, dark chroma). Hues keep >= 40 degrees from error (20) and warning (50).
INKS = {"grove": (143, 0.15, 0.14), "pollen": (98, 0.11, 0.13), "prune": (338, 0.14, 0.10),
        "attn": (276, 0.17, 0.10), "kb": (215, 0.09, 0.08)}
INK_NAMES = {"grove": "Leaf", "pollen": "Pollen gold", "prune": "Plum", "attn": "Iris", "kb": "Juniper"}


def neutral(h, c, sheets=False):
    """A NEW paper family: hue h, chroma c. sheets: the content layer is the brightest."""
    out = {}
    for mode in ("light", "dark"):
        d = mode == "dark"
        if not sheets:
            Ls = dict(ground=.215, card=.185, panel=.185, control=.275, track=.335) if d else \
                dict(ground=.972, card=.948, panel=.948, control=.915, track=.882)
        else:
            Ls = dict(ground=.172, card=.232, panel=.232, control=.285, track=.34) if d else \
                dict(ground=.938, card=.988, panel=.988, control=.948, track=.905)
        p = {}
        for k, L in Ls.items():
            cc = c * (0.9 if d else 1) * (0.6 if (sheets and k in ("card", "panel") and not d) else 1 + (0.972 - L) * 4 if not d else 1)
            p[k] = hexof(L, cc, h)
        bgs = [p["ground"], p["card"], p["control"]]
        p["fg"] = step(.93 if d else .27, .012 if d else min(.03, c * 2), h, [p["ground"]], 7, d)
        p["fgMuted"] = step(.77 if d else .46, .014 if d else .02, h, bgs, 4.5, d)
        p["fgFaint"] = step(.63 if d else .58, .014, h, bgs[:2], 3, d)
        p["outline"] = p["fgFaint"]
        p["outlineVariant"] = hexof(.34 if d else .855, c * 1.3, h)
        ih, cl, cd = INKS["attn"]
        p["accent"] = step(.80 if d else .52, cd if d else cl, ih, bgs, 4.5, d)
        p["accentText"] = p["accent"]
        p["onAccent"] = hexof(.16, .01, h) if d else hexof(.985, .006, h)
        for name, (lv, dv) in STATUS.items():
            L, C, H = to_oklch(dv if d else lv)
            p[name] = step(L, C, H, bgs[:2], 4.5, d)
        out[mode] = p
    return out


PAPERS = {
    "now": NOW,
    "linen": neutral(88, .012),
    "sage": neutral(150, .014),
    "clay": neutral(76, .03),
    "sheets": neutral(88, .016, sheets=True),
}


def ink(app, paper, mode):
    h, cl, cd = INKS[app]
    d = mode == "dark"
    p = PAPERS[paper][mode]
    return step(.82 if d else .52, cd if d else cl, h, [p["ground"], p["card"], p["control"]], 4.5, d)


def derived(p):
    q = dict(p)
    q["hairline"] = mix(p["fg"], p["card"], .2)
    q["hairlineSoft"] = mix(p["fg"], p["card"], .09)
    q["tint10"] = mix(p["fg"], p["card"], .10)
    q["inverse"] = p["fg"]
    q["onInverse"] = max((p["card"], p["ground"]), key=lambda c: contrast(p["fg"], c))
    return q


def kebab(s):
    return re.sub(r"[A-Z]", lambda m: "-" + m.group(0).lower(), s)


def token_css():
    out = []
    for name, modes in PAPERS.items():
        L, D = derived(modes["light"]), derived(modes["dark"])
        new = "" if name == "now" else "NEW "
        out.append(f"/* {new}paper: {name} */\n.app.t-{name} {{")
        out += [f"  --{kebab(k)}: light-dark({L[k]}, {D[k]});" for k in L]
        out.append("}")
    for i in range(5):
        out.append(f".app {{ --data-{i+1}: light-dark({DATA['light'][i]}, {DATA['dark'][i]}); }}")
    out.append(f".app {{ --data-none: light-dark({DATA_NONE['light']}, {DATA_NONE['dark']}); }}")
    # Now: Grove and Prune carry the phone core's green ink (apps/phone/core palette.xml), the rest lavender.
    out.append(".app.t-now.ink-grove, .app.t-now .ink-grove, .app.t-now.ink-prune, .app.t-now .ink-prune "
               "{ --accent: light-dark(#297816, #a6e3a1); --accent-text: light-dark(#297816, #a6e3a1); }")
    for paper in ("linen", "sage", "clay", "sheets"):
        for app in INKS:
            a = f"light-dark({ink(app, paper, 'light')}, {ink(app, paper, 'dark')})"
            out.append(f"/* NEW ink: {INK_NAMES[app]} */ .app.t-{paper}.ink-{app}, .app.t-{paper} .ink-{app} "
                       f"{{ --accent: {a}; --accent-text: {a}; }}")
    return "\n".join(out)


def report():
    rows = []
    for name, modes in PAPERS.items():
        for mode, p in modes.items():
            rows.append(f"{name:7} {mode:5} fg/ground {contrast(p['fg'], p['ground']):4.1f}  fg/card {contrast(p['fg'], p['card']):4.1f}  "
                        f"muted/control {contrast(p['fgMuted'], p['control']):4.1f}  accent/card {contrast(p['accent'], p['card']):4.1f}  "
                        f"warning/card {contrast(p['warning'], p['card']):4.1f}  card-vs-ground {contrast(p['card'], p['ground']):4.2f}")
    return "\n".join(rows)


COMPONENTS = r"""
/* Shared by every frame. Sizes mirror attn design/DESIGN.md §2 (web: 13 px body, radii 6/8, 4 px scale)
   and docs/plans/2026-11-29-grove-design-system.md §3-4 (phone: 16 sp body, radii 8/12, 48 dp targets). */
.app { color-scheme: light; background: var(--ground); color: var(--fg);
  --font-ui: "IBM Plex Sans", "IBM Plex Sans Arabic", system-ui, sans-serif;
  --font-mono: "IBM Plex Mono", "BlexMono Nerd Font", ui-monospace, monospace;
  --font-title: var(--font-ui); --font-reading: var(--font-ui);
  font: 13px/1.45 var(--font-ui); font-variant-numeric: tabular-nums; }
.app.dark { color-scheme: dark; }
.app.serif { --font-title: "IBM Plex Serif", "IBM Plex Sans Arabic", serif; --font-reading: "IBM Plex Serif", "IBM Plex Sans Arabic", serif; } /* NEW */
.app * { box-sizing: border-box; }
.app svg { display: block; }
.app .muted { color: var(--fg-muted); } .app .faint { color: var(--fg-faint); }
.app .link { color: var(--accent-text); text-decoration: underline; }
.app .mono { font-family: var(--font-mono); }
/* web: source attn packages/viewer (TopBar, Strip, Ledger, Inspector) */
.app .w-top { height: 56px; display: flex; align-items: center; gap: 24px; padding: 0 24px; background: var(--panel); border-bottom: 1px solid var(--hairline); }
.app .w-brand { display: flex; gap: 8px; align-items: center; font-size: 15px; font-weight: 600; }
.app .w-brand i { width: 14px; height: 14px; border-radius: 3px; background: var(--accent); }
.app .w-tabs { display: flex; gap: 4px; align-self: stretch; }
.app .w-tabs span { display: flex; align-items: center; padding: 0 12px; font-size: 14px; color: var(--fg-muted); border-bottom: 2px solid transparent; }
.app .w-tabs span.on { color: var(--fg); font-weight: 500; border-color: var(--accent); }
.app .w-sp { flex: 1; }
.app .btn { display: inline-flex; align-items: center; gap: 6px; height: 32px; padding: 0 12px; border-radius: 6px; font-size: 14px; background: var(--control); color: var(--fg); border: 1px solid var(--hairline); }
.app .btn.primary { background: var(--inverse); color: var(--on-inverse); border-color: var(--inverse); font-weight: 500; }
.app .btn.ink { background: var(--accent); color: var(--on-accent); border-color: var(--accent); font-weight: 500; }
.app .w-body { display: flex; height: 844px; }
.app .w-main { flex: 1; padding: 24px 28px; display: flex; flex-direction: column; gap: 16px; min-width: 0; }
.app .w-h1 { font: 500 24px/1.25 var(--font-title); margin: 0; }
.app .card { background: var(--card); border: 1px solid var(--hairline); border-radius: 8px; padding: 16px; }
.app .w-stats { display: grid; grid-template-columns: repeat(3, 1fr); gap: 16px; }
.app .w-fig { font-size: 40px; line-height: 1.1; font-weight: 400; margin: 6px 0 10px; }
.app .w-fig small { font-size: 15px; color: var(--fg-muted); margin-inline-start: 4px; }
.app .label { font-size: 12px; font-weight: 500; color: var(--fg-muted); letter-spacing: .02em; }
.app .meter { height: 4px; border-radius: 99px; background: var(--track); overflow: hidden; }
.app .meter b { display: block; height: 100%; background: var(--fg); }
.app .w-strip { position: relative; height: 92px; margin: 12px 0 4px; border-bottom: 1px solid var(--hairline); }
.app .w-strip b { position: absolute; bottom: 0; border-radius: 2px 2px 0 0; }
.app .w-strip .gap { background: repeating-linear-gradient(135deg, var(--fg-faint) 0 1px, transparent 1px 6px); top: 0; }
.app .w-axis { display: flex; justify-content: space-between; font-size: 11px; color: var(--fg-muted); }
.app .w-legend { display: flex; gap: 16px; font-size: 12px; color: var(--fg-muted); }
.app .w-legend i { display: inline-block; width: 10px; height: 10px; border-radius: 2px; margin-inline-end: 6px; }
.app table.tbl { width: 100%; border-collapse: collapse; font-size: 13px; }
.app .tbl th { text-align: start; font-size: 12px; font-weight: 500; color: var(--fg-muted); padding: 6px 8px; border-bottom: 1px solid var(--hairline); }
.app .tbl td { padding: 9px 8px; border-bottom: 1px solid var(--hairline-soft); }
.app .tbl tr.sel td { background: var(--tint10); }
.app .tbl tr.sel td:first-child { box-shadow: inset 2px 0 0 var(--accent); }
.app .tbl i { display: inline-block; width: 10px; height: 10px; border-radius: 2px; margin-inline-end: 8px; }
.app .w-side { width: 372px; background: var(--panel); border-inline-start: 1px solid var(--hairline); padding: 24px 20px; display: flex; flex-direction: column; gap: 14px; }
.app .w-h2 { font: 500 18px/1.3 var(--font-title); margin: 0; }
.app .field { height: 36px; display: flex; align-items: center; padding: 0 10px; border-radius: 6px; background: var(--ground); border: 1px solid var(--outline); font-size: 14px; }
.app .field.focus { border: 2px solid var(--accent); padding: 0 9px; }
.app .field .caret { width: 1.5px; height: 18px; background: var(--accent); margin-inline-start: 1px; }
.app .chips { display: flex; gap: 8px; flex-wrap: wrap; }
.app .chip { height: 28px; display: inline-flex; align-items: center; padding: 0 10px; border-radius: 6px; border: 1px solid var(--hairline); font-size: 13px; }
.app .chip.on { background: var(--inverse); color: var(--on-inverse); border-color: var(--inverse); }
.app .row { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
.app .switch { width: 36px; height: 20px; border-radius: 99px; background: var(--accent); position: relative; flex: none; }
.app .switch::after { content: ""; position: absolute; top: 3px; inset-inline-end: 3px; width: 14px; height: 14px; border-radius: 99px; background: var(--on-accent); }
.app .banner { background: var(--card); border: 1px solid var(--hairline); border-inline-start: 3px solid var(--warning); border-radius: 8px; padding: 10px 12px; font-size: 13px; }
.app .banner.info { border-inline-start-color: var(--info); }
.app .ok { color: var(--success); } .app .warn { color: var(--warning); } .app .err { color: var(--error); }
/* phone: source apps/phone/core nixconf.core.ui (TopBar, WeekStrip, EntryRow, Banner, bottom bar) */
.app.phone { font-size: 16px; line-height: 24px; display: flex; flex-direction: column; }
.app .p-status { height: 36px; display: flex; justify-content: space-between; align-items: center; padding: 0 20px; font-size: 13px; font-weight: 500; }
.app .p-top { height: 64px; display: flex; align-items: center; padding: 0 16px; gap: 16px; }
.app .p-top h1 { font: 500 24px/32px var(--font-title); margin: 0; flex: 1; }
.app .p-week { display: grid; grid-template-columns: repeat(7, 1fr); padding: 4px 16px 0; text-align: center; font-size: 12px; color: var(--fg-muted); }
.app .p-week div { display: flex; flex-direction: column; align-items: center; gap: 6px; justify-content: flex-end; height: 56px; }
.app .p-week b { width: 4px; border-radius: 2px; background: var(--accent); }
.app .p-week s { width: 4px; height: 4px; border-radius: 4px; background: var(--fg-faint); }
.app .p-week span { width: 28px; height: 24px; line-height: 24px; border-radius: 6px; }
.app .p-week .today span { background: var(--inverse); color: var(--on-inverse); }
.app .p-cap { font-size: 12px; line-height: 16px; color: var(--fg-muted); padding: 10px 16px 0; }
.app .p-list { flex: 1; padding: 0 16px; overflow: hidden; }
.app .p-day { font-size: 14px; font-weight: 500; color: var(--fg-muted); padding: 20px 0 6px; }
.app .p-entry { background: var(--card); border: 1px solid var(--hairline); border-radius: 12px; padding: 11px 14px; margin-bottom: 8px; }
.app .p-entry .row { font-size: 14px; line-height: 20px; color: var(--fg-muted); }
.app .p-entry .row b { color: var(--fg); font-weight: 500; font-size: 16px; }
.app .p-entry p { margin: 4px 0 0; font: 400 16px/24px var(--font-reading); overflow: hidden; white-space: nowrap; text-overflow: ellipsis; }
.app .p-mark { width: 4px; border-radius: 2px; background: var(--accent); }
.app .p-bar { display: flex; gap: 12px; padding: 12px 16px 28px; background: var(--panel); border-top: 1px solid var(--hairline); }
.app .p-bar .btn { height: 56px; border-radius: 8px; font-size: 16px; justify-content: center; }
.app .p-bar .btn.ink { flex: 2; } .app .p-bar .btn:not(.ink) { flex: 1; background: var(--card); }
/* phone, Record and Entry: source docs/plans/2026-11-29-grove-design-system.md §5, §7 (RecordButton, Waveform, TranscriptLine, PlayerBar) */
.app .p-chip { height: 36px; display: inline-flex; align-items: center; gap: 8px; padding: 0 12px; border-radius: 8px; border: 1px solid var(--hairline); font-size: 14px; font-weight: 500; background: var(--card); }
.app .p-rec { flex: 1; display: flex; flex-direction: column; align-items: center; padding: 0 16px; }
.app .p-timer { font-size: 48px; line-height: 56px; margin-top: 56px; }
.app .p-wave { display: flex; align-items: center; gap: 2px; height: 120px; width: 328px; margin-top: 40px; justify-content: center; }
.app .p-wave b { width: 4px; border-radius: 2px; background: color-mix(in srgb, var(--fg) 38%, var(--ground)); }
.app .p-wave b.ink { background: var(--accent); }
.app .p-stoprow { display: flex; align-items: center; gap: 28px; margin-top: 72px; padding-inline-start: 84px; }
.app .p-stop { width: 96px; height: 96px; border-radius: 99px; background: var(--error); display: grid; place-items: center; }
.app .p-stop i { width: 30px; height: 30px; border-radius: 6px; background: var(--on-accent); }
.app .p-mark56 { width: 56px; height: 56px; border-radius: 99px; background: var(--card); border: 1px solid var(--hairline); display: grid; place-items: center; }
.app .p-sub { font-size: 12px; line-height: 16px; color: var(--fg-muted); }
.app .p-lines { flex: 1; margin: 12px 16px 0; padding: 8px; background: var(--card); border: 1px solid var(--hairline); border-radius: 12px; overflow: hidden; }
.app .p-line { display: flex; gap: 10px; padding: 8px; border-radius: 8px; }
.app .p-line span { width: 34px; flex: none; font-size: 12px; line-height: 24px; color: var(--fg-faint); }
.app .p-line p { margin: 0; font: 400 16px/24px var(--font-reading); }
.app .p-line.on { background: var(--tint10); } .app .p-line.on span { color: var(--accent-text); font-weight: 500; }
.app .p-player { background: var(--panel); border-top: 1px solid var(--hairline); padding: 14px 16px 26px; }
.app .p-scrub { height: 4px; border-radius: 4px; background: var(--track); position: relative; }
.app .p-scrub b { position: absolute; inset: 0 62% 0 0; background: var(--accent); border-radius: 4px; }
.app .p-scrub i { position: absolute; left: 38%; top: -6px; width: 16px; height: 16px; margin-left: -8px; border-radius: 99px; background: var(--accent); }
.app .p-ctl { display: flex; align-items: center; justify-content: space-between; margin-top: 10px; font-size: 14px; font-weight: 500; }
.app .p-play { width: 56px; height: 56px; border-radius: 99px; background: var(--accent); color: var(--on-accent); display: grid; place-items: center; }
/* decision 3 and 4 boards */
.app .board { padding: 28px; display: grid; gap: 16px; }
.app .board.five { grid-template-columns: repeat(5, 1fr); }
.app .board.two { grid-template-columns: 1.5fr 1fr; }
.app .tile { display: flex; flex-direction: column; gap: 14px; }
.app .tile h3 { font: 500 18px/1.3 var(--font-title); margin: 0; display: flex; gap: 8px; align-items: center; }
.app .tile h3 i { width: 14px; height: 14px; border-radius: 3px; background: var(--accent); }
.app .bars { display: flex; gap: 5px; align-items: flex-end; height: 44px; }
.app .bars b { width: 9px; border-radius: 2px 2px 0 0; background: var(--accent); }
.app .read h2 { font: 500 28px/1.25 var(--font-title); margin: 0 0 4px; }
.app .read p { font: 400 17px/28px var(--font-reading); margin: 14px 0 0; max-width: 62ch; }
"""

# ---------- frames ----------
ICON = {
    "search": '<svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><circle cx="11" cy="11" r="6"/><path d="m16 16 4 4"/></svg>',
    "gear": '<svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><circle cx="12" cy="12" r="3"/><path d="M12 3v3M12 18v3M3 12h3M18 12h3M5.6 5.6l2.1 2.1M16.3 16.3l2.1 2.1M18.4 5.6l-2.1 2.1M7.7 16.3l-2.1 2.1"/></svg>',
    "mic": '<svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><rect x="9" y="3" width="6" height="11" rx="3"/><path d="M5 11a7 7 0 0 0 14 0M12 18v3"/></svg>',
    "pen": '<svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><path d="m4 20 4-1L19 8l-3-3L5 16l-1 4z"/></svg>',
}


def web(cls):
    bars = [(0, 6, 96, 1), (6, 3, 60, 1), (9.5, 7, 100, 2), (17, 2.5, 14, 0), (20, 9, 100, 1), (29, 4, 62, 3),
            (35, 6, 100, 3), (45, 5, 62, 1), (50, 3, 14, 0), (53, 8, 100, 4), (61, 5, 100, 2), (66, 4, 62, 2), (72, 6, 100, 1), (78, 4, 100, 5)]
    strip = "".join(
        f'<b style="left:{x}%;width:{w - .4}%;height:{h}%;background:var(--{"data-none" if c == 0 else f"data-{c}"})"></b>'
        for x, w, h, c in bars) + '<b class="gap" style="left:41.2%;width:3.4%"></b>'
    rows = [("Transit model", 1, "2 h 12", 33, 9, ""), ("nixconf", 2, "1 h 31", 23, 14, "sel"), ("Field notes", 3, "58 min", 14, 4, ""),
            ("Hardware key", 4, "34 min", 8, 3, ""), ("Reading", 5, "27 min", 7, 2, ""), ("Unlabelled", 0, "40 min", 10, 6, "")]
    tbl = "".join(
        f'<tr class="{s}"><td><i style="background:var(--{"data-none" if c == 0 else f"data-{c}"})"></i>{n}</td><td>{t}</td>'
        f'<td style="width:34%"><div class="meter"><b style="width:{p * 2.6}%"></b></div></td><td class="muted">{p} %</td><td class="muted">{k}</td></tr>'
        for n, c, t, p, k, s in rows)
    legend = "".join(f'<span><i style="background:var(--data-{c})"></i>{n}</span>' for n, c, *_ in rows[:5])
    return f'''<div class="app {cls} ink-attn">
<div class="w-top"><div class="w-brand"><i></i>attn</div>
  <div class="w-tabs"><span class="on">Day</span><span>Summary</span><span>Sources</span><span>Data</span></div><div class="w-sp"></div>
  <span class="muted">Coverage 94 % so far</span><span class="btn">‹ &nbsp;Thu 3 Dec&nbsp; ›</span><span class="btn primary">Pull now</span></div>
<div class="w-body"><div class="w-main">
  <div><h1 class="w-h1">Thursday 3 December</h1><div class="muted">Waking window 08:10 to now · 6 h 42 min seen</div></div>
  <div class="w-stats">
    <div class="card"><div class="label">Focused</div><div class="w-fig">4<small>h</small> 05<small>min</small></div><div class="meter"><b style="width:61%"></b></div></div>
    <div class="card"><div class="label">Supervising agents</div><div class="w-fig">1<small>h</small> 50<small>min</small></div><div class="meter"><b style="width:27%"></b></div></div>
    <div class="card"><div class="label">Away</div><div class="w-fig">47<small>min</small></div><div class="meter"><b style="width:12%"></b></div></div>
  </div>
  <div class="card"><div class="row"><div class="label">Day strip</div><div class="w-legend">{legend}<span>▨ no data</span></div></div>
    <div class="w-strip">{strip}</div>
    <div class="w-axis"><span>08</span><span>09</span><span>10</span><span>11</span><span>12</span><span>13</span><span>14</span><span>15</span><span>16</span><span>17</span><span>18</span></div></div>
  <div class="card" style="flex:1"><table class="tbl"><thead><tr><th>Project</th><th>Time</th><th>Share of the day</th><th></th><th>Blocks</th></tr></thead><tbody>{tbl}</tbody></table></div>
</div>
<div class="w-side">
  <div><h2 class="w-h2">nixconf · 10:42 to 11:27</h2><div class="muted">45 min · kitty, VSCodium, Firefox</div></div>
  <div><div class="label" style="margin-bottom:6px">Project</div><div class="field">nixconf<span class="w-sp"></span><span class="muted">▾</span></div></div>
  <div><div class="label" style="margin-bottom:6px">Why</div><div class="field focus">Design system review<span class="caret"></span></div></div>
  <div class="chips"><span class="chip on">✓ Work</span><span class="chip">Personal</span><span class="chip">Admin</span></div>
  <div class="row"><span>Apply to similar blocks</span><span class="switch"></span></div>
  <div class="banner"><b class="warn">Sensor paused 09:14 to 09:31.</b> Those 17 minutes are drawn as no data. <span class="link">Show evidence</span></div>
  <div class="row" style="justify-content:flex-start"><span class="btn primary">Save label</span><span class="btn">Skip</span><span class="ok">✓ Saved 11:28</span></div>
  <div class="w-sp"></div>
  <div class="muted" style="font-size:12px">Brain on butternut · last pull 2 min ago · <span class="mono">a58c5e7</span></div>
</div></div></div>'''


def phone(cls):
    week = [("M", 12), ("T", 20), ("W", 0), ("T", 16), ("F", 8), ("S", None), ("S", None)]
    ws = "".join(
        f'<div class="{"today" if i == 3 else ""}">{"<b style=height:%dpx></b>" % h if h else ("<s></s>" if h == 0 else "")}<span>{d}</span></div>'
        for i, (d, h) in enumerate(week))

    def entry(kind, time, meta, text, mood, rtl=False):
        mark = f'<span class="p-mark" style="height:{mood}px"></span>' if mood else ""
        return (f'<div class="p-entry"><div class="row"><span style="display:flex;gap:10px;align-items:center">{ICON[kind].replace("22", "20")}'
                f'<b>{time}</b>{meta}</span>{mark}</div><p{" dir=rtl" if rtl else ""}>{text}</p></div>')
    return f'''<div class="app phone {cls} ink-grove">
<div class="p-status"><span>21:14</span><span>▂▄▆ &nbsp;78 %</span></div>
<div class="p-top"><h1>Grove</h1>{ICON["search"]}{ICON["gear"]}</div>
<div class="p-week">{ws}</div>
<div class="p-cap">This week · 6 entries</div>
<div class="p-list">
  <div class="banner info" style="margin-top:14px;font-size:14px;border-radius:12px">Weekly review is ready. <span class="link">Open</span></div>
  <div class="p-day">Today</div>
  {entry("mic", "21:02", "3:24", "Walked back along the canal after the long call, and I think", 16)}
  {entry("pen", "13:40", "38 words", "النهاردة كان يوم هادي، اشتغلت على الحديقة شوية", 12, True)}
  <div class="p-day">Yesterday</div>
  {entry("mic", "22:15", '<span class="warn">Interrupted</span>', "No transcript yet", 0)}
  {entry("mic", "08:05", "1:12", "Slept badly but the morning light in the kitchen was", 8)}
</div>
<div class="p-bar"><span class="btn ink">{ICON["mic"]}Record</span><span class="btn">{ICON["pen"]}Write</span></div>
</div>'''


def inks(cls, mode):
    apps = [("grove", "Grove", "Voice diary", "Record"), ("pollen", "Pollen", "Dictation keyboard", "Start dictating"),
            ("prune", "Prune", "Notification cleanup", "Clean up 14"), ("attn", "attn", "Attention tracker", "Save label"),
            ("kb", "kb", "Knowledge base", "Capture")]
    hs = [18, 30, 12, 40, 26, 34, 22]
    tiles = "".join(f'''<div class="card tile {'ink-' + mode if mode else 'ink-' + a}"><h3><i></i>{n}</h3><div class="muted" style="margin-top:-10px">{d}</div>
  <div class="bars">{"".join(f'<b style="height:{h}px"></b>' for h in hs)}</div>
  <div class="field focus">Search<span class="caret"></span></div>
  <div class="row"><span>Reminders</span><span class="switch"></span></div>
  <div class="row"><span class="btn ink">{b}</span><span class="link">Details</span></div></div>''' for a, n, d, b in apps)
    return f'<div class="app {cls}"><div class="board five">{tiles}</div></div>'


def type_board(cls):
    return f'''<div class="app {cls} ink-kb"><div class="board two">
<div class="card read" style="padding:28px 32px"><div class="label">NOTE · 3 DEC</div><h2>Why cards should be lighter than the page</h2>
  <div class="muted">Linked from 4 notes · 212 words</div>
  <p>A reading surface works when the thing you read sits on the brightest paper in view. Everything around it can carry colour; the sheet itself should not.</p>
  <p dir="rtl">الورقة اللي بتقرا منها لازم تكون أفتح حاجة قدامك، وكل اللي حواليها ممكن ياخد لون.</p></div>
<div class="card read" style="padding:28px 32px"><div class="label">GROVE · ENTRY</div><h2>Thu 3 December</h2><div class="muted">21:02 · 3:24</div>
  <p>Walked back along the canal after the long call. The light was low and gold, and for once I was not in a hurry.</p></div>
</div></div>'''


def phone_record(cls):
    hs = [18, 30, 44, 26, 60, 38, 72, 50, 28, 64, 90, 46, 34, 70, 52, 24, 40, 58, 84, 66, 36, 48, 76, 100, 62, 30, 54, 88, 44, 68, 96, 56, 38, 74, 50, 82, 60, 42, 92, 70, 34, 58, 80, 46, 66, 104, 72, 52]
    wave = "".join(f'<b class="{"ink" if i >= len(hs) - 14 else ""}" style="height:{h}px"></b>' for i, h in enumerate(hs))
    return f"""<div class="app phone {cls} ink-grove">
<div class="p-status"><span>21:02</span><span>▂▄▆ &nbsp;78 %</span></div>
<div class="p-top"><span style="flex:1"></span><span class="p-chip">{ICON["mic"].replace('"22"', '"18"')}Earbuds</span></div>
<div class="p-rec"><div class="p-timer">3:24</div><div class="p-sub" style="margin-top:6px">Thu 3 Dec · 21:02</div>
  <div class="p-wave">{wave}</div>
  <div class="p-stoprow"><div style="text-align:center"><div class="p-stop"><i></i></div><div style="font-size:14px;font-weight:500;margin-top:10px">Stop</div></div>
    <div style="text-align:center;margin-bottom:30px"><div class="p-mark56">{ICON["pen"]}</div><div class="p-sub" style="margin-top:8px">Mark</div></div></div>
</div></div>"""


def phone_entry(cls):
    lines = [("0:00", "Walked back along the canal after the long call, and I think it went better than I feared.", False, False),
             ("0:41", "The light was low and gold, and for once I was not in a hurry.", True, False),
             ("1:18", "وأنا راجع افتكرت إن الحديقة محتاجة مية قبل ما الشمس تطلع بكرة.", False, True),
             ("2:05", "Tomorrow I want to start with the hard thing first, before messages.", False, False),
             ("2:52", "That is all. Tired, but the good kind.", False, False)]
    body = "".join(f'<div class="p-line {"on" if on else ""}"><span>{t}</span><p{" dir=rtl style=flex:1" if rtl else ""}>{x}</p></div>' for t, x, on, rtl in lines)
    back = '<svg width="24" height="24" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8"><path d="M15 5l-7 7 7 7"/></svg>'
    return f"""<div class="app phone {cls} ink-grove">
<div class="p-status"><span>21:14</span><span>▂▄▆ &nbsp;78 %</span></div>
<div class="p-top">{back}<div style="flex:1"><div style="font:500 20px/28px var(--font-title)">Thursday 3 December</div><div class="p-sub">21:02 · 3:24</div></div><span style="font-size:22px">⋮</span></div>
<div style="display:flex;gap:8px;padding:4px 16px 0"><span class="p-chip"><span class="p-mark" style="height:16px"></span>calm · tired</span><span class="p-chip">Earbuds</span><span class="p-chip">{ICON["pen"].replace('"20"', '"16"')}Edit</span></div>
<div class="p-lines">{body}</div>
<div class="p-player"><div class="p-scrub"><b></b><i></i></div>
  <div class="row p-sub" style="margin-top:8px"><span>1:18</span><span>3:24</span></div>
  <div class="p-ctl"><span>1×</span><span>−10</span><span class="p-play"><svg width="22" height="22" viewBox="0 0 24 24" fill="currentColor"><path d="M8 5v14l11-7z"/></svg></span><span>+10</span><span>⋮</span></div></div>
</div>"""


def grove_view(vid, lede, cls, key):
    s = states([(k + d, f"{label} · {'dark' if d else 'light'}", frame(fn(cls + (" dark" if d else "")), 390, 844, key and k == "home" and not d))
                for d in ("", "-dark") for k, label, fn in (("home", "Home", phone), ("record", "Record", phone_record), ("entry", "Entry", phone_entry))])
    return f'<section class="rv-view" id="{vid}" data-decision="7"><p class="rv-lede">{lede}</p>{s}</section>'


def frame(inner, w, h, key=False, crop=None):
    mw = f' style="max-width:{w}px"' if w < 1440 else ""
    return (f'<div class="rv-frame" data-w="{w}" data-h="{h}"{" data-key" if key else ""}'
            f'{f" data-crop={chr(34)}{crop}{chr(34)}" if crop else ""}{mw}>{inner}</div>')


def states(pairs):
    btn = "".join(f'<button data-state="{k}">{label}</button>' for k, label, _ in pairs)
    body = "".join(f'<div class="rv-state" data-state="{k}">{f}</div>' for k, _, f in pairs)
    return f'<div class="rv-states">{btn}</div>{body}'


def paper_view(vid, decision, lede, cls, notes):
    crop = "620,56,820,470"
    s = states([
        ("web", "Web · light", frame(web(cls), 1440, 900, True, crop)),
        ("web-dark", "Web · dark", frame(web(cls + " dark"), 1440, 900)),
        ("phone", "Phone · light", frame(phone(cls), 390, 844)),
        ("phone-dark", "Phone · dark", frame(phone(cls + " dark"), 390, 844)),
    ])
    n = "".join(f"<li>{x}</li>" for x in notes)
    return (f'<section class="rv-view" id="{vid}" data-decision="{decision}"><p class="rv-lede">{lede}</p>{s}'
            f'<details><summary>Notes ({len(notes)})</summary><ul class="rv-notes">{n}</ul></details></section>')


def board_view(vid, decision, lede, light, dark, h, notes):
    s = states([("light", "Light", frame(light, 1200, h, True)), ("dark", "Dark", frame(dark, 1200, h))])
    n = "".join(f"<li>{x}</li>" for x in notes)
    return (f'<section class="rv-view" id="{vid}" data-decision="{decision}"><p class="rv-lede">{lede}</p>{s}'
            f'<details><summary>Notes ({len(notes)})</summary><ul class="rv-notes">{n}</ul></details></section>')


def q(n, question, opts, why, principles, details, status="open"):
    o = "".join(
        f'<label{" class=rec" if rec else ""}><input type="radio" name="q{n}" value="{val}"><span>{label}</span>'
        f'{"<span class=rv-tag>Recommended</span>" if rec else ""}</label>' for val, label, rec in opts)
    pr = "".join(f'<span class="rv-principle">{p}</span>' for p in principles)
    d = "".join(f"<li>{x}</li>" for x in details)
    return (f'<article class="rv-q" data-q="{n}" data-status="{status}"><h3><b>{n}</b>{question}</h3><div class="rv-opts">{o}</div>'
            f'<p class="rv-why" data-why>{why}{pr}</p><details><summary>What it gives up, and why not the others</summary>'
            f'<ul class="rv-notes">{d}</ul></details></article>')


def matrix(head, rows):
    th = "".join(f'<th{" class=rec" if "★" in x else ""}>{x}</th>' for x in head)
    tr = ""
    for name, *cells in rows:
        tds = "".join(f'<td class="{c[0]}">{c[1]}</td>' if isinstance(c, tuple) else f"<td>{c}</td>" for c in cells)
        tr += f"<tr><th>{name}</th>{tds}</tr>"
    return f'<div class="rv-scroll"><table class="rv-matrix"><thead><tr><th></th>{th}</tr></thead><tbody>{tr}</tbody></table></div>'


def build():
    kit = ("/* design/design-system/kit.css: the apps' shared design system for the 2026-12-06 review, generated by build.py.\n"
           "   Sources (2026-12-06):\n"
           "     modules/theme.nix                               palettes.catppuccin, stepped roles -> .t-now\n"
           "     attn design/DESIGN.md, packages/viewer/src/tokens.css   web sizes, data-1..5, component measures\n"
           "     docs/plans/2026-11-29-grove-design-system.md    phone sizes and components\n"
           "     apps/phone/core/src/main/res/values/palette.xml Grove and Prune ink (green)\n"
           "   NEW (exists in no app): papers .t-linen .t-sage .t-clay .t-sheets, the five named inks, .serif.\n"
           "   Roles here are named by layer (ground, card, panel, control, track); in today's apps they are\n"
           "   surface, surfaceContainerLow (card and panel), surfaceContainer, surfaceContainerHigh.\n"
           "   Fonts: IBM Plex Sans / Sans Arabic / Serif / Mono are installed on the desktop, not embedded. */\n"
           + token_css() + COMPONENTS)
    (HERE / "kit.css").write_text(kit, encoding="utf8")

    tpl = SKILL.read_text(encoding="utf8")
    head, rest = tpl.split("/* kit:start", 1)
    _, rest = rest.split("/* kit:end */", 1)
    style_tail, rest = rest.split("</style>", 1)
    script = rest[rest.index("<script>"):]
    head = head.replace("FEATURE — design review, round 1", "Design system: design review, round 1")
    head = re.sub(r"<!--[\s\S]*?-->\n", "", head, count=1)

    decide = "".join([
        q(1, "Which paper do the apps sit on?",
          [("A", "<b>1A</b> Linen <small>· warm cream</small>", True), ("B", "<b>1B</b> Sage <small>· pale green</small>", False),
           ("C", "<b>1C</b> Clay <small>· sand, most colour</small>", False), ("now", "Keep today's blue-grey", False)],
          "<b>Why 1A:</b> warm paper with near-black text ends the grey-on-grey, and every app ink and chart colour stays true on it.",
          ["Figure and ground", "Colour constancy"],
          ["<b>1A gives up:</b> the match with the Catppuccin desktop and terminal until decision 5 lands.",
           "<b>Not 1B:</b> green paper under Grove's green ink leaves the ink little to stand out against, and tints charts.",
           "<b>Not 1C:</b> the strongest character, but a sand page shifts chart hues and tires on a 21 inch screen.",
           "<b>Not today's:</b> text is slate at 7:1 on blue-grey, cards are a darker grey: the murk you named."]),
        q(2, "Is the content the brightest layer, or a darker one?",
          [("B", "<b>2B</b> Sheets <small>· bright cards on a tinted page</small>", True), ("A", "<b>2A</b> Sunk <small>· cards darker, as today</small>", False)],
          "<b>Why 2B:</b> charts, tables and diary text sit on the cleanest surface, and the page can carry real colour without touching them.",
          ["Figure and ground", "One focal point per screen"],
          ["<b>2B gives up:</b> some calm; the page has two clear tones instead of one, and the desktop chrome keeps the old order.",
           "<b>Not 2A:</b> every card, bar and panel darkens the page a step, so a full dashboard reads as grey."]),
        q(3, "How do apps get their colour?",
          [("A", "<b>3A</b> A named ink per app", True), ("B", "<b>3B</b> One green for all", False), ("C", "<b>3C</b> As today <small>· green on phone, lavender elsewhere</small>", False)],
          "<b>Why 3A:</b> with five apps and more coming, the ink tells you which one you are in before you read a word.",
          ["Recognition over recall", "Consistency within a family"],
          ["<b>3A gives up:</b> each new app needs an ink that keeps clear of error red and warning orange; the rule is in the Appendix.",
           "<b>Not 3B:</b> one strong family look, but attn, kb and Grove tabs become indistinguishable.",
           "<b>Not 3C:</b> the split is an accident of which code the app was built from, not a choice."]),
        q(4, "Add a serif for titles and long reading?",
          [("A", "<b>4A</b> Plex Sans only <small>· as today</small>", True), ("B", "<b>4B</b> Plex Serif for titles and reading", False)],
          "<b>Why 4A:</b> Plex has no Arabic serif, so mixed Arabic and English entries would switch voice line by line.",
          ["Consistency", "One family, one rhythm"],
          ["<b>4A gives up:</b> the almanac feel that would suit a diary and a knowledge base.",
           "<b>Not 4B:</b> beautiful in English; the Arabic paragraph beside it stays sans and looks like a different app."]),
        q(5, "Does the desktop (Sway, terminal, GTK) move to the new paper?",
          [("later", "Apps first, desktop after", True), ("together", "Both together", False), ("no", "Desktop stays Catppuccin", False)],
          "<b>Why apps first:</b> you judge the new paper in three apps for a week before the terminal and every toolkit follow.",
          ["Error prevention", "Progressive rollout"],
          ["<b>Gives up:</b> for a while the apps and the desktop around them do not match.",
           "<b>Not together:</b> 88 contrast pairs and terminal colours to redo before you have lived with the paper.",
           "<b>Not never:</b> the reason the apps echoed the desktop was to feel like one tool."]),
        q(6, "One generated token file and one chart palette for every app?",
          [("yes", "Yes", True), ("no", "No, each app keeps its copy", False)],
          "<b>Why yes:</b> today the same colours are typed by hand in four places and two chart palettes exist; a change reaches one app.",
          ["Single source of truth", "Consistency"],
          ["<b>Gives up:</b> attn and kb take a build step that fetches the tokens instead of owning a CSS file."]),
        # Decision 7: the owner first took 7B on the card, then reversed to 7A in a message (2026-12-06).
        q(7, "Does Grove keep its pastel paper, or move to Linen?",
          [("A", "<b>7A</b> Keep the pastel", True), ("B", "<b>7B</b> Linen", False)],
          "<b>Why 7A:</b> the owner finds the pastel warm for a personal, intimate app; a diary may look unlike the tools.",
          ["Match between the app and its use"],
          ["<b>7A gives up:</b> one paper across every app; Grove is the exception, by choice.",
           "<b>Not 7B:</b> picked first, then reversed by the owner the same day."]),
    ])
    # Round 1 answers (2026-12-06): 1A, 2B, 4A (the owner likes Grove's type as it is), 5 apps first.
    for n, pick in ((1, "A"), (2, "B"), (3, "A"), (4, "A"), (5, "later"), (6, "yes"), (7, "A")):
        decide = decide.replace(f'data-q="{n}" data-status="open"', f'data-q="{n}" data-status="decided"')
        decide = decide.replace(f'name="q{n}" value="{pick}"', f'name="q{n}" value="{pick}" checked')
    decide = (f'<section class="rv-view" id="decide"><p class="rv-lede">One design system for Grove, Pollen, Prune, attn and kb: '
              f'six decisions on paper, ink and type. The gap list is in docs/plans/2026-12-06-design-system-audit.md.</p>{decide}'
              f'<details><summary>Already decided (0)</summary><ul class="rv-notes"></ul></details>'
              f'<div class="rv-answer"><output id="rv-answer">Pick above, then paste this in the chat</output><button id="rv-copy">Copy</button></div></section>')

    compare = '<section class="rv-view" id="compare"><h2>1 · Paper</h2><div class="rv-strip" data-strip="1"></div>' + matrix(
        ["Now", "1A Linen ★", "1B Sage", "1C Clay"], [
            ("Text on page", ("worst", "Slate, 7:1"), ("best", "Near-black, 13:1"), "Green-black, 13:1", "Brown-black, 13:1"),
            ("Chart colours", "True", ("best", "True"), "Greens merge", ("worst", "Warm shift")),
            ("Green ink stands out", "Yes", ("best", "Yes"), ("worst", "Least"), "Yes"),
            ("Character", ("worst", "Generic theme"), "Quiet, seed-packet", "Garden, cool", ("best", "Strongest")),
            ("Long sessions", "Dull", ("best", "Calm"), "Calm", ("worst", "Heavy")),
        ]) + '<h2>2 · Layering</h2><div class="rv-strip" data-strip="2"></div>' + matrix(
        ["2A Sunk", "2B Sheets ★"], [
            ("Brightest surface", ("worst", "The empty page"), ("best", "The content")),
            ("Full dashboard reads as", ("worst", "Grey mass"), ("best", "Sheets on a ground")),
            ("Page can carry colour", "No", ("best", "Yes")),
            ("Change to today's rules", ("best", "None"), "Card and page swap tones"),
        ]) + '<h2>3 · Ink</h2><div class="rv-strip" data-strip="3"></div>' + matrix(
        ["3A Per app ★", "3B One green", "3C As today"], [
            ("Tell apps apart at a glance", ("best", "Yes"), ("worst", "No"), "Phone vs web only"),
            ("Family likeness", "Paper and type", ("best", "Paper, type, ink"), "Split in two"),
            ("New app needs", "A free hue", ("best", "Nothing"), "Nothing"),
        ]) + '<h2>4 · Type</h2><div class="rv-strip" data-strip="4"></div>' + matrix(
        ["4A Sans ★", "4B Serif"], [
            ("Arabic and English together", ("best", "One voice"), ("worst", "Two voices")),
            ("Reading feel", "Plain, clear", ("best", "Bookish")),
            ("Fonts shipped in the phone apps", ("best", "4 files"), "6 files"),
        ]) + ('<h2>7 · Grove on Linen</h2><div class="rv-strip" data-strip="7"></div><h2>5 · Desktop</h2><p class="rv-notes">Nothing is drawn: the desktop keeps today\'s look until you say otherwise.</p>'
              '<h2>6 · One source</h2><p class="rv-notes">Nothing is drawn: it changes where the values live, not how they look.</p></section>')

    views = "".join([
        paper_view("Now", 1, "Now · Catppuccin Latte and Mocha: blue-grey paper, slate text, cards a step darker.", "t-now",
                   ["Page, cards and controls are three greys within 12 % lightness.",
                    "Text is 7.1:1 on the page and 5.2:1 on controls."]),
        paper_view("1A", 1, "<b>1A Linen</b> · warm cream paper, near-black text, same for every app · small", "t-linen",
                   ["Dark mode is a warm bark brown instead of Mocha's navy.", "Layering is as today (2A) so only the paper differs from Now."]),
        paper_view("1B", 1, "<b>1B Sage</b> · pale green-grey paper, green-black text; the garden in the paper · small", "t-sage",
                   ["Dark mode is a moss black."]),
        paper_view("1C", 1, "<b>1C Clay</b> · sand paper with visible colour, brown-black text · small", "t-clay",
                   ["Dark mode is a deep umber.", "The most character and the most risk for charts."]),
        paper_view("2A", 2, "<b>2A Sunk</b> · cards one step darker than the page, as today (drawn on Linen) · none", "t-linen",
                   ["Same as 1A."]),
        paper_view("2B", 2, "<b>2B Sheets</b> · tinted page, content on the brightest sheets (drawn on Linen) · small", "t-sheets",
                   ["In dark mode sheets are lighter than the page, which is how raised surfaces usually read at night.",
                    "The page tone could take more colour later; this draw keeps it close to Linen."]),
        grove_view("7A", "<b>7A Today</b> · Grove on the Catppuccin paper, as shipped.", "t-now", True),
        grove_view("7B", "<b>7B Linen</b> · the same three screens on Linen with bright sheets · confirm", "t-sheets", True),
        board_view("3A", 3, "<b>3A Per app</b> · Leaf, Pollen gold, Plum, Iris, Juniper: one named ink each · small",
                   inks("t-sheets", None), inks("t-sheets dark", None), 304,
                   ["Every ink is text grade: 4.5:1 or more on page, sheet and control, in both modes.",
                    "Rule for a new app: pick a hue at least 40 degrees from error red and warning orange and 30 from the other apps."]),
        board_view("3B", 3, "<b>3B One green</b> · Grove's leaf green everywhere · none",
                   inks("t-sheets", "grove"), inks("t-sheets dark", "grove"), 304, ["Success green and the ink are the same hue in every app."]),
        board_view("3C", 3, "<b>3C As today</b> · green in Grove and Prune, lavender in Pollen, attn and kb · none",
                   inks("t-sheets ink-attn", None).replace("ink-pollen", "ink-attn").replace("ink-kb", "ink-attn").replace("ink-prune", "ink-grove"),
                   inks("t-sheets dark ink-attn", None).replace("ink-pollen", "ink-attn").replace("ink-kb", "ink-attn").replace("ink-prune", "ink-grove"),
                   304, ["Prune inherits green from the shared phone code, not by choice."]),
        board_view("4A", 4, "<b>4A Sans</b> · IBM Plex Sans and Sans Arabic for everything, as today · none",
                   type_board("t-sheets"), type_board("t-sheets dark"), 330, ["Titles are weight 500, reading text 17/28."]),
        board_view("4B", 4, "<b>4B Serif</b> · IBM Plex Serif for titles and reading text; Arabic stays Plex Sans Arabic · small",
                   type_board("t-sheets serif"), type_board("t-sheets dark serif"), 330,
                   ["Labels, buttons, tables and numbers stay sans."]),
    ])

    appendix = ('<section class="rv-view" id="appendix">'
                '<details><summary>Design system used</summary><p class="rv-notes">Mirrored: modules/theme.nix (Catppuccin Latte and Mocha, stepped roles), '
                'attn design/DESIGN.md and tokens.css (web sizes, data colours), the Grove design system (phone sizes), palette.xml (Grove ink). '
                'Proposed additions, all marked NEW in kit.css: papers Linen, Sage, Clay and the Sheets layering; inks Leaf, Pollen gold, Plum, Iris, Juniper; '
                'a serif title and reading face. Fonts are the installed IBM Plex, not embedded: on a phone the page falls back to the system font.</p></details>'
                f'<details><summary>Measured contrast of every paper</summary><pre class="rv-notes">{report()}</pre></details>'
                '<details><summary>Ink rule for new apps</summary><p class="rv-notes">Hue at least 40 degrees from error (20) and warning (50), 30 from every other app ink; '
                'lightness stepped until 4.5:1 on page, sheet and control. An app whose ink is green shows success in ink (Grove already does).</p></details>'
                '<details><summary>For engineering</summary><p class="rv-notes">Layer names in this page (ground, card, panel, control, track) map to surface, surfaceContainerLow, '
                'surfaceContainerLow, surfaceContainer, surfaceContainerHigh. Under 2B the values of surface and surfaceContainerLow swap order, so code that assumes '
                '"low is darker in light mode" needs a pass. Regenerate with python3 design/design-system/build.py.</p></details></section>')

    nav = ('<a href="#decide">Decide</a><a href="#compare">Compare</a><a href="#Now">Now</a><a href="#1A" class="rec">1A Linen</a>'
           '<a href="#1B">1B Sage</a><a href="#1C">1C Clay</a><a href="#2A">2A Sunk</a><a href="#2B" class="rec">2B Sheets</a>'
           '<a href="#3A" class="rec">3A Per app</a><a href="#3B">3B One green</a><a href="#3C">3C As today</a>'
           '<a href="#4A" class="rec">4A Sans</a><a href="#4B">4B Serif</a><a href="#7A" class="rec">7A Grove today</a><a href="#7B">7B Grove on Linen</a><a href="#appendix">Appendix</a>')
    body = (f'</style>\n</head>\n<body>\n<header class="rv-top"><div class="rv-wrap"><div class="rv-title"><h1>Design system</h1>'
            f'<span>Round 2 · all decided: 1A, 2B, 3A, 4A, 5 apps first, 6 yes, 7A Grove keeps its pastel · design system: modules/theme.nix, attn DESIGN.md, Grove design system</span></div>'
            f'<nav class="rv-nav">{nav}</nav></div></header>\n<main class="rv-wrap">\n{decide}\n{compare}\n{views}\n{appendix}\n</main>\n')
    page = head + "/* kit:start */\n" + kit + "\n/* kit:end */" + style_tail + body + script
    (HERE / "design-system.html").write_text(page, encoding="utf8")
    print(report())


if __name__ == "__main__":
    build()
