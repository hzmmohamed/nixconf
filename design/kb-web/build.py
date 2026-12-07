#!/usr/bin/env python3
"""Build design/kb-web/kb-web.html: round 1 of kb's web experience (mockups, no app code).

Usage: python3 design/kb-web/build.py <repo root> <ui-mockups template.html>
Then, for the chat card's pictures: python3 <ui-mockups>/thumbs.py design/kb-web/kb-web.html 720
(the card uses the open decision's two; the others can be deleted)
(the build also writes design/kb-web/card.html, whose pictures are named by absolute path for T3).

Frames are built from design/_kit/kb.css (the generated kb tokens plus first-draft components).
Every frame shows invented sample data: the real graph is never read by an agent.
Each decision is drawn on the recommended answers to the other four.
"""
import json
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
head = head.replace("FEATURE — design review, round 1", "kb on the web — design review, round 1")
head = re.sub(r"(/\* kit:start[\s\S]*?\*/)[\s\S]*?(/\* kit:end \*/)", lambda m: m.group(1) + "\n" + kit + "\n" + m.group(2), head)
head = head.replace("/* review:end */", (
    '.rv-frame[data-w="390"] { max-width: 390px; }\n'
    ".rv-row { display: flex; gap: 16px; flex-wrap: wrap; align-items: flex-start; }\n"
    ".rv-row > .rv-frame { flex: 1 1 260px; }\n"
    ".rv-cap { font-size: 13px; color: var(--rv-dim); margin: 8px 2px 0; max-width: 75ch; }\n"
    ".rv-strip.phones { grid-template-columns: repeat(auto-fit, minmax(180px, 260px)); margin-top: 12px; }\n"
    ".rv-view { scroll-margin-top: 200px; } /* a link that opens a view lands below the sticky header */\n"
    "/* review:end */"))
script = re.search(r"<script>[\s\S]*</script>", rest).group(0)


# ---------- html helpers ----------
def el(tag, cls=None, *kids, **at):
    a = (f' class="{cls}"' if cls else "") + "".join(f' {k}="{v}"' for k, v in at.items())
    return f"<{tag}{a}>{''.join(kids)}</{tag}>"


def div(cls=None, *kids, **at):
    return el("div", cls, *kids, **at)


def span(cls=None, *kids, **at):
    return el("span", cls, *kids, **at)


def p(cls=None, *kids, **at):
    return el("p", cls, *kids, **at)


def i(name, cls=""):
    return f'<span class="i i-{name}{" " + cls if cls else ""}"></span>'


def kbd(k):
    return span("kbd", k)


def btn(label, cls="", key=None):
    return span(f"btn {cls}".strip(), label + (kbd(key) if key else ""))


GROW = span("grow")


def frame(inner, w=1440, h=900, key=False, crop=None, cls=""):
    """One screen at real size. Consecutive closing divs get a comment between them so that
    check.py's frame pattern (which ends at the first two closing divs) swallows the whole frame."""
    inner = re.sub(r"</div>\s*(?=</div>)", "</div><!---->", inner)
    at = f' data-w="{w}" data-h="{h}"' + (" data-key" if key else "") + (f' data-crop="{crop}"' if crop else "")
    return f'<div class="rv-frame"{at}><div class="app{" " + cls if cls else ""}">{inner}</div></div>'


def phone(inner, key=False, crop=None, cls="", clock="09:41"):
    sysbar = div("sys-bar", span(None, clock), span(None, "5G · 78%"))
    return frame(div("scr", sysbar + inner) + div("sys-pill"), 390, 844, key, crop, ("ph " + cls).strip())


# ---------- marks: what the graph knows about a row ----------
def lock(text="private"):
    return span("q-i", i("lock", "sm") + text)


def period(text):
    return span("q-i", i("span", "sm") + text)


def sugg(text="suggested"):
    return span("q-i q-sugg", i("spark", "sm") + text)


def forked(text="changed in two places"):
    return span("q-i q-fork", i("fork", "sm") + text)


def rel(name, d="out"):
    return f'{name} {span("dir", "→" if d == "out" else "←")}'


def ref(glyph, name, sub=""):
    return span("ref", i(glyph) + el("b", None, name, dir="auto")) + (span("sub", sub, dir="auto") if sub else "")


def st(k, v, q="", cls=""):
    return div(f"st {cls}".strip(), span("k", k), div("v", v), span("q", q))


def sth(*kids):
    return div("st-h", *kids)


CONFIRM = btn("Confirm", "sm") + btn("No", "sm quiet")


# ---------- sample content (invented; public works and venues only) ----------
PAPER = "Efficient Memory Management for Large Language Model Serving with PagedAttention"
PAPER_WHY = ("To understand how the KV cache is laid out in memory. I run models on peacelily, "
             "and prompt reuse between requests is where the time goes.")
Q_KV = "How does the KV cache behave when I run a model locally?"
Q_KV_WHY = ("Every agent turn sends the whole conversation again. If the cache survives between turns I can run "
            "a bigger model at the same speed; if it does not, I want to know why.")
Q_MAQAM = "ليه نفس المقام بيختلف إحساسه بين العود والكمان؟"
Q_ASR = "What makes Egyptian Arabic hard for speech models?"
Q_AGENTS = "Sub-agents or threads: when does each pay off?"
Q_BEES = "How do bees tell each other where the flowers are?"
Q_ROCKETS = "How do rockets steer in space?"
PROJ_AI = "Local models on peacelily"
PROJ_AI_WHY = ("So the diary and the knowledge base can be read by a model that never leaves the house. "
               "Everything here is about making that fast enough to use every day.")
PROJ_ASR = "Egyptian Arabic dictation"
PROJ_OUD = "Oud: learn Bayati properly"
ZAR = "Mazaher: Zar night at Makan"
ZAR_WHY = "عايز أحضر زار حي مرة، وأشوف الإيقاع بيتبني إزاي من الدفوف."
ATLAL = "أم كلثوم – الأطلال (حفلة 1966)"
ATLAL_WHY = "عشان أسمع القفلات تاني على مهلي."
LOCALFIRST = "Local-first software: you own your data, in spite of the cloud"
LOCALFIRST_B = "Local-first software (Kleppmann et al., 2019)"
LOCALFIRST_WHY = "The seven ideals are the checklist I want kb to pass."
GPT = "Let's build GPT: from scratch, in code, spelled out"
GPT_WHY = "Second half only: where a KV cache would sit in this code."
SAID = "محمود سعيد – بنات بحري (1935)"
SAID_WHY = "اللون الأزرق ده."
WHISPER = "Robust Speech Recognition via Large-Scale Weak Supervision"
WHISPER_WHY = "The table with Arabic error rates, to compare with my own numbers."
QAF = "Thread: why speech models drop the qaf"
QAF_WHY = "Examples for the dictation project."
CHAHINE = "Cairo Station (باب الحديد), restored print at Zawya"
CHAHINE_WHY = "Missed it. Catch the next Chahine screening."
OUDPOD = "The oud, a short history (podcast)"
BEES = "How honeybees decide where to go"
BEES_WHY = "For the bees question, when I get back to it."
OUDDOC = "وثائقي: صناعة العود في شارع محمد علي"
OUDDOC_WHY = "عايز أعرف الخشب بيفرق في الصوت قد إيه."
LLAMA = "llama.cpp server: slots, cache_prompt, slot save and restore"
LLAMA_WHY = "The flags I actually use. Does cache_prompt survive a slot swap?"
ATTN = "Attention Is All You Need"
ATTN_WHY = "Only section 3.2: what K and V are before anyone caches them."
LORA = "LoRA: Low-Rank Adaptation of Large Language Models"
LORA_WHY = "Which rank to pick for the Egyptian fine-tune."
HL = "“Only the common prefix of the last prompt is reused; everything after the first changed token is evaluated again.”"

# kind, title, why, time, badge
TRAY = [
    ("paper", PAPER, PAPER_WHY, "09:14", "s2"),
    ("event", ZAR + " · Wed 9 Dec, 21:00", ZAR_WHY, "09:31", "s2"),
    ("listen", ATLAL, ATLAL_WHY, "10:02", "s1"),
    ("read", LOCALFIRST, LOCALFIRST_WHY, "10:42", "fork"),
    ("watch", GPT, GPT_WHY, "11:15", "s1"),
    ("image", SAID, SAID_WHY, "11:48", ""),
    ("paper", WHISPER, WHISPER_WHY, "12:20", "s1"),
    ("read", QAF, QAF_WHY, "13:05", ""),
    ("event", CHAHINE + " · missed, Fri 4 Dec", CHAHINE_WHY, "13:30", ""),
    ("watch", OUDDOC, OUDDOC_WHY, "14:10", "s1"),
]
STALE = [
    ("listen", OUDPOD, None, "Sun", ""),
    ("read", BEES, BEES_WHY, "Sun", "s1"),
]
BADGE = {"": "", "s1": span("m info", i("spark", "sm") + " 1"), "s2": span("m info", i("spark", "sm") + " 2"),
         "fork": span("m warn", i("fork", "sm"))}


def lrow(glyph, title, sub=None, meta="", badge="", sel=False, lines=2, cls=""):
    c = "lrow" + (" sel" if sel else "") + (" " + cls if cls else "")
    s = p("s clamp2" if lines == 2 else "s clip", sub, dir="auto") if sub is not None else p("s warn", "No why yet")
    return div(c, i(glyph), p("t clip", title, dir="auto"), span("m", meta), s, badge or span("m"))


def tray_rows(sel=0, n=10, lines=2, skip=()):
    out = ""
    for k, (g, t, w, tm, b) in enumerate(TRAY[:n]):
        if k not in skip:
            out += lrow(g, t, w, tm, BADGE[b], sel == k, lines)
    return out


def tray_head(count="14", width="70%", extra=""):
    return div("bar", span("h2", "Tray"), span("muted", "Mon 7 Dec"), GROW,
               span("meta muted", f"{count} of about 20"), div("meter", el("b", None, "", style=f"width:{width}"), style="width:56px")) + extra


NOTICE = div("lrow", i("fork"), p("t warn", "2 changed in two places"), span("m", i("chev", "sm")),
             style="grid-template-columns:16px minmax(0,1fr) auto;border:0")


def tray_list(sel=0, top="", notice=True, n=10, stale=True, count="14", width="70%", skip=()):
    rows = top + (NOTICE if notice else "") + div("lsec", "To sort") + tray_rows(sel, n, skip=skip)
    if stale:
        rows += div("lsec", span("warn", "Since yesterday"), span(None, "· reasons fade"))
        rows += "".join(lrow(g, t, w, tm, BADGE[b]) for g, t, w, tm, b in STALE)
    return div("list", tray_head(count, width) + div("lrows", rows))


PLACES = [("tray", "Tray", "14"), ("q", "Questions", "6"), ("proj", "Projects", "3"), ("all", "Everything", "248")]


def lens_ctl(label="Now", glyph="eye", cls=""):
    return div(f"lens {cls}".strip(), i(glyph), span("grow", label), i("down", "sm"))


def rail(on="tray", lens="Now", lens_glyph="eye", menu="", counts=None):
    out = div("brand", "<i></i>kb")
    out += span("btn primary", i("plus") + span("grow", "Save", style="text-align:start") + kbd("N"))
    out += div("field", i("search"), span("grow", "Search or jump"), kbd("/"), style="margin:8px 0 12px")
    for key, label, n in PLACES:
        n = (counts or {}).get(key, n)
        out += div("nav" + (" on" if key == on else ""), i(key), span(None, label), span("n", n))
    out += GROW + menu
    out += div("sec", "Looking at", style="padding:0 8px 4px") + lens_ctl(lens, lens_glyph)
    out += p("cap", i("sync", "sm") + "Synced · 3 devices", style="padding:10px 8px 0")
    return div("rail", out, style="position:relative")


def page(body, foot="", cls="", style=""):
    return div(f"page {cls}".strip(), div("page-body", body) + (div("page-foot", foot) if foot else ""), **({"style": style} if style else {}))


def page_head(glyph, type_label, title, url=None, right=""):
    out = div("row", span("tag", i(glyph) + type_label), GROW, span("row muted meta", right))
    out += el("h1", "h1", title, dir="auto", style="margin-top:8px")
    if url:
        out += p(None, span("a", url) + " " + i("ext", "sm"), style="margin-top:6px")
    return out


def why(text, cap, label="Why"):
    return sth(label, lock()) + p("why", text, dir="auto") + p("cap", cap, style="margin-top:6px")


ADD = st("", span("faint", "+ Add a fact: a property or a link. A new name makes a new one."), cls="")


def desk(*cols, cls="", strip=""):
    return div(f"desk {cls}".strip(), strip + "".join(cols))


# ---------- pages on the recommended grammar (3A) ----------
def page_paper(foot=True, pos="1 of 14"):
    b = page_head("paper", "Item · paper", PAPER, "arxiv.org/abs/2309.06180", pos + " " + i("up", "sm") + i("down", "sm") + i("more"))
    b += why(PAPER_WHY, "Kept as you wrote it · from your phone, today 09:14")
    b += sth("Where it fits", sugg("suggested from your why"), span(None, "· private until you confirm"))
    b += st(rel("for"), ref("q", Q_KV), CONFIRM)
    b += st("", ref("proj", PROJ_AI), CONFIRM, "same")
    b += st("", span("faint", "+ Link it to something else"), "", "same")
    b += sth("About")
    b += st("kind", "paper")
    b += st("authors", "Kwon, Li, Zhuang, Sheng, Zheng, Yu, Gonzalez, Zhang, Stoica")
    b += st("year", "2023")
    b += ADD
    f = btn("Sorted", "primary", "↵") + btn("Discard") + GROW + span("meta muted clip", "Next: " + ZAR) + kbd("J")
    return page(b, f if foot else "")


def gathered():
    """The things saved for the KV cache question, each with its own why."""
    out = st(rel("for", "in"), ref("paper", PAPER, PAPER_WHY), sugg() + CONFIRM)
    out += st("", ref("read", LLAMA, LLAMA_WHY), "", "same")
    out += st("", ref("watch", GPT, GPT_WHY), sugg() + CONFIRM, "same")
    out += st("", ref("paper", ATTN, ATTN_WHY), "", "same")
    out += st("", ref("quote", HL, "Highlight · from the llama.cpp server page"), "", "same")
    return out


def page_question():
    b = page_head("q", "Question", Q_KV, right=i("more"))
    b += why(Q_KV_WHY, "Kept as you wrote it · on hazel, 12 Oct")
    b += sth("About")
    b += st("status", "open", span(None, "since 12 Oct · 1 earlier"))
    b += sth("Links")
    b += st(rel("part of"), ref("proj", PROJ_AI))
    b += gathered()
    b += ADD
    return page(b)


QUESTIONS = [
    (Q_KV, "open · 5 things · part of " + PROJ_AI),
    (Q_MAQAM, "open · 4 things"),
    (Q_ASR, "open · 6 things · part of " + PROJ_ASR),
    (Q_AGENTS, "open · 2 things"),
    (Q_BEES, "stashed · 1 thing"),
    (Q_ROCKETS, "answered 2 Nov · 3 things"),
]


def question_list(sel=0):
    rows = "".join(lrow("q", t, s, "", sel=(k == sel), lines=1) for k, (t, s) in enumerate(QUESTIONS))
    return div("list", div("bar", span("h2", "Questions"), GROW, span("meta muted", "4 open · 1 stashed · 1 answered")) + div("lrows", rows))


# ---------- decision 1: the frame ----------
def v1A():
    tray = frame(desk(rail("tray"), tray_list(0), page_paper()), key=True)
    question = frame(desk(rail("q"), question_list(0), page_question()))
    dark = frame(desk(rail("tray"), tray_list(0), page_paper()), cls="dark")
    return [("tray", "Sorting the tray", tray), ("question", "A question", question), ("phone", "Phone", ph1A()), ("dark", "Dark", dark)]


def p_tabs(on="tray"):
    return div("p-tabs", *[div("p-tab" + (" on" if k == on else ""), i(k, "lg"), span(None, label)) for k, label, _ in PLACES])


def p_top(title, left="", right=""):
    return div("p-top", left + span("h clip", title, dir="auto") + right)


def ph_tray(key=False):
    head = p_top("Tray", right=span("meta muted", "14 of about 20") + span("btn icon primary", i("plus")))
    rows = div("lrows", NOTICE + tray_rows(-1, 6), style="flex:1")
    return phone(head + rows + p_tabs("tray"), key=key)


def ph_paper():
    head = p_top("", left=i("back", "lg"), right=span("meta muted", "1 of 14") + i("more", "lg"))
    b = div("row", span("tag", i("paper") + "Item · paper"))
    b += el("h1", "h1", PAPER, style="margin-top:6px")
    b += p(None, span("a", "arxiv.org/abs/2309.06180"), style="margin-top:4px;font-size:14px")
    b += sth("Why", lock()) + p("why", PAPER_WHY) + p("cap", "Kept as you wrote it · today 09:14", style="margin-top:6px")
    b += sth("Where it fits", sugg("suggested"))
    b += st(rel("for"), ref("q", Q_KV), CONFIRM)
    b += st("", ref("proj", PROJ_AI), CONFIRM, "same")
    foot = span("btn lg primary grow", "Sorted") + span("btn lg", "Discard")
    return phone(head + page(b, foot))


def ph1A():
    return div("rv-row", ph_tray(), ph_paper()) + p("rv-cap", "The same three levels, stacked: places are the bottom bar, the list is a screen, a tap opens the page.")


def topbar(crumbs, right=""):
    return div("bar", span("btn icon quiet", i("back")), span("btn icon quiet", i("chev")), crumbs, GROW,
               div("field", i("search"), span("grow", "Search or jump"), kbd("/"), style="width:320px"),
               span("btn primary", i("plus") + "Save" + kbd("N")), right,
               style="grid-column:1/-1;background:var(--surface-container-low);border-bottom:1px solid var(--hairline)")


def pages_shell(bar, body, margin=""):
    grid = "position:absolute;inset:0;display:grid;grid-template-rows:56px minmax(0,1fr);grid-template-columns:minmax(0,1fr) 760px minmax(0,1fr)"
    return div(None, bar + div(None, "") + body + div(None, margin, style="padding:36px 24px 0 4px"), style=grid)


def today_body():
    b = el("h1", "h1", "Monday 7 December")
    b += p("muted", "14 saves to sort · " + span("warn", "2 changed in two places") + " · " + span("info", "5 suggested links"), style="margin-top:4px")
    b += sth("Tray · 14 of about 20")
    b += div(None, tray_rows(-1, 5, lines=1), style="margin:0 -8px")
    b += sth("Open questions · 4")
    b += div(None, "".join(lrow("q", t, s, "", lines=1) for t, s in QUESTIONS[:3]), style="margin:0 -8px")
    b += sth("Projects · 3")
    b += div(None, lrow("proj", PROJ_AI, "active · 2 questions · 9 things", "", lines=1) + lrow("proj", PROJ_ASR, "active · 1 question · 7 things", "", lines=1), style="margin:0 -8px")
    return b


def v1B():
    today = frame(pages_shell(topbar(span("med", "Today")), page(today_body())), key=True)
    crumbs = span("muted", "Today") + i("chev", "sm") + span("med clip", "Efficient Memory Management…", style="max-width:260px")
    stepper = span("row meta muted", i("back", "sm") + "1 of 14" + i("chev", "sm"), style="margin-inline-start:12px")
    back = sth("Links here") + p("muted", "Nothing links here yet.", style="font-size:13px")
    opened = frame(pages_shell(topbar(crumbs + stepper), page_paper(pos=""), back))
    return [("today", "Today", today), ("opened", "A save, opened", opened), ("phone", "Phone", ph1B())]


def ph_today(key=False):
    bar = div("p-top", i("back", "lg"), span("h", "Today"), i("search", "lg"), span("btn icon primary", i("plus")))
    b = el("h1", "h1", "Monday 7 December") + p("muted", "14 saves to sort · " + span("warn", "2 changed in two places"), style="font-size:14px;margin-top:4px")
    b += sth("Tray · 14 of about 20") + div(None, tray_rows(-1, 4, lines=1), style="margin:0 -8px")
    b += sth("Open questions · 4") + div(None, "".join(lrow("q", t, s, "", lines=1) for t, s in QUESTIONS[:2]), style="margin:0 -8px")
    return phone(bar + page(b), key=key)


def ph1B():
    bar2 = div("p-top", i("back", "lg"), span("h clip muted", "Today", style="font-size:16px"), span("meta muted", "‹ 1 of 14 ›"), i("more", "lg"))
    b2 = div("row", span("tag", i("paper") + "Item · paper")) + el("h1", "h1", PAPER, style="margin-top:6px")
    b2 += sth("Why", lock()) + p("why", PAPER_WHY)
    b2 += sth("Where it fits", sugg("suggested")) + st(rel("for"), ref("q", Q_KV), CONFIRM) + st("", ref("proj", PROJ_AI), CONFIRM, "same")
    two = phone(bar2 + page(b2, span("btn lg primary grow", "Sorted") + span("btn lg", "Discard")))
    return div("rv-row", ph_today(), two) + p("rv-cap", "Identical to the desktop: one column, a bar on top. There are no places; you go back to Today or search.")


# ---- the map: nodes are (x, y, glyph, label, class); edges join node keys ----
MAP_NODES = {
    "ai": (318, 300, "proj", PROJ_AI, "big"),
    "kv": (505, 425, "q", "How does the KV cache behave…", "big"),
    "llama": (150, 205, "term", "llama.cpp", ""),
    "ollama": (120, 330, "term", "Ollama", ""),
    "host": (345, 150, "host", "peacelily", ""),
    "paged": (700, 520, "paper", "PagedAttention", ""),
    "srv": (742, 440, "read", "llama.cpp server: slots…", ""),
    "gpt": (560, 560, "watch", "Let's build GPT", ""),
    "attn": (385, 540, "paper", "Attention Is All You Need", ""),
    "hl": (700, 345, "quote", "“Only the common prefix…”", ""),
    "asr": (250, 700, "proj", PROJ_ASR, "big"),
    "qasr": (470, 770, "q", "What makes Egyptian Arabic hard…", "big"),
    "whisper": (690, 705, "paper", "Whisper", ""),
    "lora": (660, 835, "paper", "LoRA", ""),
    "qaf": (290, 850, "read", "Thread: the qaf", ""),
    "maqam": (640, 150, "q", Q_MAQAM, "big"),
    "atlal": (760, 70, "listen", "أم كلثوم – الأطلال", ""),
    "ouddoc": (790, 235, "watch", "صناعة العود", ""),
    "zar": (520, 60, "event", "Zar night at Makan", ""),
    "bees": (150, 565, "q", "How do bees tell each other…", "big"),
    "beesitem": (190, 645, "read", "How honeybees decide", ""),
    "rockets": (130, 465, "q", "How do rockets steer…", "big"),
}
MAP_EDGES = [("ai", "kv"), ("ai", "llama"), ("ai", "ollama"), ("ai", "host"), ("kv", "paged", "sugg"), ("kv", "srv"), ("kv", "gpt", "sugg"),
             ("kv", "attn"), ("kv", "hl"), ("srv", "hl"), ("asr", "qasr"), ("qasr", "whisper"), ("qasr", "lora"), ("qasr", "qaf"), ("asr", "whisper"),
             ("maqam", "atlal"), ("maqam", "ouddoc"), ("maqam", "zar", "sugg"), ("bees", "beesitem")]


def the_map(nodes, edges, sel=None, w=856, h=900, dx=0, dy=0, drag=""):
    lines = ""
    for e in edges:
        a, b = nodes[e[0]], nodes[e[1]]
        lines += f'<line x1="{a[0] + dx}" y1="{a[1] + dy}" x2="{b[0] + dx}" y2="{b[1] + dy}"{" class=" + chr(34) + e[2] + chr(34) if len(e) > 2 else ""}/>'
    out = f'<svg viewBox="0 0 {w} {h}" preserveAspectRatio="none">{lines}</svg>'
    for k, (x, y, g, label, cls) in nodes.items():
        c = "mnode" + (" " + cls if cls else "") + (" sel" if k == sel else "")
        out += span(c, i(g, "sm") + span("clip", label, dir="auto"), style=f"left:{x + dx}px;top:{y + dy}px")
    return out + drag


def shelf():
    out = div("brand", "<i></i>kb")
    out += span("btn primary", i("plus") + span("grow", "Save", style="text-align:start") + kbd("N"))
    out += div("field", i("search"), span("grow", "Search or jump"), kbd("/"), style="margin:8px 0 12px")
    out += div("sec", "Tray · 14 of about 20", style="padding:4px 8px 8px")
    for k, (g, t, w, tm, b) in enumerate(TRAY[:9]):
        out += div("card", div("row", i("grip", "sm") + i(g) + span("clip grow med", t, dir="auto")),
                   style="padding:8px 10px;margin-bottom:6px" + (";opacity:.45" if k == 0 else ""))
    out += GROW + div("sec", "Looking at", style="padding:0 8px 4px") + lens_ctl()
    return div("rail", out)


def inspector():
    b = div("row", span("tag", i("q") + "Question"), GROW, i("x"))
    b += el("h1", "h1", Q_KV, style="margin-top:8px;font-size:18px;line-height:24px")
    b += sth("Why", lock()) + p("why", Q_KV_WHY, style="font-size:14px;line-height:22px")
    b += sth("Links")
    b += st(rel("part of"), ref("proj", PROJ_AI))
    b += st(rel("for", "in"), ref("read", LLAMA), "")
    b += st("", ref("paper", ATTN), "", "same")
    b += st("", ref("quote", "“Only the common prefix…”"), "", "same")
    return div("page narrow", div("page-body", b, style="padding:20px"), style="margin:12px 12px 12px 0")


def v1C():
    ghost = div("card rv-diff", div("row", i("grip", "sm") + i("paper") + span("clip grow med", PAPER)),
                style="position:absolute;left:356px;top:476px;width:230px;padding:8px 10px;border-color:var(--fg)")
    canvas = div("map", the_map(MAP_NODES, MAP_EDGES, sel="kv", drag=ghost))
    grid = "position:absolute;inset:0;display:grid;grid-template-columns:224px minmax(0,1fr) 360px"
    key = frame(div(None, shelf() + canvas + inspector(), style=grid), key=True)
    return [("map", "The map", key), ("phone", "Phone", ph1C())]


def ph_map():
    nodes = {k: v for k, v in MAP_NODES.items() if k in ("ai", "kv", "llama", "host", "paged", "srv", "gpt", "attn", "hl")}
    edges = [e for e in MAP_EDGES if e[0] in nodes and e[1] in nodes]
    bar = div("p-top", span("h", "Map"), i("search", "lg"), span("btn icon primary", i("plus")))
    canvas = div("map", the_map(nodes, edges, sel="kv", w=390, h=560, dx=-250, dy=-120), style="flex:1")
    tray = div(None, div("sec", "Tray · 14", style="padding:8px 16px 6px") + div("row", *[
        div("card", div("row", i(g) + span("clip grow", t, dir="auto")), style="padding:8px 10px;flex:0 0 200px;font-size:14px") for g, t, _, _, _ in TRAY[:3]
    ], style="padding:0 16px 28px;overflow:hidden"), style="background:var(--surface-container-low);border-top:1px solid var(--hairline)")
    return phone(bar + canvas + tray)


def ph1C():
    return div("rv-row", ph_map()) + p("rv-cap", "The map needs two fingers and cuts every label; the tray becomes a strip you drag from.")


# ---------- decision 2: making a save ----------
KINDS = ["event", "read", "listen", "watch", "paper", "image"]
CARET = span("caret")
POST = "instagram.com/p/DQx7mZtCk2f"


def cb(on=False):
    return span("cb on", i("check")) if on else span("cb")


def saved_card():
    return div("card", div("row", i("event", "lg"), div("grow", p("med", ZAR), p("muted meta", "Wed 9 Dec, 21:00 · Makan, Cairo · from a post by Makan"))), style="margin-top:8px")


def capture_page():
    b = div("row", span("tag", i("plus") + "New save"), GROW, span("meta muted", "Esc closes it and saves nothing"))
    b += div("field", i("share"), span("grow", POST, style="color:var(--fg)"), span("meta", "pasted"), style="margin-top:12px")
    b += saved_card()
    b += div("row", span("sec", "Kind"), *[span("chip" + (" on" if k == "event" else ""), i(k) + k) for k in KINDS], style="margin-top:12px;flex-wrap:wrap")
    b += sth("Why are you saving this?", lock())
    b += div("field area focus rv-diff", p(None, ZAR_WHY + CARET, dir="auto", style="flex:1"), style="min-height:104px")
    b += p("cap", "Sealed on this device before it syncs. Only you and your own models read it. Kept exactly as written.", style="margin-top:6px")
    b += sth("Where it fits", span(None, "· found in the post and in your why; tap to link"))
    b += st(rel("at"), span("row", cb(True), ref("pin", "Makan")), span(None, "Venue · 3 events saved") + lock())
    b += st(rel("by"), span("row", cb(True), ref("user", "Mazaher")), span(None, "Artist"))
    b += st(rel("for"), span("row", cb(), ref("q", Q_MAQAM)), span(None, "Question · 4 things"))
    b += st("", span("row", cb(), ref("proj", PROJ_OUD)), span(None, "Project"), "same")
    b += st("", span("faint", "+ A new question, project or thing"), "", "same")
    f = btn("Save to the tray", "primary", "Ctrl ↵") + btn("Save without a why", "quiet") + GROW + span("meta muted", "It becomes save 14 of about 20")
    return page(b, f)


def v2A():
    draft = div("lsec", "New") + lrow("event", ZAR, "Not saved yet", "now", sel=True, lines=1)
    key = frame(desk(rail("tray", counts={"tray": "13"}), tray_list(-1, top=draft, skip=(1,), count="13", width="65%"), capture_page()), key=True, crop="640,0,800,620")
    return [("save", "A save", key), ("phone", "Phone", div("rv-row", ph_capture()) + p(
        "rv-cap", "From any app's share menu: the same sheet over that app. The keyboard is Pollen, so the why can be spoken."))]


def ph_capture():
    post = div(None, div("p-top", i("back", "lg"), span("h", "makan", style="font-size:16px"), i("more", "lg")),
               div(None, "", style="height:300px;background:var(--surface-container-highest)"),
               p("muted", "Mazaher · Zar night · Wed 9 Dec, 21:00", style="padding:12px 16px"), style="position:absolute;inset:32px 0 0 0")
    card = div("card", div("row", i("event"), div("grow", p("med clip", ZAR), p("muted meta", "Wed 9 Dec, 21:00 · Makan"))), style="margin:0 16px")
    why_f = div("field area focus", p(None, ZAR_WHY + CARET, dir="auto", style="flex:1"), style="margin:8px 16px 0;min-height:76px;font-size:16px")
    cap = p("cap", i("lock", "sm") + "Private. Sealed before it syncs.", style="padding:6px 16px 0")
    fits = div("row", span("chip on", i("check", "sm") + "at Makan"), span("chip on", i("check", "sm") + "by Mazaher"), span("chip", "for " + Q_MAQAM),
               style="padding:10px 16px 0;overflow:hidden")
    save = div("row", span("btn lg primary grow", "Save to the tray"), span("btn lg quiet", "Skip why"), style="padding:10px 16px 12px")
    ime = div("ime", p(None, *[span(None, c) for c in "ضصثقفغعهخح"]), p(None, *[span(None, c) for c in "شسيبلاتنمك"]),
              p(None, span("m", "⇧"), *[span(None, c) for c in "ظطذدزروة"], span("m", "⌫")),
              p(None, span("m", "?123"), span("m", i("mic")), span("w", ""), span("m", "↵")))
    sheet = div("sheet", div("grab") + div("row", span("med", "Save to kb"), GROW, i("x"), style="padding:4px 16px 10px;font-size:16px") + card + why_f + cap + fits + save)
    over = div(None, sheet + ime, style="position:absolute;inset:auto 0 0 0")
    return phone(post + div("scrim") + over)


def v2B():
    quick = div("field area focus rv-diff", div("grow col", p(None, POST, style="font-size:14px;line-height:20px"),
                                                p(None, ZAR_WHY + CARET, dir="auto", style="font-size:14px;line-height:20px")), kbd("↵"),
                style="margin:0 8px 4px;padding:7px 9px")
    hint = p("cap", "A link, then Tab, then why. Enter saves it to the tray.", style="padding:2px 16px 8px")
    key = frame(desk(rail("tray", counts={"tray": "13"}), tray_list(-1, top="", notice=False, skip=(1,), count="13", width="65%").replace(
        '<div class="lrows">', quick + hint + '<div class="lrows">', 1), page_paper()), key=True, crop="208,0,800,620")
    return [("save", "A save", key)]


def v2C():
    rows = div("lsec", "To sort")
    for k, (g, t, w, tm, b) in enumerate(TRAY[:9]):
        rows += lrow(g, t, w if k in (3, 6) else None, tm, "", sel=(k == 1), lines=2)
    lst = div("list", tray_head("14", "70%") + div("lrows", rows))
    b = page_head("event", "Item · event", ZAR, POST, "2 of 14 " + i("up", "sm") + i("down", "sm") + i("more"))
    b += sth("Why did you save this?", lock())
    b += div("field area focus rv-diff", p(None, CARET, style="flex:1"), style="min-height:104px")
    b += p("cap", "Saved 11 hours ago from your phone, with one tap.", style="margin-top:6px")
    b += sth("About") + st("kind", "event") + st("when", "Wed 9 Dec, 21:00") + ADD
    f = btn("Sorted", "primary", "↵") + btn("Discard") + GROW + span("meta muted", "12 of today's 14 have no why yet")
    key = frame(desk(rail("tray"), lst, page(b, f)), key=True, crop="420,0,800,620")
    return [("evening", "That evening", key)]


# ---------- decision 3: a thing's page ----------
HEADROOM = "Running a 30B model in 16 GB: what actually helps"
HEADROOM_WHY = "Before buying more memory for peacelily."
OWN_TYPES = lock("Tool and Host are types you made: private until you share them")


def project_links(menu=False):
    b = st(rel("runs"), ref("term", "llama.cpp"), period("since Nov 2026") + lock() + (span("btn sm icon focus", i("more", "sm")) if menu else ""))
    b += st("", ref("term", "Ollama"), period("Jun to Nov 2026 · ended") + lock(), "same past")
    b += st(rel("on"), ref("host", "peacelily"), period("since Jun 2026") + lock())
    b += st(rel("part of", "in"), ref("q", Q_KV, "open · 5 things"))
    b += st("", ref("q", Q_AGENTS, "open · 2 things"), "", "same")
    b += st(rel("for", "in"), ref("read", LLAMA, LLAMA_WHY))
    b += st("", ref("paper", PAPER, PAPER_WHY), sugg() + CONFIRM, "same")
    b += st("", ref("watch", HEADROOM, HEADROOM_WHY), "", "same")
    return b


def page_project(menu=False, cls=""):
    b = page_head("proj", "Project", PROJ_AI, right=i("more"))
    b += why(PROJ_AI_WHY, "Kept as you wrote it · on butternut, 14 Jun")
    b += sth("About")
    b += st("status", "active", span(None, "2 earlier"))
    b += st("started", "June 2026")
    b += sth("Links", OWN_TYPES)
    b += project_links(menu)
    b += ADD
    m = ""
    if menu:
        m = div("menu rv-diff", div("mi on", i("span"), div("grow", p("med", "It ended"), p("meta muted", "Close the period. The link stays, as history."))),
                div("mi", i("x"), div("grow", p("med", "It was wrong"), p("meta muted", "Remove the link. It was never true."))),
                div("mi-sep"), div("mi", i("agent"), span(None, "Share this row with agents")), div("mi", i("hist"), span(None, "Earlier values")),
                style="right:32px;top:400px;width:320px")
    return page(b + m, cls=cls)


PROJECTS = [(PROJ_AI, "active · 2 questions · 9 things"), (PROJ_ASR, "active · 1 question · 7 things"), (PROJ_OUD, "active · 1 question · 5 things")]


def project_list(sel=0):
    rows = "".join(lrow("proj", t, s, "", sel=(k == sel), lines=1) for k, (t, s) in enumerate(PROJECTS))
    return div("list", div("bar", span("h2", "Projects"), GROW, span("meta muted", "3 active")) + div("lrows", rows))


VENUES = [("Makan", "3 events"), ("Zawya", "2 events"), ("ساقية الصاوي", "2 events"), ("Cairo Opera House, small hall", "1 event"),
          ("Cairo Jazz Club", "1 event")]


def page_type():
    b = page_head("tag", "Type · made by you", "Venue", right=i("more"))
    b += sth("About")
    b += st("name", "Venue")
    b += st("also called", "Place", span(None, "merged 3 Dec · 4 things made as Place now show as Venue"))
    b += st("agents see", "nothing yet", lock("private, like every type you make") + btn("Share this type", "sm"), "rv-diff")
    b += sth("Facts things of this type carry")
    b += st("area", "text · 7 of 9 venues")
    b += st("address", "text · 5 of 9 venues", lock())
    b += sth("Things of this type · 9")
    for k, (n, s) in enumerate(VENUES):
        b += st("", ref("pin", n, s), "", "same" if k else "")
    b += ADD
    return page(b)


def venue_list():
    rows = "".join(lrow("pin", n, s, "", lines=1) for n, s in VENUES)
    chips = div("row", span("chip on", i("tag", "sm") + "Venue" + span("n", "9")), span("chip dash", "+ narrow"), style="padding:0 16px 8px")
    return div("list", div("bar", span("h2", "Everything"), GROW, span("meta muted", "9 of 248")) + chips + div("lrows", rows))


def ph_project(locked=False):
    head = p_top("", left=i("back", "lg"), right=(span("btn sm", i("lock", "sm") + "Unlock") if locked else "") + i("more", "lg"))
    b = div("row", span("tag", i("proj") + "Project")) + el("h1", "h1", PROJ_AI, style="margin-top:6px")
    if locked:
        b += sth("Why", lock()) + div("note rv-diff", i("lock", "sm") + " Locked on this phone. Unlock with your fingerprint to read it.")
    else:
        b += sth("Why", lock()) + p("why", PROJ_AI_WHY)
    b += sth("About") + st("status", "active")
    b += sth("Links")
    if locked:
        b += st("", span("muted", i("lock", "sm") + " 3 links to things whose names are locked"), "", "rv-diff")
    else:
        b += st(rel("runs"), ref("term", "llama.cpp"), period("since Nov 2026") + lock())
        b += st("", ref("term", "Ollama"), period("Jun to Nov 2026 · ended") + lock(), "same past")
    b += st(rel("part of", "in"), ref("q", Q_KV))
    b += st(rel("for", "in"), ref("read", LLAMA, None if locked else LLAMA_WHY) + (span("sub", i("lock", "sm") + " why locked") if locked else ""))
    return phone(head + page(b))


def v3A():
    key = frame(desk(rail("proj"), project_list(0), page_project()), key=True, crop="640,0,800,620")
    ending = frame(desk(rail("proj"), project_list(0), page_project(menu=True)))
    typ = frame(desk(rail("all"), venue_list(), page_type()))
    phones = div("rv-row", ph_project(), ph_project(locked=True)) + p(
        "rv-cap", "Left: the same rows in one column, marks under the value. Right: before the second unlock, sealed text is locked and links to locked things are counted.")
    return [("project", "A project", key), ("ending", "Ending a link", ending), ("type", "A type's page", typ), ("phone", "Phone", phones)]


def v3B():
    main = div("row", span("tag", i("proj") + "Project"), GROW, span("row muted meta", i("more")))
    main += el("h1", "h1", PROJ_AI, style="margin-top:8px")
    main += p(None, PROJ_AI_WHY, style="font-size:17px;line-height:28px;margin-top:12px")
    main += p("cap", lock() + "· kept as you wrote it · on butternut, 14 Jun", style="margin-top:6px")
    main += el("h2", "h2", "Gathered for this", style="margin-top:28px")
    for g, t, w in (("read", LLAMA, LLAMA_WHY), ("paper", PAPER, PAPER_WHY), ("watch", HEADROOM, HEADROOM_WHY)):
        main += div(None, p(None, ref(g, t)), p("muted", w, style="margin-top:2px;padding-inline-start:22px"), style="margin-top:14px")
    main += el("h2", "h2", "Questions inside it", style="margin-top:28px")
    main += div(None, p(None, ref("q", Q_KV)), style="margin-top:12px") + div(None, p(None, ref("q", Q_AGENTS)), style="margin-top:8px")

    def fact(k, *vals):
        return div(None, p("sec", k), *[p(None, v, style="margin-top:2px") for v in vals], style="padding:10px 0;border-top:1px solid var(--hairline-soft)")

    box = div("rv-diff", p("med", "Project"),
              fact("status", "active"), fact("started", "June 2026"),
              fact("runs", "llama.cpp " + span("muted meta", "since Nov 2026 ") + i("lock", "sm"), "Ollama " + span("muted meta", "Jun to Nov 2026 ") + i("lock", "sm")),
              fact("on", "peacelily " + span("muted meta", "since Jun 2026 ") + i("lock", "sm")),
              fact("part of this", "2 questions"), fact("saved for this", "3 things · 1 suggested"),
              style="width:232px;flex:none;padding:14px 16px;background:var(--surface-container);border-radius:var(--radius-panel);align-self:flex-start")
    body = div("row", div("grow", main), box, style="align-items:flex-start;gap:28px")
    key = frame(desk(rail("proj"), project_list(0), page(body)), key=True, crop="640,0,800,620")
    return [("project", "A project", key)]


def ncard(g, name, cap, mark="", bar=None, sub=""):
    inner = div("row", i(g), span("grow med clamp2", name, dir="auto"), style="align-items:flex-start")
    inner += p("meta muted", cap, style="margin-top:6px")
    if bar:
        inner += div("meter", el("b", None, "", style=f"width:{bar[1]}%;margin-inline-start:{bar[0]}%"), style="margin-top:6px")
    if mark:
        inner += p("meta muted", mark, style="margin-top:6px")
    return div("card", inner)


def v3C():
    b = page_head("proj", "Project", PROJ_AI, right=i("more"))
    b += p("muted clamp2", PROJ_AI_WHY, style="margin-top:8px") + p("cap", lock() + "· status active · started June 2026", style="margin-top:6px")
    grid = "display:grid;grid-template-columns:repeat(3,minmax(0,1fr));gap:12px"
    b += sth("Tools · 2") + div("rv-diff", ncard("term", "llama.cpp", "runs · since Nov 2026", lock(), (83, 17)),
                                 ncard("term", "Ollama", "ran · Jun to Nov 2026", lock(), (42, 41)), style=grid)
    b += sth("Hosts · 1") + div(None, ncard("host", "peacelily", "on · since Jun 2026", lock(), (42, 58)), style=grid)
    b += sth("Questions · 2") + div(None, ncard("q", Q_KV, "part of this · open"), ncard("q", Q_AGENTS, "part of this · open"), style=grid)
    b += sth("Saved for this · 3") + div(None, ncard("read", LLAMA, "for this"), ncard("paper", PAPER, "for this", sugg()),
                                          ncard("watch", HEADROOM, "for this"), style=grid)
    key = frame(desk(rail("proj"), project_list(0), page(b)), key=True, crop="640,0,800,620")
    return [("project", "A project", key)]


# ---------- decision 4: looking through many things ----------
TYPES = [("all", "All", "248"), ("paper", "Item", "187"), ("q", "Question", "6"), ("proj", "Project", "3"), ("quote", "Highlight", "31"),
         ("pin", "Venue", "9"), ("user", "Artist", "12")]
VIA = "via " + Q_KV[:27] + "…"
# glyph, name, how it is reached, mark
NEAR1 = [("term", "llama.cpp", "runs → · since Nov 2026", "lock"), ("term", "Ollama", "runs → · Jun to Nov 2026, ended", "lock"),
         ("host", "peacelily", "on → · since Jun 2026", "lock"), ("q", Q_KV, "← part of", ""), ("q", Q_AGENTS, "← part of", ""),
         ("read", LLAMA, "← for", ""), ("paper", PAPER, "← for · suggested", "sugg")]
NEAR2 = [("watch", GPT, VIA + " ← for", "sugg"), ("paper", ATTN, VIA + " ← for", ""), ("quote", HL, VIA + " ← for", "")]
NMARK = {"": "", "lock": span("m", i("lock", "sm")), "sugg": span("m info", i("spark", "sm"))}


def facets(cls="rv-diff"):
    chips = div("row", *[span("chip" + (" on" if k == 0 else ""), (i(g, "sm") if k else "") + n + span("n", c)) for k, (g, n, c) in enumerate(TYPES)],
                style="flex-wrap:wrap;gap:6px")
    near = div("row", span("sec", "Near"), div("field grow", i("proj"), span("grow clip", PROJ_AI, style="color:var(--fg)"), i("x", "sm"), style="min-height:28px"),
               div("seg", span(None, "1 link"), span("on", "2 links")), style="margin-top:8px")
    more = div("row", *[span("chip dash", x) for x in ("has a period", "private", "no why")], style="margin-top:8px;gap:6px")
    return div(cls, chips + near + more, style="padding:0 16px 10px")


def near_rows(sel=3):
    rows = div("lsec", "1 link away · 8")
    rows += "".join(lrow(g, n, how, "", NMARK[m], sel=(k == sel), lines=1) for k, (g, n, how, m) in enumerate(NEAR1))
    rows += div("lsec", "2 links away · 15")
    rows += "".join(lrow(g, n, how, "", NMARK[m], lines=1) for g, n, how, m in NEAR2)
    return rows


def v4A():
    lst = div("list", div("bar", span("h2", "Everything"), GROW, span("meta muted", "23 of 248")) + facets() + div("lrows", near_rows()))
    key = frame(desk(rail("all"), lst, page_question()), key=True, crop="208,0,800,620")
    chips = div("row", span("chip on", "All" + span("n", "248")), span("chip", i("paper", "sm") + "Item" + span("n", "187")), span("chip", i("q", "sm") + "Question" + span("n", "6")),
                span("chip", i("proj", "sm") + "Project" + span("n", "3")), style="padding:0 16px;overflow:hidden")
    near = div("row", div("field grow", i("proj"), span("grow clip", "Near: " + PROJ_AI, style="color:var(--fg)"), i("x", "sm")),
               div("seg", span(None, "1"), span("on", "2")), style="padding:8px 16px")
    rows = div("lsec", "1 link away · 8") + "".join(lrow(g, n, how, "", NMARK[m], lines=1) for g, n, how, m in NEAR1[:6])
    ph = phone(p_top("Everything", right=span("meta muted", "23 of 248") + span("btn icon primary", i("plus"))) + chips + near + div("lrows", rows, style="flex:1") + p_tabs("all"))
    return [("near", "Near a project", key), ("phone", "Phone", div("rv-row", ph) + p("rv-cap", "The same list. The types scroll sideways; “near” is one field."))]


TB = "24px minmax(0,2.4fr) 72px minmax(0,1.5fr) minmax(0,2.2fr) 84px"
TABLE = [
    ("paper", PAPER, "paper", "KV cache question · " + PROJ_AI, PAPER_WHY, "Today"),
    ("paper", WHISPER, "paper", "Egyptian Arabic question", WHISPER_WHY, "Today"),
    ("paper", LORA, "paper", PROJ_ASR, LORA_WHY, "2 Dec"),
    ("paper", ATTN, "paper", "KV cache question", ATTN_WHY, "14 Oct"),
    ("read", LLAMA, "read", "KV cache question · " + PROJ_AI, LLAMA_WHY, "3 Dec"),
    ("read", LOCALFIRST, "read", "", LOCALFIRST_WHY, "Today"),
    ("read", QAF, "read", PROJ_ASR, QAF_WHY, "Today"),
    ("read", BEES, "read", "Bees question", BEES_WHY, "Sun"),
    ("watch", GPT, "watch", "KV cache question", GPT_WHY, "Today"),
    ("watch", HEADROOM, "watch", PROJ_AI, HEADROOM_WHY, "28 Nov"),
    ("watch", OUDDOC, "watch", "Maqam question", OUDDOC_WHY, "Today"),
    ("listen", ATLAL, "listen", "Maqam question", ATLAL_WHY, "Today"),
    ("listen", OUDPOD, "listen", "", "", "Sun"),
    ("event", ZAR, "event", "Makan · Mazaher", ZAR_WHY, "Today"),
    ("event", CHAHINE, "event", "Zawya", CHAHINE_WHY, "Today"),
    ("image", SAID, "image", "", SAID_WHY, "Today"),
]


def v4B():
    head = div("tb h", span(None), span(None, "Name"), span(None, "Kind " + i("down", "sm")), span(None, "For"), span("row", "Why " + i("lock", "sm")), span(None, "Saved"),
               style=f"grid-template-columns:{TB}")
    rows = ""
    for k, (g, n, kind, fr, w, d) in enumerate(TABLE):
        rows += div("tb" + (" sel" if k == 4 else ""), i(g), span("clip med", n, dir="auto"), span("muted", kind), span("clip", fr or span("faint", "nothing yet")),
                    span("clip muted", w or span("warn", "No why yet"), dir="auto"), span("muted", d), style=f"grid-template-columns:{TB}")
    tabs = div("row", *[span("chip" + (" on" if n == "Item" else ""), i(g, "sm") + n + span("n", c)) for g, n, c in TYPES[1:]], style="gap:6px")
    bar = div("bar", span("h2", "Everything"), tabs, GROW, span("meta muted", "187 items · sorted by kind"), span("meta muted", "Enter opens the page"), kbd("↵"))
    main = div("col", bar + div("page rv-diff", div(None, head + rows, style="padding:8px 12px"), style="flex:1;margin-top:0"), style="min-width:0;min-height:0")
    key = frame(desk(rail("all"), main, cls="two"), key=True, crop="208,0,800,620")
    return [("table", "Items as a table", key)]


NEAR_MAP = {
    "ai": (370, 380, "proj", PROJ_AI, "big"),
    "llama": (170, 250, "term", "llama.cpp", ""),
    "ollama": (130, 395, "term", "Ollama", ""),
    "host": (350, 200, "host", "peacelily", ""),
    "room": (150, 530, "watch", "Running a 30B model in 16 GB…", ""),
    "kv": (560, 520, "q", "How does the KV cache behave…", "big"),
    "agents": (300, 640, "q", "Sub-agents or threads…", "big"),
    "srv": (610, 300, "read", "llama.cpp server: slots…", ""),
    "paged": (700, 420, "paper", "PagedAttention", ""),
    "gpt": (690, 640, "watch", "Let's build GPT", ""),
    "attn": (520, 700, "paper", "Attention Is All You Need", ""),
    "hl": (690, 200, "quote", "“Only the common prefix…”", ""),
    "a1": (160, 740, "read", "Agents that call agents", ""),
    "a2": (330, 790, "watch", "Threads in practice", ""),
}
NEAR_EDGES = [("ai", "llama"), ("ai", "ollama"), ("ai", "host"), ("ai", "room"), ("ai", "kv", "hot"), ("ai", "agents"), ("ai", "srv"), ("ai", "paged", "sugg"),
              ("kv", "srv"), ("kv", "paged", "sugg"), ("kv", "gpt", "sugg"), ("kv", "attn"), ("kv", "hl"), ("srv", "hl"), ("agents", "a1"), ("agents", "a2")]


def v4C():
    over = div("row", span("sec", "Near"), div("field", i("proj"), span("clip", PROJ_AI, style="color:var(--fg)"), i("x", "sm"), style="min-height:28px"),
               div("seg", span(None, "1 link"), span("on", "2 links")), style="position:absolute;left:16px;top:14px")
    legend = p("cap", "Solid: a link you made. Dashed: suggested. Click a thing to open it, twice to centre the map on it.", style="position:absolute;left:16px;bottom:14px")
    canvas = div("map rv-diff", the_map(NEAR_MAP, NEAR_EDGES, sel="kv", w=812, h=900) + over + legend)
    grid = "position:absolute;inset:0;display:grid;grid-template-columns:208px minmax(0,1fr) 420px"
    pg = page_question().replace('class="page"', 'class="page narrow"', 1).replace("margin-top:8px", "margin-top:8px;font-size:18px;line-height:24px", 1)
    key = frame(div(None, rail("all") + canvas + pg, style=grid), key=True, crop="208,130,800,620")
    return [("map", "Near a project, drawn", key)]


def colm(title_glyph, title, body):
    return div("colm", div("bar", i(title_glyph), span("med clip", title, dir="auto"), style="min-height:48px;border-bottom:1px solid var(--hairline-soft)") + div("lrows", body))


def v4D():
    c1 = colm("proj", "Projects · 3", "".join(lrow("proj", t, s, i("chev", "sm") if k == 0 else "", sel=(k == 0), lines=1) for k, (t, s) in enumerate(PROJECTS)))
    c2 = div("lsec", rel("runs")) + lrow("term", "llama.cpp", "since Nov 2026", "", NMARK["lock"], lines=1) + lrow("term", "Ollama", "Jun to Nov 2026, ended", "", NMARK["lock"], lines=1)
    c2 += div("lsec", rel("on")) + lrow("host", "peacelily", "since Jun 2026", "", NMARK["lock"], lines=1)
    c2 += div("lsec", rel("part of", "in")) + lrow("q", Q_KV, "open · 5 things", i("chev", "sm"), sel=True, lines=1) + lrow("q", Q_AGENTS, "open · 2 things", lines=1)
    c2 += div("lsec", rel("for", "in")) + lrow("read", LLAMA, LLAMA_WHY, lines=1) + lrow("paper", PAPER, PAPER_WHY, "", NMARK["sugg"], lines=1) + lrow("watch", HEADROOM, HEADROOM_WHY, lines=1)
    c3 = div("lsec", rel("part of")) + lrow("proj", PROJ_AI, "active", lines=1)
    c3 += div("lsec", rel("for", "in")) + lrow("paper", PAPER, PAPER_WHY, i("chev", "sm"), sel=True, lines=1) + lrow("read", LLAMA, LLAMA_WHY, lines=1)
    c3 += lrow("watch", GPT, GPT_WHY, "", NMARK["sugg"], lines=1) + lrow("paper", ATTN, ATTN_WHY, lines=1) + lrow("quote", HL, "Highlight", lines=1)
    cols = div("cols rv-diff", c1, colm("proj", PROJ_AI, c2), colm("q", Q_KV, c3), style="grid-template-columns:repeat(3,290px)")
    pg = page_paper(foot=False, pos="").replace('class="page"', 'class="page narrow"', 1).replace(
        'style="margin-top:8px"', 'style="margin-top:8px;font-size:18px;line-height:24px"', 1)
    grid = "position:absolute;inset:0;display:grid;grid-template-columns:208px 870px minmax(0,1fr)"
    key = frame(div(None, rail("proj") + cols + pg, style=grid), key=True, crop="208,0,800,620")
    return [("trail", "Following links", key)]


# ---------- decision 5: disagreements and the past ----------
LF_URL = "inkandswitch.com/essay/local-first"


def who(glyph, text):
    return span("meta muted", i(glyph, "sm") + " " + text, style="white-space:nowrap")


def fork_block(extra=""):
    return div("fork rv-diff",
               p(None, span("grow med", LOCALFIRST), who("phone", "phone · today 10:42 · shown now"), btn("Keep", "sm")),
               p(None, span("grow med", LOCALFIRST_B), who("laptop", "hazel · today 10:40"), btn("Keep", "sm")),
               p(None, span("grow faint", "+ Write a third; it replaces both"), extra))


def page_conflict(with_fork=True, foot=True):
    b = page_head("read", "Item · read", LOCALFIRST, LF_URL, "4 of 14 " + i("up", "sm") + i("down", "sm") + i("more"))
    if with_fork:
        b += sth("Name", forked("changed in two places, while the phone was offline"))
        b += fork_block()
    b += why(LOCALFIRST_WHY, "Kept as you wrote it · on hazel, today 10:40")
    b += sth("About")
    b += st("kind", "read", span(None, "1 earlier " + i("up", "sm")))
    if with_fork:
        b += div("past-v rv-diff", span(None, "paper"), who("laptop", "hazel · today 10:38 to 10:41"), style="padding:0 0 8px 128px")
    b += st("author", "Kleppmann, Wiggins, van Hardenberg, McGranaghan")
    b += sth("Links")
    b += st(rel("from", "in"), ref("quote", "“You own your data, in spite of the cloud.”", "Highlight"))
    b += ADD
    f = btn("Sorted", "primary", "↵") + btn("Discard") + GROW + span("meta muted clip", "Next: " + GPT) + kbd("J")
    return page(b, f if foot else "")


def lens_menu():
    return div("menu rv-diff",
               div("mi on", i("eye"), div("grow", p("med", "Now"), p("meta muted", "As you see it"))),
               div("mi", i("hist"), div("grow", p("med", "As of a day"), p("meta muted", "As written by then"))),
               div("mi", i("agent"), div("grow", p("med", "What agents see"), p("meta muted", "Nothing private"))),
               style="left:12px;right:12px;bottom:112px")


def v5A():
    key = frame(desk(rail("tray", menu=lens_menu()), tray_list(3), page_conflict()), key=True, crop="640,0,800,620")
    # as of 12 Oct: the question on the day it was asked
    strip = div("lens-strip", i("hist"), span("med", "As of Mon 12 Oct 2026, 18:00"), span("muted", "Read-only. Every list and page shows what had been written by then."),
                GROW, btn("Back to now", "sm"))
    qs = [(Q_KV, "open · asked today"), (Q_ROCKETS, "open · 2 things"), (Q_BEES, "stashed · 1 thing")]
    ql = div("list", div("bar", span("h2", "Questions"), GROW, span("meta muted", "2 open · 1 stashed")) + div(
        "lrows", "".join(lrow("q", t, s, "", sel=(k == 0), lines=1) for k, (t, s) in enumerate(qs))))
    b = page_head("q", "Question", Q_KV, right=i("more"))
    b += why(Q_KV_WHY, "Kept as you wrote it · on hazel, 12 Oct")
    b += sth("About") + st("status", "open", span(None, "written 12 Oct, 17:52"))
    b += sth("Links") + st(rel("part of"), ref("proj", PROJ_AI))
    b += div("note rv-diff", "Nothing had been saved for this question yet. 5 things were linked after this day.", style="margin-top:12px")
    asof = frame(desk(rail("q", lens="12 Oct 2026", lens_glyph="hist", counts={"tray": "6", "q": "3", "proj": "2", "all": "141"}), ql, page(b), cls="lensed", strip=strip))
    # what agents see: the same project, without anything private
    strip2 = div("lens-strip", i("agent"), span("med", "What agents see"), span("muted", "Private rows are left out, not greyed. Nothing here can be changed."),
                 GROW, btn("Back to now", "sm"))
    b2 = page_head("proj", "Project", PROJ_AI, right=i("more"))
    b2 += sth("About") + st("status", "active") + st("started", "June 2026")
    b2 += sth("Links")
    b2 += st(rel("part of", "in"), ref("q", Q_KV, "open")) + st("", ref("q", Q_AGENTS, "open"), "", "same")
    b2 += st(rel("for", "in"), ref("read", LLAMA)) + st("", ref("watch", HEADROOM), "", "same")
    b2 += div("note rv-diff", "Left out: the why, three links to Tool and Host (your own types), one suggested link, and the why of each saved thing.", style="margin-top:12px")
    seen = [(PROJ_AI, "active · 2 questions · 2 things"), (PROJ_ASR, "active · 1 question · 4 things"), (PROJ_OUD, "active · 1 question · 2 things")]
    pl = div("list", div("bar", span("h2", "Projects"), GROW, span("meta muted", "3 active")) + div(
        "lrows", "".join(lrow("proj", t, s, "", sel=(k == 0), lines=1) for k, (t, s) in enumerate(seen))))
    agents = frame(desk(rail("proj", lens="What agents see", lens_glyph="agent", counts={"tray": "14", "all": "212"}), pl, page(b2), cls="lensed", strip=strip2))
    # phone
    head = p_top("", left=i("back", "lg"), right=span("meta muted", "4 of 14") + i("more", "lg"))
    pb = div("row", span("tag", i("read") + "Item · read")) + el("h1", "h1", LOCALFIRST, style="margin-top:6px")
    pb += sth("Name", forked("changed in two places"))
    pb += div("fork rv-diff", div(None, p("med", LOCALFIRST), div("row", who("phone", "phone · 10:42 · shown now"), GROW, btn("Keep", "sm"), style="margin-top:6px"), style="padding:10px 12px"),
              div(None, p("med", LOCALFIRST_B), div("row", who("laptop", "hazel · 10:40"), GROW, btn("Keep", "sm"), style="margin-top:6px"),
                  style="padding:10px 12px;border-top:1px solid var(--hairline-soft)"))
    pb += sth("Why", lock()) + p("why", LOCALFIRST_WHY)
    ph = phone(head + page(pb, span("btn lg primary grow", "Sorted") + span("btn lg", "Discard")))
    return [("row", "Two versions", key), ("asof", "As of 12 Oct", asof), ("agents", "What agents see", agents),
            ("phone", "Phone", div("rv-row", ph) + p("rv-cap", "The two versions stack. The lens sits behind the three dots."))]


def v5B():
    def ev(t, g, what, cls="", extra=""):
        return div("row " + cls, span("meta muted", t, style="width:36px;flex:none"), i(g, "sm"), div("grow", what), extra,
                   style="align-items:flex-start;padding:8px 0 8px 10px;border-top:1px solid var(--hairline-soft)")

    log = div("sec", "History of this thing", style="padding-bottom:8px") + p("meta muted", "Today", style="padding:4px 0")
    log += ev("10:42", "phone", p(None, "name") + p("meta muted clamp2", LOCALFIRST), "rule-warn", btn("Keep", "sm"))
    log += ev("10:41", "phone", p(None, "kind") + p("meta muted", "paper, then read"))
    log += ev("10:40", "laptop", p(None, "name") + p("meta muted clamp2", LOCALFIRST_B), "rule-warn", btn("Keep", "sm"))
    log += ev("10:40", "laptop", p(None, "why written " + i("lock", "sm")))
    log += ev("10:38", "laptop", p(None, "saved as Item · paper"))
    log += p("cap", forked("the two names were written apart; keep one"), style="margin-top:10px")
    log += p("cap", "Click a line to see the page as it was then.", style="margin-top:6px")
    pg = page_conflict(with_fork=False)
    pg = pg.replace('<div class="page-body">', '<div class="row" style="flex:1;min-height:0;align-items:stretch;gap:0"><div class="page-body">', 1)
    side = div("rv-diff", log, style="width:300px;flex:none;padding:24px 20px;border-inline-start:1px solid var(--hairline)")
    pg = pg.replace('<div class="page-foot">', side + '</div><div class="page-foot">', 1)
    key = frame(desk(rail("tray"), tray_list(3), pg), key=True, crop="640,0,800,620")
    return [("log", "The log beside the page", key)]


def v5C():
    def opt(on, text, dev):
        return div("row", cb(on), div("grow", p("med clamp2", text), p("meta muted", dev)), style="align-items:flex-start;margin-top:8px")

    c1 = div("card rule-warn", p("meta muted", "Two names for one saved page"), opt(True, LOCALFIRST, "phone · today 10:42"), opt(False, LOCALFIRST_B, "hazel · today 10:40"),
             div("row", btn("Keep the ticked one", "sm"), btn("Open the page", "sm quiet"), style="margin-top:10px"), style="margin-bottom:8px")
    c2 = div("card rule-warn", p("meta muted", "Two periods for one link: " + PROJ_AI + " runs llama.cpp"), opt(True, "since Nov 2026", "butternut · Sat 5 Dec"),
             opt(False, "since Oct 2026", "phone · Sat 5 Dec"), div("row", btn("Keep the ticked one", "sm"), btn("Open the page", "sm quiet"), style="margin-top:10px"),
             style="margin-bottom:8px")
    top = div("lsec", span("warn", "Changed in two places · 2")) + div("rv-diff", c1 + c2)
    lst = div("list", tray_head() + div("lrows", top + div("lsec", "To sort") + tray_rows(0, 5)))
    key = frame(desk(rail("tray"), lst, page_paper()), key=True, crop="208,0,800,620")
    return [("cards", "Cards in the tray", key)]


# ---------- decision 6 (round 2): the table as a second drawing of the narrowed list ----------
KIND_CHIPS = [("paper", "paper", "11"), ("read", "read", "67"), ("watch", "watch", "40"), ("listen", "listen", "31"), ("event", "event", "14"), ("image", "image", "24")]
# title, year, authors, for (glyph, name, suggested), highlights, why, saved
PAPERS = [
    (PAPER, "2023", "Kwon, Li, Zhuang +6", [("q", "KV cache question", True), ("proj", PROJ_AI, True)], 0, PAPER_WHY, "Today"),
    ("QLoRA: Efficient Finetuning of Quantized LLMs", "2023", "Dettmers, Pagnoni +2", [("proj", PROJ_ASR, False)], 1, "Whether the 16 GB card can fine-tune at all.", "2 Dec"),
    ("Scaling Speech Technology to 1,000+ Languages", "2023", "Pratap, Tjandra +14", [("q", "Egyptian Arabic question", False)], 0, "How they found data for the dialects.", "21 Nov"),
    (WHISPER, "2022", "Radford, Kim +4", [("q", "Egyptian Arabic question", True)], 0, WHISPER_WHY, "Today"),
    ("FlashAttention: Fast and Memory-Efficient Exact Attention with IO-Awareness", "2022", "Dao, Fu +3", [("q", "KV cache question", False)], 2,
     "Where the memory goes during attention.", "20 Oct"),
    ("Making CRDTs Byzantine Fault Tolerant", "2022", "Kleppmann", [], 0, "Does kb need this if every device is mine?", "30 Nov"),
    (LORA, "2021", "Hu, Shen +6", [("proj", PROJ_ASR, False)], 1, LORA_WHY, "2 Dec"),
    ("wav2vec 2.0: A Framework for Self-Supervised Learning of Speech Representations", "2020", "Baevski, Zhou +2", [("q", "Egyptian Arabic question", False)], 0, None, "12 Nov"),
    ("Conformer: Convolution-augmented Transformer for Speech Recognition", "2020", "Gulati, Qin +9", [("proj", PROJ_ASR, False)], 0, "What Parakeet grew out of.", "12 Nov"),
    ("A Conflict-Free Replicated JSON Datatype", "2017", "Kleppmann, Beresford", [], 1, "The register and the map, to compare with kb's fold.", "29 Nov"),
    (ATTN, "2017", "Vaswani, Shazeer +6", [("q", "KV cache question", False)], 0, ATTN_WHY, "14 Oct"),
]
# name, area, address (a private fact), events saved there
VENUE_T = [("Makan", "El Mounira", "1 Saad Zaghloul St", "3 events"), ("Zawya", "Downtown", "Cinema Karim, Emad El-Din St", "2 events"),
           ("ساقية الصاوي", "Zamalek", "26th of July St, under the bridge", "2 events"), ("Cairo Opera House, small hall", "Gezira", "Opera grounds", "1 event"),
           ("Cairo Jazz Club", "Agouza", "197, 26th of July St", "1 event"), ("El Genaina Theatre", "Al-Azhar Park", "", "1 event"),
           ("AUC Tahrir, Ewart Hall", "Downtown", "", ""), ("ROOM Art Space", "", "", ""), ("Bibliotheca Alexandrina", "", "", "")]
PT = "24px minmax(0,2.9fr) 48px minmax(0,1.25fr) minmax(0,1.7fr) 100px minmax(0,1.6fr) 56px 20px"
VT = "24px minmax(0,1.5fr) minmax(0,1fr) minmax(0,1.6fr) 96px 232px"
NONE = span("faint", "—")


def chips(items, on):
    return [span("chip" + (" on" if n == on else ""), (i(g, "sm") if g != "all" else "") + n + span("n", c)) for g, n, c in items]


def draw_switch(on, cls=""):
    return div(f"seg {cls}".strip(), span("on" if on == "list" else None, "List"), span("on" if on == "table" else None, "Table"))


def table_main(count, facet_rows, table, foot):
    bar = div("bar", span("h2", "Everything"), draw_switch("table", "rv-diff"), GROW, span("meta muted", count), span("meta muted", "Enter opens the page"), kbd("↵"))
    sheet = div("page", div(None, table + foot, style="padding:8px 12px"), style="flex:1;margin-top:0")
    return div("col", bar + facet_rows + sheet, style="min-width:0;min-height:0")


def paper_table():
    head = div("tb h", span(None), span(None, "name"), span(None, "year " + i("down", "sm")), span(None, "authors"), span(None, rel("for")), span(None, rel("from", "in")),
               span(None, "why " + i("lock", "sm")), span(None, "saved"), span(None, i("plus", "sm")), style=f"grid-template-columns:{PT}")
    rows = ""
    for k, (n, year, authors, fors, hl, w, saved) in enumerate(PAPERS):
        fr = " · ".join(i(g, "sm") + " " + name + (" " + span("info", i("spark", "sm")) if s else "") for g, name, s in fors) or span("faint", "nothing yet")
        high = (i("quote", "sm") + f" {hl} highlight" + ("s" if hl > 1 else "")) if hl else NONE
        rows += div("tb" + (" sel" if k == 0 else ""), i("paper"), span("clip med", n), span(None, year), span("clip", authors), span("clip", fr), span("clip", high),
                    span("clip muted", w) if w else span("warn", "No why yet"), span("muted", saved), span(None), style=f"grid-template-columns:{PT}")
    return head + rows


def v6no():
    lst = div("list", div("bar", span("h2", "Everything"), GROW, span("meta muted", "23 of 248")) + facets(cls="") + div("lrows", near_rows()))
    return [("list", "As picked", frame(desk(rail("all"), lst, page_question()), key=True, crop="208,0,1232,640"))]


def v6yes():
    # papers: one type and one kind chosen, so the columns are the facts papers carry
    fac = div(None, div("row", *chips(TYPES, "Item"), style="gap:6px") + div(
        "row", *chips(KIND_CHIPS, "paper"), GROW, span("sec", "Near"), div("field", i("search", "sm"), span(None, "any thing"), style="min-height:28px;width:200px"),
        *[span("chip dash", x) for x in ("has a period", "private", "no why")], style="gap:6px;margin-top:8px"), style="padding:0 16px 10px")
    foot = p("cap", "11 papers · 4 with highlights · " + span("warn", "1 without a why") + " · 2 linked to nothing yet", style="padding:12px 12px 4px")
    papers = frame(desk(rail("all"), table_main("11 of 248 · sorted by year", fac, paper_table(), foot), cls="two"), key=True, crop="208,0,1232,640")

    # a type you made gets its table by itself; a new fact is a new column
    vfac = div(None, div("row", *chips(TYPES, "Venue"), GROW, lock("Venue is a type you made: private until you share it"), style="gap:6px"), style="padding:0 16px 10px")
    adder = div("field focus", span("grow", "capacity" + CARET, style="color:var(--fg)"), style="min-height:26px;padding:0 7px")
    vhead = div("tb h", span(None), span(None, "name " + i("up", "sm")), span(None, "area"), span(None, "address " + i("lock", "sm")), span(None, rel("at", "in")), adder,
                style=f"grid-template-columns:{VT}")
    vrows = ""
    for n, area, addr, ev in VENUE_T:
        vrows += div("tb", i("pin"), span("clip med", n, dir="auto"), span("clip", area or NONE), span("clip muted", addr or NONE), span("clip", ev or NONE),
                     span("faint", ""), style=f"grid-template-columns:{VT}")
    menu = div("menu rv-diff", p("meta muted", "A new name makes a new fact", style="padding:4px 8px"), div("mi", "text"), div("mi on", "number"), div("mi", "date"),
               div("mi", "a link to another thing"), div("mi-sep"), p("meta muted", "It becomes a column here and a row on each venue's page.", style="padding:4px 8px"),
               style="right:24px;top:48px;width:232px")
    vfoot = p("cap", "9 venues · area on 7 · address on 5", style="padding:12px 12px 4px")
    vmain = table_main("9 of 248 · sorted by name", vfac, vhead + vrows + menu, vfoot)
    venues = frame(desk(rail("all"), vmain, cls="two"))

    # Enter on a row: the table narrows to the list, the page opens beside it
    lfac = div(None, div("row", *chips(TYPES[:4], "Item"), style="gap:6px;overflow:hidden") + div("row", *chips(KIND_CHIPS[:4], "paper"), style="gap:6px;margin-top:8px;overflow:hidden"),
               style="padding:0 16px 10px")
    lrows = "".join(lrow("paper", n, w, saved, "", sel=(k == 0), lines=2) for k, (n, _y, _a, _f, _h, w, saved) in enumerate(PAPERS[:8]))
    lst = div("list", div("bar", span("h2", "Everything"), draw_switch("list", "rv-diff"), GROW, span("meta muted", "11 of 248")) + lfac + div("lrows", lrows))
    opened = frame(desk(rail("all"), lst, page_paper(foot=False, pos="1 of 11")))
    return [("papers", "Papers as a table", papers), ("venues", "A type you made", venues), ("opened", "A row, opened", opened)]


# ---- more frames below ----
VARIANTS = [
    # id, decision, name, idea, cost, recommended, states, notes
    ("6no", 6, "List only", "everything stays a list, as picked in 4A", "no extra cost", False, v6no, [
        "The list narrowed by type, kind and what is near; the page beside it.",
        "Gaps are found with the switches (“no why”), one kind of gap at a time.",
    ]),
    ("6yes", 6, "With the table", "a List | Table switch: every fact the shown things carry becomes a column", "2 days", True, v6yes, [
        "The same narrowed list, drawn wide: one line per thing, one column per label. A label is a property or a relation (→ from the thing, ← to it), as on the page.",
        "Columns are the facts the shown things carry, the most common first. Cells keep the row marks: lock, suggested, “No why yet”.",
        "Any column sorts. Empty cells are the gaps: no year, no why, linked to nothing.",
        "The + at the end adds a fact by name; a new name makes a new property or relation, a column here and a row on each page.",
        "Enter narrows the table back to the list with the page beside it; Esc widens it again. The choice of thing and the narrowing are shared.",
        "Read-only in the first build: a fact is changed on the thing's page. The phone keeps the list; the switch is not shown there.",
    ]),
    ("1A", 1, "Desk", "places, a list and the open page side by side; it opens on today's tray", "4 days", True, v1A, [
        "Places are four fixed lists: the tray, questions, projects, everything. Nothing else lives in the rail.",
        "A row is a title and two lines of your why. The open row is an inverse plate, as in the launcher.",
        "Sorted (Enter) takes the save out of the tray and opens the next one. J and K move without sorting.",
        "The list keeps its place while you follow a link in the page; Back returns the page.",
    ]),
    ("1B", 1, "Pages", "one page at a time; Today lists the tray; you move by links and search", "3 days", False, v1B, [
        "Today is the home page: the tray, open questions and projects as sections of one page.",
        "A save opened from the tray carries a small stepper (1 of 14) so the next one is one click away, unseen.",
        "Wide screens leave both margins empty, or show what links here.",
    ]),
    ("1C", 1, "Map", "the graph as a canvas; saves are dragged from a shelf onto what they are for", "8 days", False, v1C, [
        "Questions and projects are the large nodes; what was saved for them sits around.",
        "Dropping a save on a question links it and takes it off the shelf. A dashed line is a suggested link.",
        "A node's page opens beside the map, narrower than in 1A.",
    ]),
    ("2A", 2, "Why first", "a save opens as a page whose one question is why; kb offers where it fits", "2 days", True, v2A, [
        "N (or the Save button) opens it in the page's place: no pop-up, nothing dimmed. A copied link is pasted in for you.",
        "The why is sealed before it leaves the device, and kept exactly as written.",
        "Fits come from a quick look-up of the post and the words of the why. A ticked fit is a link you made; agents see it only when both ends and the relation are shareable.",
        "Kind is guessed and one tap changes it. “Save without a why” is there, and the tray will say “No why yet”.",
    ]),
    ("2B", 2, "Quick line", "a two-line box on top of the tray: the link, then why, Enter", "1 day", False, v2B, [
        "Fastest with a keyboard. Fits and kind wait for the tray.",
        "The phone cannot show this: a share menu opens over another app, so it needs a sheet of its own.",
    ]),
    ("2C", 2, "Why later", "a save is one tap; the tray asks why when you sort", "1 day", False, v2C, [
        "The save is a toast and nothing else.",
        "Sorting starts with remembering. The frame shows the tray that evening: 12 of 14 without a why.",
    ]),
    ("3A", 3, "Statements", "every fact is a row: label, value, and marks for its period, lock and state", "3 days", True, v3A, [
        "A property is one row. Links are grouped by relation and direction (→ from this thing, ← to it); a linked thing shows its own why underneath.",
        "Marks sit at the end of the row they describe: a period, a lock (agents cannot see this row), suggested, changed in two places.",
        "A link has two endings: “It ended” closes its period and keeps it; “It was wrong” removes it.",
        "A type is a thing too, with the same page: its other names, what agents see, the facts its things carry.",
        "“Add a fact” takes a property or a relation by name; a name kb has not seen makes a new one.",
    ]),
    ("3B", 3, "Document", "the why as the opening paragraph, gathered things as text, facts in a side box", "3 days", False, v3B, [
        "Reads well for a thing with a body of text. Today a thing has a why and its links, nothing longer.",
        "Periods and locks move to the box, away from the names they belong to.",
    ]),
    ("3C", 3, "Neighbours", "the things around this one as cards, grouped by what they are", "4 days", False, v3C, [
        "Grouped by the type at the other end, so the relation becomes a caption.",
        "A period is a small bar on a one-year scale. A why does not fit on a card.",
    ]),
    ("4A", 4, "Facets", "the same list and page, narrowed by type, kind and what is near a thing", "2 days", True, v4A, [
        "Types and kinds are chips with counts, taken from the graph: a type you make appears here by itself.",
        "“Near” takes any thing and lists what is one or two links away, with the way it is reached under each name.",
        "The other switches (has a period, private, no why) are the marks of the fact row, used as filters.",
        "Search is the same list narrowed by words.",
    ]),
    ("4B", 4, "Table", "one type at a time as a table: a column per property, sortable", "3 days", False, v4B, [
        "Columns follow the type: items show kind, what they are for, the why, the day saved.",
        "Enter opens the page over the table.",
    ]),
    ("4C", 4, "Map", "what is near a thing, drawn: the neighbourhood as a canvas beside the page", "6 days", False, v4C, [
        "The same “near” as 4A, as a drawing: solid lines are links you made, dashed ones are suggested.",
        "Names are cut to fit. A why, a period and a lock are only on the page.",
    ]),
    ("4D", 4, "Trail", "columns that follow links: each choice opens what it links to in the next column", "4 days", False, v4D, [
        "A column lists one thing's links, grouped by relation. The columns to the left are the way you came.",
        "Arrow keys move through it. The page gets what is left of the width.",
    ]),
    ("5A", 5, "On the row", "a disagreement is settled on its own row; the past and the agents' view are lenses", "3 days", True, v5A, [
        "Two versions appear when two devices wrote the same field without seeing each other. Both are kept, with who wrote each and when; the later one is shown until you choose.",
        "Keep is an ordinary write that covers both. The tray counts what is waiting and jumps to the first.",
        "“1 earlier” opens a field's former values in place.",
        "The lens (bottom of the rail) switches the whole app: now, as of a day (read-only), or what agents see (private rows left out, not greyed).",
    ]),
    ("5B", 5, "Side log", "every write to a thing in a column beside its page; disagreements are settled there", "3 days", False, v5B, [
        "Newest first: time, device, the field, the value.",
        "Clicking a line shows the page as it was at that moment.",
    ]),
    ("5C", 5, "Tray cards", "a disagreement is a card in the tray, settled like any other sorting", "2 days", False, v5C, [
        "Each card holds the two versions and one button. A link's period can disagree too.",
        "A field's former values would need a dialog of their own; there is no view of a past day.",
    ]),
]


# ---------- assembly ----------
def P(*names):
    return "".join(f'<span class="rv-principle">{n}</span>' for n in names)


# Picked by the owner on 2026-12-07: round 1 (1 to 5), then the table of round 2 (6).
PICKS = {1: "1A", 2: "2A", 3: "3A", 4: "4A", 5: "5A", 6: "6yes"}
NAMES = {v[0]: v[2] for v in VARIANTS}
RECS = {v[0] for v in VARIANTS if v[5]}


def answer(vid):
    """A pick as the owner types it: "1A", "6:yes"."""
    return f"{vid[0]}:{vid[1:]}" if vid[1:] in ("yes", "no") else vid


def label(vid):
    """How a variant is named in tabs, captions and tables: "1A Desk", "6 yes · With the table"."""
    return f"{vid[0]} {vid[1:]} · {NAMES[vid]}" if vid[1:] in ("yes", "no") else f"{vid} {NAMES[vid]}"


def matrix(cols, rows):
    h = "<thead><tr><th></th>" + "".join(
        f'<th{" class=" + chr(34) + "rec" + chr(34) if c in RECS else ""}>{label(c)}{" ★" if c in RECS else ""}</th>' for c in cols) + "</tr></thead>"
    b = ""
    for r in rows:
        b += "<tr><th>" + r[0] + "</th>"
        for cell in r[1:]:
            tx, cls = cell if isinstance(cell, tuple) else (cell, "")
            b += f'<td class="{cls}">{tx}</td>' if cls else f"<td>{tx}</td>"
        b += "</tr>"
    return f'<div class="rv-scroll"><table class="rv-matrix">{h}<tbody>{b}</tbody></table></div>\n'


def view(v):
    vid, dec, _name, idea, cost, _rec, fn, notes = v
    states = fn()
    fate = "" if dec not in PICKS else (" · <b>picked</b>" if PICKS[dec] == vid else " · not picked")
    out = f'<section class="rv-view" id="{vid}" data-decision="{dec}">\n<p class="rv-lede"><b>{label(vid)}</b> · {idea} · {cost}{fate}</p>\n'
    if len(states) > 1:
        out += '<div class="rv-states">' + "".join(f'<button data-state="{k}">{name}</button>' for k, name, _ in states) + "</div>\n"
    for k, _name, body in states:
        out += f'<div class="rv-state" data-state="{k}">{body}</div>\n'
    out += f'<details><summary>Notes ({len(notes)})</summary><ul class="rv-notes">' + "".join(f"<li>{n}</li>" for n in notes) + "</ul></details>\n"
    return out + "</section>\n"


# ---------- the words: Decide, Compare, Appendix ----------
LEDE = ("Everything is picked: 1A 2A 3A 4A 5A, and the table comes along as a second drawing of the same narrowed list (6: yes). "
        "This page is now the reference for the first build.")

# The one open decision of round 2: a confirmation, yes or no.
Q6 = ("Confirm: the table as a second drawing of the narrowed list, in the first build?",
      "<b>Why yes:</b> the page's fact rows turned sideways: the same labels as columns, over the list you already narrowed. A new fact is a new column. "
      + P("Consistency"),
      ["<b>Yes gives up:</b> two more days in the first build, and the page is closed while the table is wide (Enter narrows it back to the list, with the page).",
       "<b>Not “not yet”:</b> leaner today, and right if the table has no real case yet. But the prototype is where you find out whether it earns its place, "
       "and a drawing cannot be sorted.",
       "<b>Also weighed:</b> a table on each type's own page. It repeats the list beside it and needs its own narrowing, so it is not drawn."])

# Picked in round 1, one line each.
ROUND1 = {
    1: ("The frame", "places, a list and the open page side by side; it opens on the tray."),
    2: ("Making a save", "a save opens as a page whose one question is why; kb offers where it fits."),
    3: ("A thing's page", "every fact is a row, with its period, lock and state beside it."),
    4: ("Looking through many things", "the same list, narrowed by type, kind and what is near. The table is decision 6."),
    5: ("Disagreements and the past", "two versions are settled on their own row; the past and the agents' view are lenses."),
}
DECIDED = [f"<b>{n} · {label(PICKS[n])}.</b> {text[0].upper() + text[1:]}" for n, (_title, text) in ROUND1.items()] + [
    "Phone and desktop share one experience, both built with Effect UI (2026-12-07).",
    "A web experience comes first, to try the experience and the graph before any phone work (2026-12-07).",
]


def decide6():
    question, why, lis = Q6
    done = PICKS.get(6)
    opts = (f'<label class="rec"><input type="radio" name="q6" value="yes"{" checked" if done == "6yes" else ""}><span><b>Yes</b>, in the first build <small>· 2 days</small></span>'
            '<span class="rv-tag">Recommended</span></label>'
            f'<label><input type="radio" name="q6" value="no"{" checked" if done == "6no" else ""}><span><b>Not yet</b>, the list only</span></label>')
    return (f'<article class="rv-q" data-q="6" data-status="{"decided" if done else "open"}">\n<h3><b>6</b>{question}</h3>\n<div class="rv-opts">{opts}</div>\n'
            f'<p class="rv-why" data-why>{why}</p>\n'
            '<details><summary>What yes gives up, and why not “not yet”</summary><ul class="rv-notes">' + "".join(f"<li>{x}</li>" for x in lis) + "</ul></details>\n</article>\n")


B, W = "best", "worst"
MATRICES = {
    1: ("The frame", ["1A", "1B", "1C"], [
        ["The tray while a save is open", ("In view", B), ("One step back", W), "A shelf of titles"],
        ["To reach the next save", ("One key", B), "A blind arrow, or back", "Find it on the shelf"],
        ["On the phone", ("Same levels, stacked", B), ("Identical", B), ("Pan and zoom; labels cut", W)],
        ["Page width at 1440", ("800 px", B), "760 px, margins empty", ("360 px beside the map", W)],
        ["Shows the graph's shape", "No", "No", ("Yes", B)],
        ["Cost", "4 days", ("3 days", B), ("8 days", W)]]),
    2: ("Making a save", ["2A", "2B", "2C"], [
        ["When the why is written", ("At the save, with room", B), "At the save, one line", ("Hours later, from memory", W)],
        ["Where it fits", ("Offered; tap to link", B), ("Typed later in the tray", W), ("Later in the tray", W)],
        ["Time per save", "About 15 seconds", "About 8 seconds", ("One tap", B)],
        ["From the phone's share menu", ("The same sheet", B), ("Needs its own screen", W), "A toast"],
        ["Cost", "2 days", ("1 day", B), ("1 day", B)]]),
    3: ("A thing's page", ["3A", "3B", "3C"], [
        ["A new type or property needs", ("Nothing: one more row", B), "Nothing: one more box line", ("Its own card", W)],
        ["A link's period", ("On the link's row", B), ("In the side box, as text", W), "On the card"],
        ["The why of a gathered thing", ("Under its row", B), "In the text", ("Hidden until opened", W)],
        ["What agents cannot see", ("A lock on that row", B), ("A lock in the side box", W), "A lock on the card"],
        ["A linked thing takes", ("A line, and its why", B), "A paragraph", ("A card of 100 px", W)],
        ["Cost", ("3 days", B), ("3 days", B), ("4 days", W)]]),
    4: ("Looking through many things", ["4A", "4B", "4C", "4D"], [
        ["A new screen to learn", ("None", B), "A table", ("A canvas", W), "Columns"],
        ["How things connect", "“Near”, as a list with the path", ("Not shown", W), ("Drawn", B), "The path you took"],
        ["Compare many of one type", "One line each", ("Column by column", B), ("No", W), "One line each"],
        ["On the phone", ("The same list", B), "Falls back to a list", ("Does not fit", W), "One column at a time"],
        ["Cost", ("2 days", B), "3 days", ("6 days", W), "4 days"]]),
    5: ("Disagreements and the past", ["5A", "5B", "5C"], [
        ["Where two versions are settled", ("On the value's own row", B), "In the log", ("In the tray, off the page", W)],
        ["The rest of the page in view", ("Yes", B), "Yes, 300 px narrower", ("No", W)],
        ["The past", ("Any day, the whole app", B), "One thing, step by step", ("One field's versions", W)],
        ["What agents see", ("The same switch", B), ("Not shown", W), ("Not shown", W)],
        ["Cost", "3 days", "3 days", ("2 days", B)]]),
    6: ("The table", ["6no", "6yes"], [
        ["What a row shows", "A title and two lines of why", ("Every fact, one column each", B)],
        ["Gaps: no why, no year, no link", "One switch at a time", ("Empty cells, at a glance", B)],
        ["Sorting", "By the day saved", ("By any column", B)],
        ["The page", ("Beside the list", B), "Closed while wide; Enter opens"],
        ["On the phone", "The list", "The list; no switch there"],
        ["Cost", ("None", B), "2 days"]]),
}


OPEN = [n for n in MATRICES if n not in PICKS]


def compare():
    out = '<section class="rv-view" id="compare">\n'
    for n in [k for k in MATRICES if k not in PICKS] + [k for k in MATRICES if k in PICKS]:
        title, cols, rows = MATRICES[n]
        if n == 1 and OPEN:
            out += "<h2>Picked in round 1</h2>\n"
        out += f'<h2>{n} · {title}{" · picked " + answer(PICKS[n]) if n in PICKS else ""}</h2>\n<div class="rv-strip" data-strip="{n}"></div>\n'
        if n == 1:
            figs = "".join(f'<figure><a href="#{vid}/phone">{fr}</a><figcaption>{vid} on the phone</figcaption></figure>'
                           for vid, fr in (("1A", ph_tray()), ("1B", ph_today()), ("1C", ph_map())))
            out += f'<div class="rv-strip phones">{figs}</div>\n'
        out += matrix(cols, rows)
    return out + "</section>\n"


def A(url, text):
    return f'<a href="{url}">{text}</a>'


APPENDIX = ('<section class="rv-view" id="appendix">\n'
            '<details><summary>Design system used</summary><ul class="rv-notes">'
            "<li>Tokens: design/tokens/kb/tokens.css and tokens.json (Linen paper, Juniper ink), generated by <code>nix run .#design-tokens</code> "
            "and never edited by hand. The kit, design/_kit/kb.css, copies those values; this page's build fails when one differs.</li>"
            "<li>kb has no screens yet, so every component in the kit is a first draft: the shell (rail, list, page), list rows, the fact row and its marks, "
            "the why block, chips, buttons, fields, the phone chrome.</li>"
            "<li>Proposed additions (NEW), to confirm when the first screen is built: a type scale (14/20 text, 15/24 for a why, 12/16 small, 18/24 and 22/28 titles; "
            "attn's viewer uses 13 px); IBM Plex Sans Arabic in the text stack; a drawn glyph set for places, types, kinds and marks; "
            "the warning hue for “changed in two places”, the info hue for “suggested”, no success colour.</li>"
            "<li>Kept from the house system: paper, not glass (no shadow, no blur, no dimmed dialog: a save is a page, not a pop-up); one ink, on the caret, "
            "the focus ring and links; the chosen row as an inverse plate; text direction per paragraph, so Arabic lines start from the right.</li>"
            "<li>Fonts are named first in the stacks, not embedded.</li></ul></details>\n"
            '<details><summary>Regions and their limits</summary><ul class="rv-notes">'
            "<li>Rail, 208 px: Save, search, four places, the lens. Nothing user-made lives there in round 1.</li>"
            "<li>List, 432 px: a title on one line, the why on two, one mark at the end. About ten rows at 900 px. Saves older than a day sit under “Since yesterday”.</li>"
            "<li>Tray: about 20. The meter fills towards 20; nothing blocks save 21.</li>"
            "<li>Page: an 800 px sheet at 1440. Label column 112 px. A mark sits at the end of the row it describes. A linked thing shows its own why under its name.</li>"
            "<li>Periods are shown as written: year, month or day, open at either end (“since Nov 2026”, “Jun to Nov 2026”).</li>"
            "<li>Phone: the four places as a bottom bar, 48 px targets, rows of at least 56 px, label column 72 px, marks wrap under the value.</li>"
            "<li>Table (decision 6): one line of 36 px per thing, about 20 at 900 px. The name keeps at least 240 px; every other cell is cut to its column. "
            "No sideways scrolling in the first build: columns past the width wait behind the +.</li></ul></details>\n"
            '<details><summary>For engineering: the prototype after the pick</summary><ul class="rv-notes">'
            "<li><b>The real core, in the page.</b> kb's model and fold packages and its writer run in the browser over the in-memory event log "
            "(<code>Writer.layer</code> over <code>EventLog.layerMemory</code>, <code>HybridClock.layer</code>, <code>Digest.layerWebCrypto</code>), with a private key made in the page "
            "(<code>PrivateKeys.fromIdentities</code> on a fresh age identity), so a why is really sealed and really opened. Segments, the store, sync, device keys and the vault stay out: "
            "they use Bun's zstd and node:fs.</li>"
            "<li><b>No real data, no real keys.</b> A seed script writes the sample graph through the writer, as the kb repo's demo script does. It lives until the tab closes.</li>"
            "<li><b>Two devices in one page.</b> Two writers over two in-memory logs stand in for the laptop and the phone; copying events between them gives real "
            "conflicts from the real fold for decision 5.</li>"
            "<li><b>Lenses are the core's own views.</b> “Now” is the owner's view (<code>openView</code>), “what agents see” is <code>shareableView</code>, “as of” is the fold over "
            "the events written up to a moment (design §5.11; K3 will serve it, the prototype folds a filtered list). Levels are judged over all events, as the design requires.</li>"
            "<li><b>Periods</b> are the <code>valid</code> property on links (K2a). The interval grammar is still open (K3): the prototype takes year, month or day with an open end, and only shows them.</li>"
            "<li><b>Nothing new in the format.</b> Relations (for, part of, at, by, runs) and properties (status, authors, year) are objects the seed defines; "
            "being in the tray is one select property; “near” is a walk of one or two links; search is a scan until K3's index.</li>"
            "<li><b>Sharing follows the fold's rules.</b> A relation or type you make is private until shared, so a link through it is private too. "
            "The seed shares the starter relations (for, part of, from, by) and leaves Venue, Tool and Host private, which is what the lock marks in the frames show.</li>"
            "<li><b>Screens</b> are Effect UI components on the DOM host: model, messages and update written once in modules that import no host "
            "(<code>Component.define(…).logic(…)</code>), the view added with <code>Html.component</code>, so the phone host can add its own view to the same logic.</li>"
            "<li><b>Before it starts:</b> kb pins effect 4.1.5 and <code>effect/ui</code> arrived in 4.2.0, so the pin moves to 4.2.x and kb's tests run again on it; "
            "and K2c (the core as a library) should land first, or the page imports the writer by file path.</li>"
            "<li><b>The table (decision 6)</b> is the list's own query drawn wide: a column per label (property or relation id) on the shown things, ordered by how many carry it; "
            "a cell is that register's value, or the linked things' names, with the view's own level, conflict and provenance for its marks. Sorting compares values, "
            "or the first linked name. No new state: the drawing is one field of the list's model.</li>"
            "<li><b>Home:</b> proposed as a package in the kb repository, built to static files. nixconf keeps these mockups and the kit.</li></ul></details>\n"
            '<details><summary>Effect UI today (checked on GitHub and npm, 2026-12-07)</summary><ul class="rv-notes">'
            f"<li>{A('https://github.com/Effect-TS/ui', 'github.com/Effect-TS/ui')} is archived (read-only; last push 2026-12-01). Its README still says experimental and not on npm.</li>"
            f"<li>The code moved into the Effect monorepo, {A('https://github.com/Effect-TS/effect/tree/main/packages/effect/src/ui', 'Effect-TS/effect, packages/effect/src/ui')}, "
            "and ships inside the <code>effect</code> package since 4.2.0 (npm: effect 4.2.1, 2026-12-06): <code>effect/ui</code> (core), <code>effect/ui/html</code> (the DOM host), "
            "<code>effect/ui/kit</code> (unstyled components: dialog, combobox, menu, tabs, virtual list, sortable, drawer, direction) and <code>effect/ui/testing</code>. "
            "Every module is marked experimental.</li>"
            f"<li>Other hosts are separate packages, on npm at 4.2.1: {A('https://github.com/Effect-TS/effect/tree/main/packages/ui/native', '@effect/ui-native')} "
            "(React Native through Fabric, without React; needs the New Architecture and Hermes, react-native 0.88 or later), @effect/ui-opentui (terminals) and @effect/ui-devtools.</li>"
            "<li>One component's logic runs on several hosts, each adding its view: "
            + A("https://github.com/Effect-TS/effect/blob/main/ai-docs/src/90_ui/12_hosts/10_sharing-logic.ts", "the monorepo's own example") + ".</li>"
            "<li>So “public preview, not on npm” is out of date: it is on npm, still experimental, and its API may change between minor versions.</li></ul></details>\n"
            '<details><summary>What Effect UI means for the phone (K2d): a decision for later</summary><ul class="rv-notes">'
            "<li><b>Decided so far (K2 revision, D1):</b> the TypeScript core runs on the phone in an embedded engine (QuickJS) under a Kotlin shell, behind a measured gate. The shell is proposed as a module of the phone apps' Gradle project.</li>"
            "<li><b>With Effect UI on the phone</b> the app is a React Native app on <code>@effect/ui-native</code>, whose engine is Hermes. The core would run in Hermes, "
            "in the same runtime as the screens, with nothing between them. D1's point, meaning written once, holds and grows: the screens' logic is shared too.</li>"
            "<li><b>What would change:</b> the gate is measured on Hermes, not QuickJS; the phone app gains Metro, a Node toolchain and a Vite pre-bundle in a build that is Nix and Gradle today, "
            "and is its own app rather than screens inside Pollen; the shell's native duties (Keystore keys, the biometric unlock, zstd, age, hashing, background sync, the share target) "
            "become native modules or stay Kotlin beside it.</li>"
            "<li><b>To check then, not assumed here:</b> whether Hermes offers WebCrypto and WebAssembly (from memory, neither is built in), which decides how hashing, age and zstd run.</li>"
            "<li><b>What stays:</b> K2a, K2b and K2c. K2c's library is what both this web prototype and a React Native app would import.</li>"
            "<li><b>Not decided here.</b> K2d in the design document is unchanged; this is a flag for the owner before K2d starts.</li></ul></details>\n"
            '<details><summary>Not in this round</summary><ul class="rv-notes">'
            "<li>Leaving with a reflection, paced inboxes and chat (sub-project 5).</li>"
            "<li>Fetching posts and pages, captions, summaries, and a model that suggests links (sub-project 4). The suggested links in the frames are sample data.</li>"
            "<li>Making types, properties and relations by hand beyond the “add a fact” row; the phone's second unlock; search results; devices and sync screens.</li></ul></details>\n"
            "</section>\n")

nav = '<a href="#decide">Decide</a><a href="#compare">Compare</a>' + "".join(
    f'<a href="#{v[0]}"{" class=" + chr(34) + "rec" + chr(34) if v[5] and v[1] not in PICKS else ""}>{label(v[0])}{" ✓" if PICKS.get(v[1]) == v[0] else ""}</a>'
    for v in VARIANTS) + '<a href="#appendix">Appendix</a>'
top = ('<header class="rv-top"><div class="rv-wrap"><div class="rv-title"><h1>kb on the web</h1>'
       f'<span>Round 2 · {str(len(OPEN)) + " decision open" if OPEN else "all decided"} · picked: {" ".join(answer(PICKS[n]) for n in sorted(PICKS))} '
       "· sample data only · design system: design/_kit/kb.css over design/tokens/kb</span></div>"
       f'<nav class="rv-nav">{nav}</nav></div></header>\n')
decide = ('<section class="rv-view" id="decide">\n' f'<p class="rv-lede">{LEDE}</p>\n' + decide6()
          + f'<details><summary>Already decided ({len(DECIDED)})</summary><ul class="rv-notes">' + "".join(f"<li>{x}</li>" for x in DECIDED) + "</ul></details>\n"
          '<div class="rv-answer"><output id="rv-answer">Pick above, then paste this in the chat</output><button id="rv-copy">Copy</button></div>\n</section>\n')
views = "".join(view(v) for v in VARIANTS)
page_html = head + "<body>\n" + top + '<main class="rv-wrap">\n' + decide + compare() + views + APPENDIX + "</main>\n" + script + "\n</body>\n</html>\n"
out = root / "design/kb-web/kb-web.html"
out.write_text(page_html)
print(out, len(page_html) // 1024, "KB")

# ---------- the chat card: the open decision, smaller. The owner asked to see the table, so its two
# pictures are stacked at the reply's full width (the skill's thumbs.py, width 720). ----------
card_tpl = (pathlib.Path(sys.argv[2]).parent / "decision-card.html").read_text()


def thumb(vid):
    return out.parent.resolve() / "thumbs" / (vid + ".png")


card = re.search(r"<style>[\s\S]*?</style>", card_tpl).group(0).replace("</style>", "  .dc-strip { grid-auto-flow: row; }\n</style>") + '\n<div class="dc">\n'
card += (f'<div class="dc-q{" dc-picked" if 6 in PICKS else ""}" data-q="6"><h3><b>6</b>{Q6[0]}</h3><div class="dc-strip">'
         f'<figure><img src="{thumb("6no")}" alt="6 no"><figcaption>List only, as picked</figcaption></figure>'
         f'<figure class="rec"><img src="{thumb("6yes")}" alt="6 yes"><figcaption>With the table</figcaption></figure></div>'
         f'<div class="dc-opts"><label><input type="radio" name="q6" value="yes"{" checked" if PICKS.get(6) == "6yes" else ""}><span><b>Yes</b>, first build <small>2 d</small></span>'
         f'<span class="dc-rec">Rec</span></label><label><input type="radio" name="q6" value="no"{" checked" if PICKS.get(6) == "6no" else ""}><span><b>Not yet</b></span></label></div>'
         "<p class=\"dc-why\">The page's fact rows turned sideways, over the list you already narrowed. <i>Consistency</i></p></div>\n")
card += ('<div class="dc-answer"><output id="dc-out">Tap your pick, then paste this as your reply</output><button id="dc-copy">Copy</button></div>\n</div>\n'
         + re.search(r"<script>[\s\S]*?</script>", card_tpl).group(0) + "\n")
(out.parent / "card.html").write_text(card)
print(out.parent / "card.html", len(card) // 1024, "KB")
