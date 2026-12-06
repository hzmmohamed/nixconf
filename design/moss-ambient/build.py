#!/usr/bin/env python3
"""Build design/moss-ambient/moss-ambient.html: quiet, human things on Moss's home.

Usage: python3 design/moss-ambient/build.py <repo root> <ui-mockups template.html>
Frames reuse design/_kit/paper.css. Ideas and their sources: docs/plans/2026-12-06-moss-ambient-ideas.md
(the catalogue, 57 ideas; this page decides the first round). Decision numbers follow design/moss-media (15-17).
"""
import pathlib
import random
import re
import sys

root = pathlib.Path(sys.argv[1])
tpl = pathlib.Path(sys.argv[2]).read_text()
kit = (root / "design/_kit/paper.css").read_text()

head, rest = tpl.split("<body>", 1)
head = head.replace("FEATURE — design review, round 1", "Moss ambient — design review, round 1")
head = re.sub(r"(/\* kit:start[\s\S]*?\*/)[\s\S]*?(/\* kit:end \*/)", lambda m: m.group(1) + "\n" + kit + "\n" + m.group(2), head)
head = head.replace("/* review:end */", '.rv-frame[data-w="390"] { max-width: 390px; }\n/* review:end */')
script = re.search(r"<script>[\s\S]*</script>", rest).group(0)

FAVS = ["Termux", "Grove", "WhatsApp", "Spotify", "Maps", "KeePassDX"]
PAUSE = '<svg viewBox="0 0 24 24"><path d="M7 5h4v14H7zM13 5h4v14h-4z"/></svg>'
NEXT = '<svg viewBox="0 0 24 24"><path d="M6 6l9 6-9 6zM16 6h2v12h-2z"/></svg>'

# time, date, clock-line suffix, hints
SCENES = {
    "work": ("10:05", "Sun 6 Dec", "", ['<span class="hint">2.4G today</span>', '<span class="hint warn"><b>T3</b> 1 waiting</span>']),
    "morning": ("08:12", "Sun 6 Dec", "", ['<span class="hint">0.1G today</span>']),
    "evening": ("21:40", "Sun 6 Dec", "", ['<span class="hint">3.1G today</span>']),
    "dusk": ("16:10", "Sun 6 Dec", "", ['<span class="hint">2.9G today</span>']),
}


def top(scene="work", suffix="", diff=False):
    tm, dt, _, hs = SCENES[scene]
    suf = f' · <span class="{"rv-diff" if diff else ""}">{suffix}</span>' if suffix else ""
    clock = f'<div><div class="t-headline">{tm}</div><div class="t-body-m muted">{dt}{suf}</div></div>'
    hints = '<div style="display:flex;flex-direction:column;align-items:flex-end;gap:4px">' + "".join(hs) + "</div>"
    return f'<div style="display:flex;justify-content:space-between;padding:12px 24px">{clock}{hints}</div>'


def favs():
    return '<div style="padding:0 24px">' + "".join(f'<span class="fav">{n}</span>' for n in FAVS) + "</div>"


def prompt(text="Type an app, host or command", diff=False):
    d = " rv-diff" if diff else ""
    return f'<div style="padding:8px 16px 40px"><div class="prompt{d}">{text}</div></div>'


def strip():
    return ('<div><div class="np-track"><i style="width:38%"></i></div><div class="np-row"><div class="np-text">'
            '<span class="np-title">Blinding Lights</span><span class="np-sub">The Weeknd <span class="faint">· Spotify</span></span></div>'
            f'<span class="np-btn">{PAUSE}</span><span class="np-btn">{NEXT}</span></div></div>')


def human(text, diff=True):
    return f'<div class="human{" rv-diff" if diff else ""}" dir="auto">{text}</div>'


def frame(body, key=False, crop=None, cls="", sys_time="10:05", overlay=""):
    k = " data-key" if key else ""
    c = f' data-crop="{crop}"' if crop else ""
    return (f'<div class="rv-frame" data-w="390" data-h="844"{k}{c}><div class="app {cls}"><div class="scr">'
            f'<div class="sys-bar"><span>{sys_time}</span><span>5G · 61%</span></div>' + body + "</div>" + overlay
            + '<div class="sys-pill"></div></div></div>')


def home(scene="work", suffix="", line="", music=False, ph="Type an app, host or command", ph_diff=False,
         suffix_diff=False, **kw):
    kw.setdefault("sys_time", SCENES[scene][0])
    return frame(top(scene, suffix, suffix_diff) + '<div style="flex:1"></div>' + line + favs()
                 + '<div style="height:16px"></div>' + (strip() if music else "") + prompt(ph, ph_diff), **kw)


LINE_CROP = "0,300,390,544"
TOP_CROP = "0,0,390,200"

# ---------- Now ----------
def vNow():
    return [("rest", "Home today", home(key=True))]


# ---------- 18: where warm things live ----------
def v18A():
    return [("morning", "Morning", home("morning", line=human('on this day · 2023 · <b>14 photos</b>'), key=True, crop=LINE_CROP)),
            ("weather", "Rain coming", home("work", line=human('rain by 15:00'))),
            ("evening", "Evening, no entry", home("evening", line=human('nothing written today · <b>record</b>'))),
            ("music", "With music", home("evening", line=human('nothing written today · <b>record</b>'), music=True)),
            ("plain", "Ordinary day", home("work"))]


def v18B():
    return [("morning", "Morning", home("morning", ph="good morning · 14 photos from 2023", ph_diff=True, key=True, crop=LINE_CROP)),
            ("weather", "Rain coming", home("work", ph="rain by 15:00", ph_diff=True)),
            ("evening", "Evening, no entry", home("evening", ph="still up? <b>d</b> to record", ph_diff=True)),
            ("plain", "Ordinary day", home("work"))]


def day_sheet():
    rows = [("Sunday 6 Dec", "6 Jumada II"), ("now 19°, clear", "14–22°"), ("rain", "by 15:00"),
            ("sunset", "16:54 · 10h22 of day"), ("air", "fine"), ("standup", "10:30"),
            ("diary", "nothing yet today"), ("on this day", "2023 · 14 photos"), ("tomorrow", "13–20°, windy")]
    body = "".join(f'<div class="day-line"><span>{a}</span><span>{b}</span></div>' for a, b in rows)
    return ('<div class="sheet rv-diff" style="position:absolute;left:0;right:0;top:32px;border-radius:0 0 12px 12px;'
            'border-top:none;padding-bottom:8px">' + body
            + '<div class="t-body-s faint" style="padding:8px 16px">weather: Open-Meteo, CC BY 4.0 · via butternut 09:58</div>'
            '<div class="grab"></div></div>')


def v18C():
    return [("sheet", "Day sheet pulled down from the clock", home("work", overlay=day_sheet(), key=True, crop=LINE_CROP)),
            ("rest", "Home (unchanged)", home("work"))]


# ---------- 19: weather on home ----------
def v19A():
    return [("rain", "Rain today", home("work", line=human('rain by 15:00'), key=True, crop=LINE_CROP)),
            ("dust", "Dust day", home("work", line=human('<span class="warn">dust from noon · close windows</span>'))),
            ("heat", "Hot", home("work", line=human('38° this afternoon'))),
            ("plain", "Ordinary day: nothing", home("work"))]


def v19B():
    return [("rain", "Rain today", home("work", suffix="19° · rain 15:00", suffix_diff=True, key=True, crop=TOP_CROP)),
            ("plain", "Ordinary day", home("work", suffix="19° clear", suffix_diff=True))]


def w_results():
    rows = ('<div class="sep"></div>'
            '<div class="row"><span class="name">now 19° · clear</span><span class="kind">weather</span></div>'
            '<div class="row"><span class="name">rain by 15:00 · 14–22°</span><span class="kind">today</span></div>'
            '<div class="row sel"><span class="name"><mark>w</mark>eather for the week</span><span class="kind">day sheet</span></div>')
    kbd = '<div class="kbd"><div>' + "".join(f"<span>{c}</span>" for c in "qwertyuiop") + '</div><div>' + "".join(
        f"<span>{c}</span>" for c in "asdfghjkl") + '</div><div>' + "".join(f"<span>{c}</span>" for c in "zxcvbnm") + \
        '</div><div><span class="m">?123</span><span class="w"></span><span class="m">Go</span></div></div>'
    return (top("work") + '<div style="flex:1"></div><div class="rv-diff">' + rows + '</div>'
            '<div style="padding:8px 16px"><div class="prompt focus">w<span class="caret"></span></div></div>' + kbd)


def v19C():
    return [("typed", "Typed w", frame(w_results(), sys_time="10:05", key=True, crop=LINE_CROP)),
            ("plain", "Home: nothing, ever", home("work"))]


# ---------- 21: living paper ----------
def moss_patch(density):
    rnd = random.Random(7)
    dots = ""
    for _ in range(density):
        # cluster toward the bottom-end corner
        x = 220 - abs(rnd.gauss(0, 70))
        y = 260 - abs(rnd.gauss(0, 80))
        r = rnd.uniform(0.8, 2.6)
        dots += f'<circle cx="{x:.0f}" cy="{y:.0f}" r="{r:.1f}" opacity="{rnd.uniform(.25, .7):.2f}"/>'
    return f'<svg class="moss-patch rv-diff" viewBox="0 0 220 260">{dots}</svg>'


def v21A():
    return [("morning", "Morning", home("morning", cls="sun-morning")),
            ("work", "Midday", home("work")),
            ("dusk", "Hour before sunset", home("dusk", cls="sun-low", key=True)),
            ("night", "Night", home("evening", cls="sun-night")),
            ("dark", "Night, dark theme", home("evening", cls="dark sun-night"))]


def v21B():
    return [("winter", "December", home("work", cls="sun-low", overlay=moss_patch(90), key=True)),
            ("spring", "After a rainy month", home("work", overlay=moss_patch(320))),
            ("dark", "Dark theme", home("evening", cls="dark", overlay=moss_patch(200)))]


VARIANTS = [
    ("Now", "Now", "18", "home as built: clock, edge hints, gesture middle, favourites, now playing, type box", "", vNow),
    ("18A", "Human line", "18", "one muted line above the favourites, at most one thing at a time", "1 day", v18A),
    ("18B", "Voice in the box", "18", "the type box's placeholder says the one thing", "½ day", v18B),
    ("18C", "Day sheet only", "18", "home unchanged; pull down the clock for the day's whole picture", "1½ days", v18C),
    ("19A", "Only when notable", "19", "a line only when today departs from normal: rain, dust, heat", "1 day + host", v19A),
    ("19B", "Always in the clock", "19", "a muted temperature after the date, all day", "½ day + host", v19B),
    ("19C", "Only when asked", "19", "nothing on home; typed w and the day sheet", "½ day + host", v19C),
    ("21A", "Paper follows the sun", "21", "the paper warms before sunset and darkens at night, wordless", "½ day", v21A),
    ("21B", "Moss grows", "21", "a moss patch in the corner, thicker with season and rain, blind to what you do", "3 days", v21B),
]
REC = {"18A", "19A", "20A", "21A", "22Y"}
PICKED = {"18": "A", "19": "A", "20": "B", "21": "A", "22": "Y"}

NOTES = {
    "18A": ('<details><summary>Notes (4)</summary><ul class="rv-notes"><li>Priority when several apply: dust/heat warnings, then diary in the evening, '
            'memory in the morning, ordinary weather news last.</li><li>Tap acts (record, open Immich, open the day sheet). Swipe it away: "not today" '
            '(memories rest a week).</li><li>Never coloured except a severe dust or heat day.</li><li>Ordinary day: the line is not drawn at all.</li></ul></details>'),
    "18B": ('<details><summary>Notes (2)</summary><ul class="rv-notes"><li>Costs no space, but vanishes the moment you tap the box: fine for '
            '"good morning", wrong for "dust from noon".</li><li>Typing the shown word runs it ("d").</li></ul></details>'),
    "18C": ('<details><summary>Notes (2)</summary><ul class="rv-notes"><li>Pull down on the clock (not the hints: those open devices).</li>'
            '<li>Text only, one screen, never scrolls. Also typed <b>day</b>.</li></ul></details>'),
    "19A": ('<details><summary>Notes (2)</summary><ul class="rv-notes"><li>"Normal" = the last week at your place, computed on butternut.</li>'
            '<li>Thresholds to tune: any rain, ±6° on the week, wind over 40 km/h, dust/PM10 above a level.</li></ul></details>'),
    "21A": ('<details><summary>Notes (2)</summary><ul class="rv-notes"><li>Sun times computed on the phone from the city you set; no network.</li>'
            '<li>Stays inside the contrast check the paper system already runs.</li></ul></details>'),
    "21B": ('<details><summary>Notes (2)</summary><ul class="rv-notes"><li>Seeded by date and the weather history; never by app use or diary entries, so it '
            'can\'t turn into a streak.</li><li>Lives in the corner under the gesture area; drawn behind everything, never touchable.</li></ul></details>'),
}


def sid(v):
    return v if v == "Now" else "v" + v


views = ""
for vid, name, dec, idea, cost, fn in VARIANTS:
    states = fn()
    btns = "".join(f'<button data-state="{s}">{lbl}</button>' for s, lbl, _ in states) if len(states) > 1 else ""
    body = "".join(f'<div class="rv-state" data-state="{s}">{f}</div>' for s, _, f in states)
    label = name if vid == "Now" else f"{vid} {name}"
    views += (f'<section class="rv-view" id="{sid(vid)}" data-decision="{dec}">\n'
              f'<p class="rv-lede"><b>{label}</b> · {idea}' + (f" · {cost}" if cost else "") + "</p>\n"
              + (f'<div class="rv-states">{btns}</div>\n' if btns else "") + body + "\n"
              + NOTES.get(vid, "") + "</section>\n")

nav = '<a href="#decide">Decide</a><a href="#compare">Compare</a>' + "".join(
    f'<a href="#{sid(v)}"{" class=\"rec\"" if v in REC else ""}>{v if v == "Now" else v + " " + n}</a>' for v, n, *_ in VARIANTS) + '<a href="#appendix">Appendix</a>'


def q(n, title, opts, why, details):
    o = ""
    for vid, label, cost in opts:
        rec = vid in REC
        o += (f'<label{" class=\"rec\"" if rec else ""}><input type="radio" name="q{n}" value="{vid[len(str(n)):]}"{" checked" if PICKED.get(str(n)) == vid[len(str(n)):] else ""}>'
              f'<span><b>{vid}</b> {label} <small>· {cost}</small></span>'
              + ('<span class="rv-tag">Recommended</span>' if rec else "") + "</label>")
    return (f'<article class="rv-q" data-q="{n}" data-status="{"decided" if str(n) in PICKED else "open"}"><h3><b>{n}</b>{title}</h3>'
            f'<div class="rv-opts">{o}</div><p class="rv-why" data-why>{why}</p>'
            f'<details><summary>What it gives up, and why not the others</summary><ul class="rv-notes">{details}</ul></details></article>\n')


P = lambda t: f'<span class="rv-principle">{t}</span>'
FIRST_ROUND = ("<li>The human line (18) with: notable weather and dust, \"nothing written today\" in the evening (from Grove's own state, not its notification), "
               "\"on this day\" from Immich in the morning.</li><li>Clock line: next calendar event within the hour, next alarm after 22:00, sunset in the hour before.</li>"
               "<li>Typed <b>w</b>, <b>sun</b>, and the day sheet behind <b>day</b>.</li><li>Device sheet in garden words: \"peacelily asleep\", \"fern dormant\", "
               "\"maple evergreen · 41 days\"; faults stay literal (\"maple down\").</li><li>\"T3 1 waiting 40m\" (age after 10 min) and a cap of three edge hints "
               "(\"+2 more\"; errors always show).</li>")
decide = (
    '<section class="rv-view" id="decide">\n<p class="rv-lede">Quiet, human things on home: weather, the diary, memories, the time of day. '
    'The full idea list (57, five tiers) is in the ideas document; this round decides where they live and what goes in first. '
    'Numbers follow on from Moss now playing (15–17).</p>\n'
    + q(18, "Where do warm things (weather, diary, memories) show on home?",
        [("18A", "Human line", "1 d"), ("18B", "Voice in the box", "½ d"), ("18C", "Day sheet only", "1½ d")],
        "<b>Why 18A:</b> one line, one thing, gone when done: warm news without becoming a widget. " + P("One focal point") + P("Visibility of status"),
        "<li><b>18A gives up:</b> a 48 px row of the gesture area while it shows.</li>"
        "<li><b>Not 18B:</b> the placeholder disappears the moment you tap to type, so a warning there is missed.</li>"
        "<li><b>Not 18C:</b> you must remember to pull; the diary nudge you asked for would never reach you.</li>")
    + q(19, "How much weather on home?",
        [("19A", "Only when notable", "1 d"), ("19B", "Always in the clock", "½ d"), ("19C", "Only when asked", "½ d")],
        "<b>Why 19A:</b> a line appears only when it changes your plans, so it gets read. " + P("Signal over noise"),
        "<li><b>19A gives up:</b> no glance at today's temperature; that's in the day sheet or typed <b>w</b>.</li>"
        "<li><b>Not 19B:</b> the archetypal widget: read once, then ignored all day, every day.</li>"
        "<li><b>Not 19C:</b> misses the dust day you would have closed the windows for.</li>")
    + q(20, "Who talks to the weather service?",
        [("20A", "butternut, hourly", "½ d host"), ("20B", "The phone, directly", "—"), ("20C", "Self-hosted Open-Meteo", "2 d + disk")],
        "<b>Why 20A:</b> the service sees butternut and a rounded city, never the phone; Moss already asks butternut. " + P("Privacy by default"),
        "<li><b>20A gives up:</b> no weather when butternut is off or you're off the tailnet (the line just doesn't show).</li>"
        "<li><b>Not 20B:</b> the phone's IP and moves reach a third party on every refresh.</li>"
        "<li><b>Not 20C:</b> gigabytes of model data a day for one city; wrong on a metered link.</li>")
    + q(21, "Should the paper itself react to the day?",
        [("21A", "Paper follows the sun", "½ d"), ("21B", "Moss grows", "3 d"), ("21C", "No, flat paper", "—")],
        "<b>Why 21A:</b> you feel the hour without reading anything; zero words, zero network. " + P("Calm technology"),
        "<li><b>21A gives up:</b> the paper is no longer exactly the same as Grove's and Pollen's.</li>"
        "<li><b>Not 21B:</b> lovely, but three days of drawing work before the useful parts; better as round two.</li>"
        "<li><b>Not 21C:</b> fine and safe; Moss stays a plain launcher.</li>")
    + '<article class="rv-q" data-q="22" data-status="decided"><h3><b>22</b>Confirm the first round below?</h3><div class="rv-opts">'
    '<label class="rec"><input type="radio" name="q22" value="Y" checked><span><b>22Y</b> Yes, build this set</span><span class="rv-tag">Recommended</span></label>'
    '<label><input type="radio" name="q22" value="N"><span><b>22N</b> No, I\'ll name the set</span></label></div>'
    '<p class="rv-why" data-why><b>Why:</b> the asked-for ideas plus the cheapest on-device ones; everything else waits in the ideas document. ' + P("Progressive disclosure") + '</p>'
    f'<details open><summary>The set</summary><ul class="rv-notes">{FIRST_ROUND}</ul></details>'
    '<details><summary>Not doing, on purpose</summary><ul class="rv-notes"><li>Streaks or day counts ("7 entries this week").</li>'
    '<li>A temperature-and-icon widget.</li><li>Message previews or unread counts.</li><li>Screen-time numbers.</li>'
    '<li>Headlines or quotes from a feed.</li><li>Diary text on home, or a model talking on every visit.</li></ul></details></article>\n'
    '<details><summary>Already settled</summary><ul class="rv-notes">'
    '<li>KDE Connect state stays on the laptop, not on the phone.</li>'
    '<li>Diary and photos never go to a commercial model; anything summarised runs on peacelily\'s open-weight models.</li>'
    '<li>The city for weather and sun times is typed once in Moss settings, rounded to about 10 km; no GPS, not in the public repo.</li></ul></details>\n'
    '<div class="rv-answer"><output id="rv-answer">Pick above, then paste this in the chat</output><button id="rv-copy">Copy</button></div>\n</section>\n')


def matrix(cols, rows):
    h = "<thead><tr><th></th>" + "".join(f'<th{" class=\"rec\"" if c in REC else ""}>{c}{" ★" if c in REC else ""}</th>' for c in cols) + "</tr></thead>"
    b = "".join("<tr><th>" + r[0] + "</th>" + "".join(
        f'<td class="{cls}">{tx}</td>' if cls else f"<td>{tx}</td>" for tx, cls in r[1:]) + "</tr>" for r in rows)
    return f'<div class="rv-scroll"><table class="rv-matrix">{h}<tbody>{b}</tbody></table></div>'


compare = ('<section class="rv-view" id="compare">\n'
           '<h2>18 · Where warm things show</h2><div class="rv-strip" data-strip="18"></div>'
           + matrix(["Now", "18A", "18B", "18C"], [
               ["Diary nudge reaches you", ("No", "worst"), ("Yes, as a line", "best"), ("Until you tap", ""), ("Only if you pull", "worst")],
               ["Gesture area kept", ("Whole", "best"), ("Less 48 px, sometimes", ""), ("Whole", "best"), ("Whole", "best")],
               ["Survives tapping the box", ("—", ""), ("Yes", "best"), ("No", "worst"), ("—", "")],
               ["Cost", ("—", ""), ("1 day", ""), ("½ day", "best"), ("1½ days", "worst")]])
           + '<h2>19 · Weather on home</h2><div class="rv-strip" data-strip="19"></div>'
           + matrix(["19A", "19B", "19C"], [
               ["Ordinary day on home", ("Nothing", "best"), ("19° clear, all day", "worst"), ("Nothing", "best")],
               ["Dust or rain day", ("One line", "best"), ("Short suffix", ""), ("Nothing", "worst")],
               ["Today's temperature at a glance", ("Day sheet", ""), ("Always", "best"), ("Typed w", "")]])
           + '<h2>21 · Living paper</h2><div class="rv-strip" data-strip="21"></div>'
           + matrix(["Now", "21A", "21B"], [
               ["Feels like the hour", ("No", "worst"), ("Yes", "best"), ("Season, not hour", "")],
               ["Cost", ("—", "best"), ("½ day", ""), ("3 days", "worst")],
               ["Matches Grove and Pollen", ("Exactly", "best"), ("Close", ""), ("Close, plus moss", "")]])
           + "</section>\n")

appendix = ('<section class="rv-view" id="appendix">\n'
            '<details><summary>Design system used</summary><p class="rv-notes">design/_kit/paper.css. Proposed additions marked NEW: .human, .day-line, '
            '.sun-morning / .sun-low / .sun-night (mixes of existing tokens: surface with info, warning, inverse-surface), .moss-patch (ink-moss). No new colours.</p></details>\n'
            '<details><summary>Regions and their limits</summary><ul class="rv-notes">'
            '<li>Human line: one line, 14 px muted, ellipsis; never two at once; sits above the favourites, now playing stays above the type box.</li>'
            '<li>Clock suffix: one fact, after the date, shown at most an hour.</li><li>Day sheet: one screen, no scrolling, text only, credits weather at the bottom.</li></ul></details>\n'
            '<details><summary>For engineering</summary><ul class="rv-notes">'
            '<li>Weather: Open-Meteo forecast + air-quality (dust, PM10), no key, free for non-commercial use under 10,000 calls a day, data CC BY 4.0 (credit in the day sheet). '
            'butternut fetches hourly into phone-status and adds a <code>weather</code> block to /routes; "notable" computed there against its own last-week cache. '
            'Fallback: MET Norway Locationforecast (needs an identifying User-Agent; outside the Nordics a 3 h minimum cache).</li>'
            '<li>Diary: Grove exposes "entry today?" through a signature-protected provider (same signing key); Moss never reads Grove\'s notification.</li>'
            '<li>Memories: Immich memories endpoint with a read-only key, count only.</li>'
            '<li>Clock suffix: CalendarContract (READ_CALENDAR, opt-in), AlarmManager.getNextAlarmClock, sun times computed on device.</li>'
            '<li>Hint cap changes spec §5.3 ("every applicable hint shows").</li></ul></details>\n'
            "</section>\n")

top_ = ('<header class="rv-top"><div class="rv-wrap"><div class="rv-title"><h1>Moss ambient</h1>'
        '<span>Round 1 · all decided (18A 19: setting, default 19A 20B 21A 22Y) · ideas: docs/plans/2026-12-06-moss-ambient-ideas.md · design system: design/_kit/paper.css</span></div>'
        f'<nav class="rv-nav">{nav}</nav></div></header>\n')

page = head + "<body>\n" + top_ + '<main class="rv-wrap">\n' + decide + compare + views + appendix + "</main>\n" + script + "\n</body>\n</html>\n"
out = root / "design/moss-ambient/moss-ambient.html"
out.write_text(page)
print(out, len(page) // 1024, "KB")
