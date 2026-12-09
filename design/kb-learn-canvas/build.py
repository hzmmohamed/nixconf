#!/usr/bin/env python3
"""Build design/kb-learn-canvas/kb-learn-canvas.html: the inquiry canvas's camera, map, levels of detail, motion, hues.

Usage: python3 design/kb-learn-canvas/build.py <repo root> <ui-mockups template.html>
Then:  python3 <ui-mockups>/check.py design/kb-learn-canvas/kb-learn-canvas.html design/_kit/kb.css

Mockups only, no kb app code. Content and the piece drawings are round 2's (design/kb-learn/build.py, run here up
to its page section), with three more questions so the canvas is bigger than the window. Frames are interactive:
one script (CANVAS_JS below) drives every canvas from its data-* settings, so the owner can pinch, scroll, drag,
press keys and use the map in each variant. Components and tokens: design/_kit/kb.css, section
"NEW: kb-learn-canvas".
"""
import pathlib
import re
import sys

root = pathlib.Path(sys.argv[1])
tpl_path = sys.argv[2]

# Round 2's helpers and drawings: run its build up to its page section (it checks the kit against the tokens too).
_r2 = (root / "design/kb-learn/build.py").read_text().split("# ---------- the page ----------")[0]
_ns: dict = {"__name__": "kb_learn_round2"}
_argv, sys.argv = sys.argv, ["design/kb-learn/build.py", str(root), tpl_path]
exec(compile(_r2, "design/kb-learn/build.py", "exec"), _ns)
sys.argv = _argv
el, div, span, p, i, btn, GROW = (_ns[k] for k in ("el", "div", "span", "p", "i", "btn", "GROW"))
frame, irail, arrow_defs, uid = _ns["frame"], _ns["irail"], _ns["arrow_defs"], _ns["uid"]
TOP, Q_RELU, Q_LAT, Q_BOOT, Q_SKEW = (_ns[k] for k in ("TOP", "Q_RELU", "Q_LAT", "Q_BOOT", "Q_SKEW"))
body_r2, comparison, meter = _ns["body"], _ns["comparison"], _ns["meter"]

tpl = pathlib.Path(tpl_path).read_text()
kit = (root / "design/_kit/kb.css").read_text()
head, rest = tpl.split("<body>", 1)
head = head.replace("FEATURE — design review, round 1", "kb learning — the canvas, round 3")
head = re.sub(r"(/\* kit:start[\s\S]*?\*/)[\s\S]*?(/\* kit:end \*/)", lambda m: m.group(1) + "\n" + kit + "\n" + m.group(2), head)
head = head.replace("/* review:end */", (
    '.rv-frame[data-w="390"] { max-width: 390px; flex: 0 1 390px; }\n'
    ".rv-row { display: flex; gap: 16px; flex-wrap: wrap; align-items: flex-start; }\n"
    ".rv-row > .rv-frame { flex: 1 1 520px; }\n"
    ".rv-view { scroll-margin-top: 200px; }\n"
    ".rv-demo { display: flex; flex-wrap: wrap; gap: 6px; align-items: center; margin: 0 0 8px; font-size: 13px; color: var(--rv-dim); }\n"
    ".rv-demo button { font: inherit; font-size: 13px; padding: 5px 10px; border-radius: 99px; border: 1px solid var(--rv-line);"
    " background: var(--rv-card); color: var(--rv-ink); cursor: pointer; }\n"
    ".rv-demo button[aria-pressed=\"true\"] { background: var(--rv-ink); color: var(--rv-bg); }\n"
    ".rv-demo b { color: var(--rv-ink); font-weight: 600; }\n"
    "/* review:end */"))
script = re.search(r"<script>[\s\S]*</script>", rest).group(0)
# Now joins every decision's strip: data-decision may list several.
script = script.replace('[data-decision="${strip.dataset.strip}"]', '[data-decision~="${strip.dataset.strip}"]')

# ---------- the world: round 2's inquiry plus three questions, in world px ----------
Q_NOISE = "Where does the noise come from?"
Q_CKKS = "Why CKKS for neural networks?"
Q_KEYS = "Who holds which key?"
W, H = 2000, 930
REGIONS = [  # id, title, x, y, w, h, meta, hue, parent, open
    ("relu", Q_RELU, 488, 78, 470, 538, "part of · 2 pieces", "a", None, False),
    ("lat", Q_LAT, 990, 78, 470, 538, "part of · 1 piece", "b", None, False),
    ("skew", Q_SKEW, 1006, 444, 438, 156, "asked today", "b", "lat", True),
    ("boot", Q_BOOT, 488, 656, 972, 222, "follows from ReLU · 1 piece", "a", None, False),
    ("noise", Q_NOISE, 1492, 78, 470, 300, "part of · 1 piece", "c", None, False),
    ("ckks", Q_CKKS, 1492, 410, 470, 236, "part of · 1 piece", "d", None, False),
    ("keys", Q_KEYS, 32, 680, 420, 198, "asked today", "e", None, True),
]
PIECES = [  # id, kind, title, gist, region, session, x, y, w, h, picture
    ("idea", "Key idea", "Compute on ciphertext", "Adding or multiplying ciphertexts adds or multiplies what is inside.", None, 1, 32, 84, 420, 166, False),
    ("flow", "Diagram", "Encrypt, compute, decrypt", "The server never sees x or y.", None, 1, 32, 270, 420, 222, True),
    ("time", "Timeline", "From Gentry to Bell-0", "2009 first scheme · 2017 CKKS · 2026 Bell-0", None, 1, 32, 512, 420, 132, False),
    ("cmp", "Comparison", "ReLU against a polynomial", "ReLU compares; a polynomial is only + and ×.", "relu", 1, 504, 128, 438, 206, False),
    ("fig", "Figure", "The polynomial stand-in", "Close on −4 … 4, off by 1.6 at −6.", "relu", 1, 504, 350, 438, 250, True),
    ("lat", "Diagram", "A lattice and its basis", "Decrypting is finding the nearest point.", "lat", 2, 1006, 128, 438, 300, True),
    ("seq", "Sequence", "Bootstrapping, step by step", "Noise grows with each multiply; bootstrapping resets it.", "boot", 2, 504, 706, 940, 156, False),
    ("noise", "Key idea", "A noise budget", "Each multiply spends budget; past the limit it no longer decrypts.", "noise", 2, 1508, 128, 438, 230, False),
    ("ckks", "Comparison", "CKKS or TFHE", "Approximate numbers and fast matrix maths, or exact bits.", "ckks", 1, 1508, 460, 438, 170, False),
    ("skewk", "Key idea", "Why a skewed basis loses the point", "Long, nearly parallel arrows round to the wrong point.", "skew", 2, 1022, 488, 406, 96, False),
]
HUE = {r[0]: r[7] for r in REGIONS}
TUTOR = {
    "idea": "Adding or multiplying ciphertexts adds or multiplies what is inside; that comes first.",
    "flow": "Here is who holds the key: you encrypt, the server computes, you decrypt.",
    "time": "This took a while to become practical; a quick timeline.",
    "cmp": "ReLU compares x with zero, and comparing is not + or ×. Side by side:",
    "fig": "So we swap in a polynomial that is close where the inputs stay.",
    "ckks": "Which scheme? For neural networks, CKKS: it works on approximate numbers.",
}


def body(pid):
    if pid == "noise":
        rows = [("Fresh", 12, False), ("After 2 multiplies", 40, False), ("After 3", 86, True)]
        grid = "".join(span("lbl", t) + meter(m, hot) for t, m, hot in rows)
        return (div("kidea", "Every ciphertext carries a little noise. Decrypting rounds it away, as long as it stays under the limit.")
                + div(None, grid, style="display:grid;grid-template-columns:128px minmax(0,1fr);gap:8px 12px;align-items:center"))
    if pid == "ckks":
        c = lambda cls, s: span(cls, s)
        return div("cmp", c("h", ""), c("h", "CKKS"), c("h", "TFHE"),
                   c("k", "Numbers"), c(None, "Approximate reals"), c(None, "Exact bits"),
                   c("k", "Good at"), c(None, "Matrix multiplies"), c(None, "Comparisons"),
                   c("k", "Bootstrapping"), c(None, "Rare, slow"), c(None, "Every gate, fast"))
    if pid == "skewk":
        return div("kidea", "With long, nearly parallel arrows, rounding to the nearest point lands on the wrong one.")
    return body_r2(pid)


def links_svg():
    u = uid()
    return (f'<svg style="position:absolute;left:0;top:0;pointer-events:none" width="{W}" height="{H}" aria-hidden="true">{arrow_defs(u)}'
            f'<line class="ln" x1="723" y1="616" x2="723" y2="652" marker-end="url(#mh{u})"/>'
            '<text class="lnt" x="732" y="640">follows from</text>'
            '<line class="ln rel" x1="1225" y1="616" x2="1225" y2="656"/>'
            '<text class="lnt" x="1234" y="640">related</text></svg>')


def world_html():
    out = links_svg()
    for rid, t, x, y, w, h, m, hue, parent, open_ in REGIONS:
        cls = f"rg h-{hue}" + (" open" if open_ else "") + (" sub" if parent else "")
        inner = div("rg-h", i("q"), span(None, t, dir="auto"), span("m", m))
        if open_:
            inner += p("lbl", "No pieces yet. The tutor places them here when it explains this.", style="position:absolute;left:14px;bottom:14px;right:14px")
        out += div(cls, inner, data_rg=rid, data_title=t, data_parent=parent or "", style=f"left:{x}px;top:{y}px;width:{w}px;height:{h}px")
    out += div("wt", div("h1", TOP), p("meta muted", "Asked after the Bell-0 release · 7 sub-questions · 2 sessions"))
    for pid, kind, title, gist, rid, s, x, y, w, h, pic in PIECES:
        state = {1: "old", 2: "new"}[s]
        cls = f"pc {state}" + (f" h-{HUE[rid]}" if rid else "") + (" pic" if pic else "") + (" pending" if pid == "skewk" else "")
        stag = span("stag now" if s == 2 else "stag", "Today" if s == 2 else "Mon 7")
        hd = div("pc-h", span(None, kind), span("pc-t", title), GROW, stag)
        summ = div("pc-sum", span("k", kind), el("b", None, title), span("g", gist))
        out += div(cls, hd + body(pid) + summ, data_pc=pid, data_rg=rid or "", data_s=str(s), tabindex="0", role="group",
                   aria_label=f"{kind}: {title}", style=f"left:{x}px;top:{y}px;width:{w}px;min-height:{h}px")
    return out


# ---------- canvas chrome: the dock, the map, the trail, the keys ----------
def tipbtn(act, label, glyph=None, key=None, text=None, cls="db", pressed=None):
    tip = span("tip", label + (" " + span("kbd", key) if key else ""), role="tooltip")
    at = {"data_act": act, "aria_label": label, "type": "button"}
    if pressed is not None:
        at["aria_pressed"] = "true" if pressed else "false"
    if key:
        at["aria_keyshortcuts"] = {"−": "Minus", "+": "Plus", "?": "Shift+Slash"}.get(key, key)
    return el("button", cls, (i(glyph) if glyph else "") + (text or "") + tip, **at)


def dock(cfg, phone=False):
    z, m = cfg["zoom"], cfg["map"]
    if z == "stops":
        mid = span("seg", *[el("button", "db", t, data_act="stop", data_stop=str(n), type="button") for n, t in enumerate(("Whole", "Question", "Piece"))])
        kids = [tipbtn("out", "Step out", "minus", "Esc"), mid, tipbtn("in", "Step in", "plus", "Enter")]
    else:
        kids = [tipbtn("out", "Zoom out", "minus", "−"),
                el("button", "db pct", "100%", data_act="menu", type="button", aria_haspopup="menu", aria_label="Zoom level, choose one"),
                tipbtn("in", "Zoom in", "plus", "+")]
    kids += [span("dock-sep"), tipbtn("fit", "Fit the whole inquiry", "fit", "1")]
    if not phone:
        if m in ("corner", "dock"):
            kids.append(tipbtn("map", "Map" if m == "corner" else "Keep the map open", "map", "M", pressed=(m == "corner")))
        kids.append(tipbtn("keys", "Keyboard", "keys", "?"))
    out = div("dock", *kids, role="toolbar", aria_label="Zoom")
    if z != "stops" and not phone:
        items = [("fitall", "Fit the whole inquiry", "1"), ("fitsel", "Fit the selection or question", "2"),
                 ("z50", "50%", ""), ("z100", "100%", "0"), ("z200", "200%", "")]
        out += div("menu zmenu", *[div("mi", span(None, t) + (span("kbd", k) if k else ""), data_act=a, role="menuitem", tabindex="-1")
                                    for a, t, k in items], role="menu", hidden="")
    return out


def mmap(cfg):
    m = cfg["map"]
    if m not in ("corner", "dock"):
        return ""
    hd = div("mmap-h", span("grow", "Map"), tipbtn("map", "Hide the map", "x", "M") if m == "corner" else "")
    return div("mmap" + (" transient" if m == "dock" else ""), hd + f'<svg viewBox="0 0 {W} {H}" aria-hidden="true"></svg>',
               role="group", aria_label="Map of the inquiry")


KEYS = [("← ↑ → ↓", "Move; with Shift, further"), ("+  −", "Zoom in and out"), ("Ctrl + scroll", "Zoom at the pointer (pinch too)"),
        ("Scroll", "Move (two fingers on a trackpad)"), ("Space + drag", "Move, even over a piece"), ("1", "Fit the whole inquiry"),
        ("2", "Fit the selection or question"), ("0", "100%"), ("Tab", "Next piece; the view follows"), ("M", "Show or hide the map")]
KEYS_MAP = [("Scroll", "Zoom at the pointer"), ("Shift + scroll", "Move")]
KEYS_STOPS = [("Scroll, pinch", "One step in or out"), ("Enter", "Into the question or piece in the middle"), ("Esc", "One step out")]


def keys_panel(cfg):
    ks = KEYS
    if cfg["zoom"] == "map":
        ks = [k for k in KEYS if k[0] not in ("Ctrl + scroll", "Scroll")] + KEYS_MAP
    if cfg["zoom"] == "stops":
        ks = [k for k in KEYS if k[0] not in ("Ctrl + scroll", "Scroll", "0")] + KEYS_STOPS
    rows = "".join(span("kbd", k) + span(None, t) for k, t in ks)
    return div("keys", div("h2", "Keys on the canvas") + rows, hidden="", role="dialog", aria_label="Keys on the canvas")


def canvas(cfg, cam="fit", phone=False):
    z = cfg["zoom"]
    over = ""
    if z != "now":
        over += div("trail", "", role="navigation", aria_label="Where the view is") + dock(cfg, phone) + mmap(cfg)
        if not phone:
            over += keys_panel(cfg)
    over += div("edges") + div("rcap", "", hidden="", role="status") + p("sr", "", aria_live="polite")
    label = "Canvas of the inquiry" + ("" if z == "now" else ". Arrows move, plus and minus zoom, question mark lists the keys.")
    at = dict(style="flex:1", data_zoom=z, data_map=cfg["map"], data_lod=cfg["lod"], data_motion=cfg["motion"], data_cam=cam)
    if z != "now":
        at.update(tabindex="0", role="region", aria_roledescription="canvas", aria_label=label)
    else:
        at.update(aria_label="Canvas")
    return div("cv cvx", div("world", "", data_w=str(W), data_h=str(H), style=f"width:{W}px;height:{H}px") + over, **at)


# ---------- the shell around the canvas: as round 2 (5A outline), owned by the sibling round ----------
def lrow(glyph, t, s="", m="", cls="", indent=0, goto=None):
    kids = [i(glyph), span("t clip", t, dir="auto"), span("m", m)] + ([span("s", s)] if s else [])
    at = {"style": f"padding-inline-start:{8 + indent * 18}px"} if indent else {}
    if goto:
        at.update(data_goto=goto, role="button", tabindex="0")
    return div(f"lrow {cls}".strip(), *kids, **at)


def outline():
    q = [lrow("q", TOP, "", "2 sessions", "sel", goto="all"),
         lrow("q", Q_RELU, "part of", "2", "h-a", 1, "relu"),
         lrow("q", Q_BOOT, "follows from ReLU", "1", "h-a", 2, "boot"),
         lrow("q", Q_LAT, "part of", "1", "h-b", 1, "lat"),
         lrow("q", Q_SKEW, "part of · asked today", "0", "h-b", 2, "skew"),
         lrow("q", Q_NOISE, "part of", "1", "h-c", 1, "noise"),
         lrow("q", Q_CKKS, "part of", "1", "h-d", 1, "ckks"),
         lrow("q", Q_KEYS, "part of · asked today", "0", "h-e", 1, "keys")]
    nxt = [lrow("paper", "A Decade of Lattice Cryptography", "Peikert, 2016 · sections 1–2", "read"),
           lrow("watch", "TFHE deep dive, part 1", "Zama · bootstrapping, drawn", "watch")]
    body_ = div("lsec", "Questions") + "".join(q) + div("lsec", "Next") + "".join(nxt)
    return div("list", div("bar", span("h2 grow clip", "Learn"), btn(i("plus", "sm") + "Question", "sm")) + div("lrows", body_)
               + div("bar", btn("Start a session", "primary grow"), style="border-top:1px solid var(--hairline-soft)"))


def lens_bar(now=False):
    chip = lambda s, n, on: span("chip on" if on else "chip", ("Session 2 · today" if s == 2 else "Session 1 · Mon 7 Dec") + span("n", f"{n} pieces"))
    out = (span("sec", "Sessions") + chip(1, 6, False) + chip(2, 4, True)
           + el("button", "btn sm", i("hist", "sm") + "Replay Monday", data_act="replay", type="button"))
    if now:
        out += GROW + span("seg", el("button", "db", "−", data_act="out", type="button", aria_label="Zoom out", style="height:26px;min-width:28px"),
                           span("pctnow", "50%", style="padding:3px 8px;font-size:12px;line-height:20px"),
                           el("button", "db", "+", data_act="in", type="button", aria_label="Zoom in", style="height:26px;min-width:28px"))
        out += el("button", "btn sm quiet", "Fit", data_act="fit", type="button")
    return out


def desk(cfg, cam="fit", dark=False):
    page = div("page", div("bar", lens_bar(cfg["zoom"] == "now"), style="min-height:48px;border-bottom:1px solid var(--hairline-soft)")
               + canvas(cfg, cam), style="margin:12px")
    return div("desk", irail(), outline(), page, data_hue=cfg["hue"], style="grid-template-columns:56px 300px minmax(0,1fr)")


def phone_screen(cfg, cam="fit"):
    top = div("p-top", i("back"), div("col grow", span("med clip", TOP), span("meta muted", "2 sessions · 10 pieces")),
              el("button", "btn sm", i("hist", "sm") + "Replay", data_act="replay", type="button"))
    if cfg["zoom"] == "now":
        top += span("seg", el("button", "db", "−", data_act="out", type="button", aria_label="Zoom out", style="height:26px;min-width:28px"),
                    el("button", "db", "+", data_act="in", type="button", aria_label="Zoom in", style="height:26px;min-width:28px"))
    cv = canvas(cfg, cam, phone=True)
    return div("scr", div("sys-bar", span(None, "18:52"), span(None, "5G · 64%")) + top
               + div(None, cv, style="flex:1;min-height:0;display:flex;flex-direction:column;border-top:1px solid var(--hairline-soft)"),
               data_hue=cfg["hue"])


def fr_desk(cfg, cam="fit", key=False, crop=None, dark=False, demo=True):
    return frame(desk(cfg, cam), key=key, crop=crop, cls="dark" if dark else "")


def fr_phone(cfg, cam=None, key=False):
    cam = cam or ("fit" if cfg["zoom"] == "now" else "0.7,1225,330")
    return frame(phone_screen(cfg, cam) + div("sys-pill"), 390, 844, key, None, "ph")


def demo_bar(cfg):
    b = lambda act, t: f'<button type="button" data-demo="{act}">{t}</button>'
    how = {"now": "Buttons only; scroll and pinch go to the page, as today.",
           "canvas": "Pinch or Ctrl+scroll zooms, scroll or drag moves; click the canvas, then ?.",
           "map": "Scroll to zoom, drag to move, Shift+scroll to move sideways.",
           "stops": "Scroll or pinch steps between Whole, Question and Piece; double-click an area."}[cfg["zoom"]]
    return (f'<div class="rv-demo"><b>Try</b> {how} '
            + b("arrive", "A new piece arrives") + b("busy", "…while you read elsewhere") + b("focus", "Go to “What is a lattice?”")
            + b("replay", "Replay Monday") + '<button type="button" data-demo="rm" aria-pressed="false">Reduce motion</button>'
            + b("reset", "Reset") + "</div>")


BASE = {"zoom": "canvas", "map": "corner", "lod": "three", "motion": "gentle", "hue": "tint"}
NOW = {"zoom": "now", "map": "none", "lod": "geo", "motion": "now", "hue": "none"}


def v(**kw):
    return {**BASE, **kw}


# ---------- the page ----------
def section(vid, dec, lede, states, notes="", extra="", demo=None):
    btns = "".join(f'<button data-state="{k}">{label}</button>' for k, label, _ in states) if len(states) > 1 else ""
    sts = "".join(f'<div class="rv-state" data-state="{k}">{fr}</div>' for k, _, fr in states)
    return (f'<section class="rv-view" id="{vid}" data-decision="{dec}"><p class="rv-lede">{lede}</p>'
            + (f'<div class="rv-states">{btns}</div>' if btns else "") + (demo_bar(demo) if demo else "") + sts + extra
            + (f"<details><summary>Notes</summary><ul class=\"rv-notes\">{notes}</ul></details>" if notes else "") + "</section>")


CROP = "356,60,1084,840"  # the canvas pane
CAM_LAT = "1,1225,330"
CAM_MID = "0.62,1000,420"
views = []
views.append(section("Now", "1 2 3 4 5", "<b>Now</b> · today's canvas: zoom only by the −/+ buttons, no map, the world simply shrinks", [
    ("desk", "Desktop", fr_desk(NOW, key=True, crop=CROP)),
    ("phone", "Phone", fr_phone(NOW))],
    "<li>Scrolling over the canvas scrolls the page; a trackpad pinch or Ctrl+scroll zooms the whole browser page.</li>"
    "<li>Zoom steps by 25% from 20% to 150%, about the middle of the canvas; Fit shows everything. Only drag moves.</li>"
    "<li>At the fitted 50%, body text is 7 px on screen: the overview is unreadable, and there is no way to see what is off screen.</li>"
    "<li>No keyboard: the canvas cannot be focused; Tab skips its pieces.</li>"
    "<li>Motion: the camera eases 210 ms on buttons; a new piece just appears with a dashed edge; the camera centres on it unless you ever panned.</li>", demo=NOW))

# 1: zoom and pan
views.append(section("1A", "1", "<b>1A Canvas rules</b> · as Figma and whiteboards: pinch zooms at the fingers, two-finger scroll moves · 2 days", [
    ("desk", "Desktop", fr_desk(v(), key=True, crop=CROP)),
    ("phone", "Phone", fr_phone(v()))],
    "<li>Trackpad: two-finger scroll moves, pinch zooms at the fingers. Mouse: wheel moves, Ctrl+wheel zooms at the pointer. Touch: one finger moves, two pinch.</li>"
    "<li>Every gesture is captured inside the canvas: the page never scrolls or zooms from it. Outside the canvas the page behaves as usual.</li>"
    "<li>Zoom runs from 10% to 300%; pinching follows the fingers 1:1, with no easing, so it feels attached.</li>"
    "<li>Dock (bottom left): −, the zoom level (opens Fit all, Fit selection, 50, 100, 200%), +, Fit, the map, keys. Each button's tooltip names its key.</li>"
    "<li>Keys once the canvas has focus: arrows move (Shift: further), + and − zoom, 0 = 100%, 1 = fit all, 2 = fit the selection, Space+drag moves over pieces, Tab walks the pieces and the view follows.</li>"
    "<li>Double-click a question's area to fit it.</li>", demo=v()))
views.append(section("1B", "1", "<b>1B Map rules</b> · as a street map: the wheel zooms at the pointer, drag moves · 1.5 days", [
    ("desk", "Desktop", fr_desk(v(zoom="map"), key=True, crop=CROP)),
    ("phone", "Phone", fr_phone(v(zoom="map")))],
    "<li>Best with a mouse wheel; on a trackpad, two-finger scroll zooms instead of moving, which fights the habit from every other canvas tool.</li>"
    "<li>Moving sideways needs Shift+scroll or a drag.</li>"
    "<li>Dock, keys and map are as 1A.</li>", demo=v(zoom="map")))
views.append(section("1C", "1", "<b>1C Zoom stops</b> · three set levels: whole inquiry, one question, one piece; scroll steps between them · 3 days", [
    ("desk", "Desktop", fr_desk(v(zoom="stops"), key=True, crop=CROP)),
    ("phone", "Phone", fr_phone(v(zoom="stops")))],
    "<li>Scroll or pinch takes one step, toward the question or piece under the pointer; the camera glides to frame it.</li>"
    "<li>Double-click or Enter dives in, Esc steps out. Drag still moves freely within a level.</li>"
    "<li>Never lands at an awkward 63%: every stop is framed. The cost: no in-between, and a scroll is a jump, not a slide.</li>", demo=v(zoom="stops")))

# 2: where am I
views.append(section("2A", "2", "<b>2A Map and trail</b> · a map in the bottom corner, a trail of questions at the top · 2 days", [
    ("desk", "Desktop", fr_desk(v(), cam=CAM_LAT, key=True, crop=CROP)),
    ("phone", "Phone", fr_phone(v(), cam="0.62,1225,330"))],
    "<li>The map draws every question's area in its hue and every sheet as a block; today's sheets darker. The view is the framed part; the rest is dimmed.</li>"
    "<li>Click the map to glide there, drag on it to move live. M or its × hides it; the dock's map button brings it back.</li>"
    "<li>The trail names the question under the middle of the view, with its parents; each step takes you there.</li>"
    "<li>A new piece off screen pings on the map (see decision 4).</li>"
    "<li>Phone: a 132 px map in the bottom end corner; the trail on top.</li>", demo=v()))
views.append(section("2B", "2", "<b>2B Map on the move</b> · the map shows above the dock only while the view moves · 2.5 days", [
    ("desk", "Desktop", fr_desk(v(map="dock"), cam=CAM_LAT, key=True, crop=CROP)),
    ("phone", "Phone", fr_phone(v(map="dock"), cam="0.62,1225,330"))],
    "<li>Quietest canvas at rest: the map fades in on the first move and out 1.2 s after the last.</li>"
    "<li>The dock's map button keeps it open. Trail as 2A.</li>"
    "<li>Cost: where-am-I is answered only after you move; a glance at rest shows nothing.</li>", demo=v(map="dock")))
views.append(section("2C", "2", "<b>2C Signposts</b> · no map: each question off screen is a chip on the edge, pointing to it · 2 days", [
    ("desk", "Desktop", fr_desk(v(map="edges"), cam=CAM_LAT, key=True, crop=CROP)),
    ("phone", "Phone", fr_phone(v(map="edges"), cam="0.62,1225,330"))],
    "<li>Each chip names the question and points the way; click it to travel there. Trail as 2A.</li>"
    "<li>Good for a handful of questions; with many, the chips crowd the edges and say nothing about distance or shape.</li>", demo=v(map="edges")))

# 3: levels of detail
views.append(section("3A", "3", "<b>3A Three levels</b> · close: whole sheets; midway: each sheet's gist; far: blocks under large question titles · 3 days", [
    ("whole", "Whole inquiry (fit)", fr_desk(v(), key=True, crop=CROP)),
    ("mid", "Midway, 62%", fr_desk(v(), cam=CAM_MID)),
    ("close", "Close, 100%", fr_desk(v(), cam=CAM_LAT)),
    ("phone", "Phone, whole inquiry (far)", fr_phone(v(), cam="fit"))],
    "<li>Below 85%, a text sheet shows its kind, title and one-line gist at 16 and 14 px on screen; figures and diagrams stay as pictures, titled above.</li>"
    "<li>Below 40%, sheets become blocks in their question's hue; only the questions are written, in large type.</li>"
    "<li>Question titles and the inquiry's title keep their size on screen at every zoom.</li>"
    "<li>Levels change at once, no animation: the camera's own movement is the transition.</li>", demo=v()))
views.append(section("3B", "3", "<b>3B Readable labels</b> · everything shrinks, but question titles and sheet heads keep their size · 1 day", [
    ("whole", "Whole inquiry (fit)", fr_desk(v(lod="labels"), key=True, crop=CROP)),
    ("mid", "Midway, 62%", fr_desk(v(lod="labels"), cam=CAM_MID))],
    "<li>Cheapest: no gists to write. The labels are readable; the sheets under them are not until 85%.</li>", demo=v(lod="labels")))
views.append(section("3C", "3", "<b>3C Cards at a distance</b> · below 60% every sheet, pictures too, becomes a title card · 2 days", [
    ("whole", "Whole inquiry (fit)", fr_desk(v(lod="cards"), key=True, crop=CROP)),
    ("close", "Close, 100%", fr_desk(v(lod="cards"), cam=CAM_LAT))],
    "<li>Two levels only; the switch at 60% is one jump from a full sheet to a card.</li>"
    "<li>Figures lose their picture at a distance, the one thing that reads well small.</li>", demo=v(lod="cards")))

# 4: motion
views.append(section("4A", "4", "<b>4A Follow gently</b> · the view glides to a new piece, unless you moved in the last 10 s · 2 days", [
    ("desk", "Desktop", fr_desk(v(), key=True, crop=CROP))],
    "<li>Camera: one critically damped spring, 320 ms, interruptible: grab it mid-glide and it stops under your hand. Far trips zoom out, travel, zoom back in.</li>"
    "<li>A piece arrives by fading up 12 px into place on the canvas's spring (210 ms); its area turns from dashed to solid.</li>"
    "<li>If you moved the canvas in the last 10 s, the view stays; a signpost on the edge and a ping on the map say where the piece landed. Click it to go.</li>"
    "<li>Going to a question (outline or trail): glide, then its area's edge glows once and fades.</li>"
    "<li>Replay: each of Monday's pieces fills in, the view gliding only when the piece is off screen.</li>"
    "<li>Reduced motion: the view cuts instead of gliding; pieces and glows only fade. Follows the system setting; try the button above.</li>", demo=v()))
views.append(section("4B", "4", "<b>4B View stays put</b> · the camera moves only when you move it; arrivals are signposted · 1 day", [
    ("desk", "Desktop", fr_desk(v(motion="still"), key=True, crop=CROP))],
    "<li>New pieces off screen get a signpost and a map ping; going to a question cuts straight there, then glows.</li>"
    "<li>Calmest; during a session you chase every piece yourself.</li>", demo=v(motion="still")))
views.append(section("4C", "4", "<b>4C Always follow</b> · the view flies to every new piece and every replay step at 100% · 1 day", [
    ("desk", "Desktop", fr_desk(v(motion="follow"), key=True, crop=CROP))],
    "<li>A guided tour; it pulls the view away while you are reading something else.</li>", demo=v(motion="follow")))

# 5: colour
views.append(section("5A", "5", "<b>5A Paper only</b> · as round 2: every area the same warm grey · 0 days", [
    ("desk", "Desktop", fr_desk(v(hue="none"), key=True, crop=CROP))],
    "<li>Areas tell apart by title and position alone; the map is grey blocks.</li>", demo=v(hue="none")))
views.append(section("5B", "5", "<b>5B A hue per branch</b> · each top question and its sub-questions share a hue, tinted lightly · 1 day", [
    ("desk", "Desktop", fr_desk(v(), key=True, crop=CROP)),
    ("dark", "Dark", fr_desk(v(), dark=True))],
    "<li>Areas tint 9% of their hue (nested 16%) with a 45% edge; the question glyph, the map and the outline's glyph carry the full hue.</li>"
    "<li>Hues come from the chart palette, never mean status, and text never takes them: all text stays ink on paper (AA in both themes).</li>"
    "<li>At a distance (3A far), sheets become blocks in their branch's hue: the canvas reads as a coloured map of the inquiry.</li>", demo=v()))
views.append(section("5C", "5", "<b>5C Hue marks only</b> · areas stay grey; the hue is on the glyph, the map and the outline · 0.5 day", [
    ("desk", "Desktop", fr_desk(v(hue="mark"), key=True, crop=CROP))],
    "<li>A small step from round 2; the canvas itself stays almost colourless.</li>", demo=v(hue="mark")))


PICKS = {"1": "A", "2": "A", "3": "A", "4": "A", "5": "B"}  # owner, 2026-12-09


def q(n, text, opts, why, principles, details):
    o = ""
    for vid, name, cost, rec in opts:
        o += (f'<label{" class=\"rec\"" if rec else ""}><input type="radio" name="q{n}" value="{vid[-1]}"{" checked" if PICKS.get(str(n)) == vid[-1] else ""}><span><b>{vid}</b> {name} <small>· {cost}</small></span>'
              + ('<span class="rv-tag">Recommended</span>' if rec else "") + "</label>")
    pr = "".join(f'<span class="rv-principle">{x}</span>' for x in principles)
    return (f'<article class="rv-q" data-q="{n}" data-status="{"decided" if str(n) in PICKS else "open"}"><h3><b>{n}</b>{text}</h3><div class="rv-opts">{o}</div>'
            f'<p class="rv-why" data-why>{why} {pr}</p><details><summary>What it gives up, and why not the others</summary><ul class="rv-notes">{details}</ul></details></article>')


decide = ('<section class="rv-view" id="decide"><p class="rv-lede">The canvas itself: zooming and moving, knowing where you are, what reads at each zoom, '
          'how it moves on its own, and colour. Every frame works: pinch, scroll, drag, press keys. '
          'Decided by the owner on 2026-12-09: 1A 2A 3A 4A 5B (decision.md).</p>'
          + q(1, "How do you zoom and move around the canvas?",
              [("1A", "Canvas rules", "2 d", True), ("1B", "Map rules", "1.5 d", False), ("1C", "Zoom stops", "3 d", False)],
              "<b>Why 1A:</b> pinch and two-finger scroll work as in every whiteboard, so your trackpad zooms the canvas, never the page.",
              ["Consistency (Jakob's law)", "Direct manipulation"],
              "<li><b>1A gives up:</b> a mouse wheel moves rather than zooms; zooming with a mouse needs Ctrl.</li>"
              "<li><b>Not 1B:</b> on a trackpad two-finger scroll zooms, so moving sideways needs Shift or a drag.</li>"
              "<li><b>Not 1C:</b> a scroll jumps a whole level; no way to sit between a question and a piece.</li>")
          + q(2, "How do you see where you are and what is off screen?",
              [("2A", "Map and trail", "2 d", True), ("2B", "Map on the move", "2.5 d", False), ("2C", "Signposts", "2 d", False)],
              "<b>Why 2A:</b> one glance at the same corner shows where the view sits in the whole inquiry; drag there to travel.",
              ["Visibility of system status", "Recognition over recall"],
              "<li><b>2A gives up:</b> 216 × 140 px of the canvas's corner (hideable with M).</li>"
              "<li><b>Not 2B:</b> at rest there is nothing to glance at; the map appears only once you already moved.</li>"
              "<li><b>Not 2C:</b> chips name directions, not distance or shape; they crowd once an inquiry grows.</li>")
          + q(3, "What do the sheets show when you zoom out?",
              [("3A", "Three levels", "3 d", True), ("3B", "Readable labels", "1 d", False), ("3C", "Cards at a distance", "2 d", False)],
              "<b>Why 3A:</b> every zoom shows words at a readable size: sheets close up, their gist midway, questions far out.",
              ["Progressive disclosure", "Information scent"],
              "<li><b>3A gives up:</b> each piece needs a title and a one-line gist from the tutor.</li>"
              "<li><b>Not 3B:</b> between 40 and 85% the sheets are unreadable grey texture under readable labels.</li>"
              "<li><b>Not 3C:</b> figures, which read well small, turn into text; one abrupt switch at 60%.</li>")
          + q(4, "How does the canvas move on its own?",
              [("4A", "Follow gently", "2 d", True), ("4B", "View stays put", "1 d", False), ("4C", "Always follow", "1 d", False)],
              "<b>Why 4A:</b> new pieces come to you, unless you are reading elsewhere; then a signpost waits. A glide never fights your hand.",
              ["User control and freedom", "Feedback within 400 ms"],
              "<li><b>4A gives up:</b> a rule to learn: the view follows only after 10 s without your input.</li>"
              "<li><b>Not 4B:</b> during a session you chase each new piece by hand.</li>"
              "<li><b>Not 4C:</b> pulls the view away mid-read; every replay step is a flight.</li>")
          + q(5, "Should each question branch carry its own colour?",
              [("5B", "A hue per branch", "1 d", True), ("5A", "Paper only", "0 d", False), ("5C", "Hue marks only", "0.5 d", False)],
              "<b>Why 5B:</b> the same hue on the area, the map and the outline lets you find a question by colour before reading.",
              ["Common region", "Recognition over recall"],
              "<li><b>5B gives up:</b> some of kb's quiet paper look; five hues on screen at once.</li>"
              "<li><b>Not 5A:</b> the map and the far view are grey blocks told apart only by position.</li>"
              "<li><b>Not 5C:</b> the hue is too small to find an area by on the canvas itself.</li>")
          + '<details><summary>Already decided (round 2)</summary><ul class="rv-notes">'
            "<li>1A Areas, 2A Session lens, 3A Side talk, 4A Sheets, 5A Outline column: this round draws on all of them. "
            "The outline, sidebar and session column are redesigned in the sibling round; here they are as round 2 left them.</li></ul></details>"
          + '<div class="rv-answer"><output id="rv-answer">Pick above, then paste this in the chat</output><button id="rv-copy">Copy</button></div></section>')


def cell(kind, text):
    return {"+": f'<td class="best">{text}</td>', "-": f'<td class="worst">{text}</td>', "": f"<td>{text}</td>"}[kind]


def mtx(cols, rec, rows):
    hd = "".join(f'<th class="rec">{c} ★</th>' if c == rec else f"<th>{c}</th>" for c in cols)
    b = "".join("<tr><th>" + r[0] + "</th>" + "".join(cell(k, t) for k, t in r[1]) + "</tr>" for r in rows)
    return f'<div class="rv-scroll"><table class="rv-matrix"><thead><tr><th></th>{hd}</tr></thead><tbody>{b}</tbody></table></div>'


compare = ('<section class="rv-view" id="compare">'
           '<h2>1 · Zooming and moving</h2><div class="rv-strip" data-strip="1"></div>'
           + mtx(["Now", "1A Canvas rules", "1B Map rules", "1C Zoom stops"], "1A Canvas rules", [
               ("Trackpad pinch", [("-", "Zooms the page"), ("+", "Zooms at fingers"), ("+", "Zooms at fingers"), ("", "One step")]),
               ("Two-finger scroll", [("-", "Scrolls the page"), ("+", "Moves"), ("-", "Zooms"), ("", "One step")]),
               ("Keyboard", [("-", "None"), ("+", "Move, zoom, fit, Tab"), ("+", "Move, zoom, fit, Tab"), ("+", "Steps, Tab")]),
               ("Lands somewhere useful", [("", "Any 25% step"), ("", "Anywhere"), ("", "Anywhere"), ("+", "Always framed")]),
               ("Cost", [("", "—"), ("", "2 days"), ("+", "1.5 days"), ("-", "3 days")])])
           + '<h2>2 · Where am I</h2><div class="rv-strip" data-strip="2"></div>'
           + mtx(["Now", "2A Map and trail", "2B Map on the move", "2C Signposts"], "2A Map and trail", [
               ("Glance at rest", [("-", "Nothing"), ("+", "Map + trail"), ("", "Trail only"), ("", "Trail + chips")]),
               ("Shape and distance", [("-", "No"), ("+", "Yes"), ("+", "While moving"), ("-", "Direction only")]),
               ("Travel by", [("", "Drag"), ("+", "Map, trail, drag"), ("", "Map while open"), ("", "Chips, trail")]),
               ("Canvas covered", [("+", "None"), ("", "216 × 140, hideable"), ("+", "None at rest"), ("", "Edge chips")])])
           + '<h2>3 · Reading at each zoom</h2><div class="rv-strip" data-strip="3"></div>'
           + mtx(["Now", "3A Three levels", "3B Readable labels", "3C Cards at a distance"], "3A Three levels", [
               ("Text at fit (50%)", [("-", "7 px, unreadable"), ("+", "Gists at 14–16 px"), ("", "Labels only"), ("+", "Cards at 14–16 px")]),
               ("Figures far out", [("", "Tiny"), ("+", "Pictures, titled"), ("", "Tiny"), ("-", "Text card")]),
               ("Question titles", [("-", "Shrink"), ("+", "Same size"), ("+", "Same size"), ("+", "Same size")]),
               ("Cost", [("", "—"), ("-", "3 days, gists"), ("+", "1 day"), ("", "2 days, gists")])])
           + '<h2>4 · Motion</h2><div class="rv-strip" data-strip="4"></div>'
           + mtx(["Now", "4A Follow gently", "4B View stays put", "4C Always follow"], "4A Follow gently", [
               ("New piece off screen", [("", "Centres, once"), ("+", "Glides, or signposts"), ("", "Signpost only"), ("-", "Always flies")]),
               ("While you read elsewhere", [("-", "Never follows again"), ("+", "Waits, signposts"), ("+", "Waits"), ("-", "Pulls away")]),
               ("Piece arrival", [("-", "Pops in"), ("+", "Fades up, 210 ms"), ("+", "Fades up"), ("+", "Fades up")]),
               ("Reduced motion", [("-", "Ignored"), ("+", "Cuts and fades"), ("+", "Cuts and fades"), ("+", "Cuts and fades")])])
           + '<h2>5 · Colour</h2><div class="rv-strip" data-strip="5"></div>'
           + mtx(["Now", "5A Paper only", "5B A hue per branch", "5C Hue marks only"], "5B A hue per branch", [
               ("Find a question by colour", [("-", "No"), ("-", "No"), ("+", "Area, map, outline"), ("", "Glyph, map")]),
               ("Map legibility", [("-", "No map"), ("", "Grey blocks"), ("+", "Coloured areas"), ("+", "Coloured areas")]),
               ("Quiet paper look", [("+", "Yes"), ("+", "Yes"), ("", "Light tints"), ("+", "Nearly")])])
           + "</section>")

appendix = ('<section class="rv-view" id="appendix">'
            '<details><summary>Design system used</summary><p class="rv-notes">design/_kit/kb.css: the generated kb tokens (design/tokens/kb), round 1 and 2 '
            "components, and a new block headed “NEW: kb-learn-canvas”: the camera's tier (--motion-camera 320 ms), an exit tier (--motion-exit 120 ms), "
            "a critically damped spring as a CSS linear() curve (--ease-spring) and a quick ease-in for exits (--ease-exit); the dock (.dock, .db, .tip, .zmenu), "
            "the map (.mmap, .mm-*), the trail (.trail), signposts (.ech), the replay caption (.rcap), the keys panel (.keys), the gist of a sheet (.pc-sum, .pc-t), "
            "the level-of-detail rules (data-lod × data-level, sized by --inv = 1 ÷ zoom), question hues (.h-a … .h-e, mapped to --data-3, -7, -5, -4, -2) and "
            "seven glyphs (minus, fit, map, keys, arrow, play, pause). No new colours.</p></details>"
            '<details><summary>Borrowed and rejected: effectcn, Fluid Functionalism</summary><ul class="rv-notes">'
            "<li><b>effectcn</b> (Effect-TS/effectcn: a shadcn-style copy-in registry of 47 styled effect/ui/kit components; Tailwind v4 classes; "
            "no licence file, so nothing is copied). Taken: the behaviour of kit's Toolbar (one tab stop, arrows between buttons) for the dock, "
            "Tooltip and Menu for the dock's level menu, Toggle for the map button: all in effect/ui/kit, which kb already depends on, so the dock is "
            "kit behaviour with Pleat styles. Rejected: its Tailwind styling layer and token names (ring-ring, bg-popover clash with kb's), its uniform "
            "150 ms tween (FFF's tiered springs fit a canvas better), its Slider for zoom (a level menu plus keys is faster and needs no fine drag). "
            "It has no canvas, map or kbd-hint components.</li>"
            "<li><b>Fluid Functionalism</b> (Micka Touillaud, MIT; fff.timhanlon.com is Tim Hanlon's Effect UI port). Taken: springs, not tweens, "
            "for anything that enters or travels, so an interrupted glide turns from where it is (the camera is one spring you can grab); "
            "three tiers by size, and a named fourth for the one big mover (its own rule for “a large canvas re-layout”); exits as tweens one tier quicker "
            "(tooltips leave in 120 ms, arrive in 90 ms); move only transform and opacity; reduced motion means fewer and gentler, keeping fades "
            "and colour, dropping travel; the icon swap and press feedback (a tint, no scale) on dock buttons. "
            "Rejected: its bounce (0.12 on slow surfaces: a bouncing camera makes the world wobble), fluid hover's gliding highlight on the canvas "
            "(pieces are spatial, not a list; a highlight sliding between them would read as motion of the content), the Inter optical-size weight shift "
            "(kb is IBM Plex), and its 80/160/240 ms values (kb's 90/170/210 are within a hair: kept).</li></ul></details>"
            '<details><summary>Regions and their limits</summary><ul class="rv-notes">'
            "<li>Canvas pane: 1058 × 826 at 1440 × 900 beside the outline; fit shows the example inquiry (2000 × 930) at 51%.</li>"
            "<li>Zoom 10–300% (1A, 1B); levels at 40% and 85% (3A), 60% (3C). Text on screen never below 12 px at a level that shows it.</li>"
            "<li>Dock 32 px buttons (40 on the phone); map 216 px wide (132 on the phone); trail at most 300 px per step.</li>"
            "<li>The view follows a new piece only after 10 s without input from you (4A).</li></ul></details>"
            '<details><summary>For engineering</summary><ul class="rv-notes">'
            "<li>Wheel: listen with passive: false and preventDefault inside the canvas. Chromium and Firefox send a trackpad pinch as a wheel event "
            "with ctrlKey set; Safari sends gesturestart/gesturechange: handle both. Normalise deltaMode lines to px (× 16).</li>"
            "<li>Zoom at a point keeps that world point under the pointer: new centre = point − (point − centre) × old ÷ new scale.</li>"
            "<li>Touch: pointer events with capture, two pointers pinch about their midpoint; touch-action: none on the canvas only.</li>"
            "<li>Camera state: centre and scale in the model (as today); the glide is one critically damped spring per axis on centre and log scale, "
            "ω = 4.74 ÷ 0.32 s, interrupted by any input. Far trips aim first at a view framing both ends.</li>"
            "<li>Levels: a data attribute on the canvas from the scale, and --inv = 1 ÷ scale for text that keeps its screen size. "
            "The tutor's piece needs a title and a one-line gist (3A, 3C): a model change.</li>"
            "<li>Map: an SVG in world coordinates (viewBox = world), rectangles from the layout; the view frame and dim path redrawn per camera change.</li>"
            "<li>Accessibility: the canvas is a focusable region with aria-roledescription canvas and aria-keyshortcuts; pieces are focusable "
            "groups in reading order and focusing one brings it into view; zoom changes and arrivals go to a polite live region; the dock is a kit Toolbar.</li>"
            "<li>The climb that produced this round: design/kb-learn-canvas/climb.md (rubric, scores per round, what changed).</li></ul></details>"
            "</section>")

nav = ('<nav class="rv-nav"><a href="#decide">Decide</a><a href="#compare">Compare</a><a href="#Now">Now</a>'
       '<a href="#1A" class="rec">1A Canvas rules</a><a href="#1B">1B Map rules</a><a href="#1C">1C Zoom stops</a>'
       '<a href="#2A" class="rec">2A Map and trail</a><a href="#2B">2B Map on the move</a><a href="#2C">2C Signposts</a>'
       '<a href="#3A" class="rec">3A Three levels</a><a href="#3B">3B Readable labels</a><a href="#3C">3C Cards at a distance</a>'
       '<a href="#4A" class="rec">4A Follow gently</a><a href="#4B">4B View stays put</a><a href="#4C">4C Always follow</a>'
       '<a href="#5A">5A Paper only</a><a href="#5B" class="rec">5B A hue per branch</a><a href="#5C">5C Hue marks only</a>'
       '<a href="#appendix">Appendix</a></nav>')

world_tpl = f'<template id="cvx-world">{world_html()}</template>'
CANVAS_JS = (pathlib.Path(__file__).parent / "canvas.js").read_text()
body_html = (f'<body>\n<header class="rv-top"><div class="rv-wrap"><div class="rv-title"><h1>kb learning: the canvas</h1>'
             f'<span>Round 3 · decided 2026-12-09 (1A 2A 3A 4A 5B) · design system: design/_kit/kb.css</span></div>{nav}</div></header>\n'
             f'<main class="rv-wrap">{decide}{compare}{"".join(views)}{appendix}</main>\n{script}\n'
             f"<script>\n{CANVAS_JS}</script>\n</body>\n</html>\n")

out = root / "design/kb-learn-canvas/kb-learn-canvas.html"
out.write_text(head.replace("</head>", world_tpl + "\n</head>") + body_html)
print(f"wrote {out} ({out.stat().st_size // 1024} KB)")
