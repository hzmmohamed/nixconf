#!/usr/bin/env python3
"""Build design/kb-learn/kb-learn.html: kb learning round 2, the inquiry canvas (mockups, no app code).

Usage: python3 design/kb-learn/build.py <repo root> <ui-mockups template.html>
Then: python3 <ui-mockups>/check.py design/kb-learn/kb-learn.html design/_kit/kb.css
      python3 <ui-mockups>/thumbs.py design/kb-learn/kb-learn.html 520, then each PNG to a 400 px WebP
      (design/kb-learn/thumbs/); card.html embeds them as data URIs.

Frames are built from design/_kit/kb.css (generated kb tokens, first-draft components, and the
learn section added this round). Content is the owner's own example (FHE for ML); public works only.
Each decision is drawn on the recommended answers to the other four.
"""
import json
import math
import pathlib
import re
import sys

root = pathlib.Path(sys.argv[1])
tpl = pathlib.Path(sys.argv[2]).read_text()
kit = (root / "design/_kit/kb.css").read_text()

# The kit's colour tokens are the generated ones, value for value.
_tok = json.loads((root / "design/tokens/kb/tokens.json").read_text())
_kebab = lambda k: re.sub(r"([A-Z])", lambda m: "-" + m.group(1).lower(), k)
_want = {_kebab(k): (v, _tok["dark"][k]) for k, v in _tok["light"].items()}
_want |= {f"data-{n}": pair for n, pair in enumerate(zip(_tok["data"]["light"], _tok["data"]["dark"]), 1)}
_have = {m[0]: (m[1], m[2]) for m in re.findall(r"--([\w-]+): light-dark\((#\w+), (#\w+)\);", kit)}
_bad = [k for k, v in _want.items() if _have.get(k) != v]
if _bad:
    sys.exit(f"design/_kit/kb.css differs from design/tokens/kb/tokens.json: {_bad}")

head, rest = tpl.split("<body>", 1)
head = head.replace("FEATURE — design review, round 1", "kb learning — the inquiry canvas, round 1")
head = re.sub(r"(/\* kit:start[\s\S]*?\*/)[\s\S]*?(/\* kit:end \*/)", lambda m: m.group(1) + "\n" + kit + "\n" + m.group(2), head)
head = head.replace("/* review:end */", (
    '.rv-frame[data-w="390"] { max-width: 390px; flex: 0 1 390px; }\n'
    ".rv-row { display: flex; gap: 16px; flex-wrap: wrap; align-items: flex-start; }\n"
    ".rv-row > .rv-frame { flex: 1 1 520px; }\n"
    ".rv-cap { font-size: 13px; color: var(--rv-dim); margin: 8px 2px 0; max-width: 75ch; }\n"
    ".rv-view { scroll-margin-top: 200px; }\n"
    "/* review:end */"))
script = re.search(r"<script>[\s\S]*</script>", rest).group(0)


# ---------- html helpers (as design/kb-web/build.py) ----------
def el(tag, cls=None, *kids, **at):
    a = (f' class="{cls}"' if cls else "") + "".join(f' {k.rstrip("_").replace("_", "-")}="{v}"' for k, v in at.items())
    return f"<{tag}{a}>{''.join(kids)}</{tag}>"


def div(cls=None, *kids, **at):
    return el("div", cls, *kids, **at)


def span(cls=None, *kids, **at):
    return el("span", cls, *kids, **at)


def p(cls=None, *kids, **at):
    return el("p", cls, *kids, **at)


def i(name, cls=""):
    return f'<span class="i i-{name}{" " + cls if cls else ""}"></span>'


def btn(label, cls=""):
    return span(f"btn {cls}".strip(), label)


GROW = span("grow")


def frame(inner, w=1440, h=900, key=False, crop=None, cls=""):
    inner = re.sub(r"</div>\s*(?=</div>)", "</div><!---->", inner)
    at = f' data-w="{w}" data-h="{h}"' + (" data-key" if key else "") + (f' data-crop="{crop}"' if crop else "")
    return f'<div class="rv-frame"{at}><div class="app{" " + cls if cls else ""}">{inner}</div></div>'


def phone(inner, key=False, crop=None):
    sysbar = div("sys-bar", span(None, "18:52"), span(None, "5G · 64%"))
    return frame(div("scr", sysbar + inner) + div("sys-pill"), 390, 844, key, crop, "ph")


# ---------- content: the owner's FHE inquiry ----------
TOP = "How do encrypted models run?"
Q_RELU = "Why can't ReLU run under FHE?"
Q_LAT = "What is a lattice?"
Q_BOOT = "How does bootstrapping work?"
Q_SKEW = "Why does a skewed basis make it hard?"
S1, S2 = "Mon 7", "Today"


def arrow_defs(uid):
    return (f'<defs><marker id="mh{uid}" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7" markerHeight="7" orient="auto-start-reverse">'
            f'<path class="sv-head" d="M0 0L10 5L0 10z"/></marker>'
            f'<marker id="mf{uid}" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="7" markerHeight="7" orient="auto-start-reverse">'
            f'<path class="sv-head fg" d="M0 0L10 5L0 10z"/></marker></defs>')


_uid = [0]


def uid():
    _uid[0] += 1
    return _uid[0]


def svg_flow(w=396, h=176):
    """Diagram (level 2): you encrypt, the server computes on ciphertext, you decrypt."""
    u = uid()
    t = lambda x, y, s, c="sv-t", a="middle": f'<text class="{c}" x="{x}" y="{y}" text-anchor="{a}">{s}</text>'
    return (f'<svg width="{w}" height="{h}" viewBox="0 0 396 176">{arrow_defs(u)}'
            '<rect class="sv-box" x="2" y="58" width="88" height="60" rx="6"/>'
            '<rect class="sv-box hi" x="144" y="40" width="112" height="96" rx="6"/>'
            '<rect class="sv-box" x="310" y="58" width="84" height="60" rx="6"/>'
            + t(46, 84, "You") + t(46, 102, "encrypt x", "sv-m")
            + t(200, 70, "Server") + t(200, 90, "runs the model", "sv-m") + t(200, 106, "on Enc(x)", "sv-m")
            + t(352, 84, "You") + t(352, 102, "decrypt y", "sv-m")
            + f'<line class="sv-ln" x1="90" y1="88" x2="142" y2="88" marker-end="url(#mh{u})"/>'
            + f'<line class="sv-ln" x1="256" y1="88" x2="308" y2="88" marker-end="url(#mh{u})"/>'
            + t(116, 78, "Enc(x)", "sv-f") + t(282, 78, "Enc(y)", "sv-f")
            + '<rect class="sv-grp" x="1" y="140" width="394" height="0.5"/>'
            + t(46, 162, "holds the key", "sv-m") + t(200, 162, "never sees x or y", "sv-m") + t(352, 162, "holds the key", "sv-m")
            + "</svg>")


def poly(x):
    return 0.117 * x * x + 0.5 * x + 0.375


def svg_relu(w=414, h=200, ann=True):
    """Annotated figure (level 2): ReLU against its polynomial stand-in."""
    X = lambda x: 34 + (x + 6) / 12 * 370
    Y = lambda y: 176 - (y + 1) / 8 * 166
    relu = f"M{X(-6):.1f} {Y(0):.1f} L{X(0):.1f} {Y(0):.1f} L{X(6):.1f} {Y(6):.1f}"
    pts = [(x / 10, poly(x / 10)) for x in range(-60, 61) if poly(x / 10) <= 7]
    pl = "M" + " L".join(f"{X(a):.1f} {Y(b):.1f}" for a, b in pts)
    t = lambda x, y, s, c="sv-m", a="start": f'<text class="{c}" x="{x:.0f}" y="{y:.0f}" text-anchor="{a}">{s}</text>'
    out = (f'<svg width="{w}" height="{h}" viewBox="0 0 414 200">'
           f'<rect class="sv-band" x="{X(-4):.1f}" y="8" width="{X(4) - X(-4):.1f}" height="170"/>'
           f'<line class="sv-ax" x1="34" y1="{Y(0):.1f}" x2="406" y2="{Y(0):.1f}"/>'
           f'<line class="sv-ax" x1="{X(0):.1f}" y1="8" x2="{X(0):.1f}" y2="178"/>'
           f'<path class="sv-c1" d="{relu}"/><path class="sv-c2" d="{pl}"/>'
           + t(X(-6), 194, "−6") + t(X(0), 194, "0", a="middle") + t(X(6), 194, "6", a="end")
           + f'<text class="sv-t" style="fill:var(--data-1)" x="{X(6):.0f}" y="{Y(6) + 22:.0f}" text-anchor="end">ReLU</text>'
           + f'<text class="sv-t" style="fill:var(--data-7)" x="{X(5.1) - 8:.0f}" y="{Y(7) + 10:.0f}" text-anchor="end">polynomial</text>')
    if ann:
        out += (t(X(0), 22, "inputs kept in −4 … 4", a="middle")
                + f'<line class="sv-ln thin" x1="{X(-6):.1f}" y1="{Y(1.59) - 4:.1f}" x2="{X(-4.9):.1f}" y2="{Y(3.1):.1f}"/>'
                + t(X(-4.8), Y(3.2) - 2, "off by 1.6 at −6"))
    return out + "</svg>"


def svg_lattice(w=414, h=256, partial=False):
    """Diagram (level 2): a lattice, a good and a skewed basis, a noisy point."""
    u = uid()
    ox, oy = 110, 170
    b1, b2 = (58, -10), (20, -52)
    dots = []
    for a in range(-3, 6):
        for b in range(-2, 4):
            x, y = ox + a * b1[0] + b * b2[0], oy + a * b1[1] + b * b2[1]
            if 10 < x < 404 and 12 < y < 222:
                dots.append((x, y))
    g = "".join(f'<circle class="sv-dot{" dim" if partial and (x > 260) else ""}" cx="{x}" cy="{y}" r="3"/>' for x, y in dots)
    tx, ty = ox + b1[0] * 2 + b2[0] + 9, oy + b1[1] * 2 + b2[1] - 13
    near = (ox + b1[0] * 2 + b2[0], oy + b1[1] * 2 + b2[1])
    t = lambda x, y, s, c="sv-m", a="start": f'<text class="{c}" x="{x}" y="{y}" text-anchor="{a}">{s}</text>'
    out = f'<svg width="{w}" height="{h}" viewBox="0 0 414 256">{arrow_defs(u)}{g}'
    out += (f'<line class="sv-ln fg" x1="{ox}" y1="{oy}" x2="{ox + b1[0]}" y2="{oy + b1[1]}" marker-end="url(#mf{u})"/>'
            f'<line class="sv-ln fg" x1="{ox}" y1="{oy}" x2="{ox + b2[0]}" y2="{oy + b2[1]}" marker-end="url(#mf{u})"/>'
            + t(ox + 30, oy + 14, "b₁", "sv-f") + t(ox + 4, oy - 30, "b₂", "sv-f", "end"))
    if not partial:
        sk = (b1[0] * 3 + b2[0] * 2, b1[1] * 3 + b2[1] * 2)
        out += (f'<line class="sv-ln warn" x1="{ox}" y1="{oy}" x2="{ox + sk[0]}" y2="{oy + sk[1]}"/>'
                + t(ox + sk[0] - 8, oy + sk[1] - 6, "skewed basis, same points", a="end")
                + f'<circle class="sv-ring" cx="{tx}" cy="{ty}" r="5"/>'
                + f'<line class="sv-ln thin" x1="{tx}" y1="{ty}" x2="{near[0]}" y2="{near[1]}" stroke-dasharray="2 2"/>'
                + t(tx + 10, ty + 16, "noisy point = the ciphertext")
                + t(12, 248, "Decrypting = finding the nearest point. Short basis: round. Skewed: lost."))
    return out + "</svg>"


def kidea():
    return (div("kidea", "Adding or multiplying ciphertexts adds or multiplies what is inside. "
                "Anything built only from + and × can run without decrypting.")
            + div("row", span("fx", "Enc(a) + Enc(b) = Enc(a + b)")) + div("row", span("fx", "Enc(a) × Enc(b) = Enc(a × b)")))


def timeline():
    item = lambda y, s, now=False: div("now" if now else None, el("b", None, y), span(None, s))
    return div("tl", item("2009", "Gentry: the first FHE scheme"), item("2016", "TFHE: fast bootstrapping"),
               item("2017", "CKKS: approximate numbers, fits ML"), item("2026", "Bell-0 release", True))


def comparison():
    c = lambda cls, s: span(cls, s)
    return div("cmp", c("h", ""), c("h", "ReLU"), c("h", "Polynomial"),
               c("k", "Formula"), c("mono", "max(0, x)"), c("mono", "0.117x² + 0.5x + 0.375"),
               c("k", "Only + and ×"), c(None, "No: compares x with 0"), c(None, "Yes"),
               c("k", "Under FHE"), c(None, "Cannot be computed"), c(None, "Two multiplies"),
               c("k", "Accuracy"), c(None, "Exact"), c(None, "Close on −4 … 4 only"))


def meter(pct, hot=False):
    return div("meter", f'<b{" class=\"hot\"" if hot else ""} style="width:{pct}%"></b>')


def sequence(cur=4):
    steps = [("Encrypt", "Fresh ciphertext, a little noise.", 12, False),
             ("Multiply", "Noise grows with each multiply.", 40, False),
             ("Multiply again", "Near the limit: one more and it no longer decrypts.", 86, True),
             ("Bootstrap", "Run the decryption on the ciphertext, with the key itself encrypted.", 86, True),
             ("Fresh again", "Same value, small noise. Multiply on.", 14, False)]
    out = ""
    for n, (t, s, m, hot) in enumerate(steps, 1):
        out += div("step cur" if n == cur else "step", span("n", f"{n} · noise"), span("t", t), span("muted", s), meter(m, hot))
    return div("seq", out)


# ---------- the canvas: regions and pieces, in world coordinates ----------
REGIONS = {  # id: (title, x, y, w, h, meta)
    "relu": (Q_RELU, 488, 78, 470, 538, "part of · 2 pieces"),
    "lat": (Q_LAT, 990, 78, 470, 538, "part of · 1 piece"),
    "skew": (Q_SKEW, 1006, 444, 438, 156, "asked today"),
    "boot": (Q_BOOT, 488, 656, 972, 222, "follows from ReLU · 1 piece"),
}
PIECES = [  # id, kind, region, session, x, y, w, h
    ("idea", "Key idea", "top", 1, 32, 84, 420, 166),
    ("flow", "Diagram", "top", 1, 32, 270, 420, 222),
    ("time", "Timeline", "top", 1, 32, 512, 420, 132),
    ("cmp", "Comparison", "relu", 1, 504, 128, 438, 206),
    ("fig", "Figure", "relu", 1, 504, 350, 438, 250),
    ("lat", "Diagram", "lat", 2, 1006, 128, 438, 300),
    ("seq", "Sequence", "boot", 2, 504, 706, 940, 156),
]


def body(pid, partial=False):
    return {"idea": kidea, "flow": svg_flow, "time": timeline, "cmp": comparison, "fig": svg_relu,
            "lat": lambda: svg_lattice(partial=partial), "seq": sequence}[pid]()


def stag(s, mode):
    """The piece's lineage: which session made it."""
    if mode == "dates":
        return span("stag", (span("dot") if s == 2 else "") + ("Session 2 · today" if s == 2 else "Session 1 · Mon 7 Dec"))
    return span("stag now" if s == 2 and mode != "plain" else "stag", S2 if s == 2 else S1)


def piece(pid, kind, s, x, y, w, h, state="", mode="lens", partial=False, extra=""):
    cls = f"pc {state}".strip()
    hd = div("pc-h", span(None, kind), GROW, extra, stag(s, mode))
    return div(cls, hd + body(pid, partial), style=f"left:{x}px;top:{y}px;width:{w}px;min-height:{h}px")


def region(rid, style="areas"):
    t, x, y, w, h, m = REGIONS[rid]
    open_ = rid == "skew"
    hd = div("rg-h", i("q"), span(None, t), span("m", m))
    inner = ""
    if open_:
        inner = p("lbl", "No pieces yet. The tutor places them here when it explains this.",
                  style="position:absolute;left:14px;top:48px;right:14px")
    return div("rg open" if open_ else "rg", hd + inner, style=f"left:{x}px;top:{y}px;width:{w}px;height:{h}px")


def links_svg():
    u = uid()
    return (f'<svg style="position:absolute;left:0;top:0" width="1490" height="980">{arrow_defs(u)}'
            f'<line class="ln" x1="723" y1="616" x2="723" y2="652" marker-end="url(#mh{u})"/>'
            '<text class="lnt" x="732" y="640">follows from</text>'
            '<line class="ln rel" x1="1225" y1="616" x2="1225" y2="656"/>'
            '<text class="lnt" x="1234" y="640">related</text></svg>')


def world(states=None, mode="lens", partial_lat=False, title=True, extra=None):
    """The whole inquiry: states maps piece id -> extra class (old, new, ghost, arriving, sel)."""
    states = states or {}
    extra = extra or {}
    out = links_svg() + "".join(region(r) for r in ("relu", "lat", "skew", "boot"))
    if title:
        out += div(None, div("h1", TOP), p("meta muted", "Asked after the Bell-0 release · 4 sub-questions · 2 sessions"),
                   style="position:absolute;left:32px;top:16px;width:440px")
    for pid, kind, _, s, x, y, w, h in PIECES:
        out += piece(pid, kind, s, x, y, w, h, states.get(pid, ""), mode, partial=(pid == "lat" and partial_lat), extra=extra.get(pid, ""))
    return out


LENS_STATES = {"idea": "old", "flow": "old", "time": "old", "cmp": "old", "fig": "old", "lat": "new", "seq": "new"}


def canvas(inner, scale, tx=0, ty=0, cls="", h=None, overlay=""):
    st = f"transform:translate({tx}px,{ty}px) scale({scale})"
    return div(f"cv {cls}".strip(), div("world", inner, style=st + ";width:1490px;height:980px") + overlay,
               style=("flex:1" if h is None else f"height:{h}px"))


# ---------- shell pieces ----------
def irail(on="q"):
    items = [("tray", "Tray"), ("all", "Everything"), ("q", "Learn"), ("proj", "Projects")]
    return div("irail", div("brand", el("i", None)), *[div("nav on" if g == on else "nav", i(g)) for g, _ in items])


def lens_bar(active=2, replay=False):
    chip = lambda s, n, on: span("chip on" if on else "chip", ("Session 2 · today" if s == 2 else "Session 1 · Mon 7 Dec") + span("n", f"{n} pieces"))
    return (span("sec", "Sessions") + chip(1, 5, active == 1) + chip(2, 2, active == 2)
            + span("btn sm", i("hist", "sm") + ("Replaying 3 of 5" if replay else "Replay")))


def zoom(pct):
    return span("seg", span(None, "−"), span(None, f"{pct}%"), span(None, "+")) + btn("Fit", "sm quiet")


def canvas_page(world_html, scale, tx, ty, bar_left, pct, cls="", overlay=""):
    return div("page", div("bar", bar_left, GROW, zoom(pct), style="min-height:48px;border-bottom:1px solid var(--hairline-soft)")
               + canvas(world_html, scale, tx, ty, cls, overlay=overlay), style="margin:12px")


def lrow(glyph, t, s="", m="", cls="", indent=0):
    kids = [i(glyph), span("t clip", t, dir="auto"), span("m", m)] + ([span("s", s)] if s else [])
    at = {"style": f"padding-inline-start:{8 + indent * 18}px"} if indent else {}
    return div(f"lrow {cls}".strip(), *kids, **at)


def outline(sel="top"):
    """5A: the inquiry's lists beside the canvas: the question tree, then next, plan, resources, understandings."""
    q = [lrow("q", TOP, "", "2 sessions", "sel" if sel == "top" else ""),
         lrow("q", Q_RELU, "part of", "2", indent=1),
         lrow("q", Q_BOOT, "follows from ReLU", "1", indent=2),
         lrow("q", Q_LAT, "part of · related to bootstrapping", "1", indent=1),
         lrow("q", Q_SKEW, "part of · asked today", "0", indent=2)]
    nxt = [lrow("paper", "A Decade of Lattice Cryptography", "Peikert, 2016 · sections 1–2", "read"),
           lrow("watch", "TFHE deep dive, part 1", "Zama · bootstrapping, drawn", "watch")]
    plan = [div("lrow", span("cb"), span("t", "Recall Monday's core aloud"), span("m", "Fri")),
            div("lrow", span("cb"), span("t", "Session: why a skewed basis is hard"), span("m", "next"))]
    und = [lrow("quote", "Adding or multiplying ciphertexts adds or multiplies…", "2 solid · 2 fuzzy · 1 corrected", "Mon")]
    body_ = (div("lsec", "Questions") + "".join(q) + div("lsec", "Next") + "".join(nxt) + div("lsec", "Plan") + "".join(plan)
             + div("lsec", "Resources", span("grow"), span(None, "2"), i("chev", "sm")) + div("lsec", "Understandings") + "".join(und))
    return div("list", div("bar", span("h2 grow clip", "Learn"), btn(i("plus", "sm") + "Question", "sm")) + div("lrows", body_)
               + div("bar", btn("Start a session", "primary grow"), style="border-top:1px solid var(--hairline-soft)"))


def inquiry_screen(world_html=None, scale=0.7, tx=8, ty=8, bar=None, cls="", overlay="", left=None, cols="56px 300px minmax(0,1fr)"):
    w = world_html if world_html is not None else world(LENS_STATES)
    bl = bar if bar is not None else lens_bar()
    return div("desk", irail(), left if left is not None else outline(),
               canvas_page(w, scale, tx, ty, bl, round(scale * 100), cls, overlay), style=f"grid-template-columns:{cols}")


# ---------- Now: slice 1 as built ----------
def now_session():
    boxes = [("Plaintext x", 40, 60), ("Encrypt", 260, 60), ("Ciphertext", 480, 60), ("Compute ?", 260, 210)]
    u = uid()
    svg = f'<svg width="760" height="380" viewBox="0 0 760 380">{arrow_defs(u)}'
    for t, x, y in boxes:
        svg += f'<rect class="sv-box" x="{x}" y="{y}" width="150" height="70" rx="4"/><text class="sv-t" x="{x + 75}" y="{y + 40}" text-anchor="middle">{t}</text>'
    svg += (f'<line class="sv-ln" x1="190" y1="95" x2="258" y2="95" marker-end="url(#mh{u})"/>'
            f'<line class="sv-ln" x1="410" y1="95" x2="478" y2="95" marker-end="url(#mh{u})"/>'
            f'<line class="sv-ln" x1="555" y1="130" x2="412" y2="230" marker-end="url(#mh{u})"/>'
            '<rect class="sv-grp" x="240" y="196" width="190" height="98" rx="8"/><text class="sv-m" x="248" y="190">Server</text></svg>')
    board = div(None, div("st-h", "Encryption pipeline", style="padding-top:0"), svg,
                div("row", btn("Back", "sm"), span("meta muted", "Step 2 of 4"), btn("Next", "sm")),
                style="padding:16px;border-inline-end:1px solid var(--hairline-soft);display:flex;flex-direction:column;gap:8px")
    turns = [("You", "Can a model learn to work on encrypted data?"),
             ("Tutor", "Not quite: the model doesn't learn encryption. Some operations give the same result on ciphertext as on plaintext. Let me draw the pipeline."),
             ("You", "So what happens to ReLU?"), ("Tutor", "…")]
    talk = div("page-body", p("med", TOP), *[div("turn", div("who", w), div("tx", t)) for w, t in turns],
               p("note", "Proposed for later: What is a lattice?"))
    foot = div("page-foot", div("field area grow", "Message to the tutor", style="min-height:64px"), btn("Send", "primary"))
    split = div(None, board, div("col", talk, foot, style="min-height:0"),
                style="flex:1;min-height:0;display:grid;grid-template-columns:minmax(0,3fr) minmax(320px,2fr)")
    page = div("page", split, div("page-foot", GROW, btn("End session")))
    rail = div("rail", div("brand", el("i", None), "kb"), div("nav", i("tray"), "Tray"), div("nav", i("all"), "Everything"),
               div("nav on", i("q"), "Learn"), div("nav", i("proj"), "Projects"))
    return div("desk two", rail, page)


# ---------- 3: the session screen ----------
STREAM = ("Picture a grid of points, slanted: every point is a whole-number mix of two arrows, b₁ and b₂. "
          + span("pref live", i("spark", "sm") + "Diagram · " + Q_LAT + span("muted", " · placing")) + " "
          "Now take a point near the grid but not on it: that is your ciphertext, with a little noise. "
          "Decrypting means finding the grid point it came from. With short arrows you just round. With long, skewed ones"
          + span("caret"))


def chat_column(stream=True, end=False):
    if end:
        return understanding_editor()
    turns = [div("turn", div("who", "You"), div("tx", "Bootstrapping makes sense now. But where do lattices come in? I can't picture “lattice-based”.")),
             div("turn", div("who", "Tutor"), div("tx", "The noise you just watched grow is the whole trick: a ciphertext is a point slightly off a lattice. "
                                                       + span("pref", i("spark", "sm") + "Sequence · bootstrapping") + " shows the noise; the lattice is where it lives.")),
             div("turn", div("who", "You"), div("tx", "Can you draw what “hard” means there?")),
             div("turn", div("who", "Tutor " + span("muted", "· writing")), div("tx", STREAM))]
    foot = div("page-foot", div("field grow", "Ask, or say what you think…"), btn(i("x", "sm") + "Stop") if stream else btn("Send", "primary"))
    return div("col", div("page-body", *turns, style="padding:8px 24px"), foot,
               style="min-height:0;border-inline-start:1px solid var(--hairline)")


def understanding_editor():
    tx = (span("mk solid", "Adding or multiplying ciphertexts adds or multiplies what is inside, so a model made only of + and × runs on data the server never sees.")
          + " " + span("mk solid", "ReLU compares, so it is swapped for a polynomial that is close where the inputs stay.")
          + " " + span("was", "The model learns to work encrypted.") + " " + span("mk fixed", "The model is not retrained; only its operations are limited.")
          + " " + span("mk fuzzy", "Each multiply adds noise; bootstrapping cleans it by running decryption under encryption.")
          + " " + span("mk fuzzy", "A lattice ciphertext is a point near the grid; a skewed basis hides the nearest point, but why?"))
    marks = div("row", span("mkey", el("i", None) + "Solid"), span("mkey", el("i", "fuzzy") + "Fuzzy"), span("mkey", el("i", "fixed") + "Corrected"))
    return div("col", div("page-body",
                          div("st-h", "Your understanding · session 2", style="padding-top:0"),
                          p("muted", "In your own words. Mark what is solid, fuzzy, or corrected.", style="margin-bottom:12px"),
                          div("field area focus", div(None, tx + span("caret")), style="min-height:300px;color:var(--fg)"),
                          div(None, marks, style="margin-top:10px"),
                          div("row", span("cb"), span(None, "The tutor may read this next session")), style="padding:16px 24px;display:flex;flex-direction:column;gap:10px"),
               div("page-foot", span("meta muted grow", "Added today: 2 pieces, 1 sub-question"), btn("Back to the talk", "quiet"), btn("Save understanding", "primary")),
               style="min-height:0;border-inline-start:1px solid var(--hairline)")


def session_bar(right=""):
    return div("bar", i("back"), div("col grow", span("med clip", TOP), span("meta muted", "Session 2 · today 18:28 · 24 min")),
               right or (btn(i("q", "sm") + "Outline", "quiet") + btn("End session")),
               style="border-bottom:1px solid var(--hairline-soft)")


SESSION_STATES = {"idea": "old", "flow": "old", "time": "old", "cmp": "old", "fig": "old", "seq": "new", "lat": "arriving"}


def session_world(end=False):
    st = dict(SESSION_STATES)
    if end:
        st["lat"] = "new"
    return world(st, partial_lat=not end, title=False, extra={} if end else {"lat": span("muted", "drawing…")})


def screen_3a(end=False):
    cv = canvas(session_world(end), 0.86, -420, -40 if not end else -40)
    bar = session_bar(btn(i("q", "sm") + "Outline", "quiet") + span("meta muted", "Ended 18:52")) if end else session_bar()
    page = div("page", bar, div(None, div("col", cv, style="min-width:0;min-height:0"), chat_column(not end, end),
                                          style="flex:1;min-height:0;display:grid;grid-template-columns:minmax(0,1fr) 460px"))
    return div("desk two", irail(), page, style="grid-template-columns:56px minmax(0,1fr)")


def screen_3b():
    cv = canvas(session_world(), 0.86, -260, -40)
    dock = div(None, div("row", span("sec grow", "Talk · 4 turns"), btn(i("up", "sm") + "Expand", "sm quiet")),
               div("turn", div("who", "You"), div("tx", "Can you draw what “hard” means there?")),
               div("turn", div("who", "Tutor " + span("muted", "· writing")), div("tx clamp2", STREAM)),
               div("row", div("field grow", "Ask, or say what you think…"), btn(i("x", "sm") + "Stop")),
               style="flex:none;height:300px;padding:12px 24px;border-top:1px solid var(--hairline);display:flex;flex-direction:column;gap:6px;background:var(--surface-container-low)")
    page = div("page", session_bar(), div("col", cv, style="flex:1;min-height:0"), dock)
    return div("desk two", irail(), page, style="grid-template-columns:56px minmax(0,1fr)")


def screen_3c():
    st = dict(SESSION_STATES)
    note = div("pc arriving", div("pc-h", span(None, "Tutor · writing"), GROW, span("stag now", S2)),
               div("tx", STREAM.replace("pref live", "pref"), style="font-size:14px;line-height:21px"),
               style="left:1006px;top:444px;width:438px;min-height:156px;z-index:2")
    w = world(st, partial_lat=True, title=False, extra={"lat": span("muted", "drawing…")}) + note
    composer = div("row", div("field grow", "Ask, or say what you think…"), btn(i("hist", "sm") + "Transcript"), btn(i("x", "sm") + "Stop"),
                   style="position:absolute;left:50%;bottom:20px;width:640px;margin-left:-320px;padding:8px;background:var(--surface-container-low);border:1px solid var(--hairline-strong);border-radius:var(--radius-panel)")
    cv = canvas(w, 0.86, -260, -40, overlay=composer)
    page = div("page", session_bar(), div("col", cv, style="flex:1;min-height:0"))
    return div("desk two", irail(), page, style="grid-template-columns:56px minmax(0,1fr)")


def phone_3a():
    top = div("p-top", i("back"), div("col grow", span("med clip", TOP), span("meta muted", "Session 2 · 24 min")), btn("End", "sm"))
    cv = canvas(session_world(), 0.62, -600, -50, h=300)
    sheet = div("sheet", div("grab"),
                div(None, div("turn", div("who", "You"), div("tx", "Can you draw what “hard” means there?")),
                    div("turn", div("who", "Tutor " + span("muted", "· writing")), div("tx", STREAM)),
                    style="padding:0 16px;flex:1;min-height:0;overflow:hidden"),
                div("row", div("field grow", "Ask…"), btn(i("x", "sm") + "Stop"), style="padding:8px 16px 28px"),
                style="flex:1;min-height:0;display:flex;flex-direction:column")
    return top + cv + sheet


# ---------- 5: where the lists live ----------
def screen_5b():
    tabs = div("row", *[span("chip on" if t == "Questions" else "chip", t) for t in ("Questions", "Next", "Plan", "Resources", "Understandings")],
               style="flex-wrap:wrap;gap:6px;padding:0 16px 8px")
    q = div("lrows", lrow("q", TOP, "", "2 sessions", "sel"), lrow("q", Q_RELU, "part of", "2", indent=1), lrow("q", Q_BOOT, "follows from ReLU", "1", indent=2),
            lrow("q", Q_LAT, "part of", "1", indent=1), lrow("q", Q_SKEW, "part of · asked today", "0", indent=2))
    drawer = div("list", div("bar", span("h2 grow", "Inquiry"), btn(i("x", "sm"), "sm quiet icon")), tabs, q,
                 style="border-inline-end:0;border-inline-start:1px solid var(--hairline)")
    return div("desk", irail(), canvas_page(world(LENS_STATES), 0.66, 8, 8, lens_bar() + GROW + btn("Lists", "sm"), 66), drawer,
               style="grid-template-columns:56px minmax(0,1fr) 340px")


def screen_5c():
    cvp = div("page", div("bar", span("h2", TOP), GROW, lens_bar(), zoom(56), style="min-height:48px;border-bottom:1px solid var(--hairline-soft)")
              + canvas(world(LENS_STATES, title=False), 0.56, 120, 8, h=556), style="margin:12px 12px 0")
    col = lambda t, rows: div("col", div("lsec", t), *rows, style="min-width:0")
    lists = div(None, col("Questions", [lrow("q", Q_RELU, "part of", "2"), lrow("q", Q_LAT, "part of", "1")]),
                col("Next", [lrow("paper", "A Decade of Lattice Cryptography", "Peikert, 2016", ""), lrow("watch", "TFHE deep dive, part 1", "Zama", "")]),
                col("Plan", [div("lrow", span("cb"), span("t", "Recall Monday's core aloud"), span("m", "Fri"))]),
                col("Understandings", [lrow("quote", "Adding or multiplying ciphertexts…", "2 solid · 2 fuzzy · 1 corrected", "")]),
                style="display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:16px;padding:8px 20px")
    main = div("col", cvp, p("meta muted", "Scroll for the lists", style="padding:8px 24px 0"), lists, style="min-height:0;overflow:hidden")
    return div("desk two", irail(), main, style="grid-template-columns:56px minmax(0,1fr)")


def phone_5a():
    top = div("p-top", span("h", "Learn"), btn(i("plus", "sm") + "Question", "sm"))
    rows = div("lrows", div("lsec", "Questions"), lrow("q", TOP, "4 sub-questions · 2 sessions", "", "sel"),
               lrow("q", Q_RELU, "part of", "2"), lrow("q", Q_LAT, "part of · fuzzy", "1"), lrow("q", Q_BOOT, "follows from ReLU", "1"),
               div("lsec", "Next"), lrow("paper", "A Decade of Lattice Cryptography", "Peikert, 2016", ""),
               div("lsec", "Plan"), div("lrow", span("cb"), span("t", "Recall Monday's core aloud"), span("m", "Fri")))
    cvcard = div(None, div("row", span("sec grow", "Canvas"), span("meta muted", "Open")), canvas(world(LENS_STATES, title=False), 0.21, 0, 0, h=200),
                 style="margin:8px 16px;padding:8px;border:1px solid var(--hairline);border-radius:var(--radius-panel);background:var(--surface-container-low)")
    tabs = div("p-tabs", div("p-tab", i("tray"), "Tray"), div("p-tab", i("all"), "All"), div("p-tab on", i("q"), "Learn"), div("p-tab", i("proj"), "Projects"))
    return top + cvcard + div(None, rows, style="flex:1;min-height:0;overflow:hidden") + tabs


# ---------- 1: regions ----------
def world_lanes():
    """1B: a lane per question, side by side; nesting by indentation inside a lane."""
    lanes = [("The question itself", 32, ["idea", "flow", "time"]), (Q_RELU, 492, ["cmp", "fig"]), (Q_BOOT, 952, ["seq_n"]), (Q_LAT, 1412, ["lat"])]
    out = div(None, div("h1", TOP), style="position:absolute;left:32px;top:8px;width:900px")
    dims = {pid: (kind, s, h) for pid, kind, _, s, _, _, _, h in PIECES}
    for t, x, ids in lanes:
        out += div("lane-h", t, style=f"position:absolute;left:{x}px;top:56px;width:440px")
        out += div("rg", "", style=f"left:{x - 8}px;top:84px;width:456px;height:880px;background:none;border-color:var(--hairline-soft)")
        y = 96
        for pid in ids:
            if pid == "seq_n":
                for n, (tt, ss) in enumerate([("Encrypt", "Fresh ciphertext, little noise."), ("Multiply", "Noise grows."), ("Multiply again", "Near the limit."),
                                               ("Bootstrap", "Decrypt under encryption."), ("Fresh again", "Small noise.")], 1):
                    out += div("step cur" if n == 4 else "step", span("n", f"{n}"), span("t", tt), span("muted", ss),
                               style=f"position:absolute;left:{x}px;top:{y}px;width:440px")
                    y += 92
                continue
            kind, s, h = dims[pid]
            out += piece(pid, kind, s, x, y, 440, h, LENS_STATES[pid])
            y += h + 16
        if t == Q_LAT:
            out += div("rg open", div("rg-h", i("q"), span(None, Q_SKEW)), style=f"left:{x + 24}px;top:{y}px;width:416px;height:120px")
    return out


def world_clusters():
    """1C: no frames; each question is a pill, its pieces cluster around it, links are lines between pills."""
    u = uid()
    pills = {"top": (TOP, 32, 20), "relu": (Q_RELU, 520, 82), "lat": (Q_LAT, 1030, 82), "boot": (Q_BOOT, 520, 660), "skew": (Q_SKEW, 1040, 480)}
    out = (f'<svg style="position:absolute;left:0;top:0" width="1490" height="980">{arrow_defs(u)}'
           '<line class="ln" x1="250" y1="40" x2="520" y2="98"/><line class="ln" x1="250" y1="40" x2="1030" y2="98"/>'
           f'<line class="ln" x1="640" y1="114" x2="640" y2="656" marker-end="url(#mh{u})"/><text class="lnt" x="650" y="630">follows from</text>'
           '<line class="ln" x1="1120" y1="114" x2="1120" y2="478"/><line class="ln rel" x1="1100" y1="512" x2="820" y2="660"/></svg>')
    for k, (t, x, y) in pills.items():
        out += div("rg-h pill", i("q"), span(None, t), style=f"left:{x}px;top:{y}px;{'font-size:20px;' if k == 'top' else ''}")
    pos = {"idea": (32, 90), "flow": (32, 286), "time": (32, 528), "cmp": (500, 136), "fig": (500, 370), "lat": (1010, 136), "seq": (500, 712)}
    for pid, kind, _, s, _, _, w, h in PIECES:
        x, y = pos[pid]
        out += piece(pid, kind, s, x, y, w, h, LENS_STATES[pid])
    return out


# ---------- 2: time on the canvas ----------
def world_replay():
    st = {"idea": "new", "flow": "new", "time": "sel new", "cmp": "ghost", "fig": "ghost", "lat": "ghost", "seq": "ghost"}
    return world(st, mode="plain")


def replay_caption():
    return div(None, div("row", span("stag now", "3 of 5"), span("med", "Mon 7 Dec, 19:12"), GROW, btn(i("back", "sm"), "sm icon"), btn("Pause", "sm"), btn(i("chev", "sm"), "sm icon")),
               p("muted", "Tutor: “CKKS is the scheme that made this practical for ML, because it works on approximate numbers.”"),
               style="position:absolute;left:24px;bottom:20px;width:620px;padding:10px 14px;background:var(--surface-container-low);border:1px solid var(--hairline-strong);border-radius:var(--radius-panel);display:flex;flex-direction:column;gap:6px")


def scrub_bar(at=55):
    ticks = "".join(f'<u style="left:{x}%"></u>' for x in (0, 18, 32, 44, 55, 78, 92))
    return div("row", span("sec", "Mon 7"), div("scrub grow", f'<b style="width:{at}%"></b>{ticks}<i style="left:{at}%"></i>', style="margin:0 8px"),
               span("sec", "Today"), btn(i("hist", "sm") + "Play", "sm"), style="flex:1;gap:8px;max-width:640px")


def world_scrub():
    st = {"idea": "", "flow": "", "time": "", "cmp": "", "fig": "sel", "lat": "ghost", "seq": "ghost"}
    return world(st, mode="plain")


def world_dates():
    return world({}, mode="dates")


# ---------- 4: the look of pieces ----------
def zoomed(cls=""):
    st = {"cmp": "old", "fig": "old", "lat": "new", "seq": "new"}
    w = world(st)
    return div("desk two", irail(), canvas_page(w, 1.0, -470, -60, lens_bar(), 100, cls), style="grid-template-columns:56px minmax(0,1fr)")


def component_sheet(cls=""):
    """Levels 1 and 2 side by side, in the variant's chrome."""
    u = uid()
    prim = [("Text", p(None, "Plain words, as the tutor writes them.")), ("Heading", div("h2", "Noise budget")),
            ("Formula", span("fx", "Enc(a) × Enc(b) = Enc(a × b)")),
            ("Box · arrow · label", f'<svg width="300" height="70">{arrow_defs(u)}<rect class="sv-box" x="2" y="14" width="96" height="42" rx="6"/>'
                                     '<text class="sv-t" x="50" y="40" text-anchor="middle">Enc(x)</text>'
                                     f'<line class="sv-ln" x1="98" y1="35" x2="190" y2="35" marker-end="url(#mh{u})"/><text class="sv-m" x="144" y="28" text-anchor="middle">multiply</text>'
                                     '<rect class="sv-box hi" x="192" y="14" width="104" height="42" rx="6"/><text class="sv-t" x="244" y="40" text-anchor="middle">Enc(2x)</text></svg>'),
            ("Group", '<svg width="300" height="64"><rect class="sv-grp" x="2" y="10" width="296" height="50" rx="8"/><text class="sv-m" x="12" y="8">Server</text>'
                      '<text class="sv-t" x="150" y="40" text-anchor="middle">model on ciphertext</text></svg>'),
            ("Image", div("row", i("image", "lg"), span("muted", "Figure 2 of the CKKS paper · page 6")))]
    pcs = "".join(div("pc", div("pc-h", span(None, k)), v, style="position:relative;left:auto;top:auto") for k, v in prim)
    comp = [("Key idea", kidea()), ("Diagram", svg_flow()), ("Sequence · every step shown", sequence()),
            ("Comparison", comparison()), ("Figure · annotated", svg_relu()), ("Timeline", timeline())]
    cps = "".join(div("pc", div("pc-h", span(None, k)), v, style="position:relative;left:auto;top:auto" + (";grid-column:1 / -1" if k.startswith(("Sequence", "Timeline")) else ""))
                  for k, v in comp)
    return div(f"cv {cls}".strip(),
               div(None, div("col", div("st-h", "Level 1 · primitives", style="padding-top:0"), div("col", pcs, style="gap:12px"), style="gap:4px"),
                   div("col", div("st-h", "Level 2 · composites", style="padding-top:0"),
                       div(None, cps, style="display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:12px;align-items:start"), style="gap:4px"),
                   style="position:absolute;inset:0;padding:24px;display:grid;grid-template-columns:340px minmax(0,1fr);gap:24px"),
               style="position:absolute;inset:0")


# ---------- the page ----------
def section(vid, dec, lede, states, notes="", extra=""):
    btns = "".join(f'<button data-state="{k}">{label}</button>' for k, label, _ in states) if len(states) > 1 else ""
    sts = "".join(f'<div class="rv-state" data-state="{k}">{fr}</div>' for k, _, fr in states)
    return (f'<section class="rv-view" id="{vid}" data-decision="{dec}"><p class="rv-lede">{lede}</p>'
            + (f'<div class="rv-states">{btns}</div>' if btns else "") + sts + extra
            + (f"<details><summary>Notes</summary><ul class=\"rv-notes\">{notes}</ul></details>" if notes else "") + "</section>")


CROP1 = "356,60,1084,760"
CROP2 = "356,12,1084,560"
CROP3 = "0,0,1440,900"
CROP4 = "56,60,1000,620"
CROP5 = "0,0,1440,900"

views = []
views.append(section("Now", "3", "<b>Now</b> · slice 1 as built: a board per session, steps that show and hide boxes, a reply that arrives whole", [
    ("session", "Session", frame(now_session(), key=True, crop=CROP3))],
    "<li>The board belongs to one session and is replaced each session; nothing carries over.</li>"
    "<li>Boxes sit on a 6 × 6 grid; Next and Back show and hide them, so the picture jumps.</li>"))

# 1: regions
views.append(section("1A", "1", "<b>1A Areas</b> · each question is a tinted area; sub-questions nest as areas inside · 3 days", [
    ("canvas", "Canvas", frame(inquiry_screen(), key=True, crop=CROP1))],
    "<li>The top question is the canvas itself: its own pieces sit on the bare ground at the top left.</li>"
    "<li>An area grows to hold its pieces; areas push their neighbours, never overlap.</li>"
    "<li>Links between questions are lines between areas: solid arrow for follows from, dashed for related.</li>"
    "<li>An area with no pieces yet is dashed: an asked question waiting for an explanation.</li>"))
views.append(section("1B", "1", "<b>1B Lanes</b> · a column per question; pieces stack down it · 2 days", [
    ("canvas", "Canvas", frame(inquiry_screen(world_lanes(), 0.56, 8, 8), key=True, crop=CROP1))],
    "<li>Cheapest layout: one dimension, no packing. Panning becomes mostly sideways.</li>"
    "<li>Nesting is only an indented block at the lane's foot; a third level has no room.</li>"))
views.append(section("1C", "1", "<b>1C Clusters</b> · no frames: a question is a pill, its pieces gather around it · 4 days", [
    ("canvas", "Canvas", frame(inquiry_screen(world_clusters(), 0.7, 8, 8), key=True, crop=CROP1))],
    "<li>Lightest look, closest to a mural; the question graph is drawn as lines between pills.</li>"
    "<li>Where one question's pieces end and the next begin is left to spacing alone.</li>"))

# 2: time
views.append(section("2A", "2", "<b>2A Session lens</b> · the latest session is in full ink, older ones fade; pick a session to bring it forward or replay it in place · 2 days", [
    ("today", "Latest session", frame(inquiry_screen(), key=True, crop=CROP2)),
    ("replay", "Replaying Monday", frame(inquiry_screen(world_replay(), bar=lens_bar(1, True), overlay=replay_caption()))),
], "<li>Replay never moves or hides a piece: later pieces stay as dashed outlines in their places.</li>"
   "<li>Each step of a replay shows the tutor's line that made the piece, so the reason comes back with the picture.</li>"
   "<li>Fade is about time, not worth: a faded piece is still read, linked and dragged.</li>"))
views.append(section("2B", "2", "<b>2B Scrubber</b> · a time slider under the canvas; drag back to see the canvas as it was · 3 days", [
    ("scrub", "Scrubbed back", frame(inquiry_screen(world_scrub(), bar=scrub_bar()), key=True, crop=CROP2))],
    "<li>Every moment is reachable, not only session starts; the owner has to find the moment by dragging.</li>"))
views.append(section("2C", "2", "<b>2C Dates only</b> · no fading: every piece names its session; a dot marks what is new since your last visit · 1 day", [
    ("dates", "Canvas", frame(inquiry_screen(world_dates(), bar=span("sec", "2 sessions · 7 pieces")), key=True, crop=CROP2))],
    "<li>No replay; the transcript is the only way back to the order things were drawn in.</li>"))

# 3: session
views.append(section("3A", "3", "<b>3A Side talk</b> · canvas left, the talk in a column on the right; a reply names its piece as it places it · 3 days", [
    ("stream", "Streaming", div("rv-row", frame(screen_3a(), key=True, crop=CROP3), phone(phone_3a()))),
    ("end", "End of session", frame(screen_3a(end=True)))],
    "<li>The reply streams word by word. When it reaches a piece, a chip appears in the text at that point and the canvas glides to the area; the piece draws into its place behind a dashed edge.</li>"
    "<li>The canvas never jumps while you read: it pans only when a new piece arrives, and stops if you have panned yourself.</li>"
    "<li>Clicking a chip later pans to that piece; clicking a piece highlights the turn that made it.</li>"
    "<li>Ending turns the talk column into your understanding, with the session's pieces still highlighted beside it.</li>"
    "<li>Phone: the canvas on top, the talk in a sheet below that can be pulled up.</li>"))
views.append(section("3B", "3", "<b>3B Dock</b> · canvas full width, the talk docked underneath · 2 days", [
    ("stream", "Streaming", frame(screen_3b(), key=True, crop=CROP3))],
    "<li>Widest canvas; a long reply is cut to two lines unless the dock is expanded.</li>"))
views.append(section("3C", "3", "<b>3C On the canvas</b> · the reply itself streams as a note into the area it is about · 4 days", [
    ("stream", "Streaming", frame(screen_3c(), key=True, crop=CROP3))],
    "<li>One surface only; the talk becomes pieces, and a transcript sits behind a button.</li>"
    "<li>Every turn leaves a note on the canvas unless the tutor or owner removes it.</li>"))

# 4: look
views.append(section("4A", "4", "<b>4A Sheets</b> · each piece is a sheet on the canvas: a head line with its kind and session, the drawing below · 2 days", [
    ("zoom", "Canvas at 100%", frame(zoomed(), key=True, crop=CROP4)),
    ("sheet", "Levels 1 and 2", frame(div("desk two", irail(), div("page", div(None, component_sheet(), style="position:relative;flex:1")), style="grid-template-columns:56px minmax(0,1fr)")))],
    "<li>The same rule as the rest of kb: content sits on the brightest paper with a hairline, no shadow.</li>"
    "<li>A sheet is the handle for dragging, selecting and its lineage tag; the head line is the grip.</li>"
    "<li>Diagrams use one ink and one emphasis (the thicker box); colour only for data series in figures.</li>"
    "<li>The sequence shows every step at once; the current one is inverted, as a selected row is elsewhere in kb.</li>"))
views.append(section("4B", "4", "<b>4B Bare ink</b> · no sheets: pieces are drawn straight onto the area, like a whiteboard · 2 days", [
    ("zoom", "Canvas at 100%", frame(zoomed("bare"), key=True, crop=CROP4)),
    ("sheet", "Levels 1 and 2", frame(div("desk two", irail(), div("page", div(None, component_sheet("bare"), style="position:relative;flex:1")), style="grid-template-columns:56px minmax(0,1fr)")))],
    "<li>Quieter and more like a mural; the bounds of a piece show only on hover or selection.</li>"))

# 5: lists
views.append(section("5A", "5", "<b>5A Outline</b> · a column beside the canvas: the question tree, then next, plan, resources and understandings · 2 days", [
    ("desk", "Desktop and phone", div("rv-row", frame(inquiry_screen(), key=True, crop=CROP5), phone(phone_5a())))],
    "<li>The Desk's list, reused: the question tree is the outline of the canvas, and choosing a question pans to its area.</li>"
    "<li>During a session the column gives way to the talk; Outline brings it back over the canvas.</li>"
    "<li>Phone: the list first, the canvas a tap away, as the Desk stacks.</li>"))
views.append(section("5B", "5", "<b>5B Drawer</b> · the canvas fills the screen; lists open in a drawer with tabs · 2 days", [
    ("drawer", "Drawer open", frame(screen_5b(), key=True, crop=CROP5))],
    "<li>One list at a time; the drawer covers the canvas's right edge when open.</li>"))
views.append(section("5C", "5", "<b>5C Below</b> · canvas on top, the lists in columns under it, reached by scrolling · 1 day", [
    ("below", "Scrolled", frame(screen_5c(), key=True, crop=CROP5))],
    "<li>Simplest; the lists are out of sight whenever the canvas is in use.</li>"))


PICKS = {"1": "A", "2": "A", "3": "A", "4": "A", "5": "A"}  # owner, 2026-12-09


def q(n, text, opts, why, principles, details):
    o = ""
    for vid, name, cost, rec in opts:
        o += (f'<label{" class=\"rec\"" if rec else ""}><input type="radio" name="q{n}" value="{vid[-1]}"{" checked" if PICKS.get(str(n)) == vid[-1] else ""}><span><b>{vid}</b> {name} <small>· {cost}</small></span>'
              + ('<span class="rv-tag">Recommended</span>' if rec else "") + "</label>")
    pr = "".join(f'<span class="rv-principle">{x}</span>' for x in principles)
    return (f'<article class="rv-q" data-q="{n}" data-status="{"decided" if str(n) in PICKS else "open"}"><h3><b>{n}</b>{text}</h3><div class="rv-opts">{o}</div>'
            f'<p class="rv-why" data-why>{why} {pr}</p><details><summary>What it gives up, and why not the others</summary><ul class="rv-notes">{details}</ul></details></article>')


decide = ('<section class="rv-view" id="decide"><p class="rv-lede">The board becomes one canvas per inquiry, across sessions. '
          'Five decisions: how regions read, how time shows, where the talk sits, how pieces look, where the lists live.</p>'
          + q(1, "How does a question's region read on the canvas?",
              [("1A", "Areas", "3 d", True), ("1B", "Lanes", "2 d", False), ("1C", "Clusters", "4 d", False)],
              "<b>Why 1A:</b> an area shows at a glance which pieces explain which question, and nests to any depth.",
              ["Common region", "Proximity"],
              "<li><b>1A gives up:</b> some canvas space to area padding and titles.</li>"
              "<li><b>Not 1B:</b> lanes make a column of everything; nesting past one level has no room, and wide pieces (the sequence) squeeze.</li>"
              "<li><b>Not 1C:</b> without a boundary, two neighbouring questions' pieces blur into one cluster.</li>")
          + q(2, "How does the canvas show which session added what?",
              [("2A", "Session lens", "2 d", True), ("2B", "Scrubber", "3 d", False), ("2C", "Dates only", "1 d", False)],
              "<b>Why 2A:</b> today's pieces stand out without hiding Monday's, and a replay brings back the order and the reason.",
              ["Visibility of system status", "Recognition over recall"],
              "<li><b>2A gives up:</b> moments inside a session are reached only by replaying it.</li>"
              "<li><b>Not 2B:</b> a slider asks you to find the moment by dragging; sessions, the unit you remember, are just ticks.</li>"
              "<li><b>Not 2C:</b> every piece looks equally current, so the newest is found by reading tags.</li>")
          + q(3, "Where does the session's talk sit, and how does a new piece arrive?",
              [("3A", "Side talk", "3 d", True), ("3B", "Dock", "2 d", False), ("3C", "On the canvas", "4 d", False)],
              "<b>Why 3A:</b> you read a whole streamed reply while its piece draws beside it, linked by a chip at the exact sentence.",
              ["Proximity", "Feedback within 400 ms"],
              "<li><b>3A gives up:</b> 460 px of canvas width during a session.</li>"
              "<li><b>Not 3B:</b> long replies are cut to two lines; the reply and its piece are far apart vertically.</li>"
              "<li><b>Not 3C:</b> talk fills the canvas with notes; the owner chose a canvas that is not for everything.</li>")
          + q(4, "How do the tutor's pieces look on the canvas?",
              [("4A", "Sheets", "2 d", True), ("4B", "Bare ink", "2 d", False)],
              "<b>Why 4A:</b> each piece has a visible edge to grab, select and date, matching kb's paper sheets everywhere else.",
              ["Consistency (Jakob's law)", "Direct manipulation"],
              "<li><b>4A gives up:</b> a calmer, more mural-like canvas; sheets add a hairline per piece.</li>"
              "<li><b>Not 4B:</b> a piece's bounds appear only on hover, so dragging and lineage tags have no home, and pieces in one area run together.</li>")
          + q(5, "Where do the lists live: questions, next, plan, resources, understandings?",
              [("5A", "Outline", "2 d", True), ("5B", "Drawer", "2 d", False), ("5C", "Below", "1 d", False)],
              "<b>Why 5A:</b> the question tree stays beside the canvas as its outline: one click pans to a question's area.",
              ["Consistency (Jakob's law)", "Information scent"],
              "<li><b>5A gives up:</b> 300 px of canvas between sessions (the talk takes it during one).</li>"
              "<li><b>Not 5B:</b> one list at a time behind tabs, and the drawer covers the canvas when open.</li>"
              "<li><b>Not 5C:</b> lists are out of sight while the canvas is used; the phone gets an endless page.</li>")
          + '<details><summary>Already decided by the owner (6)</summary><ul class="rv-notes">'
            "<li>Inquiry merges into Question: questions linked by part of, follows from, related.</li>"
            "<li>The board becomes one canvas per inquiry, spanning sessions, with lineage.</li>"
            "<li>Layout is graph regions; the tutor places pieces in their question's region; the owner's drag wins.</li>"
            "<li>Nothing pops in and out: the whole canvas stays visible and pannable.</li>"
            "<li>Chat replies stream.</li><li>Lists live beside the canvas, not on it.</li></ul></details>"
          + '<div class="rv-answer"><output id="rv-answer">Pick above, then paste this in the chat</output><button id="rv-copy">Copy</button></div></section>')


def cell(kind, text):
    return {"+": f'<td class="best">{text}</td>', "-": f'<td class="worst">{text}</td>', "": f"<td>{text}</td>"}[kind]


def mtx(cols, rec, rows):
    hd = "".join(f'<th class="rec">{c} ★</th>' if c == rec else f"<th>{c}</th>" for c in cols)
    b = "".join("<tr><th>" + r[0] + "</th>" + "".join(cell(k, t) for k, t in r[1]) + "</tr>" for r in rows)
    return f'<div class="rv-scroll"><table class="rv-matrix"><thead><tr><th></th>{hd}</tr></thead><tbody>{b}</tbody></table></div>'


compare = ('<section class="rv-view" id="compare">'
           '<h2>1 · How a region reads</h2><div class="rv-strip" data-strip="1"></div>'
           + mtx(["1A Areas", "1B Lanes", "1C Clusters"], "1A Areas", [
               ("Which piece explains which question", [("+", "Bounded area"), ("", "Its column"), ("-", "Spacing only")]),
               ("Nesting depth", [("+", "Any"), ("-", "One level"), ("", "Lines only")]),
               ("Wide pieces (sequence)", [("+", "Fit"), ("-", "Squeezed"), ("+", "Fit")]),
               ("Cost", [("", "3 days"), ("+", "2 days"), ("-", "4 days")])])
           + '<h2>2 · Which session added what</h2><div class="rv-strip" data-strip="2"></div>'
           + mtx(["2A Session lens", "2B Scrubber", "2C Dates only"], "2A Session lens", [
               ("Newest pieces stand out", [("+", "Full ink, rest faded"), ("", "Up to the handle"), ("-", "Tags only")]),
               ("Replay in order", [("+", "Per session, with reasons"), ("+", "Any moment"), ("-", "None")]),
               ("Pieces ever hidden", [("+", "Never: outlines"), ("+", "Never: outlines"), ("+", "Never")]),
               ("Cost", [("", "2 days"), ("-", "3 days"), ("+", "1 day")])])
           + '<h2>3 · The session: talk and arrival</h2><div class="rv-strip" data-strip="3"></div>'
           + mtx(["Now", "3A Side talk", "3B Dock", "3C On the canvas"], "3A Side talk", [
               ("Reply streams", [("-", "No: arrives whole"), ("+", "Yes, full length"), ("", "Yes, two lines"), ("+", "Yes, as a note")]),
               ("Reply and its piece together", [("-", "Box pops in"), ("+", "Chip at the sentence"), ("", "Far apart"), ("+", "Same place")]),
               ("Canvas width", [("", "Three fifths"), ("", "Minus 460 px"), ("+", "Full"), ("+", "Full")]),
               ("Canvas stays tidy", [("", "Replaced each session"), ("+", "Yes"), ("+", "Yes"), ("-", "Notes pile up")])])
           + '<h2>4 · How pieces look</h2><div class="rv-strip" data-strip="4"></div>'
           + mtx(["4A Sheets", "4B Bare ink"], "4A Sheets", [
               ("Grab, select, see the session", [("+", "On the head line"), ("-", "On hover only")]),
               ("Same as the rest of kb", [("+", "Paper sheets"), ("-", "New idiom")]),
               ("Calm, mural feel", [("", "Hairline per piece"), ("+", "Quietest")])])
           + '<h2>5 · Where the lists live</h2><div class="rv-strip" data-strip="5"></div>'
           + mtx(["5A Outline", "5B Drawer", "5C Below"], "5A Outline", [
               ("Lists in view while on the canvas", [("+", "All, always"), ("", "One, when open"), ("-", "None")]),
               ("Question tree navigates the canvas", [("+", "Click pans"), ("+", "Click pans"), ("-", "Scroll up first")]),
               ("Canvas width between sessions", [("", "Minus 300 px"), ("", "Minus 340 when open"), ("+", "Full")]),
               ("Phone", [("+", "List, canvas a tap away"), ("", "Drawer full screen"), ("-", "One long page")])])
           + "</section>")

appendix = ('<section class="rv-view" id="appendix">'
            '<details><summary>Design system used</summary><p class="rv-notes">design/_kit/kb.css: the generated kb tokens (design/tokens/kb) and the '
            "first-draft kb components from the kb-web round. Added this round, all NEW: the learn section (canvas ground with a dot grid, region areas, "
            "pieces and their lineage tag, the key-idea card, formula, sequence, comparison, timeline, the SVG shapes for diagrams and figures, the streamed "
            "reply's piece chip, the understanding marks, the time scrubber). No new colour tokens: regions tint surface-container-high, figures use the data "
            "palette, understanding marks reuse success, warning and info. Pleat (kb's vendored kit) supplies the build's component vocabulary; nothing here "
            "needs a component pleat lacks beyond the canvas itself.</p></details>"
            '<details><summary>Regions and their limits</summary><ul class="rv-notes">'
            "<li>Canvas between sessions: 1072 × 828 at 1440 × 900 with the outline (5A); fits the example inquiry at 70%.</li>"
            "<li>Session: canvas 924 px wide, talk 460 px; the canvas opens on the area being worked in, at about 85%.</li>"
            "<li>A piece: 280–960 px wide, its own height; at most about 12 pieces an area before the tutor should ask for a sub-question.</li>"
            "<li>Phone (390): canvas 300 px tall above the talk sheet; between sessions the outline list, the canvas as a card.</li></ul></details>"
            '<details><summary>For engineering</summary><ul class="rv-notes">'
            "<li>Area layout: areas are boxes packed in reading order around their parent; a piece's position is derived from its area unless the owner moved it, "
            "then stored. An area grows to its pieces; neighbours move, never overlap.</li>"
            "<li>Fade (2A) is opacity on pieces from earlier sessions, computed from the lens, never stored; the model's faded flag is for pieces the owner set aside.</li>"
            "<li>Replay steps through a session's pieces in creation order; each step pairs the piece with the transcript turn that produced it.</li>"
            "<li>Streaming (3A): the reply's text streams; a piece arrives as one validated tree mid-reply, shown as a chip at that point in the text and drawn "
            "into its area behind a dashed edge until validation passes. A failed validation leaves the chip saying so; the turn's text stands.</li>"
            "<li>The canvas pans to a new piece only if the owner has not panned during the reply.</li>"
            "<li>The rail collapses to icons on learn screens to give the canvas room; the Desk's three levels still stack on the phone.</li></ul></details>"
            "</section>")

nav = ('<nav class="rv-nav"><a href="#decide">Decide</a><a href="#compare">Compare</a><a href="#Now">Now</a>'
       '<a href="#1A" class="rec">1A Areas</a><a href="#1B">1B Lanes</a><a href="#1C">1C Clusters</a>'
       '<a href="#2A" class="rec">2A Session lens</a><a href="#2B">2B Scrubber</a><a href="#2C">2C Dates only</a>'
       '<a href="#3A" class="rec">3A Side talk</a><a href="#3B">3B Dock</a><a href="#3C">3C On the canvas</a>'
       '<a href="#4A" class="rec">4A Sheets</a><a href="#4B">4B Bare ink</a>'
       '<a href="#5A" class="rec">5A Outline</a><a href="#5B">5B Drawer</a><a href="#5C">5C Below</a>'
       '<a href="#appendix">Appendix</a></nav>')

body_html = (f'<body>\n<header class="rv-top"><div class="rv-wrap"><div class="rv-title"><h1>kb learning: the inquiry canvas</h1>'
             f'<span>Round 1 · 5 decisions open · design system: design/_kit/kb.css</span></div>{nav}</div></header>\n'
             f'<main class="rv-wrap">{decide}{compare}{"".join(views)}{appendix}</main>\n{script}\n</body>\n</html>\n')

out = root / "design/kb-learn/kb-learn.html"
out.write_text(head + body_html)
print(f"wrote {out} ({out.stat().st_size // 1024} KB)")
