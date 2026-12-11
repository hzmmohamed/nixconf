"""Greenhouse: butternut's Jellyfin, re-dressed (design/greenhouse, decisions 1B 2C 3C 4:yes).

Build-time helper for modules/packages/greenhouse.nix. Stdlib only; colours come from
design/tokens/greenhouse/tokens.json (Linen + the Chlorophyll ink), never typed here.

  svg      <tokens.json> <outdir>                    the mark as SVG sources (rendered to PNG by resvg)
  ico      <out.ico> <png>...                        a favicon holding the given PNGs
  css      <tokens.json> <art dir> <font400> <font600> <out.css>
                                                     the server's Custom CSS (Night garden, 1B)
  patch-web <web dir> <art dir> <tokens.json>        rebrand a copied jellyfin-web dist in place
  tizen    <web dir> <tizen src> <art dir> <outdir>  the jellyfin-tizen app tree (what its gulpfile
                                                     does), named Greenhouse, from the patched web

Every patch target must be found exactly where expected; a jellyfin-web or jellyfin-tizen
release that moves one fails the build instead of shipping a half-branded client.
"""

import base64
import glob
import json
import os
import re
import shutil
import struct
import sys
import urllib.parse

NAME = "Greenhouse"
DESCRIPTION = "Films and shows, grown at home"
# The mark (2C Leaf-play), 40x40: a leaf; the play triangle is a hole in it.
LEAF = "M4 36C4 16 16 4 36 4c0 20-12 32-32 32z"
PLAY = "M16.5 13.5l11 7-11 7z"
# A package id is 10 alphanumerics: the app installs beside a stock Jellyfin app.
TIZEN_PACKAGE = "Greenhouse"
TIZEN_APP_ID = f"{TIZEN_PACKAGE}.{NAME}"


def die(msg):
    sys.exit(f"greenhouse: {msg}")


def tokens(path):
    with open(path, encoding="utf-8") as f:
        t = json.load(f)
    return t["light"], t["dark"]


def rgb(hexa):
    h = hexa.lstrip("#")
    return tuple(int(h[i : i + 2], 16) for i in (0, 2, 4))


def rgba(hexa, a):
    r, g, b = rgb(hexa)
    return f"rgba({r},{g},{b},{a})"


def mix(a, b, t):
    """a with t of b, as hex."""
    ra, rb = rgb(a), rgb(b)
    return "#" + "".join(f"{round(x + (y - x) * t):02x}" for x, y in zip(ra, rb))


def write(path, data):
    mode = "wb" if isinstance(data, bytes) else "w"
    with open(path, mode, **({} if mode == "wb" else {"encoding": "utf-8"})) as f:
        f.write(data)


# ---------- svg ----------


def mark_svg(ink):
    return (
        '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 40 40">'
        f'<path fill="{ink}" fill-rule="evenodd" d="{LEAF}{PLAY}"/></svg>'
    )


def tile_svg(ground, leaf):
    # The leaf at 62% of the tile, centred; the play hole shows the tile.
    return (
        '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 40 40">'
        f'<rect width="40" height="40" rx="8.8" fill="{ground}"/>'
        f'<g transform="translate(7.6 7.6) scale(0.62)"><path fill="{leaf}" fill-rule="evenodd" d="{LEAF}{PLAY}"/></g></svg>'
    )


def banner_svg(ink, text):
    # jellyfin-web's banner size (1302x378): the mark, then the wordmark.
    return (
        '<svg xmlns="http://www.w3.org/2000/svg" width="1302" height="378" viewBox="0 0 1302 378">'
        f'<g transform="translate(30 54) scale(6.75)"><path fill="{ink}" fill-rule="evenodd" d="{LEAF}{PLAY}"/></g>'
        f'<text x="345" y="242" font-family="IBM Plex Sans Arabic" font-weight="600" font-size="150" fill="{text}">{NAME}</text></svg>'
    )


def cmd_svg(tok, outdir):
    light, dark = tokens(tok)
    os.makedirs(outdir, exist_ok=True)
    # Dark ground (the Night garden and jellyfin's dark theme): the dark-mode ink.
    write(f"{outdir}/mark.svg", mark_svg(dark["accent"]))
    # App icons sit on unknown grounds (TV row, tabs): the light-mode ink tile.
    write(f"{outdir}/tile.svg", tile_svg(light["accent"], light["onAccent"]))
    # banner-light = light letters for dark grounds; banner-dark the reverse.
    write(f"{outdir}/banner-light.svg", banner_svg(dark["accent"], dark["fg"]))
    write(f"{outdir}/banner-dark.svg", banner_svg(light["accent"], light["fg"]))


# ---------- ico ----------


def cmd_ico(out, pngs):
    blobs = []
    for p in pngs:
        with open(p, "rb") as f:
            data = f.read()
        w, h = struct.unpack(">II", data[16:24])
        blobs.append((w, h, data))
    head = struct.pack("<HHH", 0, 1, len(blobs))
    offset = 6 + 16 * len(blobs)
    entries, body = b"", b""
    for w, h, data in blobs:
        entries += struct.pack("<BBBBHHII", w % 256, h % 256, 0, 0, 1, 32, len(data), offset + len(body))
        body += data
    write(out, head + entries + body)


# ---------- css ----------


def data_uri(path, mime):
    with open(path, "rb") as f:
        return f"data:{mime};base64," + base64.b64encode(f.read()).decode()


def svg_uri(svg):
    return "data:image/svg+xml," + urllib.parse.quote(svg, safe=" =:/;,'\"")


def css(light, dark, banner_png, font400, font600):
    d = dark
    ink, on_ink = d["accent"], d["onAccent"]
    channel = " ".join(str(c) for c in rgb(ink))
    paper_channel = " ".join(str(c) for c in rgb(d["surfaceContainerLow"]))
    v = {
        "background-default": d["surface"],
        "background-paper": d["surfaceContainerLow"],
        "background-paperChannel": paper_channel,
        # The soft glow at the foot of every page.
        "background-defaultImage": f"radial-gradient(120% 60% at 50% 110%, {rgba(ink, 0.16)}, {rgba(ink, 0)} 70%)",
        "AppBar-defaultBg": d["surface"],
        "AppBar-gradient": "none",
        "AppBar-transparentBg": rgba(d["surface"], 0.6),
        "text-primary": d["fg"],
        "text-secondary": d["fgMuted"],
        "primary-main": ink,
        "primary-mainChannel": channel,
        "primary-dark": mix(ink, d["surface"], 0.2),
        "primary-contrastText": on_ink,
        "secondary-main": ink,
        "secondary-contrastText": on_ink,
        "divider": d["hairline"],
        "FilledInput-bg": d["surfaceContainer"],
        "FilledInput-borderColor": d["surfaceContainer"],
        "error-main": d["error"],
        "error-light": d["error"],
        "error-contrastText": d["onError"],
        "action-hover": rgba(d["fg"], 0.08),
        "action-focus": rgba(d["fg"], 0.12),
        "SnackbarContent-bg": d["inverseSurface"],
        "SnackbarContent-color": d["onInverseSurface"],
        "Alert-infoFilledBg": d["info"],
        "Alert-infoFilledColor": d["onInfo"],
    }
    root = "".join(f"--jf-palette-{k}:{val}!important;" for k, val in v.items())
    banner = data_uri(banner_png, "image/png")
    leaf = svg_uri(mark_svg(ink))
    # Fireflies on the sign-in page: still dots of ink, no motion.
    flies = ",".join(
        f"radial-gradient(circle at {x}% {y}%, {rgba(ink, a)} 0, {rgba(ink, a)} {r}em, {rgba(ink, 0)} {r + 0.08:.2f}em)"
        for x, y, r, a in [(16, 76, 0.22, 0.6), (22, 65, 0.14, 0.5), (81, 70, 0.2, 0.55), (86, 82, 0.12, 0.45), (74, 86, 0.16, 0.5), (11, 88, 0.12, 0.4)]
    )
    return f"""/* Greenhouse (design/greenhouse: 1B Night garden, 2C Leaf-play). Generated by
   modules/packages/greenhouse from design/tokens/greenhouse; do not edit by hand.
   Written for old Chromium (the Samsung TV's): no color-mix, no :is, no :has. */
@font-face{{font-family:"Greenhouse Plex";font-style:normal;font-weight:400;font-display:swap;src:url({data_uri(font400, "font/woff2")}) format("woff2")}}
@font-face{{font-family:"Greenhouse Plex";font-style:normal;font-weight:600;font-display:swap;src:url({data_uri(font600, "font/woff2")}) format("woff2")}}
:root{{{root}--jf-card-borderRadius:.6em!important;color-scheme:dark}}
html,body{{font-family:"Greenhouse Plex","Noto Sans",sans-serif!important}}
html,.backgroundContainer{{background-color:{d["surface"]}}}
/* the mark: header (banner) and, in the TV layout, the leaf alone */
.pageTitleWithDefaultLogo{{background-image:url({banner})!important}}
.layout-tv .pageTitleWithDefaultLogo{{background-image:url("{leaf}")!important}}
/* section titles: letter-spaced small caps */
.sectionTitle{{text-transform:uppercase;letter-spacing:.14em;font-weight:600;font-size:.95em;color:{d["fgMuted"]}}}
/* pill tabs, pill buttons */
.emby-tab-button{{border-radius:999px;padding-left:1.1em;padding-right:1.1em}}
.emby-tab-button-active{{background:{d["surfaceContainer"]};color:{ink}!important}}
.button-submit,.raised{{border-radius:999px}}
/* the focused card lifts with an ink ring and glow */
.card.show-focus:focus .cardBox.visualCardBox,.card.show-focus:focus .cardBox:not(.visualCardBox) .cardScalable{{box-shadow:0 0 0 .18em {ink},0 0 1.6em {rgba(ink, 0.45)}}}
/* TV home: only the focused card shows its title */
.layout-tv #indexPage .card:not(:focus) .cardFooter{{visibility:hidden}}
/* progress: a rounded ink line on a dark track */
.itemProgressBar{{border-radius:999px;overflow:hidden;background:{rgba(d["surface"], 0.55)}}}
.itemProgressBarForeground{{border-radius:999px}}
/* sign-in: the mark above the form, fireflies, the note below */
#loginPage{{background-image:{flies};background-repeat:no-repeat}}
#loginPage::before{{content:"";display:block;height:5em;max-width:24em;margin:2.5em auto 0;background:url({banner}) center/contain no-repeat}}
.loginDisclaimer{{color:{d["fgMuted"]};font-size:.9em;line-height:1.5}}
"""


def cmd_css(tok, art, font400, font600, out):
    light, dark = tokens(tok)
    write(out, css(light, dark, f"{art}/banner-light.png", font400, font600))


# ---------- patch-web ----------


def replace_file(dst, src):
    if os.path.lexists(dst):
        os.remove(dst)  # the copy may be a symlink into the store
    shutil.copyfile(src, dst)
    os.chmod(dst, 0o644)


def one(pattern):
    hits = sorted(glob.glob(pattern))
    if not hits:
        die(f"patch target vanished: {pattern}")
    return hits


def rewrite(path, fn):
    with open(path, encoding="utf-8") as f:
        old = f.read()
    new = fn(old)
    if os.path.lexists(path):
        os.remove(path)
    write(path, new)


def sub_exact(text, pattern, repl, what, count=1):
    new, n = re.subn(pattern, repl, text)
    if n != count:
        die(f"{what}: expected {count} match(es) of {pattern!r}, found {n}")
    return new


def cmd_patch_web(web, art, tok):
    light, dark = tokens(tok)
    images = {
        "banner-light.*.png": "banner-light.png",
        "banner-dark.*.png": "banner-dark.png",
        "icon-transparent.*.png": "mark-536.png",
        "notificationicon.*.png": "mark-440.png",
        "touchicon.*.png": "tile-180.png",
        "touchicon144.*.png": "tile-144.png",
        "favicon.*.ico": "favicon.ico",
        "favicons/touchicon.png": "tile-180.png",
        "favicons/touchicon72.png": "tile-72.png",
        "favicons/touchicon114.png": "tile-114.png",
        "favicons/touchicon144.png": "tile-144.png",
        "favicons/touchicon512.png": "tile-512.png",
    }
    for pattern, src in images.items():
        for dst in one(f"{web}/{pattern}"):
            replace_file(dst, f"{art}/{src}")

    def index(t):
        t = sub_exact(t, r"<title>Jellyfin</title>", f"<title>{NAME}</title>", "index.html title")
        return sub_exact(t, r'name="application-name" content="Jellyfin"', f'name="application-name" content="{NAME}"', "index.html application-name")

    rewrite(f"{web}/index.html", index)

    def manifest(t):
        m = json.loads(t)
        if m.get("name") != "Jellyfin":
            die("manifest.json: name is not Jellyfin any more")
        m.update(name=NAME, short_name=NAME, description=DESCRIPTION, theme_color=dark["surface"], background_color=dark["surface"])
        return json.dumps(m, indent=4, ensure_ascii=False) + "\n"

    rewrite(f"{web}/manifest.json", manifest)

    # The default document title (LibraryMenu): `<var>="Jellyfin"` in the chunk that sets
    # `document.title=e||<var>`. One chunk, one match.
    chunks = [p for p in glob.glob(f"{web}/*.js") if "document.title=e||" in open(p, encoding="utf-8", errors="replace").read()]
    if len(chunks) != 1:
        die(f"default title: expected one chunk setting document.title=e||…, found {len(chunks)}")
    rewrite(chunks[0], lambda t: sub_exact(t, r'(?<=[,\s])([A-Za-z_$][\w$]*)="Jellyfin"(?=,)', rf'\1="{NAME}"', "default title"))


# ---------- tizen ----------


def cmd_tizen(web, src, art, out):
    """What jellyfin-tizen's gulpfile does (copy the web client into www/, inject the
    Tizen scripts into index.html), then name and icon it Greenhouse."""
    os.makedirs(out)
    for f in ("tizen.js", "index.html", "config.xml"):
        if not os.path.exists(f"{src}/{f}"):
            die(f"jellyfin-tizen: {f} vanished")
    shutil.copytree(web, f"{out}/www", symlinks=False, ignore=shutil.ignore_patterns("index.html"))
    for d, _, files in os.walk(out):  # store modes are read-only
        os.chmod(d, 0o755)
        for f in files:
            os.chmod(f"{d}/{f}", 0o644)
    with open(f"{web}/index.html", encoding="utf-8") as f:
        html = f.read()
    csp = "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src * 'self' 'unsafe-inline' 'unsafe-eval' data: gap: file: filesystem: ws: wss:;\">"
    html = sub_exact(html, r"</head>", csp + "</head>", "tizen index.html head")
    main = re.search(r"<script[^>]*src=\"main[^\"]*\"[^>]*>", html)
    if not main:
        die("tizen index.html: no main bundle script")
    tag = main.group(0)
    deferred = tag if " defer" in tag else tag.replace("<script", "<script defer", 1)
    inject = '<script src="$WEBAPIS/webapis/webapis.js"></script><script>window.appMode=\'cordova\';</script><script src="../tizen.js" defer></script>'
    html = html.replace(tag, inject + deferred, 1)
    write(f"{out}/www/index.html", html)
    shutil.copyfile(f"{src}/tizen.js", f"{out}/tizen.js")
    shutil.copyfile(f"{src}/index.html", f"{out}/index.html")
    shutil.copyfile(f"{art}/tile-512.png", f"{out}/icon.png")

    with open(f"{src}/config.xml", encoding="utf-8") as f:
        conf = f.read()
    conf = sub_exact(conf, r'id="http://jellyfin\.org/Jellyfin"', 'id="http://greenhouse.home.arpa/Greenhouse"', "config.xml widget id")
    conf = sub_exact(conf, r'<tizen:application id="[^"]+" package="[^"]+"', f'<tizen:application id="{TIZEN_APP_ID}" package="{TIZEN_PACKAGE}"', "config.xml application")
    conf = sub_exact(conf, r"<name>Jellyfin</name>", f"<name>{NAME}</name>", "config.xml name")
    conf = sub_exact(conf, r'<icon src="[^"]+"/>', '<icon src="icon.png"/>', "config.xml icon")
    write(f"{out}/config.xml", conf)


def main(argv):
    if len(argv) < 2:
        die(__doc__)
    cmd, args = argv[1], argv[2:]
    if cmd == "svg":
        cmd_svg(*args)
    elif cmd == "ico":
        cmd_ico(args[0], args[1:])
    elif cmd == "css":
        cmd_css(*args)
    elif cmd == "patch-web":
        cmd_patch_web(*args)
    elif cmd == "tizen":
        cmd_tizen(*args)
    else:
        die(f"unknown command {cmd}")


if __name__ == "__main__":
    main(sys.argv)
