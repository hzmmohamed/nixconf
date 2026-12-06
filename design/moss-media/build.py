#!/usr/bin/env python3
"""Build design/moss-media/moss-media.html: Moss's now-playing control.

Usage: python3 design/moss-media/build.py <repo root> <ui-mockups template.html>
Frames reuse design/_kit/paper.css (the phone apps' paper system); Moss's home as built is
apps/phone/moss/src/main/java/nixconf/moss/ui/Home.kt (top band: day clock + edge hints;
gesture middle; favourites; type box).
"""
import pathlib
import re
import sys

root = pathlib.Path(sys.argv[1])
tpl = pathlib.Path(sys.argv[2]).read_text()
kit = (root / "design/_kit/paper.css").read_text()

head, rest = tpl.split("<body>", 1)
head = head.replace("FEATURE — design review, round 1", "Moss now playing — design review, round 1")
head = re.sub(r"(/\* kit:start[\s\S]*?\*/)[\s\S]*?(/\* kit:end \*/)", lambda m: m.group(1) + "\n" + kit + "\n" + m.group(2), head)
head = head.replace("/* review:end */", '.rv-frame[data-w="390"] { max-width: 390px; }\n/* review:end */')
script = re.search(r"<script>[\s\S]*</script>", rest).group(0)

# ---------- fragments ----------
SYS = '<div class="sys-bar"><span>18:24</span><span>5G · 61%</span></div>'
PILL = '<div class="sys-pill"></div>'
FAVS = ["Termux", "Grove", "WhatsApp", "Spotify", "Maps", "KeePassDX"]

PLAY = '<svg viewBox="0 0 24 24"><path d="M8 5v14l11-7z"/></svg>'
PAUSE = '<svg viewBox="0 0 24 24"><path d="M7 5h4v14H7zM13 5h4v14h-4z"/></svg>'
NEXT = '<svg viewBox="0 0 24 24"><path d="M6 6l9 6-9 6zM16 6h2v12h-2z"/></svg>'
PREV = '<svg viewBox="0 0 24 24"><path d="M18 6l-9 6 9 6zM6 6h2v12H6z"/></svg>'
# album art stand-in: shapes in palette roles only
ART = ('<svg class="np-art" viewBox="0 0 40 40"><rect width="40" height="40" style="fill:var(--surface-container-high)"/>'
       '<circle cx="27" cy="14" r="8" style="fill:var(--warning)"/><path d="M0 40L14 20L26 32L32 26L40 34V40Z" style="fill:var(--inverse-surface)"/></svg>')

TRACKS = {
    "play": ("Blinding Lights", "The Weeknd", "Spotify", 38),
    "long": ("Lex Fridman Podcast, episode 452: Dario Amodei: Anthropic CEO on Claude, AGI and the future", "Lex Fridman", "Pocket Casts", 12),
    "ar": ("تملي معاك", "عمرو دياب", "SoundCloud", 71),
}


def hints(extra=""):
    return ('<div style="display:flex;flex-direction:column;align-items:flex-end;gap:4px">'
            '<span class="hint">2.4G today</span>'
            '<span class="hint warn"><b>T3</b> 1 waiting</span>' + extra + "</div>")


def top(extra_hint=""):
    clock = '<div><div class="t-headline">18:24</div><div class="t-body-m muted">Sun 6 Dec</div></div>'
    return f'<div style="display:flex;justify-content:space-between;padding:12px 24px">{clock}{hints(extra_hint)}</div>'


def favs(names=FAVS):
    return '<div style="padding:0 24px">' + "".join(f'<span class="fav">{n}</span>' for n in names) + "</div>"


PROMPT = '<div style="padding:8px 16px 40px"><div class="prompt">Type an app, host or command</div></div>'


def frame(body, key=False, crop=None, cls=""):
    k = " data-key" if key else ""
    c = f' data-crop="{crop}"' if crop else ""
    return (f'<div class="rv-frame" data-w="390" data-h="844"{k}{c}><div class="app {cls}"><div class="scr">'
            + SYS + body + "</div>" + PILL + "</div></div>")


def home(top_hint="", above_favs="", above_prompt="", **kw):
    return frame(top(top_hint) + '<div style="flex:1"></div>' + above_favs + favs()
                 + '<div style="height:16px"></div>' + above_prompt + PROMPT, **kw)


def t(k):
    return TRACKS[k]


# ---------- 15A: a hint line ----------
def hint_line(k="play", paused=False):
    title, artist, _, _ = t(k)
    glyph = "‖" if paused else "♪"
    cls = "hint" if paused else "hint ink"
    return (f'<span class="{cls} rv-diff" dir="auto" style="max-width:220px;overflow:hidden;text-overflow:ellipsis">'
            f'{glyph} {title} · {artist}</span>')


def v15A():
    return [("play", "Playing", home(top_hint=hint_line(), key=True)),
            ("paused", "Paused", home(top_hint=hint_line(paused=True))),
            ("long", "Long title", home(top_hint=hint_line("long"))),
            ("ar", "Arabic title", home(top_hint=hint_line("ar")))]


# ---------- 15B: a card above the favourites ----------
def card(k="play", paused=False, art=False):
    title, artist, src, pct = t(k)
    a = ART if art else ""
    return (f'<div class="card np-card rv-diff{" paused" if paused else ""}">'
            f'<div class="np-row">{a}<div class="np-text"><span class="np-title" dir="auto">{title}</span>'
            f'<span class="np-sub" dir="auto">{artist} <span class="faint">· {src}</span></span></div></div>'
            f'<div class="np-track" style="margin:10px 16px 2px"><i style="width:{pct}%"></i></div>'
            f'<div style="display:flex;justify-content:space-between;align-items:center;padding:0 4px 0 16px">'
            f'<span class="t-body-s faint">1:{pct:02d} / 3:20</span><span style="display:flex">'
            f'<span class="np-btn">{PREV}</span><span class="np-btn">{PLAY if paused else PAUSE}</span>'
            f'<span class="np-btn">{NEXT}</span></span></div></div><div style="height:12px"></div>')


def v15B():
    return [("play", "Playing", home(above_favs=card(), key=True)),
            ("paused", "Paused", home(above_favs=card(paused=True))),
            ("long", "Long title", home(above_favs=card("long"))),
            ("ar", "Arabic title", home(above_favs=card("ar")))]


# ---------- 15C: a strip above the type box ----------
def strip(k="play", paused=False, art=False, diff=True):
    title, artist, src, pct = t(k)
    a = ART if art else ""
    d = " rv-diff" if diff else ""
    return (f'<div class="{d.strip()}{" paused" if paused else ""}">'
            f'<div class="np-track"><i style="width:{pct}%"></i></div>'
            f'<div class="np-row" style="padding-left:{16 if art else 24}px">{a}<div class="np-text">'
            f'<span class="np-title" dir="auto">{title}</span>'
            f'<span class="np-sub" dir="auto">{artist} <span class="faint">· {src}</span></span></div>'
            f'<span class="np-btn">{PLAY if paused else PAUSE}</span><span class="np-btn">{NEXT}</span></div></div>')


STRIP_CROP = "0,560,390,200"


def v15C():
    return [("play", "Playing", home(above_prompt=strip(), key=True)),
            ("paused", "Paused", home(above_prompt=strip(paused=True))),
            ("long", "Long title", home(above_prompt=strip("long"))),
            ("ar", "Arabic title", home(above_prompt=strip("ar"))),
            ("dark", "Dark", home(above_prompt=strip(), cls="dark"))]


def vNow():
    return [("rest", "Home today", home(key=True))]


# ---------- 16: art ----------
def v16A():
    return [("play", "Playing", home(above_prompt=strip(diff=False), key=True, crop=STRIP_CROP)),
            ("dark", "Dark", home(above_prompt=strip(diff=False), cls="dark", crop=STRIP_CROP))]


def v16B():
    return [("play", "Playing", home(above_prompt=strip(art=True), key=True, crop=STRIP_CROP)),
            ("dark", "Dark", home(above_prompt=strip(art=True), cls="dark", crop=STRIP_CROP))]


VARIANTS = [
    ("Now", "Now", "15", "home as built: clock, hints, gesture middle, favourites, type box", "", vNow),
    ("15A", "Hint line", "15", "one more line in the edge hints: ♪ title · artist", "½ day", v15A),
    ("15B", "Card", "15", "a paper card above the favourites: title, progress, three controls", "1½ days", v15B),
    ("15C", "Strip", "15", "one row just above the type box: title, pause, next", "1 day", v15C),
    ("16A", "No art", "16", "text only, as the rest of Moss", "—", v16A),
    ("16B", "Art", "16", "a 40 px album-art tile at the start of the row", "+½ day", v16B),
]
REC = {"15C", "16A", "17A"}
PICKED = {"15": "C", "16": "A", "17": "A"}

NOTES = {
    "Now": '<details><summary>Notes (1)</summary><ul class="rv-notes"><li>Nothing shows what plays; you open the player or pull down the shade.</li></ul></details>',
    "15A": ('<details><summary>Notes (3)</summary><ul class="rv-notes"><li>Tap: play/pause. Long-press: open the player. No next track.</li>'
            '<li>Other hints open the devices sheet on tap; this one would not.</li>'
            '<li>Ink while playing, muted while paused.</li></ul></details>'),
    "15B": ('<details><summary>Notes (3)</summary><ul class="rv-notes"><li>Tap the text: open the player. Previous, play/pause, next.</li>'
            '<li>Takes about 120 px from the drawing area while it shows.</li>'
            '<li>Position and length come from the player; some podcasts report none, the rule then hides.</li></ul></details>'),
    "15C": ('<details><summary>Notes (4)</summary><ul class="rv-notes"><li>Tap the text: open the player. Pause and next are 48 px targets at thumb height.</li>'
            '<li>The 2 px ink rule on top is the position in the track.</li>'
            '<li>Swipe up on the strip still opens search, as on the favourites and the type box.</li>'
            '<li>While you type, the strip hides with the favourites.</li></ul></details>'),
}

def sid(v):
    """Section ids get a v prefix: a bare #15A reads as a hex colour."""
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
        o += (f'<label{" class=\"rec\"" if rec else ""}><input type="radio" name="q{n}" value="{vid[-1]}"{" checked" if PICKED.get(str(n)) == vid[-1] else ""}>'
              f'<span><b>{vid}</b> {label} <small>· {cost}</small></span>'
              + ('<span class="rv-tag">Recommended</span>' if rec else "") + "</label>")
    return (f'<article class="rv-q" data-q="{n}" data-status="{"decided" if str(n) in PICKED else "open"}"><h3><b>{n}</b>{title}</h3>'
            f'<div class="rv-opts">{o}</div><p class="rv-why" data-why>{why}</p>'
            f'<details><summary>What it gives up, and why not the others</summary><ul class="rv-notes">{details}</ul></details></article>\n')


P = lambda t: f'<span class="rv-principle">{t}</span>'
decide = (
    '<section class="rv-view" id="decide">\n<p class="rv-lede">Moss shows what Spotify, SoundCloud, a podcast app or any other player is playing, '
    'and lets you pause or skip without opening it. Tracks are examples. Decision numbers follow on from the Moss page (1–14).</p>\n'
    + q(15, "Where does now-playing sit on home?",
        [("15A", "Hint line", "½ d"), ("15B", "Card", "1½ d"), ("15C", "Strip", "1 d")],
        "<b>Why 15C:</b> pause and next sit at thumb height and the drawing area stays whole. " + P("Fitts's law") + P("Proximity"),
        "<li><b>15C gives up:</b> no previous-track button and no time readout, only the position rule.</li>"
        "<li><b>Not 15A:</b> a far, 18 px-tall target at the top; tap means something else on every other hint.</li>"
        "<li><b>Not 15B:</b> a widget-sized block that eats the middle you draw gestures in.</li>")
    + q(16, "Show the album art?",
        [("16A", "No art", "—"), ("16B", "Art", "+½ d")],
        "<b>Why 16A:</b> Moss is names, not pictures; a coloured square would be the loudest thing on home. " + P("Consistency") + P("One focal point"),
        "<li><b>16A gives up:</b> recognising a podcast or playlist by its cover.</li>"
        "<li><b>Not 16B:</b> breaks the no-icons rule the rest of home keeps; covers clash with the paper.</li>")
    + q(17, "When does it go away?",
        [("17A", "15 min after pause", "—"), ("17B", "As soon as it pauses", "—"), ("17C", "When swiped away", "—")],
        "<b>Why 17A:</b> a pause for a call leaves the resume button where you left it; later home is quiet again. " + P("Error recovery"),
        "<li><b>17A gives up:</b> a paused row lingers a while after you meant to stop.</li>"
        "<li><b>Not 17B:</b> you can't resume from home, the main reason to pause there.</li>"
        "<li><b>Not 17C:</b> one more thing to tidy by hand; stale rows pile up from apps that never end their session.</li>")
    + '<details><summary>Already decided (in chat)</summary><ul class="rv-notes">'
    '<li>Any player that shows a media notification works (Spotify, SoundCloud, YouTube Music, podcast apps); no accounts, no Spotify SDK.</li>'
    '<li>Off until you turn it on in Settings → Now playing, which opens Android\'s notification-access page. Moss reads only the player, never notification text.</li>'
    '<li>This adds Moss\'s first always-bound background piece (the listener the system keeps); Moss still runs no loops of its own.</li></ul></details>\n'
    '<div class="rv-answer"><output id="rv-answer">Pick above, then paste this in the chat</output><button id="rv-copy">Copy</button></div>\n</section>\n')


def matrix(cols, rows):
    h = "<thead><tr><th></th>" + "".join(f'<th{" class=\"rec\"" if c in REC else ""}>{c}{" ★" if c in REC else ""}</th>' for c in cols) + "</tr></thead>"
    b = "".join("<tr><th>" + r[0] + "</th>" + "".join(
        f'<td class="{cls}">{tx}</td>' if cls else f"<td>{tx}</td>" for tx, cls in r[1:]) + "</tr>" for r in rows)
    return f'<div class="rv-scroll"><table class="rv-matrix">{h}<tbody>{b}</tbody></table></div>'


compare = ('<section class="rv-view" id="compare">\n'
           '<h2>15 · Where it sits</h2><div class="rv-strip" data-strip="15"></div>'
           + matrix(["Now", "15A", "15B", "15C"], [
               ["Reach pause with the thumb", ("Open the player", "worst"), ("Top edge, small", ""), ("Lower middle", ""), ("Bottom, 48 px", "best")],
               ["Drawing area kept", ("Whole", "best"), ("Whole", "best"), ("Less 120 px", "worst"), ("Less 50 px", "")],
               ["Controls", ("None", "worst"), ("Play/pause", ""), ("Prev, pause, next, time", "best"), ("Pause, next", "")],
               ["Cost", ("—", ""), ("½ day", "best"), ("1½ days", "worst"), ("1 day", "")]])
           + '<h2>16 · Album art</h2><div class="rv-strip" data-strip="16"></div>'
           + matrix(["16A", "16B"], [
               ["Fits Moss's no-icons home", ("Yes", "best"), ("No", "worst")],
               ["Tells podcasts apart at a glance", ("By title only", "worst"), ("By cover", "best")]])
           + "</section>\n")

appendix = ('<section class="rv-view" id="appendix">\n'
            '<details><summary>Design system used</summary><p class="rv-notes">design/_kit/paper.css (phone paper system from apps/phone/core). '
            'Proposed additions marked NEW: .np-row, .np-title, .np-sub, .np-btn, .np-track, .np-art, .np-card. No new colours: progress uses the Moss ink, glyphs the text colour.</p></details>\n'
            '<details><summary>Regions and their limits</summary><ul class="rv-notes">'
            '<li>Title: one line, ellipsis; artist and source app: one line, ellipsis. Text direction per string (Arabic titles right-aligned within the row).</li>'
            '<li>Strip: 50 px (2 px rule + 48 px row); hides while searching and while nothing qualifies.</li></ul></details>\n'
            '<details><summary>For engineering</summary><ul class="rv-notes">'
            '<li>A NotificationListenerService in Moss (Prune\'s cannot be shared: getActiveSessions checks the caller owns the listener). onNotificationPosted ignored.</li>'
            '<li>MediaSessionManager.getActiveSessions + addOnActiveSessionsChangedListener; MediaController.Callback for metadata, state and position, registered only while home is resumed.</li>'
            '<li>Pick: the playing session, else the most recently paused within the window (17). Controls via transportControls.</li>'
            '<li>HyperOS: the listener needs autostart and no battery restriction, or it is unbound; Settings shows when access is lost.</li>'
            '<li>The old gesture idea "Spotify on butternut: play/pause" (desktop playback) is separate; this is phone playback only.</li></ul></details>\n'
            "</section>\n")

top_ = ('<header class="rv-top"><div class="rv-wrap"><div class="rv-title"><h1>Moss now playing</h1>'
        '<span>Round 1 · all decided (15C 16A 17A) · design system: design/_kit/paper.css</span></div>'
        f'<nav class="rv-nav">{nav}</nav></div></header>\n')

page = head + "<body>\n" + top_ + '<main class="rv-wrap">\n' + decide + compare + views + appendix + "</main>\n" + script + "\n</body>\n</html>\n"
out = root / "design/moss-media/moss-media.html"
out.write_text(page)
print(out, len(page) // 1024, "KB")
