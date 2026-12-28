#!/usr/bin/env python3
"""Build design/lock-screen/lock-screen.html: what the desktop lock screen shows.

Usage: python3 design/lock-screen/build.py <repo root> <ui-mockups template.html>
Frames use design/_kit/kit.css (the desktop kit, lock-screen section). Frames are hazel's
screen in logical px (1920x1080 at scale 1.25 = 1536x864). All figures are made up.
"""
import pathlib
import re
import sys

root = pathlib.Path(sys.argv[1])
tpl = pathlib.Path(sys.argv[2]).read_text()
here = root / "design/lock-screen"
kit = (root / "design/_kit/kit.css").read_text()

W, H = 1536, 864

head, rest = tpl.split("<body>", 1)
head = head.replace("FEATURE — design review, round 1", "Lock screen — design review, round 1")
head = re.sub(r"(/\* kit:start[\s\S]*?\*/)[\s\S]*?(/\* kit:end \*/)", lambda m: m.group(1) + "\n" + kit + "\n" + m.group(2), head)
script = re.search(r"<script>[\s\S]*</script>", rest).group(0)


def i(name, cls=""):
    return f'<span class="i i-{name} {cls}"></span>'


def frame(body, key=False, crop=None, mode="light"):
    k = " data-key" if key else ""
    c = f' data-crop="{crop}"' if crop else ""
    return f'<div class="rv-frame" data-w="{W}" data-h="{H}"{k}{c}><div class="app {mode}"><div class="lock">{body}</div></div></div>'


def disc(typing=False, extra=""):
    t = " typing" if typing else ""
    return f'<div class="lock-disc{t}"><div class="clock">14:40</div><div class="date">Monday, 28 December</div>{extra}</div>'


def plate(x, y, w, inner, diff=False, anchor="left:{x}px;top:{y}px"):
    d = " rv-diff" if diff else ""
    pos = anchor.format(x=x, y=y)
    return f'<div class="lock-plate{d}" style="{pos};width:{w}px">{inner}</div>'


def row(t, glyph, text, cls="", note=""):
    n = f'<span class="faint cap">{note}</span>' if note else ""
    return f'<div class="lock-row {cls}"><span class="t">{t}</span>{i(glyph, "sm")}<span class="grow clip">{text}</span>{n}</div>'


# ---------- the ledger (1A), with the privacy level as a parameter ----------
def ledger_rows(names=True):
    if names:
        return [
            row("14:31", "warn", "<b class='med'>routelab</b> · review of MR !312 asks you to pick", "needs"),
            row("14:36", "check", "<b class='med'>nixconf</b> · lock screen mockups finished"),
            row("14:22", "check", "butternut built hazel's system", note="6 min"),
            row("14:18", "mail", "2 mails · Ahmed Samir, GitLab"),
            row("14:05", "down", "14 files from wildflower (Camera)"),
        ]
    return [
        row("14:31", "warn", "1 agent waiting for you", "needs"),
        row("14:36", "check", "1 agent finished"),
        row("14:22", "check", "1 build finished", note="6 min"),
        row("14:18", "mail", "2 new mails"),
        row("14:05", "down", "14 files synced"),
    ]


def ledger(names=True, diff=False, busy=True):
    if busy:
        inner = ('<div class="hd">Since you locked at 14:02 · 38 min</div>' + "".join(ledger_rows(names))
                 + f'<div class="lock-row faint cap" style="margin-top:var(--space-sm)"><span class="t"></span>{i("agent","sm")}<span>3 agents still working</span></div>')
    else:
        inner = ('<div class="hd">Since you locked at 14:02 · 38 min</div>'
                 + f'<div class="lock-row muted"><span class="t"></span>{i("check","sm")}<span>Nothing new</span></div>'
                 + f'<div class="lock-row faint cap"><span class="t"></span>{i("agent","sm")}<span>3 agents still working</span></div>')
    return plate(48, 0, 420, inner, diff, anchor="left:{x}px;bottom:48px")


def corner(diff_music=False):
    music = (f'<div class="lock-row{" rv-diff" if diff_music else ""}">{i("music","sm")}<span class="grow clip">Says · Nils Frahm</span>'
             f'<span class="faint cap">3:12 / 8:39</span></div>')
    inner = (f'<div class="lock-row">{i("bat","sm")}<span class="grow">64 % · 3 h 10 left</span></div>'
             f'<div class="lock-row">{i("phone","sm")}<span class="grow">wildflower 81 %</span></div>' + music)
    return plate(0, 0, 280, inner, anchor="right:48px;bottom:48px")


NOW = frame(disc(), key=True, crop="528,192,480,480")

L1A = {
    "busy": frame(disc() + ledger(diff=True) + corner(diff_music=True), key=True, crop="0,400,1536,464"),
    "quiet": frame(disc() + ledger(busy=False) + corner()),
    "typing": frame(disc(typing=True) + ledger() + corner()),
    "dark": frame(disc() + ledger() + corner(), mode="dark"),
}

# ---------- 1B status board ----------
def card(label, big, sub, cls=""):
    return (f'<div class="lock-plate {cls}" style="position:static;flex:1"><div class="hd">{label}</div>'
            f'<div class="title">{big}</div><div class="muted cap">{sub}</div></div>')


board = ('<div class="rv-diff" style="position:absolute;left:48px;right:48px;bottom:48px;display:flex;gap:var(--space-md)">'
         + card("Agents", "3 working", "<span class='warn'>1 waiting for you</span>")
         + card("Builds", "butternut idle", "last: hazel, 6 min ago")
         + card("Mail", "4 unread", "2 since 14:02")
         + card("Power", "64 % · 3 h 10", "wildflower 81 %")
         + card("Sync", "up to date", "14 files at 14:05")
         + card("Data today", "2.4 GB", "of 10 GB · metered")
         + card("Playing", "Says", "Nils Frahm · 3:12")
         + "</div>")
L1B = {"busy": frame(disc() + board, key=True, crop="0,400,1536,464")}

# ---------- 1C day page ----------
def day_line():
    # 07:00-23:00 = 16 h over 640 px; focus blocks from the attention tracker (made up)
    blocks = [(8.5, 10.25), (10.75, 12.0), (13.0, 14.0)]
    x = lambda h: (h - 7) / 16 * 640
    segs = "".join(f'<div style="position:absolute;left:{x(a):.0f}px;width:{x(b) - x(a):.0f}px;top:0;bottom:0;background:var(--accent);border-radius:var(--radius-control)"></div>' for a, b in blocks)
    now = f'<div style="position:absolute;left:{x(14.67):.0f}px;top:-6px;bottom:-6px;width:2px;background:var(--fg)"></div>'
    ticks = "".join(f'<span style="position:absolute;left:{x(h):.0f}px;top:18px" class="faint cap">{h:02d}</span>' for h in (7, 11, 15, 19, 23))
    return f'<div style="position:relative;width:640px;height:12px;background:var(--surface-container);border-radius:var(--radius-control);margin:var(--space-md) 0 28px">{segs}{now}{ticks}</div>'


day_inner = ('<div class="hd">Today</div>' + day_line()
             + f'<div class="lock-row">{i("clock","sm")}<span class="grow">Focus 3 h 40 · longest 1 h 45</span></div>'
             + f'<div class="lock-row">{i("pen","sm")}<span class="grow">Grove: nothing recorded today</span></div>'
             + f'<div class="lock-row">{i("sun","sm")}<span class="grow">Sunset 17:06 · 2 h 26 of daylight left</span></div>'
             + f'<div class="lock-row">{i("music","sm")}<span class="grow">Says · Nils Frahm</span></div>')
L1C = {"busy": frame(disc() + plate(48, 0, 672, day_inner, True, anchor="left:{x}px;bottom:48px"), key=True, crop="0,400,1536,464")}

# ---------- 1D one line ----------
oneline = (f'<div class="rv-diff" style="position:absolute;left:0;right:0;top:calc(50% + 148px);display:flex;justify-content:center">'
           f'<div class="lock-plate" style="position:static;padding:var(--space-sm) var(--space-lg)"><span class="warn">{i("warn","sm")} 1 agent waiting for you</span>'
           f'<span class="faint"> · </span>{i("bat","sm")} 18 %, plug in</div></div>')
L1D = {
    "busy": frame(disc() + oneline, key=True, crop="0,400,1536,464"),
    "quiet": frame(disc()),
}

# ---------- 2 privacy: the ledger plate only ----------
PCROP = "0,560,560,304"
L2 = {
    "A": frame(disc() + ledger(names=False, diff=True), key=True, crop=PCROP),
    "Bhome": frame(disc() + ledger(names=True, diff=True), key=True, crop=PCROP),
    "Baway": frame(disc() + ledger(names=False, diff=True), crop=PCROP),
    "C": frame(disc() + ledger(names=True, diff=True), key=True, crop=PCROP),
}

# ---------- 4 engines: the disc while typing ----------
DCROP = "488,160,560,544"
info = ledger() + corner()
L4 = {
    "A": frame(f'<div class="lock-disc rv-diff"><div class="clock">14:40</div><div class="date">Monday, 28 December</div>'
               '<div class="lock-dots"><i></i><i></i><i></i><i></i><i></i></div></div>' + info, key=True, crop=DCROP),
    "B": frame('<div class="rv-diff" style="position:absolute;left:50%;top:50%;transform:translate(-50%,-50%);text-align:center">'
               '<div class="lock-plate" style="position:static;padding:var(--space-xl) var(--space-xxl)">'
               '<div style="font-size:var(--size-display)">14:40</div><div class="muted">Monday, 28 December</div>'
               '<div class="lock-field" style="margin-top:var(--space-lg)">•••••</div></div></div>' + info, key=True, crop=DCROP),
    "C": frame(disc(typing=True) + ledger(busy=False) + corner(), key=True, crop=DCROP),
}


def states(d):
    names = {"busy": "After 38 min away", "quiet": "Nothing happened", "typing": "Typing", "dark": "Dark mode",
             "Bhome": "At home", "Baway": "Elsewhere"}
    btns = "".join(f'<button data-state="{k}">{names.get(k, k)}</button>' for k in d)
    body = "".join(f'<div class="rv-state" data-state="{k}">{v}</div>' for k, v in d.items())
    return f'<div class="rv-states">{btns}</div>{body}'


def view(vid, dec, lede, d, notes=None):
    n = ""
    if notes:
        n = f'<details><summary>Notes ({len(notes)})</summary><ul class="rv-notes">' + "".join(f"<li>{x}</li>" for x in notes) + "</ul></details>"
    return f'<section class="rv-view" id="{vid}" data-decision="{dec}"><p class="rv-lede">{lede}</p>{states(d)}{n}</section>'


def q(num, question, opts, rec, why, principles, details):
    o = ""
    for val, label, cost in opts:
        r = val == rec
        lbl = f"<b>{num}{val}</b> {label}" if len(val) == 1 else label
        c = f" <small>· {cost}</small>" if cost else ""
        o += (f'<label{" class=\"rec\"" if r else ""}><input type="radio" name="q{num}" value="{val}"{" checked" if r else ""}><span>{lbl}{c}</span>'
              + ('<span class="rv-tag">Recommended</span>' if r else "") + "</label>")
    pr = "".join(f'<span class="rv-principle">{p}</span>' for p in principles)
    recl = f"{num}{rec}" if len(rec) == 1 else rec
    det = "".join(f"<li>{x}</li>" for x in details)
    return (f'<article class="rv-q" data-q="{num}" data-status="decided"><h3><b>{num}</b>{question}</h3><div class="rv-opts">{o}</div>'
            f'<p class="rv-why" data-why><b>Why {recl}:</b> {why} {pr}</p>'
            f'<details><summary>What {recl} gives up, and why not the others</summary><ul class="rv-notes">{det}</ul></details></article>')


decide = (
    '<section class="rv-view" id="decide"><p class="rv-lede">The lock screen today is a clock in a ring. '
    "These rounds give it something to say when you come back to the laptop. All figures are made up.</p>"
    + q(1, "What should the lock screen tell you when you come back?",
        [("A", "While you were away", "3 days"), ("B", "Status board", "2 days"), ("C", "Day page", "3 days"), ("D", "One line", "1 day")],
        "A", "you see what finished and what waits for you before you even unlock, so you know where to start.",
        ["Visibility of system status", "Recognition over recall"],
        ["<b>1A gives up:</b> it needs a small event log (agents, builds, mail, sync since the lock); a quiet hour shows almost nothing.",
         "<b>Not 1B:</b> seven equal cards, most unchanged since you left; the one that matters does not stand out.",
         "<b>Not 1C:</b> a calm day view, but it answers \"how was my day\", not \"what needs me now\".",
         "<b>Not 1D:</b> cheapest and calmest, but finished work and new mail are invisible until you unlock."])
    + q(2, "On hazel in public, how much may the lock screen name?",
        [("A", "Counts only", "0 days"), ("B", "Names at home, counts elsewhere", "½ day"), ("C", "Names always", "0 days")],
        "B", "at home you read who wrote and which project waits; in a café a passer-by sees only numbers.",
        ["Error prevention"],
        ["<b>2B gives up:</b> on the hotspot or at the office you see \"1 agent waiting\", not which.",
         "\"Home\" is what the firewall already trusts (the home Wi-Fi and the home router's cable).",
         "<b>Not 2A:</b> safe, but \"1 agent waiting\" at your own desk makes you unlock to learn which.",
         "<b>Not 2C:</b> mail senders and work project names readable by anyone next to you."])
    + q(3, "Show what is playing (title, artist, position) in the corner?",
        [("yes", "Yes", ""), ("no", "No", "")],
        "yes", "you can tell whether the music daemon is still going without unlocking; volume keys already work while locked.",
        ["Visibility of system status"],
        ["<b>Yes gives up:</b> one more line; it hides itself when nothing plays.",
         "<b>Not no:</b> the corner then shows power only."])
    + q(4, "Should the information keep updating while the screen stays locked?",
        [("A", "Yes, a new locker drawing it live", "2 days"), ("B", "Yes, a form-style locker", "2 days"), ("C", "No, a picture taken at lock time", "1 day")],
        "A", "the screen is only worth reading if it is true now; a picture from 14:02 says nothing happened.",
        ["Visibility of system status"],
        ["<b>4A gives up:</b> the ring no longer lights a segment per key; dots appear under the date instead.",
         "<b>Not 4B:</b> live too, but the password goes into a text box on a card: looks like a login form, not the desktop.",
         "<b>Not 4C:</b> keeps today's ring, but makes 1A pointless: at lock time nothing has happened yet."])
    + '<details><summary>Already decided (0)</summary><ul class="rv-notes"></ul></details>'
    '<div class="rv-answer"><output id="rv-answer">Pick above, then paste this in the chat</output><button id="rv-copy">Copy</button></div></section>'
)

compare = f"""<section class="rv-view" id="compare">
<h2>1 · What it tells you</h2><div class="rv-strip" data-strip="1"></div>
<div class="rv-scroll"><table class="rv-matrix"><thead><tr><th></th><th>Now</th><th class="rec">1A ★</th><th>1B</th><th>1C</th><th>1D</th></tr></thead><tbody>
<tr><th>What waits for you</th><td class="worst">Nothing shown</td><td class="best">First line, in warning</td><td>One card of seven</td><td class="worst">Not shown</td><td class="best">The one line</td></tr>
<tr><th>What finished while away</th><td class="worst">No</td><td class="best">Yes, with times</td><td>Counts, no times</td><td class="worst">No</td><td class="worst">No</td></tr>
<tr><th>Calm when nothing happened</th><td class="best">Yes</td><td>"Nothing new"</td><td class="worst">Always full</td><td>Same every time</td><td class="best">Clock only</td></tr>
<tr><th>Cost</th><td>—</td><td>3 days</td><td>2 days</td><td>3 days</td><td class="best">1 day</td></tr>
</tbody></table></div>
<h2>2 · Names in public</h2><div class="rv-strip" data-strip="2"></div>
<div class="rv-scroll"><table class="rv-matrix"><thead><tr><th></th><th>2A</th><th class="rec">2B ★</th><th>2C</th></tr></thead><tbody>
<tr><th>Passer-by reads names</th><td class="best">Never</td><td class="best">Never</td><td class="worst">Yes</td></tr>
<tr><th>At your desk, know which</th><td class="worst">Unlock to see</td><td class="best">Yes</td><td class="best">Yes</td></tr>
<tr><th>Cost</th><td class="best">0</td><td>½ day</td><td class="best">0</td></tr>
</tbody></table></div>
<h2>3 · What is playing</h2><p class="rv-notes">Yes: the music line in <a href="#1A/busy">1A</a>, bottom right. No: that line is gone.</p>
<h2>4 · Live or a picture</h2><div class="rv-strip" data-strip="4"></div>
<div class="rv-scroll"><table class="rv-matrix"><thead><tr><th></th><th class="rec">4A ★</th><th>4B</th><th>4C</th></tr></thead><tbody>
<tr><th>Information while locked</th><td class="best">Live</td><td class="best">Live</td><td class="worst">Frozen at lock time</td></tr>
<tr><th>Typing feedback</th><td>Dots under the date</td><td>Text box</td><td class="best">Today's ring</td></tr>
<tr><th>Looks like the desktop</th><td class="best">Disc kept</td><td class="worst">Login form</td><td class="best">Unchanged</td></tr>
<tr><th>Cost</th><td>2 days</td><td>2 days</td><td class="best">1 day</td></tr>
</tbody></table></div></section>"""

views = "".join([
    view("Now", 1, "<b>Now</b> · the clock and date in a ring over the wallpaper; nothing else", {"busy": NOW}),
    view("1A", 1, "<b>1A While you were away</b> · what finished and what waits since you locked, newest need first · 3 days", L1A,
         ["The plate lists only what happened after the lock; anything waiting for you goes to the top in the warning colour.",
          "Quiet: \"Nothing new\" and the agents still running; the plate never disappears, so its place stays known.",
          "Bottom right: battery with time left, the phone's battery, what is playing (decision 3).",
          "Opaque plates like the disc: legible on any wallpaper, no blur."]),
    view("1B", 1, "<b>1B Status board</b> · seven cards across the bottom, the same every time · 2 days", L1B,
         ["Every source always shown, changed or not.", "Quiet: same as busy, with smaller numbers."]),
    view("1C", 1, "<b>1C Day page</b> · today as a line of focus blocks, diary and daylight · 3 days", L1C,
         ["Focus blocks come from the attention tracker on hazel; they stay on the laptop.",
          "Nothing about agents, builds or mail."]),
    view("1D", 1, "<b>1D One line</b> · one sentence under the ring, only when something needs you · 1 day", L1D,
         ["Shows at most two things: something waiting for you, and a low battery.", "Nothing happened: exactly Now."]),
    view("2A", 2, "<b>2A Counts only</b> · numbers, never names, wherever you are · no extra cost", {"A": L2["A"]}),
    view("2B", 2, "<b>2B Names at home</b> · names on the home network, counts elsewhere · ½ day", {"Bhome": L2["Bhome"], "Baway": L2["Baway"]},
         ["Home = the networks the firewall already trusts: home Wi-Fi, the home router's cable, butternut's direct cable."]),
    view("2C", 2, "<b>2C Names always</b> · senders and project names everywhere · no extra cost", {"C": L2["C"]}),
    view("4A", 4, "<b>4A Live, new locker</b> · keeps the disc; dots under the date while typing · 2 days", {"typing": L4["A"]},
         ["Wrong password: the ring turns the error colour, as now. Caps lock: warning colour, as now."]),
    view("4B", 4, "<b>4B Live, form-style locker</b> · clock card with a password box · 2 days", {"typing": L4["B"]}),
    view("4C", 4, "<b>4C Picture at lock time</b> · today's ring; the plates are painted once at 14:02 · 1 day", {"typing": L4["C"]},
         ["Everything on the plates is as it was when the screen locked."]),
])

appendix = """<section class="rv-view" id="appendix">
<details><summary>Design system used</summary><p class="rv-notes">design/_kit/kit.css (desktop kit), lock-screen section added this round:
the disc mirrors modules/nixos/features/swayidle.nix (swaylock-effects config) and design-tokens.nix <code>lock.*</code>; the plates reuse
the panel tokens (surface, 1 px outline-variant, radius.panel, padding 12). NEW: <code>.lock-plate</code>; glyph stand-ins i-mail, i-music, i-bat,
i-phone, i-agent, i-sun. Frames are hazel at 1536x864 logical px (1080p, scale 1.25). The wallpaper is a stand-in.</p></details>
<details><summary>Regions and their limits</summary><ul class="rv-notes">
<li>Disc: centred, 240 px, unchanged (clock, date; typing feedback per decision 4).</li>
<li>Ledger plate: bottom left, 420 px wide, at most 6 rows (needs-you rows first, then newest first); overflow becomes "and 4 more".</li>
<li>Corner plate: bottom right, 280 px: battery (hazel only; butternut is on AC and drops the line), phone, playing.</li>
<li>Nothing in the top half: notifications' content never shows on the lock screen.</li></ul></details>
<details><summary>For engineering</summary><ul class="rv-notes">
<li>4A = hyprlock (ext-session-lock, runs on Sway): <code>label</code> widgets with <code>cmd[update:10000]</code> and Pango markup, <code>shape</code> for plates, input-field as a 240 px circle. 4B = gtklock + modules (GTK CSS). 4C = swaylock-effects with an image composed at lock time. Package availability in the pinned nixpkgs not yet checked (offline this round).</li>
<li>Event log for 1A: lock-screen writes the lock time; sources read since then: <code>$XDG_RUNTIME_DIR/agent-status</code> (working / done / waiting), the nix-build module's state, imapnotify's unread counts, Syncthing's REST events, kdeconnect battery, playerctl.</li>
<li>2B reads <code>/run/trusted-networks</code> (trusted-networks.nix) for "home".</li>
<li>One script prints the plates as Pango text; the locker only lays them out. Same script can feed a test that renders fixtures, never real mail.</li></ul></details>
</section>"""

nav = ('<nav class="rv-nav"><a href="#decide">Decide</a><a href="#compare">Compare</a><a href="#Now">Now</a>'
       '<a href="#1A" class="rec">1A While you were away</a><a href="#1B">1B Status board</a><a href="#1C">1C Day page</a><a href="#1D">1D One line</a>'
       '<a href="#2A">2A Counts</a><a href="#2B" class="rec">2B Names at home</a><a href="#2C">2C Names always</a>'
       '<a href="#4A" class="rec">4A Live locker</a><a href="#4B">4B Form locker</a><a href="#4C">4C Picture</a><a href="#appendix">Appendix</a></nav>')

page = (head + "<body>\n"
        + '<header class="rv-top"><div class="rv-wrap"><div class="rv-title"><h1>Lock screen</h1>'
        + '<span>Round 1 · all decided (1A 2B 3:yes 4A) · design system: design/_kit/kit.css</span></div>' + nav + "</div></header>\n"
        + '<main class="rv-wrap">' + decide + compare + views + appendix + "</main>\n" + script + "\n</body>\n</html>\n")
(here / "lock-screen.html").write_text(page)
print("wrote", here / "lock-screen.html")
