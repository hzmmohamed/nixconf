#!/usr/bin/env python3
"""Build design/moss-drawer/moss-drawer.html: round 4 of Moss (drawer, swipes, brightness, search kinds).

Usage: build.py <repo root> <ui-mockups template.html>
Decisions continue Moss's numbering (1-9 live in design/moss/decision.md).
"""
import pathlib
import re
import sys

root = pathlib.Path(sys.argv[1])
tpl = pathlib.Path(sys.argv[2]).read_text()
kit = (root / "design/_kit/paper.css").read_text()

head, rest = tpl.split("<body>", 1)
head = re.sub(r"<title>.*?</title>", "<title>Moss drawer review</title>", head)
head = re.sub(r"(/\* kit:start[\s\S]*?\*/)[\s\S]*?(/\* kit:end \*/)", lambda m: m.group(1) + "\n" + kit + "\n" + m.group(2), head)
# Page-only pieces, built from kit tokens: a settings switch, touch marks, the brightness rail.
EXTRA = """.rv-frame[data-w="390"] { max-width: 390px; }
.app .tog { flex: none; width: 40px; height: 24px; border-radius: var(--radius-pill); border: var(--hairline-w) solid var(--hairline-strong); background: var(--surface-container-low); position: relative; }
.app .tog::after { content: ""; position: absolute; top: 3px; left: 3px; width: 16px; height: 16px; border-radius: 8px; background: var(--fg-faint); }
.app .tog.on { background: var(--inverse-surface); border-color: var(--inverse-surface); }
.app .tog.on::after { left: 19px; background: var(--on-inverse-surface); }
.app .touch { fill: color-mix(in srgb, var(--fg) 12%, transparent); stroke: var(--fg-faint); stroke-width: 1.5; }
.app .arrow { fill: none; stroke: var(--fg-faint); stroke-width: 1.5; stroke-dasharray: 3 5; }
.app .target { outline: 1.5px dashed var(--ink); outline-offset: 2px; border-radius: 4px; }
.app .rail { position: absolute; right: 6px; width: 4px; border-radius: var(--radius-pill); background: var(--hairline); }
.app .rail i { position: absolute; left: 0; right: 0; bottom: 0; border-radius: var(--radius-pill); background: var(--ink); }
.app .letter { font: 500 11px/16px var(--font-ui); color: var(--fg-faint); padding: 12px 24px 2px; }
.app .dname { display: block; width: max-content; min-height: var(--touch); padding: 12px 0; font: 400 18px/24px var(--font-ui); }
.app .dname mark { background: none; color: var(--ink); font-weight: 600; }
.app .dname.sel { background: var(--inverse-surface); color: var(--on-inverse-surface); border-radius: var(--radius-control); padding: 12px 10px; margin-left: -10px; }
.app .dname.sel mark { color: var(--on-inverse-surface); }
/* review:end */"""
head = head.replace("/* review:end */", EXTRA)
script = re.search(r"<script>[\s\S]*</script>", rest).group(0)

# View ids are "v-10A": a bare "#10A" reads as a hex colour to the checker.
# ---------- fragments ----------
SYS = '<div class="sys-bar"><span>09:41</span><span>5G · 78%</span></div>'
PILL = '<div class="sys-pill"></div>'
KBD = ('<div class="kbd"><div>' + "".join(f"<span>{c}</span>" for c in "qwertyuiop") + "</div><div>"
       + "".join(f"<span>{c}</span>" for c in "asdfghjkl") + '</div><div><span class="m">⇧</span>'
       + "".join(f"<span>{c}</span>" for c in "zxcvbnm") + '<span class="m">⌫</span></div>'
       '<div><span class="m">?123</span><span class="w"></span><span class="m">go</span></div></div>')
FAVS = ["Termux", "Grove", "WhatsApp", "YouTube", "Maps", "KeePassDX"]
HINTS = ['<span class="hint">2.4G today</span>', '<span class="hint warn"><b>2</b> waiting</span>']
APPS = ["Calculator", "Calendar", "Camera", "Chrome", "Clock", "Contacts", "Files", "Gallery", "Gmail", "Grove",
        "KDE Connect", "KeePassDX", "Maps", "Messages", "Phone", "Photos", "Play Store", "Pollen", "Prune",
        "Settings", "Signal", "Spotify", "Syncthing", "T3 Code", "Tailscale", "Termux", "WhatsApp", "YouTube"]


def frame(body, key=False, crop=None):
    k = " data-key" if key else ""
    c = f' data-crop="{crop}"' if crop else ""
    return (f'<div class="rv-frame" data-w="390" data-h="844"{k}{c}><div class="app"><div class="scr">'
            + SYS + body + "</div>" + PILL + "</div></div>")


def stack(hints=HINTS, cls=""):
    return (f'<div class="{cls}" style="display:flex;flex-direction:column;align-items:flex-end;gap:4px;padding:16px 24px 0">'
            + "".join(hints) + "</div>")


def favs(targets=False, cls=""):
    t = ' class="target"' if targets else ""
    return (f'<div class="{cls}" style="padding:0 24px">'
            + "".join(f'<span class="fav" style="width:max-content"><span{t}>{n}</span></span>' for n in FAVS) + "</div>")


def prompt(text="Type an app, host or command", focus=False):
    f = " focus" if focus else ""
    return f'<div style="padding:0 16px 40px"><div class="prompt{f}">{text}</div></div>'


def home(box=True, targets=False, diff_favs=False, extra="", hints_cls=""):
    return (stack(cls=hints_cls) + '<div style="flex:1"></div>' + favs(targets, "rv-diff" if diff_favs else "")
            + '<div style="height:24px"></div>' + (prompt() if box else '<div style="height:56px"></div>') + extra)


def az(names, start=0, count=12):
    out, last = "", ""
    for n in names[start:start + count]:
        if n[0] != last:
            out += f'<div class="letter">{n[0]}</div>'
            last = n[0]
        out += f'<div style="padding:0 24px"><span class="dname">{n}</span></div>'
    return out


def search(text, focus=True):
    inner = f'<span>{text}</span><span class="caret"></span>' if focus else text
    return f'<div style="padding:8px 16px"><div class="prompt{" focus" if focus else ""}">{inner}</div></div>'


MA = [("<mark>Ma</mark>ps", True), ("<mark>M</mark>ess<mark>a</mark>ges", False), ("G<mark>ma</mark>il", False)]


def hits(rows):
    return "".join(f'<div style="padding:0 24px"><span class="dname{" sel" if s else ""}">{n}</span></div>' for n, s in rows)


# ---------- Now ----------
def vNow():
    rest_ = frame(stack() + '<div style="flex:1"></div>' + '<div style="padding:0 24px">'
                  + "".join(f'<span class="fav"><span class="target" style="display:block">{n}</span></span>' for n in FAVS)
                  + '</div><div style="height:24px"></div>' + prompt(), key=True)
    return [("rest", "At rest (dashes: what a tap hits)", rest_)]


# ---------- 10: the drawer ----------
def v10A():
    rest_ = frame(home(box=False, targets=True, diff_favs=True))
    drag = frame('<div style="opacity:.35;flex:1;display:flex;flex-direction:column">' + home(box=False) + "</div>"
                 '<div class="sheet rv-diff" style="position:absolute;left:0;right:0;top:470px;bottom:0;overflow:hidden">'
                 '<div class="grab"></div>' + search("Search apps", focus=False) + az(APPS, 0, 6) + "</div>")
    open_ = frame(search("") + '<div class="rv-diff" style="flex:1;overflow:hidden">' + az(APPS, 0, 9) + "</div>" + KBD, key=True)
    typing = frame(search("ma") + '<div style="flex:1;overflow:hidden;padding-top:4px">' + hits(MA) + "</div>" + KBD)
    scrolled = frame(search("Search apps", focus=False) + '<div style="flex:1;overflow:hidden">' + az(APPS, 10, 16) + "</div>")
    return [("rest", "Home", rest_), ("drag", "Swiping up", drag), ("open", "Open", open_), ("typing", "Typing “ma”", typing),
            ("scrolled", "Scrolling (keyboard hides)", scrolled)]


def v10B():
    rest_ = frame(home(box=True, targets=True, diff_favs=True))
    open_ = frame('<div class="rv-diff" style="flex:1;overflow:hidden;display:flex;flex-direction:column;justify-content:flex-end">'
                  + az(APPS, 0, 8) + "</div>" + search("") + KBD, key=True)
    typing = frame('<div style="flex:1;display:flex;flex-direction:column;justify-content:flex-end;padding-bottom:4px">'
                   + hits(list(reversed(MA))) + "</div>" + search("ma") + KBD)
    return [("rest", "Home", rest_), ("open", "Open", open_), ("typing", "Typing “ma”", typing)]


# ---------- 11: devices ----------
HOSTS = [("wildflower", "this phone", "tailnet on · 2.4G today"), ("butternut", "desk", "up · 2 waiting"),
         ("peacelily", "AI server", "up · models cold"), ("maple", "headless", "up"), ("fern", "cloud", "stopped")]


def sheet():
    rows = "".join(f'<div class="row" style="flex-direction:column;align-items:flex-start;gap:2px;padding-top:8px;padding-bottom:8px">'
                   f'<span class="name">{n} <span class="t-body-s faint">{r}</span></span><span class="t-body-m muted">{s}</span></div>'
                   for n, r, s in HOSTS)
    return ('<div style="flex:1"></div><div class="sheet" style="padding-bottom:40px"><div class="grab"></div>'
            '<div class="sect">Devices</div>' + rows + "</div>")


def v11A():
    tap = ('<svg width="390" height="844" style="position:absolute;inset:0;pointer-events:none">'
           '<circle class="touch" cx="330" cy="58" r="22"/></svg>')
    rest_ = frame(home(box=False, hints_cls="rv-diff", extra=tap), key=True, crop="0,0,390,240")
    return [("tap", "Tap a hint", rest_), ("sheet", "Devices", frame(sheet()))]


def v11B():
    zone = ('<svg width="390" height="844" style="position:absolute;inset:0;pointer-events:none">'
            '<rect x="220" y="40" width="160" height="70" rx="8" class="arrow"/>'
            '<circle class="touch" cx="320" cy="60" r="22"/><path class="arrow" d="M320 84 L320 170 M310 160 L320 172 L330 160"/></svg>')
    rest_ = frame(home(box=False, hints_cls="rv-diff", extra=zone), key=True, crop="0,0,390,240")
    return [("pull", "Pull down on the hints", rest_), ("sheet", "Devices", frame(sheet()))]


# ---------- 12: brightness ----------
def rail(pct, top=140, bottom=700):
    h = bottom - top
    return (f'<div class="rail rv-diff" style="top:{top}px;height:{h}px"><i style="height:{pct}%"></i></div>')


def v12A():
    fingers = ('<svg width="390" height="844" style="position:absolute;inset:0;pointer-events:none">'
               '<circle class="touch" cx="160" cy="430" r="24"/><circle class="touch" cx="225" cy="445" r="24"/>'
               '<path class="arrow" d="M192 400 L192 300 M182 312 L192 300 L202 312"/></svg>')
    lvl = '<div style="position:absolute;left:0;right:0;top:240px;text-align:center"><span class="toast">Brightness 70%</span></div>'
    drag = frame('<div style="opacity:.6;flex:1;display:flex;flex-direction:column">' + home(box=False) + "</div>"
                 + rail(70) + fingers + lvl, key=True)
    top = frame('<div style="opacity:.6;flex:1;display:flex;flex-direction:column">' + home(box=False) + "</div>" + rail(100)
                + '<div style="position:absolute;left:0;right:0;top:240px;text-align:center"><span class="toast">Brightness max</span></div>')
    return [("drag", "Two fingers, slide up", drag), ("max", "Flicked: max", top)]


def v12B():
    sun = ('<svg class="gest rv-diff" width="390" height="844" style="position:absolute;inset:0;pointer-events:none">'
           '<path d="M120 520 L170 380 L220 520 L270 380"/></svg>'
           '<div style="position:absolute;left:0;right:0;top:560px;text-align:center"><span class="toast">Brightness max · draw again to undo</span></div>')
    return [("draw", "Draw the sun shape", frame(home(box=False) + sun, key=True))]


def v12C():
    hold = ('<svg width="390" height="844" style="position:absolute;inset:0;pointer-events:none">'
            '<circle class="touch" cx="195" cy="470" r="30"/><path class="arrow" d="M195 436 L195 330 M185 342 L195 330 L205 342"/></svg>'
            '<div style="position:absolute;left:0;right:0;top:240px;text-align:center"><span class="toast">Brightness 40%</span></div>')
    return [("hold", "Hold, then slide", frame('<div style="opacity:.6;flex:1;display:flex;flex-direction:column">'
                                                 + home(box=False) + "</div>" + rail(40) + hold, key=True))]


# ---------- 13: what search shows ----------
KINDS = [("Apps", "Installed apps. Always on.", True, True),
         ("App shortcuts", "Actions apps offer, like “New chat” in Signal.", False, True),
         ("Devices", "Your hosts by name: status and ssh.", False, True),
         ("Commands", "Typed aliases: ssh b, t3, d, kp, ph, photos…", False, True),
         ("Remote actions", "Run on butternut: caffeine b, server b, play b. Exact alias only.", False, True)]


def settings(col):
    rows = ""
    for name, expl, a, b in KINDS:
        on = (a, b)[col]
        rows += (f'<div class="row" style="align-items:center;padding-top:10px;padding-bottom:10px">'
                 f'<div style="flex:1"><div class="t-body-l">{name}</div><div class="t-body-s muted">{expl}</div></div>'
                 f'<span class="tog{" on" if on else ""}"></span></div>')
    return frame('<div class="t-title-l" style="padding:16px 16px 4px">Settings</div>'
                 '<div class="sect">Search shows</div><div class="rv-diff">' + rows + "</div>"
                 '<div class="t-body-s faint" style="padding:12px 16px">The A–Z list is always apps only; the others appear once you type.</div>',
                 key=True, crop="0,0,390,560")


VARIANTS = [
    ("Now", "Now", None, "type box at the bottom; tap targets span the full width", "—", vNow),
    ("10A", "Top drawer", "10", "swipe up anywhere: A–Z list slides up, search on top", "3 days", v10A),
    ("10B", "Bottom drawer", "10", "the type box stays; swipe up grows it into the A–Z list", "2½ days", v10B),
    ("11A", "Tap a hint", "11", "devices open from any hint, or by typing dev", "½ day", v11A),
    ("11B", "Pull on hints", "11", "pull down on the hint column; elsewhere opens notifications", "1 day", v11B),
    ("12A", "Two-finger slide", "12", "two fingers up or down anywhere; flick for max", "1½ days", v12A),
    ("12B", "Sun shape", "12", "a built-in drawn zigzag sets max; again restores", "1 day", v12B),
    ("12C", "Hold and slide", "12", "hold empty space, then slide up or down", "1½ days", v12C),
    ("13A", "Apps first", "13", "only apps on at first; switch the others on", "1 day", lambda: [("s", "Settings", settings(0))]),
    ("13B", "All on", "13", "everything on as today; switch off what you don't use", "1 day", lambda: [("s", "Settings", settings(1))]),
]
REC = {"10A", "11A", "12A", "13A", "14B"}

NOTES = {
    "10A": '<details><summary>Notes (4)</summary><ul class="rv-notes"><li>The list follows your finger and settles with a soft spring; a short flick opens it. A swipe down, Back or Home closes it.</li><li>The keyboard comes up with it; scrolling the list hides the keyboard.</li><li>Best match on top, inverted; Go opens it.</li><li>Dashes show the tap area: the name only, so the rest of each line takes swipes.</li></ul></details>',
    "10B": '<details><summary>Notes (2)</summary><ul class="rv-notes"><li>A at the top, best match just above the box: nearest the thumb.</li><li>The box stays on home and takes room from gestures at the bottom.</li></ul></details>',
    "11A": '<details><summary>Notes (2)</summary><ul class="rv-notes"><li>Today\'s GB is always shown, so there is always a hint to tap.</li><li>Long-press a hint still opens what it is about.</li></ul></details>',
    "12A": '<details><summary>Notes (4)</summary><ul class="rv-notes"><li>Works with the screen unreadable: anywhere on home, no target to find.</li><li>A thin rail on the right edge shows the level only while you slide; a tick at max.</li><li>Moving it turns auto-brightness off; two-finger double tap turns it back on.</li><li>Needs “Modify system settings” once (Settings asks; Moss explains).</li></ul></details>',
    "12B": '<details><summary>Notes (1)</summary><ul class="rv-notes"><li>Only max and back: no in-between level.</li></ul></details>',
    "12C": '<details><summary>Notes (1)</summary><ul class="rv-notes"><li>Long-press opens Settings today; that would move.</li></ul></details>',
}

views = ""
for vid, name, dec, idea, cost, fn in VARIANTS:
    states = fn()
    btns = "".join(f'<button data-state="{s}">{lbl}</button>' for s, lbl, _ in states) if len(states) > 1 else ""
    body = "".join(f'<div class="rv-state" data-state="{s}">{f}</div>' for s, _, f in states)
    d = f' data-decision="{dec}"' if dec else ' data-decision="10"'
    views += (f'<section class="rv-view" id="v-{vid}"{d}>\n<p class="rv-lede"><b>{vid if vid != "Now" else ""} {name}</b> · {idea} · {cost}</p>\n'
              + (f'<div class="rv-states">{btns}</div>\n' if btns else "") + body + "\n" + NOTES.get(vid, "") + "</section>\n")

nav = '<a href="#decide">Decide</a><a href="#compare">Compare</a>' + "".join(
    f'<a href="#v-{v}"{" class=\"rec\"" if v in REC else ""}>{v if v != "Now" else ""} {n}</a>'.replace("> ", ">") for v, n, *_ in VARIANTS) + '<a href="#appendix">Appendix</a>'

P = lambda t: f'<span class="rv-principle">{t}</span>'


def q(n, title, opts, why, details):
    o = ""
    for vid, label, cost in opts:
        rec = vid in REC
        val = vid[len(str(n)):]
        o += (f'<label{" class=\"rec\"" if rec else ""}><input type="radio" name="q{n}" value="{val}">'
              f'<span><b>{vid}</b> {label} <small>· {cost}</small></span>' + ('<span class="rv-tag">Recommended</span>' if rec else "") + "</label>")
    return (f'<article class="rv-q" data-q="{n}" data-status="open"><h3><b>{n}</b>{title}</h3><div class="rv-opts">{o}</div>'
            f'<p class="rv-why" data-why>{why}</p><details><summary>What it gives up, and why not the others</summary><ul class="rv-notes">{details}</ul></details></article>\n')


decide = (
    '<section class="rv-view" id="decide">\n<p class="rv-lede">Moss, round 4: an Olauncher-style drawer, swipe down for notifications, '
    'name-only tap targets, brightness from home, and switches for what search shows. Decisions 1–9 are settled in the first Moss page.</p>\n'
    + q(10, "Where does the drawer's search sit?",
        [("10A", "Top drawer", "3 d"), ("10B", "Bottom drawer", "2½ d")],
        "<b>Why 10A:</b> what you asked for, and home loses the box, so the whole screen takes swipes and shapes. " + P("One focal point per screen"),
        "<li><b>10A gives up:</b> the search field is far from the thumb; you type rather than tap it, so it rarely matters.</li>"
        "<li><b>Not 10B:</b> the box stays on home and the bottom strip stops taking gestures.</li>")
    + q(11, "Swipe down now opens notifications. Where do the devices go?",
        [("11A", "Tap a hint", "½ d"), ("11B", "Pull on hints", "1 d")],
        "<b>Why 11A:</b> one swipe-down meaning everywhere; a hint is always on screen to tap. " + P("Consistency") + P("Error prevention"),
        "<li><b>11A gives up:</b> no gesture for devices; it is a tap (or typing dev).</li>"
        "<li><b>Not 11B:</b> the same swipe does two things by where it starts; a near-miss opens the wrong one.</li>")
    + q(12, "How do you change brightness from home?",
        [("12A", "Two-finger slide", "1½ d"), ("12B", "Sun shape", "1 d"), ("12C", "Hold and slide", "1½ d")],
        "<b>Why 12A:</b> works blind in the sun: anywhere on home, no target, and nothing on screen until you use it. " + P("Fitts's law") + P("Progressive disclosure"),
        "<li><b>12A gives up:</b> a two-finger gesture to learn; nothing on screen hints at it.</li>"
        "<li><b>Not 12B:</b> drawing a shape blind can miss, and it only does max or back.</li>"
        "<li><b>Not 12C:</b> long-press is Settings today, and a hold is slow when you can't see.</li>"
        "<li>All three also get a <code>sun</code> command, so a drawn shape can bind it too.</li>")
    + q(13, "What does search show at first?",
        [("13A", "Apps first", "1 d"), ("13B", "All on", "1 d")],
        "<b>Why 13A:</b> you said apps first; each other kind is one switch, explained, when you want it. " + P("Hick's law"),
        "<li><b>13A gives up:</b> ssh b, t3 and the rest stop matching until you switch Commands on.</li>"
        "<li><b>Not 13B:</b> keeps the mixed results you found confusing.</li>"
        "<li><b>T3 Code twice:</b> the <i>command</i> is the t3 link from the fleet list, opened in the browser; the <i>app</i> is the installed web app on the phone. Both open the same T3 server on butternut; nothing runs from the phone.</li>")
    + q(14, "KeePass and file search: try them now?",
        [("14A", "Park both", "—"), ("14B", "Try after the drawer", "2 d")],
        "<b>Why 14B:</b> you want to judge them in use; each sits behind its own switch, easy to drop. " + P("Reversible experiment"),
        "<li><b>Files:</b> names in folders you pick (your Syncthing folders); needs Android's “All files access”. Opens in the default app.</li>"
        "<li><b>KeePass:</b> Moss shouldn't hold the master password, so no entry search inside Moss. Instead <code>kp gmail</code> opens KeePassDX searching “gmail”, if KeePassDX accepts that (checked first).</li>"
        "<li><b>14A:</b> a backlog note only.</li>")
    + '<details><summary>Already decided (from your message)</summary><ul class="rv-notes">'
    '<li>Swipe up anywhere opens the drawer; it follows the finger and settles smoothly (respects Android\'s reduced-motion setting).</li>'
    '<li>Swipe down anywhere opens the notification shade.</li>'
    '<li>On home and in the drawer, only an app\'s name is the tap target; the rest of the line takes swipes.</li>'
    '<li>Drawn shapes, double-tap to lock and long-press for Settings stay. A shape that is just a vertical line can\'t be recorded any more (it reads as a swipe).</li></ul></details>\n'
    '<div class="rv-answer"><output id="rv-answer">Pick above, then paste this in the chat</output><button id="rv-copy">Copy</button></div>\n</section>\n')


def matrix(cols, rows):
    h = "<thead><tr><th></th>" + "".join(f'<th{" class=\"rec\"" if c in REC else ""}>{c}{" ★" if c in REC else ""}</th>' for c in cols) + "</tr></thead>"
    b = "".join("<tr><th>" + r[0] + "</th>" + "".join(f'<td class="{c}">{t}</td>' if c else f"<td>{t}</td>" for t, c in r[1:]) + "</tr>" for r in rows)
    return f'<div class="rv-scroll"><table class="rv-matrix">{h}<tbody>{b}</tbody></table></div>'


compare = ('<section class="rv-view" id="compare">\n<h2>10 · Drawer</h2><div class="rv-strip" data-strip="10"></div>'
           + matrix(["Now", "10A", "10B"], [
               ["Home room for swipes", ("Box takes the bottom", ""), ("Whole screen", "best"), ("Box takes the bottom", "worst")],
               ["Browse all apps", ("No", "worst"), ("A–Z, top down", "best"), ("A–Z, bottom up", "")],
               ["Search near the thumb", ("Yes", "best"), ("No, top", "worst"), ("Yes", "best")],
               ["Like Olauncher", ("No", ""), ("Yes", "best"), ("Partly", "")]])
           + '<h2>11 · Devices</h2><div class="rv-strip" data-strip="11"></div>'
           + matrix(["11A", "11B"], [
               ["One meaning per swipe", ("Yes", "best"), ("No, by start point", "worst")],
               ["Reach", ("Tap, top right", ""), ("Pull, top right", "")],
               ["Cost", ("½ day", "best"), ("1 day", "")]])
           + '<h2>12 · Brightness</h2><div class="rv-strip" data-strip="12"></div>'
           + matrix(["12A", "12B", "12C"], [
               ["Works without seeing", ("Yes, anywhere", "best"), ("Mostly; shapes can miss", ""), ("Yes, but slow", "")],
               ["Any level", ("Yes", "best"), ("Max or back only", "worst"), ("Yes", "best")],
               ["Clashes with today's gestures", ("None", "best"), ("None", "best"), ("Moves Settings", "worst")],
               ["Cost", ("1½ days", ""), ("1 day", "best"), ("1½ days", "")]])
           + '<h2>13 · Search shows</h2><div class="rv-strip" data-strip="13"></div>'
           + matrix(["13A", "13B"], [
               ["Results at first", ("Apps only", "best"), ("Mixed, as today", "worst")],
               ["Commands work at once", ("After one switch", "worst"), ("Yes", "best")]])
           + "</section>\n")

appendix = ('<section class="rv-view" id="appendix">\n'
            '<details><summary>Design system used</summary><p class="rv-notes">design/_kit/paper.css, unchanged (the phone apps\' paper system). '
            'Page-only helpers built from its tokens: settings switch (.tog), touch marks, the brightness rail. Proposed for the app: the switch, the rail.</p></details>\n'
            '<details><summary>For engineering</summary><ul class="rv-notes">'
            '<li>Notifications: StatusBarManager.expandNotificationsPanel via reflection with the normal EXPAND_STATUS_BAR permission, as Olauncher does; test on HyperOS.</li>'
            '<li>Brightness: Settings.System.SCREEN_BRIGHTNESS with WRITE_SETTINGS (Settings.ACTION_MANAGE_WRITE_SETTINGS); set mode to manual. HyperOS may use a range above 255: read the max from the device, verify on the phone.</li>'
            '<li>Drawer: one AnchoredDraggable state shared by the swipe and the list; spring settle; scroll at top + drag down closes.</li>'
            '<li>Gesture canvas: a fast, mostly straight vertical stroke is a swipe (up: drawer, down: shade); two pointers: brightness; everything else goes to the shape recogniser.</li>'
            '<li>Search kinds: a Prefs set; Rank filters by Kind before scoring. Defaults per decision 13.</li>'
            '<li>Files (14B): MediaStore/DocumentFile name index of picked folders, refreshed when the drawer opens; MANAGE_EXTERNAL_STORAGE. KeePassDX search intent: verify before building.</li></ul></details>\n'
            "</section>\n")

top = ('<header class="rv-top"><div class="rv-wrap"><div class="rv-title"><h1>Moss: drawer and gestures</h1>'
       '<span>Round 4 · 5 decisions open · design system: design/_kit/paper.css</span></div>'
       f'<nav class="rv-nav">{nav}</nav></div></header>\n')

page = head + "<body>\n" + top + '<main class="rv-wrap">\n' + decide + compare + views + appendix + "</main>\n" + script + "\n</body>\n</html>\n"
out = root / "design/moss-drawer/moss-drawer.html"
out.write_text(page)
print(out, len(page) // 1024, "KB")
