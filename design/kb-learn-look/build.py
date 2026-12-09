#!/usr/bin/env python3
"""Build design/kb-learn-look/kb-learn-look.html: the Learn page's look, round 3 (mockups, no app code).

Usage: python3 design/kb-learn-look/build.py <repo root> <ui-mockups template.html> [now-shots dir]
Then:  python3 <ui-mockups>/check.py design/kb-learn-look/kb-learn-look.html design/_kit/kb.css
Thumbs: python3 <ui-mockups>/thumbs.py design/kb-learn-look/kb-learn-look.html 520, each PNG scaled to 360 px WebP
        (thumbs/; Now-1..3 cropped from now/*.webp); decision-card.html points at them.

Covers the outline column, the session's talk column, the overall look and the motion language. The
canvas is context only (drawn with round 2's functions, design/kb-learn/build.py, which this file
reuses up to its page section); a sibling round owns the canvas itself. "Now" frames are screenshots
of the app at kb 8e1a164 on synthetic demo data (scripts/learn-demo.ts), embedded as WebP data URIs
(design/kb-learn-look/now/*.webp, made by `ffmpeg -i x.png -q:v 70 x.webp`).
"""
import base64
import pathlib
import re
import sys

root = pathlib.Path(sys.argv[1])
tpl = pathlib.Path(sys.argv[2]).read_text()
here = root / "design/kb-learn-look"

# Round 2's helpers, content and canvas (it validates the kit against the generated tokens on load).
_src = (root / "design/kb-learn/build.py").read_text().split("# ---------- the page ----------")[0]
_g = {"__name__": "kb_learn_round2", "__file__": str(root / "design/kb-learn/build.py")}
_argv, sys.argv = sys.argv, [sys.argv[0], str(root), sys.argv[2]]
exec(compile(_src, "design/kb-learn/build.py", "exec"), _g)
sys.argv = _argv
el, div, span, p, i, btn, GROW = (_g[k] for k in ("el", "div", "span", "p", "i", "btn", "GROW"))
frame, canvas, world, canvas_page, lens_bar, irail = (_g[k] for k in ("frame", "canvas", "world", "canvas_page", "lens_bar", "irail"))
TOP, Q_RELU, Q_LAT, Q_BOOT, Q_SKEW = (_g[k] for k in ("TOP", "Q_RELU", "Q_LAT", "Q_BOOT", "Q_SKEW"))
LENS_STATES, SESSION_STATES = _g["LENS_STATES"], _g["SESSION_STATES"]
kit = (root / "design/_kit/kb.css").read_text()

WORDS = {}  # frame name -> words visible in the outline or talk column (the climb's density measure)


def count(name, html):
    text = re.sub(r"<[^>]+>", " ", html)
    WORDS[name] = len(re.findall(r"[^\s·…]+", text))
    return html


def ph(inner, key=False, crop=None, cls="lk"):
    sysbar = div("sys-bar", span(None, "18:52"), span(None, "5G · 64%"))
    return frame(div("scr", sysbar + inner) + div("sys-pill"), 390, 844, key, crop, f"ph {cls}")


def desk(inner, key=False, crop=None, cls="lk"):
    return frame(inner, 1440, 900, key, crop, cls)


# ---------- the talk ----------
KIND = {"Figure": ("image", "k-fig"), "Sequence": ("seq", "k-seq"), "Comparison": ("span", "k-cmp"), "Diagram": ("fork", "k-dia")}


def chip(kind, q, live=False, hot=False):
    g, k = KIND[kind]
    cls = f"lk-pc {k}" + (" live" if live else "") + (" hot" if hot else "")
    return span(cls, i(g, "sm") + f"{kind} · {q}", role="button", tabindex="0")


TAIL = "the nearest grid point is hard to find, and that is what keeps your data safe."


def stream(tail=TAIL, caret=True):
    words = tail.split(" ")
    out = "".join(span("w", w + " ", style=f"--i:{n};--s:{0 if n < 7 else 1}") for n, w in enumerate(words))
    return span("lk-stream", out) + (span("lk-caret", aria_hidden="true") if caret else "")


T1 = ("Each multiply adds noise, until one more would stop the ciphertext from decrypting. Bootstrapping runs the "
      "decryption itself on the ciphertext, with the key encrypted, and the noise drops back.")
ME2 = "Bootstrapping makes sense now. But where do lattices come in? I can’t picture “lattice-based”."
ME3 = "Can you draw what “hard” means there?"
LIVE1 = "Picture a grid of points, slanted: every point is a whole-number mix of two arrows, b₁ and b₂."
LIVE2 = ("Now take a point near the grid but not on it: that is your ciphertext, with a little noise. Decrypting means "
         "finding the grid point it came from. With short arrows you just round. With long, skewed ones ")


def log_2a(state="stream", hot=False):
    t2 = div("lk-ai", p(None, "The noise you just watched grow is the whole trick: a ciphertext is a point slightly off a lattice. "
                        + chip("Sequence", "bootstrapping", hot=hot) + " shows the noise; the lattice is where it lives."))
    turns = [div("lk-me", "Last time you said each multiply adds noise. How does bootstrapping deal with it?"),
             div("lk-ai", p(None, T1 + " " + chip("Sequence", "bootstrapping"))),
             div("lk-me", ME2), t2, div("lk-me", ME3)]
    if state == "think":
        turns.append(div("lk-ai", div("lk-think", i("spark", "sm"), span(None, "Thinking about how to draw it…"))))
    else:
        turns.append(div("lk-ai", p(None, LIVE1 + " " + chip("Figure", "lattice", live=(state == "stream"))),
                         p(None, LIVE2 + (stream() if state == "stream" else TAIL))))
    if state == "done":
        turns.append(div("lk-sys", i("spark", "sm"), span(None, "Proposed for later: ", el("b", None, Q_SKEW)), btn("Add", "sm")))
    return div("lk-log", *turns, role="log", aria_label="Talk")


def composer(state="stream", typed="", phone=False):
    send = (span("lk-send", i("stop"), aria_label="Stop", title="Stop (Esc)") if state in ("stream", "think")
            else span("lk-send" + ("" if typed else " idle"), i("send"), aria_label="Send", title="Send (Ctrl+Enter)"))
    tx = div("tx typed" if typed else "tx", typed or "Reply, or say what you think…")
    hint = span(None, "Writing… " + span("kbd", "Esc") + " stops") if state in ("stream", "think") else span(None, span("kbd", "Ctrl ↵") + " sends")
    if phone:
        hint = span(None, "Writing…") if state in ("stream", "think") else ""
    return div("lk-comp focus" if typed else "lk-comp", tx, div("ft", hint, send))


def talk_2a(state="stream", hot=False, typed=""):
    return div("lk-talk", count(f"2A-{state}", log_2a(state, hot)), composer(state, typed))


def log_2b():
    turns = [div("lk-q", "Last time you said each multiply adds noise. How does bootstrapping deal with it?"),
             div("lk-gut", span("lk-mg", i("seq", "sm"), style="top:2px"), p(None, T1)),
             div("lk-q", ME2),
             div("lk-gut", span("lk-mg", i("seq", "sm"), style="top:2px", title="Sequence · bootstrapping"),
                 p(None, "The noise you just watched grow is the whole trick: a ciphertext is a point slightly off a lattice. "
                   + span("lk-hl", "The sequence on bootstrapping shows the noise;") + " the lattice is where it lives.")),
             div("lk-q", ME3),
             div("lk-gut", span("lk-mg live", i("image", "sm"), style="top:2px", title="Figure · What is a lattice? (placing)"),
                 p(None, span("lk-hl", LIVE1)), p(None, LIVE2 + stream(), style="margin-top:10px"))]
    return div("lk-log", *turns, role="log", aria_label="Talk", style="gap:16px")


def talk_2b():
    comp = div("lk-comp", div("tx", "Reply…", style="min-height:24px"), div("ft", span(None, span("kbd", "Esc") + " stops"), btn(i("stop", "sm") + "Stop", "sm", )),
               style="flex-direction:row;align-items:center;padding:8px 8px 8px 14px")
    comp = comp.replace('class="ft"', 'class="ft" style="flex:none"')
    return div("lk-talk", count("2B", log_2b()), comp)


def log_2c():
    t2 = div("lk-turn", div("b", div("lk-who", "Tutor"),
                            p(None, "The noise you just watched grow is the whole trick: a ciphertext is a point slightly off a lattice. The sequence"
                              + span("lk-sup", "1") + " shows the noise; the lattice is where it lives.")),
             div("lk-tray", div("lk-mini", i("seq"), div(None, el("b", None, "1 · Sequence"), "How does bootstrapping work?"))))
    t3 = div("lk-turn", div("b", div("lk-who", "Tutor", span("muted", "· writing")),
                            p(None, LIVE1 + span("lk-sup", "1")), p(None, LIVE2 + stream(), style="margin-top:10px")),
             div("lk-tray", div("lk-mini live", i("image"), div(None, el("b", None, "1 · Figure · placing"), Q_LAT))))
    t1 = div("lk-turn", div("b", div("lk-who", "Tutor"), p(None, T1 + span("lk-sup", "1"))),
             div("lk-tray", div("lk-mini", i("seq"), div(None, el("b", None, "1 · Sequence"), "How does bootstrapping work?"))))
    return div("lk-log", t1, div("lk-me", ME2), t2, div("lk-me", ME3), t3, role="log", aria_label="Talk", style="gap:14px")


def talk_2c():
    return div("lk-talk", count("2C", log_2c()), composer("stream"))


def talk_phone(state="stream"):
    turns = [div("lk-ai", p(None, "The noise you just watched grow is the whole trick: a ciphertext is a point slightly off a lattice. "
                            + chip("Sequence", "bootstrapping") + " shows the noise.")), div("lk-me", ME3),
             div("lk-ai", p(None, LIVE1 + " " + chip("Figure", "lattice", live=True)), p(None, LIVE2 + stream()))]
    return div("lk-talk", div("lk-log", *turns, role="log", aria_label="Talk", style="gap:14px"), composer(state, phone=True),
               style="flex:1;min-height:0;border:0;border-top:1px solid var(--hairline);border-radius:12px 12px 0 0")


# ---------- the session screen ----------
def lk_bar(outline_on=False):
    return div("lk-bar",
               span("lk-ib", i("back"), aria_label="Back to the inquiry"),
               div("tt", el("b", None, TOP), span(None, "Session 2 · today 18:13 · 29 min")),
               span("lk-ib on" if outline_on else "lk-ib", i("panel"), aria_label="Outline", title="Outline (O)"),
               btn("End session"))


def session_canvas(hot=False, tx=-330, ty=-30, scale=0.8):
    st = dict(SESSION_STATES)
    if hot:
        st["seq"] = "new sel"
    return canvas(world(st, partial_lat=True, title=False, extra={"lat": span("muted", "drawing…")}), scale, tx, ty)


def session(talk, cls="lk", key=False, crop=None, outline=None, hot=False, tx=-330):
    cv_col = div("col", session_canvas(hot, tx), outline or "", style="position:relative;min-width:0;min-height:0")
    page = div("page", lk_bar(outline is not None), div("lk-split", cv_col, talk), style="margin:12px 12px 12px 0")
    return desk(div("lk-shell", irail(), page), key, crop, cls)


# ---------- the outline ----------
def row(text, d=0, dot="", n="", cls="", rel="", t2=""):
    body = div("t2", span("clip", text), el("small", "clip", t2)) if t2 else span("t", text, dir="auto")
    return div(f"lk-row {cls}".strip(), span(f"lk-dot {dot}".strip(), aria_hidden="true"), body,
               span("lk-rel", rel, aria_hidden="true") if rel else "", span("n", n) if n else "",
               style=f"--d:{d};--guide:{'block' if d else 'none'}", role="treeitem", aria_level=str(d + 1))


TREE = [  # text, depth, dot, pieces, region hue, relation glyphs, relation text
    (Q_RELU, 0, "", "2", "k-relu", "", "part of"),
    (Q_BOOT, 1, "today", "1", "k-boot", i("out", "sm") + i("span", "sm"), "follows from ReLU · related to lattice"),
    (Q_LAT, 0, "today", "1", "k-lat", i("span", "sm"), "part of · related to bootstrapping"),
    (Q_SKEW, 1, "none", "", "k-skew", "", "part of · asked today"),
]


def tree(sel=Q_LAT, hov=None, rels=False, two=False, foc=None):
    rows = [row(t, d, f"{dot} {k}", n, ("sel " if t == sel else "") + ("hov " if t == hov else "") + ("lk-ring" if t == foc else ""), r if rels else "", rt if two else "")
            for t, d, dot, n, k, r, rt in TREE]
    return div("lk-tree", *rows, role="tree", aria_label="Questions")


def tip():
    return div("lk-tip", el("b", None, Q_BOOT),
               p(None, "Follows from: Why can’t ReLU run under FHE?"), p(None, "Related to: What is a lattice?"),
               p(None, "1 piece · Sequence · today"), style="left:300px;top:212px")


def ol_head(title="Learn"):
    return div("lk-ol-h", span("h2", title), span("lk-ib", i("plus"), aria_label="New question", title="New question"))


def inq():
    return div("lk-inq", el("b", None, TOP), span(None, "4 questions · 2 sessions · 7 pieces"))


def fold(glyph, label, n, open_=False):
    return div("lk-fold open" if open_ else "lk-fold", i(glyph), span(None, label), span("n", n), i("chev", "chev"), role="button", aria_expanded=str(open_).lower())


def foot():
    return div("lk-ol-f", btn("Continue session 2", "primary grow"), span("btn icon", i("plus"), aria_label="New session", title="New session"))


def outline_1a(hov=False, sheet=False, foc=False, in_session=False):
    body = [ol_head(), inq(), div("lk-lab", "Questions"), tree(hov=Q_BOOT if hov else None, foc=Q_BOOT if foc else None),
            div("lk-act", i("spark", "sm"), span(None, "Suggest the next session"), role="button", style="margin-bottom:8px"),
            fold("quote", "Understandings", "1"), fold("read", "Reading", "0")] + ([] if in_session else [foot()])
    return div("lk-ol sheet" if sheet else "lk-ol", *body, aria_label="Outline")


def outline_1b(tab="q"):
    tabs = div("lk-tabs", span("on" if tab == "q" else "", "Questions", span("n", "4")), span("on" if tab == "u" else "", "Notes", span("n", "1")),
               span("on" if tab == "r" else "", "Reading", span("n", "0")), role="tablist")
    if tab == "q":
        lst = tree(two=True)
    else:
        lst = div("lk-tree", div("lk-row", i("quote"), div("t2", span("clamp2", "Adding or multiplying ciphertexts adds or multiplies what is inside, so a model made only of + and × runs on data the server never sees."),
                                                    el("small", None, "Mon 7 · 1 solid · 1 fuzzy")), style="align-items:flex-start;padding-top:2px"))
    return div("lk-ol", ol_head(), inq(), tabs, lst, foot(), aria_label="Outline")


def outline_1c():
    today = div("lk-next", span("k", "Today"),
                div("row", div("col grow", el("b", None, "Session 2 is open"), span("meta muted", "Started 18:13 · 2 pieces so far")), btn("Continue", "primary sm")),
                div(None, style="border-top:1px solid var(--hairline-soft)"),
                div("row", i("spark", "sm"), div("col grow", span("meta muted", "Tutor suggests next"), span(None, "Why a short basis makes rounding easy")), btn("Start", "sm")),
                div(None, style="border-top:1px solid var(--hairline-soft)"),
                div("col", span("meta muted", "Last understanding · Mon 7"), span("clamp2", "Adding or multiplying ciphertexts adds or multiplies what is inside…")))
    return div("lk-ol", ol_head(), inq(), today, div("lk-lab", "Questions"), tree(rels=True), fold("read", "Reading", "0"),
               div("lk-ol-f", btn(i("plus", "sm") + "New session", "grow")), aria_label="Outline")


def inquiry(outline, key=False, crop=None, cls="lk", extra=""):
    cv = canvas_page(world(LENS_STATES), 0.7, 8, 8, lens_bar(), 70)
    return desk(div("lk-shell ol", irail(), count(f"ol-{len(WORDS)}", outline), cv) + extra, key, crop, cls)


def phone_outline(kind="1A"):
    top = div("p-top", span("h", "Learn"), span("lk-ib", i("plus"), aria_label="New question"))
    card = div("card", div("row", span("sec grow", "Canvas"), btn("Open", "sm quiet")),
               canvas(world(LENS_STATES), 0.22, 0, 0, h=150), style="margin:0 16px 8px;padding:8px")
    if kind == "1A":
        body = [inq(), card, div("lk-lab", "Questions"), tree(), fold("quote", "Understandings", "1"), fold("read", "Reading", "0")]
    elif kind == "1B":
        tabs = div("lk-tabs", span("on", "Questions"), span(None, "Notes"), span(None, "Reading"))
        body = [inq(), card, tabs, tree(two=True)]
    else:
        today = div("lk-next", span("k", "Today"), div("row", div("col grow", el("b", None, "Session 2 is open"), span("meta muted", "2 pieces so far")),
                                                         btn("Continue", "primary sm")))
        body = [inq(), today, div("lk-lab", "Questions"), tree(rels=True)]
    ol = div("lk-ol", *body, style="padding-top:0;flex:1")
    ft = div("lk-ol-f", btn("Continue session 2", "primary grow lg"), style="padding:8px 16px 28px;margin:0")
    return ph(top + ol + (ft if kind != "1C" else ""), key=False)


def phone_session(cls="lk", key=False):
    top = div("p-top", span("lk-ib", i("back")), div("col grow", span("med clip", TOP), span("meta muted", "Session 2 · 29 min")), btn("End", "sm"))
    cv = canvas(world(SESSION_STATES, partial_lat=True, title=False), 0.36, -170, -20, h=230)
    return ph(top + cv + talk_phone(), key=key, cls=cls)


# ---------- motion specimens ----------
def tile(title, meta, stage, loop=1600, cls=""):
    return div(f"lk-tile {cls}".strip(), el("b", None, title), span("m", meta), div("stage", stage, style="padding:12px"),
               **({"data-loop": str(loop)} if loop else {}))


MOTION = {  # variant: (in, out, big, ease words, stream, reduced)
    "4A": ("170 ms", "90 ms", "210 ms", "ease-out, no bounce", "each word fades in, 170 ms", "fades stay, movement goes"),
    "4B": ("0", "0", "0", "none", "a sentence at a time, no fade", "same as normal"),
    "4C": ("320 ms", "200 ms", "420 ms", "spring with overshoot", "words rise 6 px and unblur, 320 ms", "fades stay, movement goes"),
}


def specimen(v, rm=False):
    tin, tout, tbig, ease, strm, red = MOTION[v]
    tiles = [
        tile("A reply streams", strm, div("lk-ai", p(None, "With short arrows you just round. With long, skewed ones " + stream("the nearest point is hard to find, and that keeps it safe."))), loop=0),
        tile("Before the first word", "a shimmer on one line; Stop is ready", div("lk-think", i("spark", "sm"), span(None, "Thinking about how to draw it…")), loop=0),
        tile("A piece chip arrives", f"fade{'' if v == '4B' else ' + scale'} · {tin} in, {tout} out",
             div("lk-ai", p(None, "…two arrows, b₁ and b₂. " + span("lk-pc k-fig lk-mv fade pop", i("image", "sm") + "Figure · lattice")))),
        tile("The piece lands on the canvas", f"rise + fade, edge draws · {tbig}",
             el("svg", None, '<path class="sv-ln lk-draw" d="M20 20 C 80 20, 60 90, 130 90" style="stroke-dasharray:4 4"/>', width="200", height="120",
                style="position:absolute;left:0;top:0")
             + div("pc new lk-mv fade rise big", div("pc-h", span(None, "Figure"), GROW, span("stag now", "Today")), span("lbl", "What is a lattice?"),
                   style="left:120px;top:60px;width:150px;padding:8px")),
        tile("Hover glides between rows", f"one highlight moves · {tin}",
             div(None, div("lk-glide", style="top:0"), *[div("lk-row", span("lk-dot"), span("t", t), style="position:relative")
                                                        for t in ("Why can’t ReLU run…", "How does bootstrapping…", "What is a lattice?")],
                 style="position:relative")),
        tile("A fold opens", f"height + chevron · {tin} open, {tout} close",
             div(None, div("lk-fold", i("quote"), span(None, "Understandings"), span("n", "1"), i("chev", "chev lk-mv"), style="padding:0"),
                 div("lk-collapse", div(None, p("meta muted", "Adding or multiplying ciphertexts adds or multiplies what is inside…", style="padding:4px 0 0 26px"))))),
        tile("Send becomes Stop", f"icons cross-fade, blur 4 px · {tout}",
             div("lk-comp", div("tx", "Can you draw it?", style="min-height:24px;color:var(--fg)"), div("ft", span(None, ""), span("lk-send", i("send", "sa") + i("stop", "sb")))),
             loop=1400),
        tile("Entering a session", f"outline steps aside, talk comes in · {tbig}",
             div("row", div("card lk-mv away big", "Outline", style="width:90px;height:110px"), div("card", "Canvas", style="flex:1;height:110px"),
                 div("card lk-mv fade right big", "Talk", style="width:90px;height:110px"), style="align-items:stretch"), loop=2000),
    ]
    note = f"Tiers: in {tin}, out {tout}, large surfaces {tbig} · easing: {ease} · reduced motion: {red}"
    cls = {"4A": "lk mo-q", "4B": "lk mo-s", "4C": "lk mo-x"}[v] + (" rm" if rm else "")
    return frame(div("lk-spec", *tiles) + div(None, note, style="position:absolute;left:32px;bottom:6px;font-size:12px;color:var(--fg-muted)"),
                 1440, 640, key=not rm, crop="0,0,1440,320", cls=cls)


# ---------- Now: the app at kb 8e1a164 ----------
def shot(name, w, h, key=""):
    data = base64.b64encode((here / "now" / f"{name}.webp").read_bytes()).decode()
    at = f' data-key="{key}"' if key else ""
    return (f'<div class="rv-frame" data-w="{w}" data-h="{h}"{at}><div class="app">'
            f'<img alt="kb Learn today: {name}" width="{w}" height="{h}" style="display:block" src="data:image/webp;base64,{data}"></div></div>')


# ---------- the page ----------
def states(*pairs):
    return div("rv-states", *[f'<button data-state="{s}">{label}</button>' for s, label, _ in pairs]) + "".join(
        f'<div class="rv-state" data-state="{s}">{body}</div>' for s, _, body in pairs)


def section(vid, dec, lede, body, notes=""):
    return (f'<section class="rv-view" id="{vid}" data-decision="{dec}"><p class="rv-lede">{lede}</p>{body}'
            + (f'<details><summary>Notes</summary><ul class="rv-notes">{notes}</ul></details>' if notes else "") + "</section>")


views = []
views.append(section("Now", "1 2 3 4", "<b>Now</b> · the app today (kb 8e1a164, demo data): screenshots, not redrawn.", states(
    ("inq", "Inquiry", shot("now-desk", 1440, 900, "1")),
    ("ses", "Session", shot("now-session", 1440, 900, "2 4")),
    ("out", "Session + outline", shot("now-session-outline", 1440, 900, "3")),
    ("ph", "Phone", shot("now-phone", 390, 844) + shot("now-session-phone", 390, 844))),
    "<li>Outline: 164 words on screen; every question carries a sub-line spelling out its relations; Next, Plan, Resources and Understandings all open at once; the chosen question is a black plate.</li>"
    "<li>Talk: a ‘You’ / ‘Tutor’ label and a rule over every turn; chips are bordered buttons that break the line; the text box has a 2 px ring even when idle.</li>"
    "<li>Motion: pieces fade (210 ms) and the canvas pans; the reply appears in chunks with a static caret; no reduced-motion handling.</li>"))

O_NOTES = ("<li>Relations (follows from, related to) move off the row into a hover/focus card; the canvas draws them anyway.</li>"
           "<li>The dot says whether a question has pieces (filled), none yet (hollow), or was touched today (ink).</li>")
views.append(section("1A", "1", "<b>1A Quiet tree</b> · one line a question, relations on hover, the rest folded · 1 day", states(
    ("idle", "Inquiry", inquiry(outline_1a(), key=True, crop="56,0,560,520")),
    ("hover", "Hover a question", inquiry(outline_1a(hov=True), extra=tip())),
    ("key", "Keyboard", inquiry(outline_1a(foc=True), extra=tip())),
    ("phone", "Phone", phone_outline("1A"))), O_NOTES))
views.append(section("1B", "1", "<b>1B One list at a time</b> · tabs for questions, notes and reading · 1 day", states(
    ("q", "Questions", inquiry(outline_1b("q"), key=True, crop="56,0,560,520")),
    ("u", "Notes", inquiry(outline_1b("u"))),
    ("phone", "Phone", phone_outline("1B")))))
views.append(section("1C", "1", "<b>1C Today first</b> · what to do next on top, the tree below · 1.5 days", states(
    ("idle", "Inquiry", inquiry(outline_1c(), key=True, crop="56,0,560,520")),
    ("phone", "Phone", phone_outline("1C")))))

views.append(section("2A", "2", "<b>2A Chat</b> · your turns as bubbles, the tutor’s as prose, chips inline · 2 days", states(
    ("stream", "Streaming", session(talk_2a("stream"), key=True, crop="900,330,540,560")),
    ("think", "Before the first word", session(talk_2a("think"))),
    ("hot", "Hover a chip", session(talk_2a("done", hot=True, typed="And why does a short basis make rounding easy?"), hot=True)),
    ("phone", "Phone", phone_session())),
    "<li>Hovering or focusing a chip outlines its piece on the canvas and pans to it when off screen.</li>"
    "<li>Scrolled up while a reply streams: a ‘New reply ↓’ pill instead of a jump.</li>"
    "<li>The log is an ARIA log; each turn is announced once, when it ends, not word by word.</li>"))
views.append(section("2B", "2", "<b>2B Transcript</b> · a document of questions and answers, pieces in the margin · 1.5 days", states(
    ("stream", "Streaming", session(talk_2b(), key=True, crop="900,330,540,560")))))
views.append(section("2C", "2", "<b>2C Turn cards</b> · each reply a card, its pieces in a tray under it · 2 days", states(
    ("stream", "Streaming", session(talk_2c(), key=True, crop="900,330,540,560")))))

L_NOTES = ("<li>Selection is an ink wash with an ink edge, not a black plate; buttons keep the plate.</li>"
           "<li>Two text colours (ink and muted) plus the accent; no faint text below 4.5:1.</li>")
for vid, cls, name, idea, cost, notes in (
        ("3A", "lk", "Calm paper", "space and weight make the hierarchy; one ink; few lines", "with 1A and 2A", L_NOTES),
        ("3B", "lk dense", "Dense tool", "13 px, 28 px rows, plates and rules kept; more per screen", "0.5 day", ""),
        ("3C", "lk hue", "Kind colours", "chart hues mark each question and piece kind", "1 day, and the canvas follows", "")):
    ol = outline_1a(sheet=True, in_session=True).replace('class="lk-ol sheet"', 'class="lk-ol sheet" style="position:absolute;inset:0 auto 0 0;width:288px;z-index:2"')
    views.append(section(vid, "3", f"<b>{vid} {name}</b> · {idea} · {cost}", states(
        ("ses", "Session + outline", session(talk_2a("stream"), cls=cls, key=True, crop="56,60,1384,560", outline=ol, tx=-300)),
        ("dark", "Dark", session(talk_2a("stream"), cls=cls + " dark", outline=ol, tx=-300)),
        ("phone", "Phone", phone_session(cls=cls))), notes))

for vid, name, idea, cost in (("4A", "Quiet tiers", "kb’s three durations, fades and small moves, eased out", "0.5 day"),
                              ("4B", "Still", "state changes are instant; text arrives a sentence at a time", "0.2 day"),
                              ("4C", "Expressive", "springs with overshoot, bigger travel, words rise in", "1 day")):
    body = states(("loop", "Looping", specimen(vid)), ("rm", "Reduced motion", specimen(vid, rm=True))) if vid != "4B" else states(("loop", "Looping", specimen(vid)))
    views.append(section(vid, "4", f"<b>{vid} {name}</b> · {idea} · {cost}", body))

pathlib.Path(here / "words.txt").write_text("".join(f"{k}\t{v}\n" for k, v in sorted(WORDS.items())))
OUT = "\n".join(views)

# ---------- Decide, Compare, Appendix ----------
DECISIONS = [  # n, question, [(id, name, cost)], rec, why, principles, gives up, not the others
    ("1", "How much should the outline column show?",
     [("1A", "Quiet tree", "1 day"), ("1B", "One list at a time", "1 day"), ("1C", "Today first", "1.5 days")], "1A",
     "the tree reads in one glance, a line a question; relations show on hover, so the canvas stays the focus.",
     ["Progressive disclosure", "One focal point per screen"],
     "Relations need a hover or focus to read; on the phone a long-press.",
     ["1B: notes and reading hide behind tabs; you forget they exist.", "1C: the Today card repeats the bar and the canvas; more words, not fewer."]),
    ("2", "How should the talk read while the tutor writes?",
     [("2A", "Chat", "2 days"), ("2B", "Transcript", "1.5 days"), ("2C", "Turn cards", "2 days")], "2A",
     "it reads like the chats you already use: your turns at the edge, prose full width, words fading in.",
     ["Consistency with familiar apps (Jakob’s law)", "Visibility of system status"],
     "Bubbles take about 14% of the column’s width.",
     ["2B: margin glyphs are hard to tie to their sentence; bold questions read as headings, not talk.", "2C: boxes in boxes; the tray repeats what the canvas shows."]),
    ("3", "Which overall look for Learn?",
     [("3A", "Calm paper", "with 1A and 2A"), ("3B", "Dense tool", "0.5 day"), ("3C", "Kind colours", "1 day")], "3A",
     "fewer lines, one ink and 15 px reading type cut the noise; the chosen question stops being a black slab.",
     ["Signal over noise (aesthetic and minimalist design)", "Consistency with the rest of kb"],
     "Selection no longer matches kb-web’s black plates until kb-web follows.",
     ["3B: 13 px text and rules on every row: the complaint, smaller.", "3C: seven hues compete with the canvas and break kb’s one-ink rule."]),
    ("4", "How much should things move?",
     [("4A", "Quiet tiers", "0.5 day"), ("4B", "Still", "0.2 day"), ("4C", "Expressive", "1 day")], "4A",
     "every change shows within 210 ms and nothing bounces; with reduced motion, fades stay and movement goes.",
     ["Feedback within 400 ms", "Visibility of system status"],
     "A few more CSS rules and a reduced-motion test per animated part.",
     ["4B: a reply lands as jumps; nothing says where a piece went.", "4C: 320–420 ms springs feel slow after the tenth reply."]),
]


PICKS = {"1": "A", "2": "A", "3": "A", "4": "A"}  # owner, 2026-12-09


def q(n, text, opts, rec, why, prin, gives, nots):
    labels = "".join(
        f'<label{" class=\"rec\"" if vid == rec else ""}><input type="radio" name="q{n}" value="{vid[-1]}"{" checked" if PICKS.get(str(n)) == vid[-1] else ""}><span><b>{vid}</b> {name} <small>· {cost}</small></span>'
        + ('<span class="rv-tag">Recommended</span>' if vid == rec else "") + "</label>" for vid, name, cost in opts)
    pr = "".join(f'<span class="rv-principle">{x}</span>' for x in prin)
    det = f'<details><summary>What {rec} gives up, and why not the others</summary><ul class="rv-notes"><li><b>{rec} gives up:</b> {gives}</li>' + "".join(
        f"<li><b>Not {x.split(':')[0]}:</b>{x.split(':', 1)[1]}</li>" for x in nots) + "</ul></details>"
    return (f'<article class="rv-q" data-q="{n}" data-status="{"decided" if str(n) in PICKS else "open"}"><h3><b>{n}</b>{text}</h3><div class="rv-opts">{labels}</div>'
            f'<p class="rv-why" data-why><b>Why {rec}:</b> {why} {pr}</p>{det}</article>')


def mtx(cols, rec, rows):
    th = "".join(f'<th{" class=\"rec\"" if c.startswith(rec) else ""}>{c}{" ★" if c.startswith(rec) else ""}</th>' for c in cols)
    body = "".join("<tr><th>" + r[0] + "</th>" + "".join(
        f'<td{" class=\"best\"" if c.startswith("+") else " class=\"worst\"" if c.startswith("-") else ""}>{c.lstrip("+-")}</td>' for c in r[1:]) + "</tr>" for r in rows)
    return f'<div class="rv-scroll"><table class="rv-matrix"><thead><tr><th></th>{th}</tr></thead><tbody>{body}</tbody></table></div>'


MATRIX = {
    "1": (["Now", "1A Quiet tree", "1B One list", "1C Today first"], "1A", [
        ["Words in the column", "-164", "+49", "63", "79"],
        ["Lines per question", "-2 to 4", "+1 or 2", "2 or 3", "+1 or 2"],
        ["Notes and reading", "open, long", "+folded, counted", "-a tab away", "reading folded"],
        ["Next step", "-buried under Plan", "+footer button", "+footer button", "+top card"]]),
    "2": (["Now", "2A Chat", "2B Transcript", "2C Turn cards"], "2A", [
        ["Whose turn, at a glance", "-labels on every turn", "+side and shape", "bold rule", "cards"],
        ["Reply arriving", "-chunks, still caret", "+words fade, live dot", "words fade", "words fade"],
        ["Piece in the text", "bordered button", "+inline ink chip", "-margin glyph", "number + tray"],
        ["Turns on one screen", "6", "+6", "+6", "-4"]]),
    "3": (["Now", "3A Calm paper", "3B Dense tool", "3C Kind colours"], "3A", [
        ["Reading type", "15 / 24", "+15 / 24", "-14 / 21", "15 / 24"],
        ["Rules and plates", "-on every row", "+few", "-on every row", "few"],
        ["Colour", "one ink", "+one ink", "+one ink", "-seven hues"],
        ["Fits kb-web", "+same kit", "selection changes", "+same kit", "-new rule"]]),
    "4": (["Now", "4A Quiet tiers", "4B Still", "4C Expressive"], "4A", [
        ["Reply arriving", "-chunks", "+words fade, 170 ms", "a sentence a time", "words rise, 320 ms"],
        ["Where a piece went", "fade only", "+chip pops, piece rises", "-nothing moves", "+flies further"],
        ["Longest move", "210 ms", "+210 ms", "+0", "-420 ms, overshoots"],
        ["Reduced motion", "-not handled", "+fades only", "+nothing to cut", "fades only"]]),
}

decide = ('<section class="rv-view" id="decide"><p class="rv-lede">Learn felt crude: a wordy outline, a talk that reads like a log, '
          "nothing moves well. Four choices on the side columns and the look; the canvas is the other round’s. "
          "Decided by the owner on 2026-12-09: 1A 2A 3A 4A (decision.md).</p>"
          + "".join(q(*d) for d in DECISIONS)
          + '<details><summary>Already decided (5, round 2)</summary><ul class="rv-notes"><li>1A Areas · 2A Session lens · 3A Side talk · 4A Sheets · 5A Outline column. This round restyles 3A and 5A.</li></ul></details>'
          '<div class="rv-answer"><output id="rv-answer">Pick above, then paste this in the chat</output><button id="rv-copy">Copy</button></div></section>')

names = {"1": "The outline column", "2": "The talk column", "3": "The overall look", "4": "Motion"}
compare = '<section class="rv-view" id="compare">' + "".join(
    f'<h2>{n} · {names[n]}</h2><div class="rv-strip" data-strip="{n}"></div>' + mtx(*MATRIX[n]) for n in "1234") + "</section>"

import subprocess
APPX = pathlib.Path(here / "appendix.html").read_text().replace("CONTRAST_TABLE", subprocess.run(
    [sys.executable, str(here / "contrast.py"), str(root / "design/tokens/kb/tokens.json")], capture_output=True, text=True, check=True).stdout)

nav = ('<a href="#decide">Decide</a><a href="#compare">Compare</a><a href="#Now">Now</a>'
       + "".join(f'<a href="#{vid}"{" class=\"rec\"" if vid == d[3] else ""}>{vid} {name}</a>' for d in DECISIONS for vid, name, _ in d[2])
       + '<a href="#appendix">Appendix</a>')

head, rest = tpl.split("<body>", 1)
head = head.replace("FEATURE — design review, round 1", "kb Learn — the look, round 3")
head = re.sub(r"(/\* kit:start[\s\S]*?\*/)[\s\S]*?(/\* kit:end \*/)", lambda m: m.group(1) + "\n" + kit + "\n" + m.group(2), head)
head = head.replace("/* review:end */", (
    '.rv-frame[data-w="390"] { max-width: 390px; flex: 0 1 390px; }\n'
    ".rv-state.on { display: flex; gap: 16px; flex-wrap: wrap; align-items: flex-start; }\n"
    ".rv-state > .rv-frame { flex: 1 1 520px; }\n"
    ".rv-view { scroll-margin-top: 200px; }\n"
    ".rv-notes table { border-collapse: collapse; font-size: 14px; } .rv-notes td, .rv-notes th { text-align: start; padding: 4px 8px; border-bottom: 1px solid var(--rv-line); vertical-align: top; }\n"
    "/* review:end */"))
script = re.search(r"<script>[\s\S]*</script>", rest).group(0)
# Compare: a frame can stand for several decisions (Now): data-decision and data-key hold lists.
script = script.replace('$(`.rv-view[data-decision="${strip.dataset.strip}"]`)', '$(`.rv-view[data-decision~="${strip.dataset.strip}"]`)')
script = script.replace('const key = v.querySelector(".rv-frame[data-key]"); if (!key) return;',
                        'const key = v.querySelector(`.rv-frame[data-key~="${strip.dataset.strip}"]`) || v.querySelector(".rv-frame[data-key]"); if (!key) return;')
loops = """<script>
// The live parts of the frames: a reply streams (restarted every 6 s) and each motion tile flips its state.
(() => {
  const rerun = () => document.querySelectorAll(".lk-stream").forEach(s => { s.classList.remove("run"); void s.offsetWidth; s.classList.add("run"); });
  rerun(); setInterval(rerun, 6000);
  document.querySelectorAll("[data-loop]").forEach(t => setInterval(() => t.classList.toggle("on"), +t.dataset.loop));
})();
</script>"""
title = '<div class="rv-title"><h1>kb Learn — the look</h1><span>Round 3 · decided 2026-12-09 (1A 2A 3A 4A) · design system: design/_kit/kb.css (+ kb-learn-look block)</span></div>'
page = (head + "<body>\n" + f'<header class="rv-top"><div class="rv-wrap">{title}<nav class="rv-nav">{nav}</nav></div></header>'
        + '<main class="rv-wrap">' + decide + compare + OUT + APPX + "</main>\n" + script + loops + "\n</body>\n</html>\n")
(here / "kb-learn-look.html").write_text(page)
print("wrote", here / "kb-learn-look.html", len(page) // 1024, "KB")
print(open(here / "words.txt").read())
