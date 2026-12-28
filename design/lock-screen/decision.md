# Lock screen: decision

Picked by the owner on 2026-12-28 (round 1). Page: `design/lock-screen/lock-screen.html`.

| # | Question | Pick |
|---|---|---|
| 1 | What it tells you when you come back | **1A While you were away** |
| 2 | Names on hazel in public | **2B Names at home, counts elsewhere** |
| 3 | What is playing in the corner | **Yes** |
| 4 | Updates while locked | **4A Live, keeps the disc** (hyprlock) |

## What gets built

- The disc stays: opaque `surface` circle, 240 px, outline ring, clock at
  `type.size.display`, date below. Typing shows dots under the date; wrong
  password turns the ring `error`, caps lock `warning`, as today.
- **Ledger plate**, bottom left, 420 px: "Since you locked at HH:MM · N min",
  then at most 6 rows: things waiting for you first (warning colour), then
  newest first: agents finished, builds finished, new mail, files synced.
  A faint footer: "N agents still working". Nothing happened: "Nothing new".
- **Corner plate**, bottom right, 280 px: battery with time left (hidden on
  AC-only hosts), the phone's battery (kdeconnect), what is playing
  (title · artist, position; hidden when nothing plays).
- **Names** (agent project, mail senders) only while a trusted network is up
  (`/run/trusted-networks`); otherwise counts ("1 agent waiting for you").
- Live: hyprlock labels refresh from one script every few seconds.
- Plates take the panel tokens (surface, 1 px outline-variant, radius.panel,
  padding 12) and palette colours from the theme state, light and dark.

## Owner direction (2026-12-28, after the pick)

- More aesthetic, not noisy; a place to try new ideas.
- Every piece toggleable in config (`preferences.lockScreen.*`), calm defaults.
- A plate with nothing to say is not drawn (this replaces the "Nothing new" state).
- Each widget is a self-contained entry, so a new idea is one entry plus one toggle.

## Rejected

- 1B Status board: seven equal cards; what needs you doesn't stand out.
- 1C Day page: answers "how was my day", not "what needs me now".
- 1D One line: finished work and mail stay invisible until you unlock.
- 2A Counts only: at your own desk you'd unlock to learn which agent.
- 2C Names always: senders and work projects readable by passers-by.
- 4B gtklock: a login form, not the desktop's disc.
- 4C Picture at lock time: frozen at the lock, which makes 1A pointless.

## Open

- Mail and sync sources: only what is already on the desktop (imapnotify
  counts, Syncthing events); anything missing shows nothing, not an error.

## NEW tokens / components

- `.lock-plate` (panel tokens on the lock screen); no new colour tokens.
