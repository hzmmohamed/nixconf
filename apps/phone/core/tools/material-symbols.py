"""Vendor Material Symbols Rounded icons into :core's drawables.

    python3 apps/phone/core/tools/material-symbols.py            # every icon in ICONS
    python3 apps/phone/core/tools/material-symbols.py mic stop   # just these

Fetches Google's own VectorDrawable files (weight 400, fill 0, grade 0, 24 dp)
from google/material-design-icons at a pinned commit and writes them as
core/src/main/res/drawable/ic_<name>.xml, minus the AppCompat-only
`?attr/colorControlNormal` tint (callers tint: Compose's Icon, notification
small icons). Google's own `autoMirrored` marks (back, chevron, ...) are kept.
An entry `file=symbol` names the drawable apart from its symbol (place=location_on).
Apache-2.0: the licence ships in the APK as assets/licenses/
Material-Symbols-LICENSE.txt. Icon list: docs/plans/2026-11-29-grove-design-
system.md section 5. Stdlib + curl; needs the network.
"""

import os
import re
import subprocess
import sys

COMMIT = "10ecc14790612ca8fd164e3f4ffe9c16fc50d5b7"
BASE = f"https://raw.githubusercontent.com/google/material-design-icons/{COMMIT}"

ICONS = """
mic mic_off stop play_arrow pause replay_10 forward_10 arrow_back close edit more_vert tune
search check chevron_right expand_more calendar_today schedule key lock visibility_off
notifications notifications_off ios_share headphones smartphone cloud cloud_off image add
graphic_eq chat delete warning info history calendar_view_week drag_indicator list
photo_camera photo_library flash_on flash_off flash_auto refresh no_photography broken_image
description stacks airplanemode_active wifi wifi_off bedtime
person place=location_on event label flag hourglass chevron_left
""".split()

MAIN = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "src", "main")


def fetch(path):
    # curl, not urllib: urllib waits out every unreachable IPv6 address first.
    return subprocess.run(["curl", "-sfL", f"{BASE}/{path}"], check=True, capture_output=True, text=True).stdout


def vendor(entry):
    file, _, name = entry.partition("=")
    name = name or file
    xml = fetch(f"symbols/android/{name}/materialsymbolsrounded/{name}_24px.xml")
    xml = re.sub(r'\s+android:tint="\?attr/colorControlNormal"', "", xml)
    comment = (f"<!-- Material Symbols Rounded \"{name}\" (wght 400, fill 0, 24 dp), Apache-2.0,\n"
               f"     google/material-design-icons@{COMMIT[:12]}; vendored by\n"
               f"     core/tools/material-symbols.py. -->\n")
    xml = comment + xml.strip() + "\n"
    with open(os.path.join(MAIN, "res", "drawable", f"ic_{file}.xml"), "w") as f:
        f.write(xml)
    print(f"ic_{file}.xml")


def main(names):
    os.makedirs(os.path.join(MAIN, "res", "drawable"), exist_ok=True)
    for name in names or ICONS:
        vendor(name)
    os.makedirs(os.path.join(MAIN, "assets", "licenses"), exist_ok=True)
    with open(os.path.join(MAIN, "assets", "licenses", "Material-Symbols-LICENSE.txt"), "w") as f:
        f.write(fetch("LICENSE"))


if __name__ == "__main__":
    main(sys.argv[1:])
