#!/usr/bin/env python3
"""Check a ui-mockups review page (skill v2) before showing it.

    python3 check.py design/<feature>/<feature>.html [design/_kit/kit.css]

Exit code 1 when a rule fails. Stdlib only. With the kit path it also checks
that the page's kit block is the kit, unedited.
"""
import html
import re
import sys

HEX = re.compile(r"#[0-9a-fA-F]{3,8}\b")
MAX_VISIBLE_WORDS = 90  # per decision, outside <details>
MAX_WHY_WORDS = 25


def words(fragment: str) -> int:
    return len(html.unescape(re.sub(r"<[^>]+>", " ", fragment)).split())


def block(src: str, name: str) -> str | None:
    m = re.search(rf"/\* {name}:start[\s\S]*?\*/([\s\S]*?)/\* {name}:end \*/", src)
    return m.group(1) if m else None


def main() -> int:
    if len(sys.argv) < 2:
        print(__doc__)
        return 2
    src = open(sys.argv[1], encoding="utf8").read()
    fails: list[str] = []
    warns: list[str] = []

    kit, review = block(src, "kit"), block(src, "review")
    if kit is None:
        fails.append("no /* kit:start */ … /* kit:end */ block: the app's design system is not in the page")
    elif len(re.findall(r"--[\w-]+\s*:", kit)) < 8:
        fails.append("kit block has fewer than 8 tokens: paste design/_kit/kit.css, not the placeholder")
    if review is None:
        fails.append("no /* review:start */ … /* review:end */ block: start from template.html")
    if kit is not None and len(sys.argv) > 2:
        norm = lambda t: re.sub(r"\s+", " ", t).strip()
        if norm(open(sys.argv[2], encoding="utf8").read()) not in norm(kit):
            fails.append(f"kit block differs from {sys.argv[2]}: edit the kit, then re-paste it")

    # Colours outside the kit and the review chrome: each is a token that was skipped.
    rest = src
    for b in (kit, review):
        if b:
            rest = rest.replace(b, "")
    rest = re.sub(r"<script[\s\S]*?</script>", "", rest)
    stray = sorted(set(HEX.findall(rest)))
    if stray:
        fails.append(f"{len(stray)} colour literals outside the kit ({', '.join(stray[:8])}…): use the kit's tokens, or add the missing token to the kit with its source")
    if re.search(r"\brgba?\(|\bhsla?\(|\boklch\(", rest):
        warns.append("rgb()/hsl()/oklch() literals outside the kit: use tokens (color-mix on a token for tints)")

    # Decide comes first and opens by default.
    views = re.findall(r'<section class="rv-view"[^>]*id="([^"]+)"', src)
    if not views or views[0] != "decide":
        fails.append('the first view must be id="decide"')
    if re.search(r'href="#all"', src):
        fails.append('no "All" tab: #all is for screenshots, not navigation')

    qs = re.findall(r'<article class="rv-q"[\s\S]*?</article>', src)
    if not qs:
        fails.append("Decide has no .rv-q decisions")
    for q in qs:
        n = (re.search(r'data-q="([^"]+)"', q) or [None, "?"])[1]
        if 'data-status="decided"' in q:
            continue
        why = re.search(r"<p[^>]*data-why[^>]*>([\s\S]*?)</p>", q)
        if "rv-tag" not in q:
            fails.append(f"decision {n}: no recommended option")
        if not why:
            fails.append(f"decision {n}: no data-why line")
        else:
            body = re.sub(r'<span class="rv-principle">[\s\S]*?</span>', "", why.group(1))
            if "rv-principle" not in why.group(1):
                fails.append(f"decision {n}: the why names no principle")
            if words(body) > MAX_WHY_WORDS + 3:  # "Why 1A:" prefix
                fails.append(f"decision {n}: why is {words(body)} words (max {MAX_WHY_WORDS})")
        visible = re.sub(r"<details[\s\S]*?</details>", "", q)
        if words(visible) > MAX_VISIBLE_WORDS:
            fails.append(f"decision {n}: {words(visible)} words visible; move detail into <details>")

    if 'class="rv-matrix"' not in src or "data-strip" not in src:
        fails.append("Compare needs the side-by-side strip (data-strip) and a criteria matrix (.rv-matrix)")
    for cell in re.findall(r"<td[^>]*>([\s\S]*?)</td>", src):
        if words(cell) > 10:
            warns.append(f'matrix cell over 10 words: "{html.unescape(re.sub(r"<[^>]+>", "", cell))[:50]}…"')

    variants = re.findall(r'<section class="rv-view"[^>]*data-decision="[^"]+"[\s\S]*?</section>', src)
    for v in variants:
        vid = (re.search(r'id="([^"]+)"', v) or [None, "?"])[1]
        if "data-key" not in v:
            fails.append(f"variant {vid}: no frame marked data-key for Compare")
        loose = re.sub(r"<details[\s\S]*?</details>", "", re.sub(r'<div class="rv-frame"[\s\S]*?</div>\s*</div>', "", v))
        if words(loose) > 60:
            warns.append(f"variant {vid}: {words(loose)} words outside frames and <details>")

    if re.search(r"\b[PF]\d+(\.\d+)?\b", re.sub(r"<(script|style)[\s\S]*?</\1>", "", src)):
        warns.append("audit codes (P1.2, F7…) in the page: say the thing, not its code")
    if re.search(r'(src|href)="(?!#|data:|https?:)[^"]+"', src):
        fails.append("relative src/href: the page must be one self-contained file")

    for w in warns:
        print("warn:", w)
    for f in fails:
        print("FAIL:", f)
    print(f"{len(qs)} decisions, {len(variants)} variants, {src.count('<details')} collapsed blocks, {len(src) // 1024} KB")
    return 1 if fails else 0


if __name__ == "__main__":
    sys.exit(main())
