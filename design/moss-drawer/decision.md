# Moss drawer and gestures: decision (2026-12-06)

Reference page: `design/moss-drawer/moss-drawer.html` (round 4; Moss's decisions 1–9
are in `design/moss/decision.md`). Picked by the user: `10A 11A 12A 13A 14B`, all
as recommended.

Settled from the request itself (no pick needed):

- Swipe up anywhere on home opens the drawer. It follows the finger and settles with
  a spring; Android's reduced-motion setting (animator scale 0) makes it a cut.
- Swipe down anywhere on home opens the notification shade.
- On home and in the drawer only the name is the tap target; the rest of each line
  takes swipes and drawn shapes.
- Drawn shapes, double tap to lock and long press for Settings stay. A straight
  vertical stroke now reads as a swipe, so it can't be recorded as a shape.

## Decisions

10. **10A Top drawer.** Search field at the top, keyboard up, A–Z list of apps below
    it; typing filters it (best match first, inverted; Go opens it); scrolling the
    list hides the keyboard; swipe down at the top of the list, Back or Home closes
    it. The type box leaves home.
    - *Rejected:* 10B Bottom drawer (the box stays on home and its strip stops taking
      gestures).
11. **11A Tap a hint** for devices (or type `dev`). The pull-down that opened the
    device sheet is gone: swipe down means notifications everywhere.
    - *Rejected:* 11B Pull on hints (the same swipe doing two things by start point).
12. **12A Two-finger slide** for brightness: two fingers up or down anywhere on home;
    a thin rail on the end edge only while sliding; a fast flick up goes to max (a
    tick); two-finger double tap gives back auto-brightness. A `sun` command (max,
    again to restore) can be bound to a drawn shape. Needs "Modify system settings"
    once.
    - *Rejected:* 12B Sun shape alone (blind drawing misses; max or back only),
      12C Hold and slide (moves Settings off long press; slow when you can't see).
13. **13A Apps first.** Settings → "Search shows": Apps (always), App shortcuts,
    Devices, Commands, Remote actions, each with a one-line explanation; only Apps on
    by default. Moss's own words (`help`, `apps`, `dev`, `n`, `sun`, `moss`) always
    work. The A–Z list is apps only.
    - *Rejected:* 13B All on.
14. **14B Try KeePass and file search** after the drawer, each behind its own switch
    (off by default):
    - Files: names in folders you pick (Android's folder picker, so no "All files
      access"); a result opens in the default app.
    - KeePass: `kp <words>` hands the search to KeePassDX if it accepts one; Moss
      never holds the vault or its password.
    - *Rejected:* 14A Park both.

## Open

- HyperOS: whether `expandNotificationsPanel` and the system brightness range behave
  as on AOSP; checked on the phone.

## Tokens

None new in the app's palette. Page-only helpers (settings switch, brightness rail)
map to existing roles: inverse surface for "on", ink for the rail's level.
