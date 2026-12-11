#!/usr/bin/env python3
"""Build design/greenhouse/greenhouse.html: Greenhouse, butternut's Jellyfin re-dressed.

Usage: python3 design/greenhouse/build.py <repo root> <ui-mockups template.html>
Frames use design/greenhouse/kit.css (Linen tokens + the proposed Chlorophyll ink). Fails when a
Linen value in the kit differs from design/tokens/system/tokens.json.
"""
import json
import pathlib
import re
import sys

root = pathlib.Path(sys.argv[1])
tpl = pathlib.Path(sys.argv[2]).read_text()
here = root / "design/greenhouse"
kit = (here / "kit.css").read_text()

# ---------- the kit's Linen values must be the generated tokens ----------
tok = json.loads((root / "design/tokens/system/tokens.json").read_text())
kebab = lambda k: re.sub(r"([A-Z])", lambda m: "-" + m.group(1).lower(), k)
for k in tok["light"]:
    m = re.search(rf"--{kebab(k)}: light-dark\((#\w+), (#\w+)\);", kit)
    if m and (m.group(1), m.group(2)) != (tok["light"][k], tok["dark"][k]):
        sys.exit(f"kit.css --{kebab(k)} differs from tokens.json")
for i, (lv, dv) in enumerate(zip(tok["data"]["light"], tok["data"]["dark"]), 1):
    if f"--data-{i}: light-dark({lv}, {dv});" not in kit or f"--poster-{i}: {lv};" not in kit:
        sys.exit(f"kit.css --data-{i}/--poster-{i} differ from tokens.json")

head, rest = tpl.split("<body>", 1)
head = head.replace("FEATURE — design review, round 1", "Greenhouse — design review, round 1")
head = re.sub(r"(/\* kit:start[\s\S]*?\*/)[\s\S]*?(/\* kit:end \*/)", lambda m: m.group(1) + "\n" + kit + "\n" + m.group(2), head)
head = head.replace("/* review:end */", '.rv-frame[data-w="390"] { max-width: 390px; }\n.rv-strip.phones { grid-template-columns: repeat(auto-fit, minmax(160px, 1fr)); }\n/* review:end */')
script = re.search(r"<script>[\s\S]*</script>", rest).group(0)

# ---------- glyphs ----------
def ic(d):
    return f'<svg class="ic" viewBox="0 0 24 24"><path d="{d}"/></svg>'


SEARCH = ic("M10 3a7 7 0 015.6 11.2l5.1 5.1-1.4 1.4-5.1-5.1A7 7 0 1110 3zm0 2a5 5 0 100 10 5 5 0 000-10z")
CAST = ic("M2 16v2a3 3 0 013 3h2a5 5 0 00-5-5zm0-4v2a7 7 0 017 7h2a9 9 0 00-9-9zM3 4h18a1 1 0 011 1v14a1 1 0 01-1 1h-6v-2h5V6H4v3H2V5a1 1 0 011-1z")
USER = ic("M12 12a4 4 0 100-8 4 4 0 000 8zm0 2c-4 0-8 2-8 5v1h16v-1c0-3-4-5-8-5z")
ICONS = SEARCH + CAST + USER

JF = ('<span class="jf-logo"><svg viewBox="0 0 40 40"><path d="M20 4L37 34H3z" style="fill:var(--jf-purple)"/>'
      '<path d="M20 16l8 14H12z" style="fill:var(--jf-blue)"/></svg>JELLYFIN</span>')

GLASS_SVG = ('<svg viewBox="0 0 40 40" style="fill:none;stroke:var(--ink);stroke-width:2.6;stroke-linecap:round;stroke-linejoin:round">'
             '<path d="M5 36V19a15 15 0 0130 0v17zM3 36h34M20 4v32M12.5 8.5V36M27.5 8.5V36M5 22h30"/></svg>')
SEED_SVG = ('<svg viewBox="0 0 24 24"><path d="M12 24V12" style="stroke:var(--ink);stroke-width:2.4;fill:none"/>'
            '<path d="M12 14C12 8 8 5 2 5c0 6 4 9 10 9z" style="fill:var(--ink)"/>'
            '<path d="M12 11c0-5 3-8 10-8 0 5-3 8-10 8z" style="fill:var(--ink)"/></svg>')
LEAF_SVG = ('<svg viewBox="0 0 40 40"><path d="M4 36C4 16 16 4 36 4c0 20-12 32-32 32z" style="fill:var(--ink)"/>'
            '<path d="M16.5 13.5l11 7-11 7z" style="fill:var(--on-ink)"/></svg>')
# icon-only versions on an ink tile (TV launcher, favicon)
TILE_ART = {
    "glass": GLASS_SVG.replace("var(--ink)", "var(--on-ink)"),
    "sprout": SEED_SVG.replace("var(--ink)", "var(--on-ink)"),
    "leaf": ('<svg viewBox="0 0 40 40"><path d="M4 36C4 16 16 4 36 4c0 20-12 32-32 32z" style="fill:var(--on-ink)"/>'
             '<path d="M16.5 13.5l11 7-11 7z" style="fill:var(--ink)"/></svg>'),
}


def mark(kind="leaf", size=24):
    if kind == "glass":
        return f'<span class="mark serif" style="font-size:{size}px">{GLASS_SVG}<span class="wm">Greenhouse</span></span>'
    if kind == "sprout":
        return (f'<span class="mark lower" style="font-size:{size}px"><span class="wm">greenh'
                f'<span class="sprout-o">o{SEED_SVG}</span>use</span></span>')
    return f'<span class="mark" style="font-size:{size}px">{LEAF_SVG}<span class="wm">Greenhouse</span></span>'


def tile(kind, px):
    return f'<span class="tile" style="width:{px}px;height:{px}px">{TILE_ART[kind]}</span>'


# ---------- poster stand-ins (motifs in a 100x100 box) ----------
PI, PS = "var(--poster-ink)", "var(--poster-shade)"
MOTIF = {
    "office": f'<path d="M44 12h12l-2 10 8 46-12 16-12-16 8-46z" style="fill:{PI}"/><path d="M30 6l14 6-6 10zM70 6l-14 6 6 10z" style="fill:{PI};opacity:.6"/>',
    "inception": f'<circle cx="50" cy="52" r="40" style="fill:none;stroke:{PI};stroke-width:2;opacity:.35"/><circle cx="50" cy="52" r="27" style="fill:none;stroke:{PI};stroke-width:2;opacity:.5"/><path d="M50 24l16 26-16 26-16-26z" style="fill:{PI}"/><rect x="48" y="12" width="4" height="14" style="fill:{PI}"/>',
    "prestige": f'<rect x="33" y="26" width="34" height="42" style="fill:{PS}"/><rect x="22" y="66" width="56" height="7" rx="3" style="fill:{PS}"/><rect x="33" y="56" width="34" height="5" style="fill:{PI}"/><circle cx="72" cy="22" r="5" style="fill:{PI}"/><path d="M72 22l10-6-4 10z" style="fill:{PI}"/>',
    "forrest": f'<path d="M28 88C36 52 58 24 78 12c-4 30-22 56-50 76z" style="fill:{PI}"/><path d="M28 88L70 22" style="stroke:{PS};stroke-width:2;opacity:.5"/>',
    "oasis": f'<path d="M22 64a28 28 0 0156 0z" style="fill:{PI};opacity:.9"/><path d="M0 72q25-14 50 0t50 0V100H0z" style="fill:{PS};opacity:.55"/><path d="M70 72V44" style="stroke:{PS};stroke-width:3"/><path d="M70 44c-8-4-16-2-20 4M70 44c8-4 16-2 20 4M70 44c-2-8-8-12-14-12M70 44c2-8 8-12 14-12" style="stroke:{PS};stroke-width:3;fill:none"/>',
    "anbar": f'<rect x="34" y="18" width="32" height="66" style="fill:none;stroke:{PI};stroke-width:3"/><rect x="44" y="28" width="12" height="8" style="fill:{PI}"/><circle cx="60" cy="54" r="2.5" style="fill:{PI}"/><path d="M10 84h80" style="stroke:{PI};stroke-width:2;opacity:.5"/>',
    "movies": f'<rect x="20" y="28" width="60" height="44" rx="4" style="fill:none;stroke:{PI};stroke-width:4"/><path d="M44 40l14 10-14 10z" style="fill:{PI}"/>',
    "shows": f'<rect x="18" y="26" width="64" height="42" rx="4" style="fill:none;stroke:{PI};stroke-width:4"/><path d="M40 76h20M50 68v8" style="stroke:{PI};stroke-width:4"/>',
}
ITEMS = {  # key: (title, poster colour, year)
    "office": ("The Office", "--poster-7", "2005"),
    "inception": ("Inception", "--poster-5", "2010"),
    "prestige": ("The Prestige", "--poster-6", "2006"),
    "forrest": ("Forrest Gump", "--poster-4", "1994"),
    "oasis": ("واحة الغروب", "--poster-1", "2017"),
    "anbar": ("عنبر الموت", "--poster-2", "New"),
    "movies": ("Movies", "--poster-3", ""),
    "shows": ("Shows", "--poster-5", ""),
}


def art(key, shape="poster", label=True):
    title, col, _ = ITEMS[key]
    rtl = ' direction="rtl"' if re.search("[؀-ۿ]", title) else ""
    if shape == "poster":
        vb, g, ty = "0 0 200 300", "translate(30 50) scale(1.4)", 262
        txt = f'<text x="100" y="{ty}" text-anchor="middle"{rtl} style="fill:{PI};font:600 19px var(--font-ui)">{title}</text>' if label else ""
    else:
        vb, g = "0 0 320 180", "translate(170 20) scale(1.4)"
        txt = (f'<text x="20" y="150"{rtl} text-anchor="{"end" if rtl else "start"}" style="fill:{PI};font:600 22px var(--font-ui)"'
               + (' transform="translate(140 0)"' if rtl else "") + f">{title}</text>") if label else ""
    return (f'<svg viewBox="{vb}" preserveAspectRatio="xMidYMid slice"><rect width="100%" height="100%" style="fill:var({col})"/>'
            f'<rect width="100%" height="100%" style="fill:{PS};opacity:.18"/><g transform="{g}">{MOTIF[key]}</g>{txt}</svg>')


def d(text):  # direction for captions
    return ' dir="rtl"' if re.search("[؀-ۿ]", text) else ""


def card(key, w, h, shape, sub, prog=None, focus=False, label=True):
    title = ITEMS[key][0]
    p = f'<div class="prog"><i style="width:{prog}%"></i></div>' if prog is not None else ""
    f = " focus" if focus else ""
    return (f'<div class="card{f}" style="width:{w}px"><div class="img" style="height:{h}px">{art(key, shape, label)}{p}</div>'
            f'<div class="cap"><div class="t"{d(title)}>{title}</div><div class="s"{d(sub)}>{sub}</div></div></div>')


def libcard(key, w, h):
    return (f'<div class="card lib" style="width:{w}px"><div class="img" style="height:{h}px">{art(key, "thumb", False)}'
            f'<div class="lib-name">{ITEMS[key][0]}</div></div></div>')


CW = [("office", "S3 · E12 · Traveling Salesmen", 64), ("inception", "1 h 12 min left", 47),
      ("oasis", "الموسم 1 · الحلقة 7", 30), ("prestige", "1 h 41 min left", 15), ("forrest", "38 min left", 80)]
LATEST = ["forrest", "prestige", "inception", "anbar", "office", "oasis", "prestige", "forrest"]


def sec(title, num, cards):
    return f'<div class="sec"><h3 class="sec-t"><b>{num}</b>{title}</h3><div class="cards">{cards}</div></div>'


def logo_for(skin, size):
    return JF if skin == "s-now" else mark("leaf", size)


# ---------- screens ----------
def tv_home(skin):
    hdr = (f'<div class="hdr">{logo_for(skin, 40)}<div class="grow tabs"><span class="on">Home</span><span>Favourites</span></div>'
           f'{ICONS}</div>')
    libs = sec("My media", "I", libcard("movies", 300, 150) + libcard("shows", 300, 150))
    cw = sec("Continue watching", "II", "".join(card(k, 400, 225, "thumb", s, p, focus=(i == 0)) for i, (k, s, p) in enumerate(CW)))
    lat = sec("Latest movies", "III", "".join(card(k, 220, 330, "poster", ITEMS[k][2], label=False) for k in LATEST))
    extra = ""
    if skin == "s-night":
        extra = "".join(f'<i class="glow" style="left:{x}px;top:{y}px;width:{r}px;height:{r}px"></i>'
                        for x, y, r in [(1700, 60, 6), (1610, 120, 4), (1810, 150, 5), (1500, 40, 3)])
    return f'<div class="{skin}"><div class="tv">{extra}{hdr}{libs}{cw}{lat}</div></div>'


def phone_home(skin):
    hdr = f'<div class="hdr">{logo_for(skin, 20)}<span class="grow"></span>{SEARCH}{USER}</div>'
    tabs = '<div class="tabs" style="justify-content:flex-start;padding:0 16px"><span class="on">Home</span><span>Favourites</span></div>'
    cw = sec("Continue watching", "I", "".join(card(k, 240, 135, "thumb", s, p) for k, s, p in CW[:3]))
    lat = sec("Latest movies", "II", "".join(card(k, 112, 168, "poster", ITEMS[k][2], label=False) for k in LATEST[:4]))
    libs = sec("My media", "III", libcard("movies", 170, 96) + libcard("shows", 170, 96))
    return (f'<div class="{skin}"><div class="ph"><div class="sys"><span>21:40</span><span>5G · 72%</span></div>'
            f'{hdr}{tabs}{cw}{lat}{libs}<i class="pill-bar"></i></div></div>')


DISCLAIMER = "Grown at home on butternut. New here? Ask the gardener for a seat."


def tv_login(skin):
    top = f'<div class="hdr">{logo_for(skin, 40)}<span class="grow"></span></div>'
    if skin == "s-now":
        head_ = '<h1>Please sign in</h1>'
        disc = ""
    else:
        big = mark("leaf", 64)
        head_ = f'<div style="display:flex;justify-content:center">{big}</div><h1 style="text-align:center;font-size:30px">Sign in to watch</h1>'
        disc = f'<p class="disclaimer rv-diff">{DISCLAIMER}</p>'
        top = ""
    form = ('<div class="field"><label>Username</label><div class="box focus">Living room</div></div>'
            '<div class="field"><label>Password</label><div class="box">••••••••</div></div>'
            '<div class="chk"><i></i>Remember me</div><div class="btn">Sign in</div>'
            '<div class="btn ghost">Choose a profile</div>')
    extra = ""
    if skin == "s-night":
        extra = "".join(f'<i class="glow" style="left:{x}px;top:{y}px;width:{r}px;height:{r}px"></i>'
                        for x, y, r in [(300, 820, 8), (420, 700, 5), (1560, 760, 7), (1650, 880, 4), (1420, 930, 6), (220, 950, 4)])
    return (f'<div class="{skin}"><div class="tv">{extra}{top}<div class="login"><div class="login-col">{head_}{form}{disc}</div></div></div></div>')


def frame(w, h, body, key=False, crop=None, mode="dark"):
    k = " data-key" if key else ""
    c = f' data-crop="{crop}"' if crop else ""
    return f'<div class="rv-frame" data-w="{w}" data-h="{h}"{k}{c}><div class="app {mode}">{body}</div></div>'


def look_view(vid, skin, mode, lede, states_note="", notes=""):
    btns = '<div class="rv-states"><button data-state="tv">TV home</button><button data-state="phone">Phone home</button><button data-state="login">Sign in (TV)</button></div>'
    return (f'<section class="rv-view" id="{vid}" data-decision="1">\n<p class="rv-lede">{lede}</p>\n{btns}\n'
            f'<div class="rv-state" data-state="tv">{frame(1920, 1080, tv_home(skin), key=True, crop="0,0,1300,780", mode=mode)}</div>\n'
            f'<div class="rv-state" data-state="phone">{frame(390, 844, phone_home(skin), mode=mode)}</div>\n'
            f'<div class="rv-state" data-state="login">{frame(1920, 1080, tv_login(skin), mode=mode)}</div>\n'
            f'{notes}</section>\n')


# ---------- decision 2: logo sheets ----------
def sheet(kind):
    def half(mode):
        return (f'<div class="{mode}" style="background:var(--surface);color:var(--fg)">'
                f'<div><div class="lbl">Sign-in page</div><div style="margin-top:16px">{mark(kind, 56)}</div></div>'
                f'<div><div class="lbl">Header (phone)</div><div class="bar" style="margin-top:12px">{mark(kind, 20)}<span class="grow"></span>{SEARCH}</div></div>'
                f'<div><div class="lbl">Icon: TV app, browser tab</div><div class="row" style="margin-top:12px;gap:20px;align-items:flex-end">'
                f'{tile(kind, 96)}{tile(kind, 48)}{tile(kind, 24)}{tile(kind, 16)}</div></div></div>')
    return f'<div class="sheet2">{half("light")}{half("dark")}</div>'


def mark_view(vid, kind, lede, notes):
    return (f'<section class="rv-view" id="{vid}" data-decision="2">\n<p class="rv-lede">{lede}</p>\n'
            f'<div class="rv-state on" data-state="sheet">{frame(1200, 520, sheet(kind), key=True, crop="0,0,600,520", mode="light")}</div>\n'
            f'{notes}</section>\n')


# ---------- decision 3: where it shows ----------
def reach(level):
    yes, stay = '<span class="yes">Greenhouse</span>', '<span class="stay">says Jellyfin</span>'

    def spot(what, inner, on, changed=False):
        cls = "spot" + ("" if on else " no") + (" rv-diff" if changed else "")
        return f'<div class="{cls}"><span class="what">{what}</span>{inner}{yes if on else stay}</div>'
    gh_tile = '<span class="tvapp" style="background:var(--ink);color:var(--on-ink)">Greenhouse</span>'
    jf_tile = '<span class="tvapp" style="background:var(--jf-purple)">Jellyfin</span>'
    tab_gh = f'<span class="btab">{tile("leaf", 16)}Greenhouse</span>'
    tab_jf = f'<span class="btab"><svg viewBox="0 0 40 40" style="width:16px;height:16px"><path d="M20 4L37 34H3z" style="fill:var(--jf-purple)"/></svg>Jellyfin</span>'
    tv = ('<div class="place"><h4>TV · Samsung app</h4>'
          + spot("App on the TV's home row", gh_tile if level >= 3 else jf_tile, level >= 3, level >= 3)
          + spot("Inside: sign-in, home, player", mark("leaf", 18), level >= 1, level >= 1)
          + spot("Colours and type", '<span class="mono" style="font-size:13px">Linen + Chlorophyll</span>', level >= 1, level >= 1) + "</div>")
    ph = ('<div class="place"><h4>Phone · Jellyfin app</h4>'
          + spot("Icon on the phone", '<span class="tvapp" style="background:var(--jf-purple);width:48px;height:48px">JF</span>', False)
          + spot("Inside: sign-in, home, player", mark("leaf", 18), level >= 1, level >= 1)
          + spot("Browser tab on the phone", tab_gh if level >= 2 else tab_jf, level >= 2, level >= 2) + "</div>")
    lap = ('<div class="place"><h4>Laptop · app window</h4>'
           + spot("Window title, tab icon", tab_gh if level >= 2 else tab_jf, level >= 2, level >= 2)
           + spot("Inside: sign-in, home, player", mark("leaf", 18), level >= 1, level >= 1)
           + spot("Install as app icon", tile("leaf", 40) if level >= 2 else '<span class="tvapp" style="background:var(--jf-purple);width:40px;height:40px">JF</span>', level >= 2, level >= 2) + "</div>")
    return f'<div class="reach">{tv}{ph}{lap}</div>'


def scope_view(vid, level, lede, notes):
    return (f'<section class="rv-view" id="{vid}" data-decision="3">\n<p class="rv-lede">{lede}</p>\n'
            f'<div class="rv-state on" data-state="reach">{frame(1440, 440, reach(level), key=True, mode="light")}</div>\n'
            f'{notes}</section>\n')


def det(summary, items):
    lis = "".join(f"<li>{i}</li>" for i in items)
    return f'<details><summary>{summary}</summary><ul class="rv-notes">{lis}</ul></details>\n'


# ---------- page ----------
NAV = ('<nav class="rv-nav"><a href="#decide">Decide</a><a href="#compare">Compare</a><a href="#Now">Now</a>'
       '<a href="#1A">1A Glasshouse</a><a href="#1B" class="rec">1B Night garden</a><a href="#1C">1C Herbarium</a>'
       '<a href="#2A">2A Glasshouse</a><a href="#2B">2B Sprout</a><a href="#2C" class="rec">2C Leaf-play</a>'
       '<a href="#3A" class="rec">3A CSS only</a><a href="#3B">3B + web patch</a><a href="#3C">3C + TV rebuild</a>'
       '<a href="#appendix">Appendix</a></nav>')

HEADER = (f'<header class="rv-top"><div class="rv-wrap"><div class="rv-title"><h1>Greenhouse</h1>'
          f'<span>Round 1 · 4 decisions open · design system: Linen tokens (design/tokens/system) + a new Chlorophyll ink</span></div>{NAV}</div></header>')


def q(n, question, opts, why, principles, more):
    o = ""
    for val, label, cost, rec in opts:
        tag = '<span class="rv-tag">Recommended</span>' if rec else ""
        cls = ' class="rec"' if rec else ""
        lab = f"<b>{n}{val}</b> {label}" if len(val) == 1 and val.isupper() else label
        c = f" <small>· {cost}</small>" if cost else ""
        o += f'<label{cls}><input type="radio" name="q{n}" value="{val}"><span>{lab}{c}</span>{tag}</label>'
    pr = "".join(f'<span class="rv-principle">{p}</span>' for p in principles)
    return (f'<article class="rv-q" data-q="{n}" data-status="open">\n<h3><b>{n}</b>{question}</h3>\n<div class="rv-opts">{o}</div>\n'
            f'<p class="rv-why" data-why>{why}\n{pr}</p>\n{more}</article>\n')


DECIDE = ('<section class="rv-view" id="decide">\n'
          '<p class="rv-lede">Butternut\'s Jellyfin becomes <b>Greenhouse</b>: its own look, mark and sign-in page, on the TV, the phone app and the laptop. Nothing is built yet.</p>\n'
          + q(1, "Which overall look should Greenhouse wear?",
              [("A", "Glasshouse", "light, framed panes", False), ("B", "Night garden", "dark, bare art", True), ("C", "Herbarium", "printed specimen sheets", False)],
              "<b>Why 1B:</b> it is watched mostly at night on the TV; a dark ground keeps the poster in focus and the room dark.",
              ["One focal point per screen", "Visibility of system status"],
              det("What 1B gives up, and why not the others",
                  ["<b>1B gives up:</b> on the TV, titles show only on the focused card; the phone in daylight is dimmer than 1A.",
                   "<b>Not 1A:</b> a light ground on a 55\" TV at night glares and pulls the eye off the art.",
                   "<b>Not 1C:</b> the most \"us\" (paper, emphasis by inversion), but light too, and serif titles need a second embedded font on the TV.",
                   "All three keep Jellyfin's own layout: rows, cards and pages stay where they are; only their dress changes."]))
          + q(2, "Which mark stands for Greenhouse?",
              [("A", "Glasshouse", "arched house", False), ("B", "Sprout", "seedling in the o", False), ("C", "Leaf-play", "leaf with a play cut-out", True)],
              "<b>Why 2C:</b> one shape says plant and film at once, and still reads at 16 px in a tab or TV row.",
              ["Information scent", "Recognition over recall"],
              det("What 2C gives up, and why not the others",
                  ["<b>2C gives up:</b> the least literal to the name: it says garden, not glasshouse.",
                   "<b>Not 2A:</b> the mullions merge into a blot below 24 px (see the 16 px tile).",
                   "<b>Not 2B:</b> charming in the wordmark, but the seedling alone says nothing about films.",
                   "The mark appears in the header of every page, large on the sign-in page, and as the TV / browser icon where decision 3 allows."]))
          + q(3, "How far should the rebrand reach?",
              [("A", "CSS only", "½ day", True), ("B", "+ web patch", "+1 day, rebuilt per update", False), ("C", "+ TV rebuild", "+1 day, sideload per update", False)],
              "<b>Why 3A:</b> every screen inside the app changes today from one server setting, and Jellyfin updates can't undo it.",
              ["Consistency across clients", "Error prevention"],
              det("What 3A gives up, and why not the others",
                  ["<b>3A gives up:</b> the TV's app row, the browser tab and the phone's icon still say Jellyfin.",
                   "<b>Not 3B:</b> a patched web package changes only the laptop tab and install icon, and must be rebuilt on every Jellyfin bump.",
                   "<b>Not 3C:</b> the TV app row changes, but each Jellyfin update means rebuilding and sideloading the TV app by hand.",
                   "3B and 3C can come later on top of 3A; nothing in 3A is thrown away."]))
          + q(4, "Give Greenhouse its own ink, a new green called Chlorophyll?",
              [("yes", "Yes, Chlorophyll (new)", "", True), ("no", "No, reuse Grove's Leaf", "", False)],
              "<b>Why yes:</b> Grove's Leaf is also the \"success\" green, so a selected card would read as \"done\".",
              ["Consistency (one ink per app)"],
              det("What yes gives up",
                  ["<b>Yes gives up:</b> one more ink to keep contrast-checked (it passes 4.5:1 on all three Linen layers, both modes).",
                   "<b>Not no:</b> Leaf is the status colour for success across the apps; using it as a brand ink blurs the two."]))
          + '<details><summary>Already decided (2)</summary><ul class="rv-notes"><li>Name: Greenhouse (the server name every client shows).</li><li>Our own CSS from the design tokens, not a community theme.</li></ul></details>\n'
          '<div class="rv-answer"><output id="rv-answer">Pick above, then paste this in the chat</output><button id="rv-copy">Copy</button></div>\n</section>\n')


def matrix(cols, rec, rows):
    th = "".join(f'<th class="rec">{c} ★</th>' if c == rec else f"<th>{c}</th>" for c in cols)
    body = ""
    for name, cells in rows:
        tds = ""
        for c in cells:
            cls = ' class="best"' if c.startswith("+") else ' class="worst"' if c.startswith("-") else ""
            tds += f"<td{cls}>{c.lstrip('+-')}</td>"
        body += f"<tr><th>{name}</th>{tds}</tr>"
    return f'<div class="rv-scroll"><table class="rv-matrix"><thead><tr><th></th>{th}</tr></thead><tbody>{body}</tbody></table></div>\n'


COMPARE = ('<section class="rv-view" id="compare">\n<h2>1 · Overall look (TV home)</h2>\n<div class="rv-strip" data-strip="1"></div>\n'
           + matrix(["Now", "1A Glasshouse", "1B Night garden", "1C Herbarium"], "1B Night garden", [
               ("TV in a dark room", ["Calm, but generic", "-Light ground glares", "+Calm, art glows", "-Light paper glares"]),
               ("Which card is focused (TV)", ["White outline", "Ink ring", "+Ink glow, lifts, shows title", "+Inverted label"]),
               ("Titles at a glance", ["+Under every card", "+Inside every pane", "-Only the focused card (TV)", "+Printed label on each"]),
               ("Feels like the other apps", ["-Stock Jellyfin", "Linen paper", "Linen paper, dark", "+Paper, inversion, serif"]),
               ("Phone in daylight", ["Dark", "+Light", "-Dark", "+Light"]),
               ("CSS weight on the TV", ["—", "Medium", "+Small", "-Large: second font"]),
           ])
           + '<h2>2 · The mark: sign-in page, header and icon, light and dark</h2>\n<div class="rv-strip" data-strip="2"></div>\n'
           + matrix(["2A Glasshouse", "2B Sprout", "2C Leaf-play"], "2C Leaf-play", [
               ("Reads at 16 px", ["-Blot", "Seedling, fine", "+Leaf and play"]),
               ("Says “films here”", ["-No", "-No", "+Play cut-out"]),
               ("Says “Greenhouse”", ["+Literally", "Grows from the name", "Garden, not house"]),
               ("Playful", ["Formal, Victorian", "+Most", "Friendly"]),
           ])
           + '<h2>3 · How far it reaches</h2>\n<div class="rv-strip" data-strip="3"></div>\n'
           + matrix(["3A CSS only", "3B + web patch", "3C + TV rebuild"], "3A CSS only", [
               ("Survives Jellyfin updates", ["+Untouched", "Rebuilt automatically", "-Manual sideload"]),
               ("TV app row says", ["-Jellyfin", "-Jellyfin", "+Greenhouse"]),
               ("Laptop tab says", ["-Jellyfin", "+Greenhouse", "+Greenhouse"]),
               ("Inside every app", ["+Greenhouse", "+Greenhouse", "+Greenhouse"]),
               ("Cost", ["+½ day", "+1 day", "-+2 days, per update"]),
           ])
           + '<h2>4 · Ink</h2>\n<p class="rv-notes">Yes: every frame on this page uses Chlorophyll. No: the same frames with Grove\'s Leaf (the success green).</p>\n</section>\n')

NOW = ('<section class="rv-view" id="Now" data-decision="1">\n<p class="rv-lede">Now · stock Jellyfin 12.4, dark theme, as the TV, phone app and laptop show it today.</p>\n'
       '<div class="rv-states"><button data-state="tv">TV home</button><button data-state="phone">Phone home</button><button data-state="login">Sign in (TV)</button></div>\n'
       f'<div class="rv-state" data-state="tv">{frame(1920, 1080, tv_home("s-now"), key=True, crop="0,0,1300,780")}</div>\n'
       f'<div class="rv-state" data-state="phone">{frame(390, 844, phone_home("s-now"))}</div>\n'
       f'<div class="rv-state" data-state="login">{frame(1920, 1080, tv_login("s-now"))}</div>\n</section>\n')

LOGO_NOTE = "The mark in these frames is 2C (decision 2)."
VIEWS = (NOW
         + look_view("1A", "s-glass", "light", "<b>1A Glasshouse</b> · light Linen behind a faint pane grid; every card framed as a glass pane · ½ day",
                     notes=det("Notes (3)", [LOGO_NOTE, "Section titles get an ink leaf bullet; the header is a white sheet with a hairline.",
                                              "Focus on the TV: an ink ring around the pane."]))
         + look_view("1B", "s-night", "dark", "<b>1B Night garden</b> · dark Linen, bare rounded art, a soft green glow at the bottom · ½ day",
                     notes=det("Notes (4)", [LOGO_NOTE, "TV: titles appear only under the focused card, which lifts with an ink glow; the rest is just art.",
                                              "Phone keeps titles under every card (no focus there).",
                                              "Fireflies: a few still ink dots in the corners; no motion, so nothing distracts during playback."]))
         + look_view("1C", "s-herb", "light", "<b>1C Herbarium</b> · bright paper, numbered serif section titles, art mounted with a printed label · 1 day",
                     notes=det("Notes (3)", [LOGO_NOTE, "Focus on the TV: the whole sheet inverts (the apps' emphasis by inversion).",
                                              "Needs IBM Plex Serif embedded in the CSS for the TV (≈ 50 KB more)."]))
         + mark_view("2A", "glass", "<b>2A Glasshouse</b> · an arched Victorian glasshouse beside a serif wordmark · ½ day",
                     det("Notes (1)", ["Drawn as strokes: thin at small sizes, see the 16 px tile."]))
         + mark_view("2B", "sprout", "<b>2B Sprout</b> · lowercase wordmark; a seedling grows out of the o · ½ day",
                     det("Notes (2)", ["Wordmark first: the icon alone is just the seedling.",
                                       "Could animate (the seedling grows) on the sign-in page only."]))
         + mark_view("2C", "leaf", "<b>2C Leaf-play</b> · a leaf whose cut-out is a play button, beside a sans wordmark · ½ day",
                     det("Notes (2)", ["One filled shape: survives 16 px and the TV's app row.",
                                       "Loading spinner can become the leaf turning (CSS only)."]))
         + scope_view("3A", 1, "<b>3A CSS only</b> · branding settings on the server: CSS with the mark inside, sign-in note, name · ½ day",
                      det("Notes (2)", ["Set declaratively by the existing media setup script, like the other Jellyfin settings.",
                                        "Each person can still switch it off in their own display settings."]))
         + scope_view("3B", 2, "<b>3B + web patch</b> · 3A, plus a patched Jellyfin web package for tab title, tab icon and install icon · +1 day",
                      det("Notes (1)", ["The TV app carries its own copy of the web package, so the TV gains nothing over 3A."]))
         + scope_view("3C", 3, "<b>3C + TV rebuild</b> · 3B, plus the TV app rebuilt with the Greenhouse name and icon · +1 day, then per update",
                      det("Notes (1)", ["Rebuild with the same container builder used to sideload it; redo on every Jellyfin update."])))

APPENDIX = ('<section class="rv-view" id="appendix">\n'
            + det("Design system used", [
                "Kit: <code>design/greenhouse/kit.css</code>, Linen roles, status and chart colours copied from <code>design/tokens/system/tokens.json</code> (build.py fails if they drift).",
                "<b>NEW token</b> <code>inks.greenhouse = linenInk</code> with the light and dark values of the kit's <code>--ink</code> (Chlorophyll) in <code>modules/theme.nix</code>, plus <code>\"greenhouse\"</code> in <code>targets</code> of <code>modules/packages/design-tokens.nix</code> so <code>nix run .#design-tokens</code> writes <code>design/tokens/greenhouse/tokens.css</code>. Contrast: 4.7 / 5.5 / 4.9 : 1 light, 10.6 / 9.4 / 8.0 : 1 dark (ground / sheet / control); add it to checks.design-contrast.",
                "<b>NEW</b>: poster stand-ins pinned to dataPalette light; IBM Plex Serif (1C) as titling face, already proposed in design/design-system.",
                "Now: jellyfin-web stock dark colours, approximate, as <code>--jf-*</code> tokens."])
            + det("What Jellyfin 12.4 can take, per client", [
                "<b>Custom CSS</b> (Dashboard → Branding): loaded by jellyfin-web at start from the server. Reaches the laptop window and any browser, the <b>Jellyfin Android app</b> (it runs the server's web client in a WebView) and the <b>Samsung TV app</b> (jellyfin-tizen bundles jellyfin-web, which still fetches the server's branding CSS; verify once on the TV after setting it). Each user can turn it off under Display → \"Disable server-provided custom CSS\".",
                "<b>The mark</b> goes into the CSS as an inline SVG <code>data:</code> URI on the header logo and sign-in page (how ElegantFin and JellySkin replace the logo), so it reaches the TV without a rebuild.",
                "<b>Fonts</b>: the TV has no IBM Plex; embed Plex Sans (and Arabic) woff2 subsets as <code>data:</code> URIs in the CSS (≈ 60–90 KB), or accept the TV's own sans. Fetching from the internet is not an option (the TV may be offline from it).",
                "<b>Login disclaimer</b> (HTML, Branding): shown under the sign-in form in every jellyfin-web client.",
                "<b>Server name</b> \"Greenhouse\" (General settings): shown in server pickers and the phone app's server list.",
                "<b>Splash screen</b> image (Branding): which clients show it is unverified; not relied on here.",
                "<b>CSS cannot</b>: reorder or add home rows (each user sets row order in Home settings), rename labels like \"Continue watching\" reliably, change the browser tab title or favicon, or change the TV app's name and icon on the Samsung home row.",
                "<b>Patched jellyfin-web</b> (<code>overrideAttrs</code> replacing <code>assets/img</code>, favicon, manifest, title): reaches browsers and the Android app (both load the server's copy); not the TV, which bundles its own.",
                "<b>Rebuilt jellyfin-tizen</b>: app name and launcher icon in its <code>config.xml</code>/icon; rebuild with the docker builder used for the sideload, redo per update."])
            + det("Regions and their limits", [
                "TV layout: 1920×1080, header 104 px, cards 400×225 (continue watching) and 220×330 (posters), 72 px side margin. jellyfin-web's TV layout scales type up; frames follow it.",
                "Phone: 390×844, header 56, cards 240×135 and 112×168.",
                "Long titles clip with an ellipsis; Arabic titles run right to left (واحة الغروب, عنبر الموت)."])
            + det("For engineering", [
                "Write the CSS as a file in the repo, generated from <code>design/tokens/greenhouse/tokens.css</code> + the skin, and push it with the media setup script (<code>/System/Configuration/branding</code>: CustomCss, LoginDisclaimer), idempotently, next to the existing server options.",
                "Target jellyfin-web class names (<code>.skinHeader</code>, <code>.pageTitleWithDefaultLogo</code>, <code>.cardBox</code>, <code>.cardImageContainer</code>, <code>.itemProgressBarForeground</code>, <code>#loginPage</code>, <code>.layout-tv</code>, <code>.card:focus</code>); pin against 12.4 and re-check on each bump.",
                "1B hides card text on the TV via <code>.layout-tv .card:not(:focus-within) .cardText</code>."])
            + "</section>\n")

body = f"<body>\n\n{HEADER}\n\n<main class=\"rv-wrap\">\n{DECIDE}{COMPARE}{VIEWS}{APPENDIX}</main>\n\n{script}\n</body>\n</html>\n"
(here / "greenhouse.html").write_text(head + body)
print("wrote", here / "greenhouse.html")
