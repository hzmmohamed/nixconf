# Greenhouse: decision (2026-12-11)

Reference page: `design/greenhouse/greenhouse.html` (round 1, built by `build.py`).
Picked by the user: `1B 2C 3C 4:yes`.

## Decisions

1. **1B Night garden.** Dark Linen ground with a soft Chlorophyll glow at the bottom, no
   header bar, bare rounded art (14 px), section titles in letter-spaced small caps. On the
   TV only the focused card shows its title; it lifts (scale 1.06) with an ink ring and glow.
   Phone and laptop keep titles under every card. Pill tabs; pill buttons on the sign-in page.
   - *Rejected:* 1A Glasshouse (a light ground glares on the TV at night), 1C Herbarium
     (light too, and a second embedded serif font on the TV).
2. **2C Leaf-play.** A filled leaf with a play cut-out beside a sans wordmark "Greenhouse";
   in the header of every page, large on the sign-in page, and as the icon (TV app, favicon).
   - *Rejected:* 2A Glasshouse (mullions blur below 24 px), 2B Sprout (the seedling alone
     says nothing about films).
3. **3C CSS + patched web + rebuilt TV app.** Server branding (Custom CSS with the mark
   inline, login disclaimer, server name), a patched jellyfin-web (title, favicon, icons,
   manifest, logo images), and jellyfin-tizen rebuilt from it with the Greenhouse name and
   icon. Cost accepted: the TV app is rebuilt and sideloaded after each Jellyfin update.
   - *Rejected:* 3A alone (the TV row, tab and install icon keep saying Jellyfin), 3B alone
     (the TV keeps its own bundled copy).
4. **Yes: Chlorophyll ink.** `inks.greenhouse = linenInk "#1d7550" "#7fd3a3"` and a
   `greenhouse` design-tokens target.
   - *Rejected:* reusing Grove's Leaf (it is the success green).

## Taken from other variants

None. The login disclaimer copy from the page is kept: "Grown at home on butternut. New
here? Ask the gardener for a seat."

## Open

- Whether jellyfin-tizen applies the server's Custom CSS: check on the TV. The rebuilt TV
  app bundles the patched web, so the mark and name show either way; the colours need the CSS.
- The splash-screen branding image is not used.

## Tokens added

`inks.greenhouse` (theme.nix), target `greenhouse` in `modules/packages/design-tokens.nix`
→ `design/tokens/greenhouse/tokens.{css,json}`. Poster stand-ins and `--jf-*` stay mockup-only.
