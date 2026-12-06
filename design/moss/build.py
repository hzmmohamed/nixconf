#!/usr/bin/env python3
"""Build design/moss/moss.html from the ui-mockups template, the paper kit and the frames below."""
import pathlib
import re
import sys

root = pathlib.Path(sys.argv[1])
tpl = pathlib.Path(sys.argv[2]).read_text()
kit = (root / "design/_kit/paper.css").read_text()

head, rest = tpl.split("<body>", 1)
head = head.replace("FEATURE — design review, round 2", "Moss launcher — design review, round 2")
head = re.sub(r"(/\* kit:start[\s\S]*?\*/)[\s\S]*?(/\* kit:end \*/)", lambda m: m.group(1) + "\n" + kit + "\n" + m.group(2), head)
head = head.replace("/* review:end */", ".rv-frame[data-w=\"390\"] { max-width: 390px; }\n/* review:end */")
script = re.search(r"<script>[\s\S]*</script>", rest).group(0)

# ---------- fragments ----------
SYS = '<div class="sys-bar"><span>09:41</span><span>5G · 78%</span></div>'
PILL = '<div class="sys-pill"></div>'
KBD = ('<div class="kbd"><div>' + "".join(f"<span>{c}</span>" for c in "qwertyuiop") + "</div><div>"
       + "".join(f"<span>{c}</span>" for c in "asdfghjkl") + '</div><div><span class="m">⇧</span>'
       + "".join(f"<span>{c}</span>" for c in "zxcvbnm") + '<span class="m">⌫</span></div>'
       '<div><span class="m">?123</span><span class="w"></span><span class="m">go</span></div></div>')

FAVS = ["Termux", "Grove", "WhatsApp", "YouTube", "Maps", "KeePassDX"]


def favs(names=FAVS, pad="0 24px"):
    return f'<div style="padding:{pad}">' + "".join(f'<span class="fav">{n}</span>' for n in names) + "</div>"


# hint sets: quiet = all fine; busy = three things matter
QUIET = ['<span class="hint">2.4G today</span>']
BUSY = ['<span class="hint">2.4G today</span>',
        '<span class="hint warn"><b>butternut</b> relay</span>',
        '<span class="hint warn"><b>2</b> waiting</span>',
        '<span class="hint err"><b>butternut</b> on battery 64%</span>']


def stack(hints, align="start", extra=""):
    return (f'<div class="rv-diff" style="display:flex;flex-direction:column;align-items:flex-{"end" if align=="end" else "start"};'
            f'gap:4px;padding:16px 24px 0;{extra}">' + "".join(hints) + "</div>")


def line(hints):
    sep = ' <span class="hint faint">·</span> '
    return ('<div class="rv-diff" style="padding:16px 24px 0;white-space:normal;line-height:22px">'
            + sep.join(hints) + "</div>")


def frame(body, key=False, crop=None, cls=""):
    k = " data-key" if key else ""
    c = f' data-crop="{crop}"' if crop else ""
    return (f'<div class="rv-frame" data-w="390" data-h="844"{k}{c}><div class="app {cls}"><div class="scr">'
            + SYS + body + "</div>" + PILL + "</div></div>")


def prompt_rest(text="Type an app, host or command"):
    return f'<div style="padding:0 16px 40px"><div class="prompt">{text}</div></div>'


def results(query, rows):
    out = '<div style="flex:1;display:flex;flex-direction:column;justify-content:flex-end;padding-bottom:8px">'
    for i, (name, alias, kind) in enumerate(rows):
        sel = " sel" if i == len(rows) - 1 else ""
        a = f'<span class="alias">{alias}</span>' if alias else ""
        out += f'<div class="row{sel}"><span class="name">{name}</span>{a}<span class="kind">{kind}</span></div>'
    out += "</div>"
    out += (f'<div style="padding:0 16px 8px"><div class="prompt focus"><span>{query}</span>'
            '<span class="caret"></span></div></div>')
    return out


SS_ROWS = [("Settings", "", "app"), ("<mark>s</mark>sh peacelily", "ssh p", "Termux"),
           ("<mark>s</mark>sh butternut", "ssh b", "Termux")]
SS_ROWS = [("<mark>S</mark>ignal", "", "app"), ("<mark>ss</mark>h peacelily", "ssh p", "Termux"),
           ("<mark>ss</mark>h butternut", "ssh b", "Termux")]


def typing(cls="", query="ss", rows=SS_ROWS, hints=QUIET):
    return frame(stack(hints).replace(' class="rv-diff"', "") + results(query, rows) + KBD, cls=cls)


# ---------- variants ----------
def v1A():
    rest_ = frame(stack(BUSY).replace(' class="rv-diff"', "") + '<div style="flex:1"></div>' + favs()
                  + '<div style="height:24px"></div>' + prompt_rest(), key=True)
    quiet = frame(stack(QUIET).replace(' class="rv-diff"', "") + '<div style="flex:1"></div>' + favs()
                  + '<div style="height:24px"></div>' + prompt_rest())
    dark = frame(stack(BUSY).replace(' class="rv-diff"', "") + '<div style="flex:1"></div>' + favs()
                 + '<div style="height:24px"></div>' + prompt_rest(), cls="dark")
    return [("rest", "At rest", rest_), ("quiet", "All fine", quiet), ("typing", "Typing", typing()),
            ("dark", "Dark", dark)]


def v1B():
    body = (stack(BUSY).replace(' class="rv-diff"', "")
            + '<div class="rv-diff" style="flex:1;display:flex;flex-direction:column;justify-content:flex-end;padding-bottom:8px">'
            + "".join(f'<div class="row"><span class="name">{n}</span><span class="kind">favourite</span></div>' for n in FAVS[:5])
            + '</div><div style="padding:0 16px 8px"><div class="prompt focus"><span class="caret"></span>'
            '<span>&nbsp;Type an app, host or command</span></div></div>' + KBD)
    return [("rest", "At rest", frame(body, key=True)), ("typing", "Typing", typing())]


def v1C():
    body = ('<div class="rv-diff" style="padding:56px 24px 0"><div class="t-display">09:41</div>'
            '<div class="t-body-l muted">Sunday 6 December</div></div>'
            + stack(BUSY).replace(' class="rv-diff"', "").replace("padding:16px", "padding:12px")
            + '<div style="flex:1"></div>' + favs() + '<div style="height:24px"></div>'
            '<div class="t-body-s faint" style="text-align:center;padding-bottom:44px">swipe up to type</div>')
    return [("rest", "At rest", frame(body, key=True)), ("typing", "Typing", typing())]


def v1D():
    clock = ('<div class="rv-diff" style="position:absolute;left:24px;top:48px">'
             '<div class="t-headline">09:41</div><div class="t-body-m muted">Sun 6 Dec</div></div>')
    day = frame('<div style="position:relative">' + clock + stack(BUSY, align="end").replace(' class="rv-diff"', "") + '</div>'
                + '<div style="flex:1"></div>' + favs() + '<div style="height:24px"></div>' + prompt_rest(), key=True)
    eve = frame(stack(BUSY, align="end").replace(' class="rv-diff"', "") + '<div style="flex:1"></div>' + favs()
                + '<div style="height:24px"></div>' + prompt_rest())
    return [("day", "During set hours", day), ("evening", "Outside them", eve)]


def home_with(hint_block):
    return frame(SYS_STRIP(hint_block) + '<div style="flex:1"></div>' + favs() + '<div style="height:24px"></div>'
                 + prompt_rest(), key=True, crop="0,0,390,200")


def SYS_STRIP(x):
    return x


def v2A():
    return [("rest", "At rest", home_with(stack(BUSY)))]


def v2B():
    return [("rest", "At rest", home_with(stack(BUSY, align="end")))]


def v2C():
    return [("rest", "At rest", home_with(line(BUSY)))]


HOSTS = [
    ("wildflower", "this phone", [("", "tailnet on"), ("", "2.4G today, on pace")]),
    ("butternut", "desk", [("warn", "relay"), ("err", "on battery 64%"), ("warn", "2 waiting")]),
    ("peacelily", "AI server", [("", "up"), ("faint", "models cold")]),
    ("maple", "headless", [("", "up")]),
    ("hazel", "laptop", [("faint", "offline since 29 Nov")]),
    ("fern", "cloud", [("faint", "stopped")]),
]


def host_rows(hosts=HOSTS):
    out = ""
    for name, role, bits in hosts:
        b = '<span class="faint"> · </span>'.join(f'<span class="{c}">{t}</span>' for c, t in bits)
        out += (f'<div class="row" style="align-items:flex-start;padding-top:8px;padding-bottom:8px;flex-direction:column;gap:2px">'
                f'<span class="name">{name} <span class="t-body-s faint">{role}</span></span>'
                f'<span class="t-body-m muted">{b}</span></div>')
    return out


def v3A():
    body = ('<div style="flex:1"></div><div class="sheet rv-diff" style="padding-bottom:40px"><div class="grab"></div>'
            '<div class="sect">Devices</div>' + host_rows()
            + '<div class="t-body-s faint" style="padding:8px 16px 0">Checked 09:41 · tap a device for ssh and its pages</div></div>')
    return [("open", "Pulled down", frame(body, key=True))]


def v3B():
    rows = [("<mark>pea</mark>celily", "", "device"), ("ssh <mark>pea</mark>celily", "ssh p", "Termux")]
    body = (stack(QUIET).replace(' class="rv-diff"', "")
            + '<div style="flex:1;display:flex;flex-direction:column;justify-content:flex-end;padding-bottom:8px">'
            '<div class="card rv-diff" style="margin:0 16px 8px;padding:12px 16px">'
            '<div class="t-title-m">peacelily <span class="t-body-s faint">AI server</span></div>'
            '<div class="t-body-m muted">up <span class="faint">·</span> <span class="faint">models cold</span></div>'
            '<div class="t-body-s faint" style="margin-top:6px">T3 · Immich · LibreChat · Grafana</div></div>'
            + "".join(f'<div class="row{" sel" if i else ""}"><span class="name">{n}</span>'
                      + (f'<span class="alias">{a}</span>' if a else "") + f'<span class="kind">{k}</span></div>'
                      for i, (n, a, k) in enumerate(rows))
            + '</div><div style="padding:0 16px 8px"><div class="prompt focus"><span>pea</span><span class="caret"></span></div></div>'
            + KBD)
    return [("typing", "Typing a host", frame(body, key=True))]


Y = "M150 300 L195 380 M240 300 L195 380 L195 470"


def v4A():
    draw = ('<div class="faint" style="flex:1;position:relative">'
            '<svg class="gest rv-diff" width="390" height="560" style="position:absolute;inset:0">'
            f'<path d="{Y}"/></svg>'
            '<div style="position:absolute;left:0;right:0;top:470px;text-align:center"><span class="toast">Y · YouTube</span></div></div>')
    rest_ = frame(stack(QUIET).replace(' class="rv-diff"', "") + draw + '<div style="height:84px"></div>', key=True)
    binds = [("Y", "YouTube"), ("S", "ssh butternut"), ("G", "Grove: record"), ("M", "Maps"), ("~", "Spotify on butternut: play/pause"), ("↓↓", "lock screen")]
    lst = ('<div class="t-title-l" style="padding:16px 16px 4px">Gestures</div>'
           '<div class="t-body-m muted" style="padding:0 16px 8px">Draw in the middle of home. Edges stay MIUI\'s.</div>'
           + "".join(f'<div class="row"><span class="t-mono ink" style="width:32px">{g}</span><span class="name">{n}</span></div>'
                     for g, n in binds)
           + '<div class="row"><span class="t-mono faint" style="width:32px">+</span><span class="name muted">Draw a new gesture</span></div>')
    return [("draw", "Drawing", rest_), ("list", "Settings", frame(lst))]


def v4B():
    cx, cy, r = 195, 330, 120
    labels = ["YouTube", "Grove", "ssh b", "Maps", "Termux", "KeePassDX", "WhatsApp", "Spotify"]
    import math
    spokes, names = "", ""
    for i, n in enumerate(labels):
        a = -math.pi / 2 + i * math.pi / 4
        x, y = cx + r * math.cos(a), cy + r * math.sin(a)
        bold = ' style="font-weight:600;color:var(--ink)"' if i == 0 else ""
        names += (f'<div class="t-body-m" style="position:absolute;left:{x-50:.0f}px;top:{y-10:.0f}px;width:100px;text-align:center">'
                  f'<span{bold}>{n}</span></div>')
    ring = (f'<svg class="gest" width="390" height="560" style="position:absolute;inset:0">'
            f'<circle cx="{cx}" cy="{cy}" r="{r}" style="fill:none;stroke:var(--hairline);stroke-width:1"/>'
            f'<path d="M{cx} {cy} L{cx} {cy-r+18}"/></svg>')
    body = (stack(QUIET).replace(' class="rv-diff"', "")
            + f'<div class="rv-diff" style="flex:1;position:relative">{ring}{names}</div>'
            '<div class="t-body-s faint" style="text-align:center;padding-bottom:44px">hold, slide toward a name, let go</div>')
    return [("hold", "Hold and slide", frame(body, key=True))]


def v5(cls):
    return [("typing", "Typing", typing(cls=cls, hints=BUSY[:2]).replace('data-w="390"', 'data-w="390" data-key data-crop="0,380,390,170"', 1))]


VARIANTS = [
    ("1A", "Quiet page", "1", "hints, favourites and the type box; tap or swipe up to type", "4 days", v1A),
    ("1B", "Prompt", "1", "home opens with the keyboard up, like Super+Space", "3 days", v1B),
    ("1C", "Clock page", "1", "a big clock with hints under it; swipe up to type", "4 days", v1C),
    ("1D", "Quiet page + day clock", "1", "1A with 2B's hints; a small clock top-left during set hours only", "4½ days", v1D),
    ("2A", "Stack", "2", "one hint per line, top start, read like a list", "½ day", v2A),
    ("2B", "Edge stack", "2", "one per line against the end edge, like the desktop bar", "½ day", v2B),
    ("2C", "One line", "2", "hints as one sentence joined by dots", "½ day", v2C),
    ("3A", "Pull-down sheet", "3", "pull down on home for every device, fine ones too", "2 days", v3A),
    ("3B", "In search", "3", "type a host's name to see its status card", "1 day", v3B),
    ("4A", "Drawn shapes", "4", "draw a letter anywhere mid-screen; any shape works", "3 days", v4A),
    ("4B", "Hold and slide", "4", "hold anywhere, eight names ring the finger, slide to one", "2 days", v4B),
    ("5A", "Teal ink", "5", "caret, matched letters and gesture trail in teal", "—", lambda: v5("ink-teal")),
    ("5B", "Green ink", "5", "Grove's green: one ink across the phone apps", "—", lambda: v5("ink-moss")),
    ("5C", "No ink", "5", "everything in text colour; status hues only", "—", lambda: v5("ink-none")),
]
REC = {"1D", "2B", "3A", "4A", "5A"}
PICKED = {"1": "D", "2": "B", "3": "A", "4": "A", "5": "A"}

NOTES = {
    "1A": '<details><summary>Notes (3)</summary><ul class="rv-notes"><li>Home press shows this page; the keyboard opens on a tap on the type box or a swipe up from the middle.</li><li>The middle of the screen stays free for gestures.</li><li>"All fine": only today\'s GB is left; nothing else asks for attention.</li></ul></details>',
    "1B": '<details><summary>Notes (2)</summary><ul class="rv-notes"><li>Gestures work only after the keyboard is swiped away: the keyboard covers the drawing area.</li><li>With the keyboard up, favourites sit just above it, as vicinae shows them on an empty query.</li></ul></details>',
    "1C": '<details><summary>Notes (1)</summary><ul class="rv-notes"><li>The clock repeats the status bar; it costs the top third of the screen.</li></ul></details>',
    "3A": '<details><summary>Notes (2)</summary><ul class="rv-notes"><li>A pull-down from the middle; MIUI\'s notification shade keeps the top edge.</li><li>Fine values in text colour, costly ones in warning, failures in error, absent ones faint.</li></ul></details>',
    "4A": '<details><summary>Notes (3)</summary><ul class="rv-notes"><li>Shapes are recorded once in settings (draw it twice) and matched on the phone.</li><li>A double stroke down locks the screen.</li><li>Gestures can bind apps or any command from search (ssh, Grove record, Spotify).</li></ul></details>',
    "4B": '<details><summary>Notes (1)</summary><ul class="rv-notes"><li>Eight slots at most; reliable with no drawing skill.</li></ul></details>',
}

views = ""
for vid, name, dec, idea, cost, fn in VARIANTS:
    states = fn()
    btns = "".join(f'<button data-state="{s}">{lbl}</button>' for s, lbl, _ in states) if len(states) > 1 else ""
    body = "".join(f'<div class="rv-state" data-state="{s}">{f}</div>' for s, _, f in states)
    views += (f'<section class="rv-view" id="{vid}" data-decision="{dec}">\n'
              f'<p class="rv-lede"><b>{vid} {name}</b> · {idea} · {cost}</p>\n'
              + (f'<div class="rv-states">{btns}</div>\n' if btns else "") + body + "\n"
              + NOTES.get(vid, "") + "</section>\n")

nav = '<a href="#decide">Decide</a><a href="#compare">Compare</a>' + "".join(
    f'<a href="#{v}"{" class=\"rec\"" if v in REC else ""}>{v} {n}</a>' for v, n, *_ in VARIANTS) + '<a href="#appendix">Appendix</a>'


def q(n, title, opts, why, details):
    st = "decided" if str(n) in PICKED else "open"
    o = ""
    for vid, label, cost in opts:
        rec = vid in REC
        chk = " checked" if PICKED.get(str(n)) == vid[-1] else ""
        o += (f'<label{" class=\"rec\"" if rec else ""}><input type="radio" name="q{n}" value="{vid[-1]}"{chk}>'
              f'<span><b>{vid}</b> {label} <small>· {cost}</small></span>'
              + ('<span class="rv-tag">Recommended</span>' if rec else "") + "</label>")
    return (f'<article class="rv-q" data-q="{n}" data-status="{st}"><h3><b>{n}</b>{title}</h3>'
            f'<div class="rv-opts">{o}</div><p class="rv-why" data-why>{why}</p>'
            f'<details><summary>What it gives up, and why not the others</summary><ul class="rv-notes">{details}</ul></details></article>\n')


P = lambda t: f'<span class="rv-principle">{t}</span>'
decide = (
    '<section class="rv-view" id="decide">\n<p class="rv-lede">Moss: a home screen for the Xiaomi. Typing opens apps, hosts and commands; '
    'drawn gestures open favourites; device status shows only when it matters. All figures are made up. Round 2: picked 2B, 3A, 4A and 5A teal; home gets a day clock to confirm.</p>\n'
    + q(1, "Confirm: 1A plus a small clock, shown only during set hours?",
        [("1D", "Yes, day clock", "4½ d"), ("1A", "No, no clock", "4 d")],
        "<b>Why 1D:</b> time at a glance when the day is busy; the hint stack moved right, so the clock costs no gesture room. " + P("Progressive disclosure"),
        "<li><b>1D gives up:</b> the status bar already shows the time; this repeats it during set hours.</li>"
        "<li>Hours are a setting (default 9 to 17 on workdays; you set which days).</li>"
        "<li><b>Earlier options:</b> 1B Prompt (keyboard covers gestures) and 1C Clock page (big clock all day) are folded.</li>")
    + q(2, "Where do the hints sit?",
        [("2A", "Stack", "½ d"), ("2B", "Edge stack", "½ d"), ("2C", "One line", "½ d")],
        "<b>Why 2B:</b> status lives on the right edge, as on your desktop bar, apart from the names you read. " + P("Consistency (Jakob's law)") + P("Proximity"),
        "<li><b>2B gives up:</b> long hints read right-aligned.</li>"
        "<li><b>Not 2A:</b> hints and app names share the start edge and blur together.</li>"
        "<li><b>Not 2C:</b> a hint appearing shifts every other one; the line wraps unpredictably.</li>")
    + q(3, "How do you see every device, the fine ones too?",
        [("3A", "Pull-down sheet", "2 d"), ("3B", "In search", "1 d")],
        "<b>Why 3A:</b> one pull shows the whole fleet at once; hints alone never say \"all fine\". " + P("Visibility of system status"),
        "<li><b>3A gives up:</b> a pull-down gesture in the middle; MIUI keeps the top edge.</li>"
        "<li><b>Not 3B alone:</b> you must remember each host's name; 3A can add it later cheaply.</li>")
    + q(4, "How do gestures work?",
        [("4A", "Drawn shapes", "3 d"), ("4B", "Hold and slide", "2 d")],
        "<b>Why 4A:</b> letters are mnemonic (Y for YouTube) and unlimited, as you asked for arbitrary gestures. " + P("Recognition over recall"),
        "<li><b>4A gives up:</b> a shape recogniser to build and tune; sloppy strokes can miss.</li>"
        "<li><b>Not 4B:</b> eight fixed slots; positions must be learned, not named.</li>")
    + q(5, "Which ink marks input and live state?",
        [("5A", "Teal", "—"), ("5B", "Green", "—"), ("5C", "None", "—")],
        "<b>Why 5A:</b> you can tell Moss from Grove at a glance, and teal never reads as a status. " + P("Status is hue-fixed"),
        "<li><b>5A gives up:</b> a second ink in the phone family.</li>"
        "<li><b>Not 5B:</b> the same green as Grove blurs which app is open.</li>"
        "<li><b>Not 5C:</b> the caret and matched letters lose their cue.</li>")
    + '<details><summary>Already decided (in chat)</summary><ul class="rv-notes"><li>Scope: every hint and command from the idea list, gestures, one search box for apps, hosts and commands.</li>'
    '<li>Name: Moss (working name).</li><li>Hints refresh when you press home; no background loops, no widgets, no icons.</li></ul></details>\n'
    '<div class="rv-answer"><output id="rv-answer">Pick above, then paste this in the chat</output><button id="rv-copy">Copy</button></div>\n</section>\n')


def matrix(cols, rows):
    h = "<thead><tr><th></th>" + "".join(f'<th{" class=\"rec\"" if c in REC else ""}>{c}{" ★" if c in REC else ""}</th>' for c in cols) + "</tr></thead>"
    b = "".join("<tr><th>" + r[0] + "</th>" + "".join(
        f'<td class="{cls}">{t}</td>' if cls else f"<td>{t}</td>" for t, cls in r[1:]) + "</tr>" for r in rows)
    return f'<div class="rv-scroll"><table class="rv-matrix">{h}<tbody>{b}</tbody></table></div>'


compare = ('<section class="rv-view" id="compare">\n'
           '<h2>1 · Home</h2><div class="rv-strip" data-strip="1"></div>'
           + matrix(["1A", "1B", "1C", "1D"], [
               ["Taps to start typing", ("1", ""), ("0", "best"), ("1 swipe", ""), ("1", "")],
               ["Room to draw gestures", ("Whole middle", "best"), ("None until dismissed", "worst"), ("Lower half", ""), ("Whole middle", "best")],
               ["Clock on home", ("No", ""), ("No", ""), ("Big, always", "worst"), ("Small, set hours", "best")],
               ["Cost", ("4 days", ""), ("3 days", "best"), ("4 days", ""), ("4½ days", "")]])
           + '<h2>2 · Hints</h2><div class="rv-strip" data-strip="2"></div>'
           + matrix(["2A", "2B", "2C"], [
               ["Apart from app names", ("No, same edge", "worst"), ("Yes, end edge", "best"), ("Partly", "")],
               ["Stable when one appears", ("Yes", "best"), ("Yes", "best"), ("No, line reflows", "worst")],
               ["Matches desktop bar", ("No", ""), ("Right edge, like waybar", "best"), ("No", "")]])
           + '<h2>3 · Every device</h2><div class="rv-strip" data-strip="3"></div>'
           + matrix(["3A", "3B"], [
               ["Whole fleet at once", ("Yes", "best"), ("One host at a time", "worst")],
               ["Needs a name remembered", ("No", "best"), ("Yes", "worst")],
               ["Cost", ("2 days", ""), ("1 day", "best")]])
           + '<h2>4 · Gestures</h2><div class="rv-strip" data-strip="4"></div>'
           + matrix(["4A", "4B"], [
               ["How many", ("Unlimited", "best"), ("Eight", "worst")],
               ["Easy to remember", ("Letter = name", "best"), ("Positions learned", "")],
               ["Misfires", ("Possible on sloppy strokes", "worst"), ("Rare", "best")],
               ["Cost", ("3 days", ""), ("2 days", "best")]])
           + '<h2>5 · Ink</h2><div class="rv-strip" data-strip="5"></div>'
           + matrix(["5A", "5B", "5C"], [
               ["Tells Moss from Grove", ("Yes", "best"), ("No", "worst"), ("Yes", "")],
               ["Caret and matches stand out", ("Yes", "best"), ("Yes", "best"), ("Weakly", "worst")]])
           + "</section>\n")

appendix = ('<section class="rv-view" id="appendix">\n'
            '<details><summary>Design system used</summary><p class="rv-notes">Phone paper system mirrored in design/_kit/paper.css from apps/phone/core (palette.xml, Tokens.kt, GroveTheme.kt) and the Grove design-system spec. '
            'Proposed additions marked NEW in the kit: the Moss ink (teal, Catppuccin teal stepped for contrast), hint, favourite, prompt, gesture trail. Plex is named first, not embedded.</p></details>\n'
            '<details><summary>Hints: sources and when each shows</summary><ul class="rv-notes">'
            '<li>Today\'s GB: always, muted; warning when over pace (needs a verdict field in butternut\'s /routes reply).</li>'
            '<li>Tailnet off: Android\'s VPN state; error.</li>'
            '<li>butternut relay / net: /routes, only on a costly path; warning.</li>'
            '<li>butternut on battery: :7655/battery, only off AC; error.</li>'
            '<li>N waiting: agents waiting for input; needs a small endpoint on the agent hosts; warning.</li>'
            '<li>peacelily down / models cold: tailnet peer list plus llama-swap readiness.</li>'
            '<li>Sync behind: Syncthing-Fork\'s local API on the phone.</li>'
            '<li>Server mode: while butternut runs headless.</li></ul></details>\n'
            '<details><summary>Commands (aliases)</summary><ul class="rv-notes">'
            '<li>ssh b / ssh p / ssh m: Termux, port 7654 (needs allow-external-apps in Termux, set once by you).</li>'
            '<li>t3, d (Grove record), kp (KeePassDX), ph (clipboard to butternut over KDE Connect), photos, chat, graf, play.</li>'
            '<li>Later, need host endpoints: caffeine b, server b, fern up.</li></ul></details>\n'
            '<details><summary>For engineering</summary><ul class="rv-notes">'
            '<li>New module apps/phone/moss on the shared core theme; route client moves from Pollen into core.</li>'
            '<li>MIUI: default home app, gesture navigation with a third-party launcher, autostart and battery saver; home refresh needs no background work.</li>'
            '<li>Olauncher is GPL-3.0: original implementation, no copied code.</li></ul></details>\n'
            "</section>\n")

top = ('<header class="rv-top"><div class="rv-wrap"><div class="rv-title"><h1>Moss launcher</h1>'
       '<span>Round 2 · all decided · design system: design/_kit/paper.css</span></div>'
       f'<nav class="rv-nav">{nav}</nav></div></header>\n')

page = head + "<body>\n" + top + '<main class="rv-wrap">\n' + decide + compare + views + appendix + "</main>\n" + script + "\n</body>\n</html>\n"
out = root / "design/moss/moss.html"
out.parent.mkdir(exist_ok=True)
out.write_text(page)
print(out, len(page) // 1024, "KB")
