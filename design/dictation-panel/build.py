#!/usr/bin/env python3
"""Build design/dictation-panel/dictation-panel.html: the dictation panel, its ending and the picker.

Usage: python3 design/dictation-panel/build.py <repo root> <ui-mockups template.html>
Frames use design/_kit/kit.css and are hazel's screen in logical px (1536x864). All text is made up.
"""
import pathlib
import random
import re
import sys

root = pathlib.Path(sys.argv[1])
tpl = pathlib.Path(sys.argv[2]).read_text()
here = root / "design/dictation-panel"
kit = (root / "design/_kit/kit.css").read_text()
W, H = 1536, 864
head, rest = tpl.split("<body>", 1)
head = head.replace("picked while you were away", "picked by the agent, to confirm")
head = head.replace("FEATURE — design review, round 1", "Dictation — design review, round 1")
head = re.sub(r"(/\* kit:start[\s\S]*?\*/)[\s\S]*?(/\* kit:end \*/)", lambda m: m.group(1) + "\n" + kit + "\n" + m.group(2), head)
script = re.search(r"<script>[\s\S]*</script>", rest).group(0)


def i(name, cls=""):
    return f'<span class="i i-{name} {cls}"></span>'


def kbd(k):
    return f'<span class="kbd" style="margin-left:0">{k}</span>'


def wave(n=40, mode="speech", seed=3):
    r, out = random.Random(seed), []
    for k in range(n):
        talk = mode == "speech" and not n * .3 < k < n * .42 and not n * .72 < k < n * .78
        h = r.randint(6, 19) if talk else r.randint(2, 4)
        out.append(f'<b class="{"s" if talk else ""}" style="height:{h}px"></b>')
    return f'<span class="wave">{"".join(out)}</span>'


# ---------- the desktop behind ----------
def bar_item(glyph, text="", cls=""):
    small = f"<small>{text}</small>" if text else ""
    return f'<div class="bar-item {cls}">{i(glyph)}{small}</div>'


def bar(item):
    ws = '<span class="bar-ws on"></span><span class="bar-ws"></span><span class="bar-ws"></span>'
    return ('<div class="bar"><div class="bar-clock">14<br>40</div>' + bar_item("mail", "2") + ws + '<span class="grow"></span>'
            + bar_item("agent", "3", "live") + item + '<span class="grow"></span>'
            + bar_item("sync") + bar_item("wifi") + bar_item("vol") + bar_item("bat", "64") + "</div>")


REC, WAIT, IDLE = bar_item("mic", "00:42", "err"), bar_item("clock", "", "live"), ""


def desk(typed=""):
    chat = ('<div class="win focused" style="left:8px;top:8px;width:944px;height:848px;padding:20px 40px">'
            f'<div class="row muted" style="margin-bottom:20px">{i("agent", "sm")}<span class="grow">Quarterly review · draft the mail</span><span class="cap">T3 Code</span></div>'
            '<div style="max-width:640px;line-height:1.6"><p class="med">I read the notes from the last two reviews.</p>'
            '<p>They cover the office budget, the hiring plan and the release schedule. The mail can go out before Monday, so that everyone has a day to answer.</p>'
            '<p>Two things are still open: who presents the budget, and whether the hiring plan includes the two spring positions.</p>'
            '<p>Which three points should the review mail cover?</p></div>'
            f'<div class="card" style="position:absolute;left:40px;right:40px;bottom:24px;height:112px;border-color:var(--outline)">{typed or "<span class=faint>Reply…</span>"}</div></div>')
    log = [("a41c09e", "notes: decisions from Tuesday"), ("77b2d10", "hiring: two spring positions"),
           ("0c9ef52", "release: move the freeze"), ("d5512aa", "budget: new office")]
    term = ('<div class="win" style="left:960px;top:8px;width:532px;height:848px"><pre class="term"><b>~/review</b> $ ls\n'
            "budget.ods   hiring.md   notes.md   release.md\n\n<b>~/review</b> $ git log --oneline | head -4\n"
            + "".join(f'<span class="t-warn">{h}</span> {t}\n' for h, t in log) + "\n<b>~/review</b> $ </pre></div>")
    return chat + term


def frame(body, item=REC, key=False, crop=None, mode="light", typed=""):
    c = f' data-crop="{crop}"' if crop else ""
    k = " data-key" if key else ""
    return (f'<div class="rv-frame" data-w="{W}" data-h="{H}"{k}{c}><div class="app {mode}" style="color-scheme:{mode}">'
            f"{desk(typed)}{bar(item)}{body}</div></div>")


def panel(pos, inner, w=320, diff=True, extra=""):
    return f'<div class="dict{" rv-diff" if diff else ""}" style="{pos};width:{w}px;{extra}">{inner}</div>'


def head_row(dot, timer, right):
    return f'<div class="head"><span class="dot {dot}"></span><span class="timer">{timer}</span>{right}</div>'


def line(text, cls=""):
    return f'<div class="line {cls}">{text}</div>'


FULLCROP = "0,0,1536,520"
SAID = "Second, the hiring plan for spring. Third, the schedule for the summer release."
SAID_AR = "ثانيًا، خطة التوظيف للربيع. ثالثًا، موعد إصدار الصيف."
FULL = "First, the budget for the new office. " + SAID


# ---------- Now ----------
def now(dot, timer, level, *lines):
    right = '<span class="grow"></span><span class="line">EN · work · butternut</span>'
    return panel("left:8px;top:8px", head_row(dot, timer, right)
                 + f'<div class="meter" style="margin:2px 0;flex:none"><b style="width:{level}%"></b></div>'
                 + line("Mic: Built-in digital microphone &nbsp; Super+Alt+M ⇄") + "".join(lines), diff=False)


KEYS = line("Super+D stops · Super+Ctrl+D cancels")
NOW = {
    "recording": frame(now("", "00:42", 46, line("Draft saved · 3 of 4 parts transcribed"), KEYS), key=True, crop=FULLCROP),
    "quiet": frame(now("", "03:20", 8, line("Draft saved · 7 of 7 parts transcribed"), line("No speech: stops in 7 s", "warn"), KEYS)),
    "waiting": frame(now("wait", "09:20", 0, line("Transcribing 26 of 42 · about 2 min left"), line("Super+Ctrl+D cancels, the recording is kept")), WAIT),
}

# ---------- 1A beside the bar ----------
AT = "right:44px;top:356px"


def slab(top, words, left, right, attr=""):
    return panel(AT, top + f'<div class="words" {attr}>{words}</div>'
                 + f'<div class="row line" style="margin-top:4px"><span class="grow clip">{left}</span><span>{right}</span></div>', 300)


def warned(a, b=""):
    return f'<span class="warn med">{a}</span><br><span class="muted">{b}</span>'


STOPS = kbd("Super+D") + " stops"
RECORDING = slab(head_row("", "00:42", wave()), SAID, "English · work", STOPS)
V1A = {
    "recording": frame(RECORDING, key=True, crop=FULLCROP),
    "holding the key": frame(slab(head_row("", "00:03", wave(12)), '<span class="muted">Listening. The words appear at your first pause.</span>', "English · work", "Let go to stop")),
    "quiet": frame(slab(head_row("", "03:20", wave(mode="noise")), warned("No speech: stops in 7 s.", "What you said so far is pasted."), "English · work", STOPS)),
    "silent mic": frame(slab(head_row("warnd", "00:09", wave(mode="noise")), warned("The headset sends only silence.", "Try the next mic: built-in."), "English · work", kbd("Super+Alt+M") + " next mic")),
    "waiting": frame(slab(head_row("wait", "09:20", '<span class="meter grow"><b style="width:60%"></b></span><span class="line">about 2 min left</span>'), SAID, "English · work", kbd("Super+Ctrl+D") + " cancels"), WAIT),
    "arabic": frame(slab(head_row("", "00:42", wave()), SAID_AR, "Arabic · work", STOPS, 'dir="rtl" lang="ar"')),
    "dark": frame(RECORDING, mode="dark"),
}


# ---------- 1B strip ----------
def strip(dot, timer, mid, right):
    return panel("left:430px;top:8px", head_row(dot, timer, mid + f'<span class="line">{right}</span>'), 640, extra="padding:6px 12px")


def small_wave(mode="speech"):
    return f'<span style="width:120px;display:flex;flex:none">{wave(30, mode)}</span>'


V1B = {
    "recording": frame(strip("", "00:42", small_wave() + '<span class="grow clip">…Third, the schedule for the summer release.</span>', STOPS), key=True, crop=FULLCROP),
    "quiet": frame(strip("", "03:20", small_wave("noise") + '<span class="grow warn med">No speech: stops in 7 s</span>', STOPS)),
    "waiting": frame(strip("wait", "09:20", '<span class="meter" style="width:120px"><b style="width:60%"></b></span><span class="grow muted">About 2 min left</span>', kbd("Super+Ctrl+D") + " cancels"), WAIT),
}


# ---------- 1C icon only ----------
def toast(body, acts="", diff=True, crit=""):
    return (f'<div class="toast {crit}{" rv-diff" if diff else ""}" style="position:absolute;right:44px;top:8px"><div class="row"><span class="summary grow">Dictation</span>'
            f'<span class="time">now</span></div><div class="body">{body}</div>{acts}</div>')


def bar_level(widths, diff=" rv-diff", timer="00:42"):
    rows = "".join(f'<div style="height:2px;width:{w}px;border-radius:var(--radius-pill);background:var(--accent);margin:1px auto"></div>' for w in widths)
    return f'<div class="bar-item err{diff}">{i("mic")}<small>{timer}</small><div style="width:22px;margin-top:4px">{rows}</div></div>'


V1C = {
    "recording": frame("", bar_level((6, 12, 18, 9, 15, 20, 11, 5, 3, 3, 13, 19, 8, 14)), key=True, crop=FULLCROP),
    "quiet": frame(toast("No speech: stops in 7 s."), bar_level((3, 2, 3, 3, 2, 3, 2, 3, 3, 2, 3, 2, 3, 3), "", "03:20")),
    "waiting": frame("", bar_item("clock", "2 min", "live rv-diff")),
}


# ---------- 2 the ending ----------
def buttons(wrap, first, *labels):
    return f'<div class="{wrap}">' + "".join(f'<span class="action{" " + first if n == 0 else ""}">{x}</span>' for n, x in enumerate(labels)) + "</div>"


def ending(dot, title, body, acts="", right=""):
    return panel(AT, f'<div class="head"><span class="dot {dot}"></span><span class="med grow">{title}</span><span class="line">{right}</span></div>'
                 f'<div class="words muted">{body}</div>{acts}', 300)


CR2 = "940,0,596,560"
NOW2 = {
    "moved away": frame(toast("You moved to another window, so the text was copied, not typed. Paste it where it belongs.", diff=False), IDLE, key=True, crop=CR2),
    "pasted": frame("", IDLE, typed=FULL),
    "failed": frame(toast("Draft not delivered (2 segments failed); the recording is saved. Open “Dictation drafts” in the launcher, or run `dictate recover --latest --type`.", diff=False, crit="critical"), IDLE),
}
V2A = {
    "moved away": frame(ending("warnd", "Copied, not pasted", "You moved to another window.", buttons("dict-actions", "main", "Paste here", "Close")), IDLE, key=True, crop=CR2),
    "pasted": frame(ending("done", "Pasted into T3 Code", FULL, right="20 words"), IDLE, typed=FULL),
    "failed": frame(ending("warnd", "2 of 7 parts are missing", "The recording is safe. Nothing was pasted.", buttons("dict-actions", "main", "Try again", "Paste the rest", "Close")), IDLE),
}
V2B = {
    "moved away": frame(toast("Copied, not pasted: you moved to another window.", buttons("toast-actions", "focus", "Paste here")), IDLE, key=True, crop=CR2),
    "failed": frame(toast("2 of 7 parts are missing. The recording is safe, nothing was pasted.", buttons("toast-actions", "focus", "Try again", "Paste the rest"), crit="critical"), IDLE),
}

# ---------- 3 the picker ----------
CR3 = "375,182,786,496"


def launcher(placeholder, body, foot, crumb="", diff=True, typed=""):
    cr = f'<span class="l-crumb">{crumb}</span>' if crumb else ""
    return (f'<div class="launcher{" rv-diff" if diff else ""}" style="left:383px;top:190px"><div class="l-search">{i("back")}{cr}{typed}<span class="l-caret"></span>'
            f'<span class="faint grow">{placeholder}</span></div><div class="l-main">{body}</div><div class="l-foot">{foot}</div></div>')


def row(text, acc="", sel=False, glyph=""):
    return f'<div class="l-row{" sel" if sel else ""}">{i(glyph, "sm") if glyph else ""}<span class="grow clip">{text}</span><span class="acc">{acc}</span></div>'


def wide(section, rows):
    return f'<div class="l-list" style="width:auto;flex:1;border:0"><div class="l-sec">{section}</div>{rows}</div>'


def enter(verb):
    return f'<span class="grow"></span><span>{verb} {kbd("↵")}</span>'


def rows_of(texts):
    return "".join(row(t, sel=n == 0) for n, t in enumerate(texts))


flat = rows_of([
    "Paste last dictation", "Microphone: Built-in digital microphone (automatic): change", "Language: follows the keyboard: change",
    "Mode: pasted at the end (batch): switch", "Next dictation: work", "Next dictation: personal",
    "Interrupted  ·  02:14  ·  12-31 17:05  ·  (not transcribed yet)  &#35;a41c",
    "Delivered  ·  00:42  ·  01-01 14:31  ·  First, the budget for the new office. Second, the hiring plan for spring. Third  &#35;77b2",
    "Delivered  ·  00:09  ·  01-01 13:58  ·  Move the freeze to the week after  &#35;0c9e",
    "Delivered  ·  01:20  ·  01-01 11:12  ·  ثانيًا، خطة التوظيف للربيع  &#35;d551",
    "Cancelled  ·  00:05  ·  12-31 18:40  ·  Never mind  &#35;be07"])
second = rows_of(["Copy text", "Type text into the focused window", "Retranscribe and copy", "Discard"])
NOW3 = {
    "open": frame(launcher("Dictation", wide("Entries (11)", flat), enter("Select"), diff=False), IDLE, key=True, crop=CR3),
    "a draft": frame(launcher("Dictation", wide("Entries (4)", second), enter("Select"), diff=False), IDLE),
}

drafts = ('<div class="l-list"><div class="l-sec"><span class="warn">Not pasted yet · 1</span></div>' + row("Not transcribed yet · 2 min", "Thu 17:05")
          + '<div class="l-sec">Last 7 days</div>' + row("First, the budget for the new office", "14:31", True) + row("Move the freeze to the week after", "13:58")
          + row('<bdi lang="ar">ثانيًا، خطة التوظيف للربيع</bdi>', "11:12") + row("Never mind", "Thu 18:40")
          + '<div class="l-sec">Next dictation</div>' + row("Language", "Follows the keyboard") + row("Microphone", "Built-in") + "</div>")
facts = [("Pasted into", "T3 Code"), ("Recorded", "Today 14:31 · 42 s"), ("Language", "English"), ("Kept until", "8 January")]
detail = (f'<div class="l-detail"><div style="font-size:var(--size-title);line-height:1.5">{FULL}</div><dl class="kv">'
          + "".join(f"<dt>{a}</dt><dd>{b}</dd>" for a, b in facts) + "</dl></div>")
foot = f'<span>All actions {kbd("Ctrl")} {kbd("B")}</span><span class="grow"></span><span>Copy {kbd("Ctrl")} {kbd("C")}</span><span>Paste {kbd("↵")}</span>'
menu = ('<div class="l-menu">' + row("Paste", "↵", True) + row("Copy", "Ctrl C") + row("Play the recording", "Ctrl P") + row("Transcribe again", "Ctrl R")
        + row("Transcribe again as Arabic") + row("Discard…", "Ctrl X") + "</div>")
langs = row("Follows the keyboard", "now English", True) + row("English") + row("Arabic") + row("Mixed", "recognised as you speak")
V3A = {
    "open": frame(launcher("Search what you dictated", drafts + detail, foot, "Dictation"), IDLE, key=True, crop=CR3),
    "actions": frame(launcher("Search what you dictated", drafts + detail + menu, foot, "Dictation"), IDLE),
    "language": frame(launcher("", wide("Language of the next dictations", langs), enter("Choose"), "Dictation"), IDLE),
}
commands = [("Paste last dictation", "First, the budget for…"), ("Dictation drafts", "1 not pasted yet"), ("Dictation language: Arabic", ""), ("Dictation language: English", ""),
            ("Dictation language: follow the keyboard", "now"), ("Dictation microphone", "Built-in"), ("Dictation mode: type at each pause", "")]
V3B = {"open": frame(launcher("", wide("Results", "".join(row(t, a, n == 0, "mic") for n, (t, a) in enumerate(commands))), enter("Run"), typed="dict"), IDLE, key=True, crop=CR3)}

# ---------- views ----------
VIEWS = [
    ("Now", 1, "Now", "<b>Now</b> · five small grey lines in the top-left corner, over the window you work in", NOW, []),
    ("1A", 1, "1A Beside the bar", "<b>1A Beside the bar</b> · the bar's dictation icon opens into a small panel next to it · medium", V1A, [
        "The waveform is coloured only where speech was recognised, so noise no longer looks like talking.",
        "The size never changes: a warning takes the place of the words.",
        "The computer that transcribes, and the mic, are named only when something is wrong; both stay in the icon's tooltip."]),
    ("1B", 1, "1B Strip", "<b>1B Strip</b> · one line at the top centre · medium", V1B, ["Silent mic and holding the key: one line, as in Quiet."]),
    ("1C", 1, "1C Icon only", "<b>1C Icon only</b> · no panel; the bar icon grows a level, trouble comes as a notice · small", V1C, []),
    ("Now-2", 2, "Now: ending", "<b>Now</b> · the panel vanishes; trouble appears in another corner, without a button", NOW2, []),
    ("2A", 2, "2A In place", "<b>2A In place</b> · the panel says where the text went, with the fix as a button · medium", V2A, [
        "Pasted: leaves after 3 seconds. Trouble: stays until you act.",
        "Paste here is meant to land in the window you are in, so a click must not take the keyboard away from it.",
        "Drawn beside the bar (1A); works the same in the strip (1B)."]),
    ("2B", 2, "2B Notice with buttons", "<b>2B Notice with buttons</b> · as now, but the notice carries the fix · small", V2B, ["Pasted: as now, nothing is said."]),
    ("Now-3", 3, "Now: picker", "<b>Now</b> · settings and drafts in one flat list; a second list for what to do", NOW3, []),
    ("3A", 3, "3A Dictation page", "<b>3A Dictation page</b> · drafts with their full text beside them; Enter pastes · large", V3A, [
        "Built like the SharePoint page that is already in the launcher.",
        "Transcribe again as Arabic repairs a dictation made with the wrong keyboard layout."]),
    ("3B", 3, "3B Plain commands", "<b>3B Plain commands</b> · every setting is its own launcher entry; drafts stay a list · small", V3B, ["Dictation drafts: opens today's list, without the settings."]),
]
RECOMMENDED = {"1A", "2A", "3A"}
views = ""
for vid, dec, _, lede, states, notes in VIEWS:
    btns = "".join(f'<button data-state="{s}">{s.capitalize()}</button>' for s in states)
    body = "".join(f'<div class="rv-state" data-state="{s}">{f}</div>' for s, f in states.items())
    more = f'<details><summary>Notes ({len(notes)})</summary><ul class="rv-notes">{"".join(f"<li>{x}</li>" for x in notes)}</ul></details>' if notes else ""
    views += f'<section class="rv-view" id="{vid}" data-decision="{dec}"><p class="rv-lede">{lede}</p><div class="rv-states">{btns}</div>{body}{more}</section>\n'

nav = ('<nav class="rv-nav"><a href="#decide">Decide</a><a href="#compare">Compare</a>'
       + "".join(f'<a href="#{v[0]}"{" class=rec" if v[0] in RECOMMENDED else ""}>{v[2]}</a>' for v in VIEWS) + '<a href="#appendix">Appendix</a></nav>')


# Round 1 answers: 1 to 4 by the owner, 5 by the agent (not yet confirmed).
PICKS = {1: ("A", "decided"), 2: ("A", "decided"), 3: ("A", "decided"), 4: ("yes", "decided"), 5: ("A", "agent")}


def question(n, title, opts, why, principles, detail_items):
    o = "".join(f'<label{" class=rec" if k == 0 else ""}><input type="radio" name="q{n}" value="{v}"{" checked" if v == PICKS[n][0] else ""}><span>{t}</span>'
                f'{"<span class=rv-tag>Recommended</span>" if k == 0 else ""}</label>' for k, (v, t) in enumerate(opts))
    p = "".join(f'<span class="rv-principle">{x}</span>' for x in principles)
    d = "".join(f"<li>{x}</li>" for x in detail_items)
    return (f'<article class="rv-q" data-q="{n}" data-status="{PICKS[n][1]}"><h3><b>{n}</b>{title}</h3><div class="rv-opts">{o}</div>'
            f'<p class="rv-why" data-why>{why} {p}</p><details><summary>What it gives up, and why not the others</summary><ul class="rv-notes">{d}</ul></details></article>')


decide = ('<section class="rv-view" id="decide"><p class="rv-lede">What dictation shows you: while you talk, when it ends, and when you look for a text.</p>'
          + question(1, "Where does dictation show itself while you talk?",
                     [("A", "<b>1A</b> Beside the bar <small>· medium</small>"), ("B", "<b>1B</b> Strip <small>· medium</small>"), ("C", "<b>1C</b> Icon only <small>· small</small>")],
                     "<b>Why 1A:</b> icon, panel and click-to-stop sit together, and the first lines of your window stay free.", ["Proximity", "One focal point"],
                     ["<b>1A gives up:</b> it covers 300 px of a window tiled on the right.", "<b>Not 1B:</b> it covers the top of your window, and one line can't hold words and a warning.",
                      "<b>Not 1C:</b> 36 px can't say why something is wrong, so trouble arrives in another corner."])
          + question(2, "How do you learn where the text went?",
                     [("A", "<b>2A</b> In place <small>· medium</small>"), ("B", "<b>2B</b> Notice with buttons <small>· small</small>")],
                     "<b>Why 2A:</b> your eyes are already on the panel, and the fix is one click instead of a command to type.", ["Visibility of system status", "Error recovery"],
                     ["<b>2A gives up:</b> the panel stays 3 seconds longer after each dictation.", "<b>Not 2B:</b> success stays silent, so a paste that missed looks the same as one that landed."])
          + question(3, "How do you find a text or change a setting?",
                     [("A", "<b>3A</b> Dictation page <small>· large</small>"), ("B", "<b>3B</b> Plain commands <small>· small</small>")],
                     "<b>Why 3A:</b> you recognise the right draft by reading it, and Enter pastes it at once.", ["Recognition over recall"],
                     ["<b>3A gives up:</b> the most work of all, and a launcher page to maintain.", "<b>Not 3B:</b> drafts stay cut off after one line, and five more entries fill the launcher."])
          + question(4, "Show the recognised words while you talk, though they're pasted at the end?",
                     [("yes", "Yes, the last sentence"), ("no", "No, only that it hears you")],
                     "<b>Why yes:</b> a wrong language or a bad mic shows at the first pause, not after five minutes.", ["Visibility of system status"],
                     ["<b>Yes gives up:</b> your words are visible to anyone looking at the screen, or at a shared one.", "<b>Not no:</b> “3 of 4 parts transcribed” can't tell you that the text is nonsense.", 'Yes is drawn in <a href="#1A">1A</a>.'])
          + question(5, "Should dictation make a sound?",
                     [("A", "<b>5A</b> Only when it stops by itself"), ("B", "<b>5B</b> Start, stop and pasted"), ("C", "<b>5C</b> Never")],
                     "<b>Why 5A:</b> if you talk while looking elsewhere, you hear that nobody is listening any more.", ["Error prevention"],
                     ["<b>5A gives up:</b> now and then, a sound in a quiet room.", "<b>Not 5B:</b> three sounds per dictation, and the first can end up in the recording.", "<b>Not 5C:</b> a dead mic goes unnoticed until you look up."])
          + '<div class="rv-answer"><output id="rv-answer">Pick above, then paste this in the chat</output><button id="rv-copy">Copy</button></div></section>')


def matrix(cols, rows):
    """Cells starting with + are the best of their row, with - the worst."""
    h = "".join(f'<th{" class=rec" if c.endswith("★") else ""}>{c}</th>' for c in cols)
    mark = {"+": " class=best", "-": " class=worst"}
    b = "".join(f"<tr><th>{r[0]}</th>" + "".join(f'<td{mark.get(c[0], "")}>{c.lstrip("+-")}</td>' for c in r[1:]) + "</tr>" for r in rows)
    return f'<div class="rv-scroll"><table class="rv-matrix"><thead><tr><th></th>{h}</tr></thead><tbody>{b}</tbody></table></div>'


compare = ('<section class="rv-view" id="compare"><h2>1 · While you talk</h2><div class="rv-strip" data-strip="1" style="grid-template-columns:repeat(auto-fit,minmax(min(100%,560px),1fr))"></div>'
           + matrix(["Now", "1A Beside the bar ★", "1B Strip", "1C Icon only"], [
               ["You see that it hears you", "-Level moves for noise too", "+Speech is coloured", "+Speech is coloured", "Tiny level"],
               ["Trouble is told", "Among the grey lines", "+In place of the words", "One short line", "-In another corner"],
               ["What it covers", "-First lines of your window", "Edge of the right window", "-Top of your window", "+Nothing"],
               ["Size while recording", "-Grows with each message", "+Fixed", "+Fixed", "+Fixed"],
               ["Work to build", "+None", "Medium", "Medium", "Small"]])
           + '<h2>2 · The ending</h2><div class="rv-strip" data-strip="2" style="grid-template-columns:repeat(auto-fit,minmax(min(100%,560px),1fr))"></div>'
           + matrix(["Now", "2A In place ★", "2B Notice with buttons"], [
               ["You know it was pasted, and where", "-No", "+Yes, for 3 seconds", "-No"],
               ["Fixing a miss", "-Launcher, or a command", "+One click", "+One click"],
               ["Where you look", "Another corner", "+Same place", "Another corner"],
               ["Work to build", "+None", "Medium", "Small"]])
           + '<h2>3 · Finding a text, changing a setting</h2><div class="rv-strip" data-strip="3" style="grid-template-columns:repeat(auto-fit,minmax(min(100%,560px),1fr))"></div>'
           + matrix(["Now", "3A Dictation page ★", "3B Plain commands"], [
               ["Reading a draft before choosing", "-First words only", "+Full text beside it", "-First words only"],
               ["Paste an older draft", "-Three lists or steps", "+Open, choose", "-Three lists or steps"],
               ["Switch to Arabic", "Open, choose, choose", "Open, choose, choose", "+One command"],
               ["Work to build", "+None", "Large", "Small"]])
           + '<h2>4 · Words while you talk</h2><p class="rv-notes">Yes: drawn in <a href="#1A">1A</a>. No: the same panel without the sentence.</p>'
           + '<h2>5 · Sound</h2><p class="rv-notes">Nothing is drawn.</p></section>')

appendix = ('<section class="rv-view" id="appendix"><details><summary>Design system used</summary><p class="rv-notes">design/_kit/kit.css, the desktop kit. Hazel shows the same roles in its wallpaper colours. '
            "Proposed additions: the waveform (accent = speech) and buttons inside the panel. No new colours, sizes or fonts.</p></details>"
            '<details><summary>Regions and their limits</summary><p class="rv-notes">1A: 300 px wide, 44 px from the right edge, two lines of words; longer text loses its start, so the newest words stay. '
            "2A: at most three buttons. 3A: 344 px list, full text beside it.</p></details>"
            '<details><summary>For engineering</summary><ul class="rv-notes"><li>1A: layer-shell anchored right only, so centred on the edge; the bar item is in modules-center, whose items shift it by some px. The engine already sends level and speech.</li>'
            "<li>2A: the panel must outlive the recorder; input region over the buttons only, keyboard mode none. Not tested: that Sway leaves the focus alone on such a click.</li>"
            "<li>3A: a vicinae extension next to sharepoint; data from <code>dictate drafts --json</code>. Playing a draft and transcribing it in another language are new.</li>"
            "<li>4: the engine sends the words only in stream mode today.</li><li>All drafts shown are made up.</li></ul></details></section>")

page = (head + '<body>\n<header class="rv-top"><div class="rv-wrap"><div class="rv-title"><h1>Dictation</h1>'
        + "<span>Round 1 · 1 to 4 decided, 5 to confirm · design system: design/_kit/kit.css</span></div>" + nav + "</div></header>\n"
        + '<main class="rv-wrap">' + decide + compare + views + appendix + "</main>\n" + script + "\n</body>\n</html>\n")
(here / "dictation-panel.html").write_text(page)
print("wrote", here / "dictation-panel.html")
