# Moss: a home-screen launcher for the phone (design, 2026-12-06)

Status: picks taken (`design/moss/decision.md`, review page
`design/moss/moss.html`); this document awaits the user's approval.
Brief: the data-usage thread, on the user's behalf (2026-12-06).

## 1. Intent

The phone is a Xiaomi on **HyperOS**. Its quick settings are small bubbles and
toggles, too small for the status the user wants at a glance (the Pollen route
tile, data-usage decision 8B, isn't enough). Rather than design around HyperOS,
the user wants their own **home screen**: a personal "shell" for the phone,
minimalist like Olauncher but more functional and tailored to their setup.

It carries the desktop's habits to the phone:
- **Typing is the main way in**, as on the desktop launcher (vicinae, Super+Space):
  one box for apps, hosts and commands, with short aliases ranked first.
- **Status only when it matters**, the waybar rule ("hidden until relevant"):
  quiet text hints, not widgets.
- **One ink on paper**: the phone apps' paper system (Grove's), with Moss's own ink.

Success: the user presses home, sees at once whether anything needs them
(data, tailnet, butternut, agents), and reaches any app, host or command in a
few keystrokes or one drawn letter.

## 2. Goals, non-goals, anti-goals

Goals
- Default home app (`CATEGORY_HOME`) on the user's phone.
- Type-to-open over apps, commands and hosts; favourites while the query is empty.
- Drawn-shape gestures bound to apps or commands, unlimited, user-recorded.
- Hints (§5.3) that appear only when they matter, refreshed when home is shown.
- A pull-down sheet with every device's status, fine ones too.
- Quick actions as typed commands (§5.4), including one-tap SSH in Termux.

Non-goals
- Widgets, icons, app drawer grid, folders, themes. (Wallpapers: amended in round 3, §11.)
- A notification centre or replacing HyperOS's notification shade.
- Background polling, foreground services, or work that runs while home is hidden.
- Remote control of hosts that needs new privileged endpoints (`caffeine b`,
  `server b`, `fern up`) in v1: listed as later.
- Publishing to a store; other users' phones.

Anti-goals (a failure even if it works)
- A busy home: anything shown when nothing needs attention, beyond the day
  clock, the favourites and today's GB.
- Status shown in a colour that means something else (orange is always warning).
- Reading or summarising the user's real usage data with a commercial model, or
  in tests (fixtures only).
- Copying Olauncher code (GPL-3.0).

## 3. Constraints

- **HyperOS and third-party launchers.** With any non-stock launcher as default,
  HyperOS turns off full-screen gesture navigation ("Can't use full screen
  gestures with third party launchers") and falls back to three buttons.
  **Decided: Moss is the home app and the phone uses three-button navigation.**
  Consequence: the screen edges belong to Moss (no system back-swipe zones); the
  bottom 48 dp is the nav bar. The Second Space workaround (set Moss default, turn
  on Second Space, choose Gestures there, switch back; recents swipe still broken
  without Fluid Navigation Gestures) is documented for the user as optional, not
  designed for.
- **HyperOS power management.** Moss does nothing in the background, so
  autostart and battery saver don't affect its function. The user should still
  set Moss's battery saver to "No restrictions" and lock it in recents so HyperOS
  doesn't kill the home process (a cold home start shows blank for a moment).
  Paste-ready steps go in the user-actions list.
- **Network reach.** Butternut's `GET /routes` (port 8193,
  `preferences.data-usage.routesPort`) and battery (`:7655/battery`,
  battery-notify) answer on trusted networks only, reached over MagicDNS
  (`butternut.tail1a9f7c.ts.net`), as Pollen's `RouteClient` does. Off the tailnet,
  hints fall back to "unknown" states (§5.3), never errors on the home screen.
- **Personal data.** `gb_today` is usage data: fixtures in tests and mockups only;
  never read `/var/lib/data-usage` or real `/routes` output while developing.
- **Termux.** Commands run through Termux's `RUN_COMMAND` intent: Moss declares
  `com.termux.permission.RUN_COMMAND` (a runtime "dangerous" permission the user
  grants), and the user sets `allow-external-apps = true` in
  `~/.termux/termux.properties` (Termux ≥ 0.109). Only the user can do both.
- **Repo.** A new Gradle module in `apps/phone/` beside Pollen (`app/`), Grove,
  Prune and `core/`; build and JVM tests with `nix run .#phone-app -- test`
  (butternut only) and on GitHub Actions (`.github/workflows/phone.yml`, one alpha
  APK per branch). The workflow file change needs the user to merge (the agent
  token lacks the workflow scope).
- **Licence.** Olauncher is GPL-3.0; Moss is an original implementation.

## 4. Approaches considered

How the launcher gets its status data:

- **A. Pull on show, from what hosts already serve (picked).** Each time home
  becomes visible (`onResume`, at most every 30 s), fetch `/routes` and
  `/battery` from butternut in parallel with a short timeout; read local state
  (VPN up, Syncthing-Fork's local API) directly. Add two small fields/endpoints on
  the host side (§6). Cheap, no background work, survives HyperOS's process killing.
- **B. A status aggregator on butternut** serving one `/phone` JSON for every
  host. One request, but a new service with its own failure mode, and it hides
  per-host reachability (butternut down = everything unknown).
- **C. Push (ntfy / FCM-free notifications) into a local cache.** Fresh even
  before home is shown, but needs a background listener HyperOS will kill, and
  contradicts the "no refresh loops" decision (data-usage 8A rejected).

Picked A: it matches the "refresh on home press" decision and needs no
background work. B can come later if the fetch count grows.

How to build the gesture recogniser: an original $1/$P-style point-cloud
recogniser (unistroke, resampled to 64 points, rotation-invariant off so "N" and
"Z" differ) over Android's deprecated `GestureLibrary`. Templates are recorded in
settings, two samples per gesture. Left to the builder: thresholds.

## 5. The design

The review page (`design/moss/moss.html`, views 1D, 2B, 3A, 4A, 5A) is the visual
reference; where page and text disagree, the page wins on layout, this text on rules.

### 5.1 Home (1D + 2B)

Top to bottom, inside the system bars:
- **Top band**: at the start edge, a **day clock** (time, headline 32 sp, plus a
  short date, body 14 sp muted) **only during set hours** (setting; default
  09:00–17:00 on the user's workdays, days chosen in settings). At the end edge,
  the **hint stack**: one hint per line, end-aligned (§5.3).
- **Middle**: empty, the gesture canvas (§5.5), for drawing only.
- **Touch zones** (agent's call, from the builder check): a pull down that
  *starts in the top band* (clock/hints) opens the device sheet (§5.6); a swipe
  up that *starts on the favourites or the type box* opens typing; strokes that
  start in the middle are always gestures. Three-button navigation leaves the
  edges free, so no zone fights the system.
- **Favourites**: up to six app or command names, 24 sp, no icons, left-aligned,
  touch target 48 dp. Tap opens; long-press offers remove / move.
- **Type box** at the bottom (56 dp, hairline at rest). Tap or swipe up: the box
  takes focus (2 dp ink ring), the IME opens, and results appear above the box.

Back on home (pressing home while home shows) clears the query and closes the IME.

### 5.2 Search

One ranked list over three kinds of entry, built when the query changes:
- **Apps**: launchable activities (`queryIntentActivities` with
  `CATEGORY_LAUNCHER`; refreshed on package add/remove broadcasts).
- **Commands**: the built-in actions of §5.4, each with a short alias.
- **Hosts**: the fleet (§5.6); choosing one opens its sheet row.

Ranking: exact alias match first; then prefix match on a word; then subsequence
match (vicinae-like), ties broken by frecency (launch count with a decay, kept
locally). Matched letters in ink. The bottom result (nearest the thumb) is
selected (inverse plate) and opens on the IME's Go. Each row shows a faint kind
word (app / Termux / device / web) and the alias chip if any. Hidden apps: a
per-app "hide" in long-press, reversible from settings.

### 5.3 Hints

Shown only when they matter; text only, hue-fixed: muted = informative,
`warning` = costs or needs you, `error` = failure. Order is fixed (a hint
appearing never reorders the others). **At most three** (amended by
`design/moss-ambient` decision 22): when more apply, every error shows, then
warnings, then muted ones up to three, still in this order, and a last muted
line `+N more` opens the device sheet, where everything is. Refreshed on home show (§4 A). A failed
fetch keeps the last value for 10 minutes, then drops the hint (no "error" for
"phone off the tailnet").

| # | Hint | Shown when | Colour | Source |
|---|---|---|---|---|
| 1 | `2.4G today` | always while known | muted; warning when over pace | `/routes` `you.gb_today`; pace needs §6.1 |
| 2 | `tailnet off` | the Tailscale VPN is down | error | Android `ConnectivityManager` VPN transport + Tailscale package as owner |
| 3 | `butternut relay` / `butternut net` | butternut reaches the phone over a costly path | warning | `/routes` `you.route` (`relay` / `internet`); LAN and idle show nothing |
| 4 | `butternut on battery 64%` | butternut is off AC | error | `:7655/battery` |
| 5 | `T3 3 working · 1 waiting 40m` | agents on butternut work or wait for the user's input (the oldest wait's age after 10 min) | warning while any wait | §6.2, `waiting_since` |
| 6 | `maple down` | an **always-on** host is missing from the tailnet | warning | `/routes` peers + registry flag (§6.4) |
| 7 | `sync behind` | Syncthing-Fork reports out-of-sync folders | warning | Syncthing-Fork REST on `127.0.0.1:8384` (API key pasted once in settings) |
| 8 | `server mode` | butternut runs headless/server mode | muted | §6.3 (new field) |

Hosts that are off by design (peacelily under idle-stop, fern, a laptop) never
raise a hint; the sheet shows them faint as "off". "Models cold" (no chat or
coding model loaded in llama-swap; the resident embedder/reranker don't count)
appears only in peacelily's sheet row, not as a hint. Long-press on a hint opens
what it's about: 1 and 3 the data report page, 4 the device sheet, 5 butternut's
T3, 7 Syncthing-Fork. Hints and their labels come from a pure
Kotlin function over a fixture-friendly snapshot, so the JVM tests cover every row.

### 5.4 Commands

| Alias | Does | How |
|---|---|---|
| `ssh b`, `ssh p`, `ssh m` | SSH to butternut / peacelily / maple in Termux | `RUN_COMMAND` with `ssh -p 7654 <host>` in a new session |
| `t3` | T3 Code on peacelily | browser to peacelily's tailscale-serve HTTPS |
| `d` | Grove: record | Grove's record intent (`RecordActivity`) |
| `kp` | KeePassDX | app launch |
| `ph` | send the clipboard to butternut | KDE Connect share intent with the clipboard text; v1 accepts KDE Connect's device picker (agent's call); one tap needs an endpoint, later |
| `photos`, `chat`, `graf` | Immich, LibreChat, Grafana | browser to their tailnet URLs |
| `play` | play/pause Spotify on butternut | KDE Connect media control (or later an endpoint) |
| later: `caffeine b`, `server b`, `fern up` | remote toggles | need host endpoints; out of v1 |

Hosts, ports and URLs come from one generated file (§7), not literals in Kotlin.

### 5.5 Gestures (4A)

Draw one stroke in the middle area (below the top band, above the favourites).
The trail follows the finger in ink (6 dp, round caps) and fades in 210 ms. On
release: a match opens its target and shows the gesture's name as a short inverse
plate; no match fades the trail and nothing happens. A stroke shorter than
48 dp is a tap, not a gesture. Recognition is single-stroke only. **No lock gesture** (amended 2026-12-06): a
double tap was to lock through an accessibility service, but Play Protect's
fraud protection blocks installing any sideloaded app that declares one
("App blocked to protect your device"), so Moss declares none. Lock with the
power button.

Settings → Gestures: list of bindings (shape preview in mono ink, target);
"Draw a new gesture" records two samples and asks for a target from the same
search (any app or command). Defaults offered, not forced: Y YouTube, S `ssh b`,
G Grove record, M Maps.

### 5.6 Device sheet (3A)

A pull down from the middle opens a sheet (surfaceContainerLow, hairline top,
radius 12): one row per host from the hosts registry (wildflower, butternut,
peacelily, maple, hazel, fern), name + role, then its states joined by dots in
the hint colours, faint for absent/unknown, and "Checked HH:MM" at the bottom.
Tap a row: its actions (ssh, its web pages). Data: the same fetches as the
hints plus tailnet online state per peer from `/routes`.

### 5.7 Look (5A and the paper system)

The phone paper system from `apps/phone/core` (`GroveTheme`, `Tokens.kt`): opaque
surfaces, no shadows, hairlines, IBM Plex, emphasis by inversion, status
hue-fixed. Moss's ink is **teal** (light `#097277`, dark `#94e2d5`, the desktop's
stepped `ansiCyan`), generated by `phone-design` like Grove's green. Ink marks
only the caret, the focus ring, matched letters and the gesture trail.
Light/dark follows the system. Edge-to-edge with transparent system bars drawn
over `surface`.

## 6. Host-side additions

Small, each its own change; Moss treats a missing field as "unknown".
1. **Pace verdict in `/routes`.** Add `you.verdict` (`on-track` / `over-pace` /
   `used-up`), computed where the bar cell computes it, only alongside
   `gb_today` (same allowlist).
2. **Agents waiting.** v1: a `waiting` count next to `/routes` on butternut,
   summed over both accounts' `agent-status` (Claude Code hooks; T3 sessions
   that run through them count, others don't). Counts only, no titles. Other
   agent hosts later (agent's call: butternut is where the user's agents run).
3. **Server mode.** A boolean in the battery JSON or `/routes` (`server_mode`).
4. **Registry additions** (data only, `modules/hosts-registry.nix`): an
   `alwaysOn` flag (butternut, maple; peacelily only while idle-stop is off) and
   a small `services` list per host (name, port, scheme/path) for the phone's
   links: Immich, LibreChat, Grafana, T3, llama-swap, routes, battery. The phone
   generator reads only the registry, so its freshness check stays cheap (agent's
   call over reading host configs).

## 7. Structure

- New module `apps/phone/moss` (`nixconf.moss`, alpha `nixconf.moss.alpha`),
  Compose, on `:core`'s theme; included in `settings.gradle.kts`, in
  `phone.yml`'s tests and alpha APKs.
- Move `parseRoutes`, `RouteClient` and the retry logic from
  `app/.../butternut/ButternutRoute.kt` into `core/` (e.g. `nixconf.core.fleet`),
  Pollen keeps using them from there; add the battery client beside it.
- Fleet constants (host names, roles, `alwaysOn`, tailnet domain, ssh port,
  `services`, §6.4) generated from `modules/hosts-registry.nix` into a checked-in Kotlin or
  JSON file by a `nix run .#phone-fleet`-style generator (like `phone-design`), with a
  flake check that it is current.
- Pure logic (ranking, hint snapshot → hints, gesture matching, schedule for
  the day clock) in plain Kotlin with JVM tests and fixtures.

## 8. Left to the builder

Recogniser thresholds; frecency decay; the 30 s refresh floor and timeouts;
settings screen layout (follow Grove's settings components); the lock-screen
fallback; exact HyperOS strings in the user steps; whether `play` uses KDE
Connect or waits for an endpoint.

## 9. User steps (paste-ready list to produce)

Set Moss as default home; three-button navigation (HyperOS sets it); Moss
battery saver "No restrictions" and lock in recents; Termux
`allow-external-apps = true` and grant Moss "Run commands in Termux";
Syncthing-Fork API key into Moss settings; optional Second Space trick.

## 10. Calls made by the agent (check these)

From the builder check, settled without the user: touch zones (§5.1); double tap
to lock instead of a double stroke (§5.5); "down" only for always-on hosts,
"models cold" in the sheet only (§5.3); agents-waiting from butternut only in v1
(§6.2); `ph` goes through KDE Connect's picker in v1 (§5.4); service URLs in the
registry, not read from host configs (§6.4).

## 11. Round 3 amendments (2026-12-06, agent while the user was away)

From the user's notes after a day of use, the UX audit
(`docs/plans/2026-12-06-moss-ux-audit.md`) and the wallpaper research
(`docs/plans/2026-12-06-moss-wallpapers-research.md`); picks in
`design/moss/decision.md` round 3.
- **Apps screen** (`apps`, Settings, "Manage apps…"): home's six with Up / Down /
  Remove; everything A–Z with a Home / Hidden chip. Long-press menus: Move up/down,
  Remove, Add / Replace on home…, Alias…, App info, Hide; Undo snackbars.
- **Gestures invisible by default**: no trail or name; haptic tick on a match, buzz
  on a miss. Settings → While drawing: Invisible / Faint trail / Ink trail and name.
- **T3 line**: hint "T3 3 working · 1 waiting" from agent-status counts
  (`phone-status`, `/routes` `working`), warning while anything waits.
- **Backgrounds** (off by default): Paper · Grain · Contours · Picture of the day
  (Wikimedia featured, PD/CC0/CC BY/BY-SA, credited in Settings) · Own image (photo
  picker). Pictures stored greyscale and tinted into the paper band at draw time:
  opaque, no scrim. "Match the system wallpaper" sets flat paper (SET_WALLPAPER).
- **Remote actions** report Termux's real result; never sent while the tailnet is
  off; `server b`, `fern up|down` need a second Go; they never win search on their
  label or a fragment.
- **Navigation**: tap a hint for devices, tap the clock for alarms, swipe down on the
  bottom half for devices; commands `dev`, `n` (notifications), `apps`, `help`.
- **Double tap to lock** (user request after round 3): through a companion, Moss
  Lock (`apps/phone/moss-lock`), which holds the one accessibility service and accepts
  a lock broadcast from Moss only (sender identity, Android 14+). Separate because
  Play Protect blocks sideloaded apps declaring an accessibility service; Moss stays
  installable from a file, Moss Lock is installed once over adb.
- **Reliability**: tailnet state shown first; "butternut unreachable" when `/routes`
  fails with the tailnet up; one process-wide model survives theme switches.

## 12. Round 4: ambient (2026-12-06, decisions 18–22)

Picks in `design/moss-ambient/decision.md` (ideas: `docs/plans/2026-12-06-moss-ambient-ideas.md`).
- **Human line** above the favourites: one muted line, one thing at a time, by priority
  (severe dust or heat, the evening "nothing written today", the morning "on this day",
  other weather news; tomorrow's from 18:00). Tap acts; a sideways swipe rests it for the
  day (memories a week). Warning colour only on a severe day.
- **Weather** (setting: only when notable · always in the clock · only when asked): the phone
  asks Open-Meteo (forecast, air quality for dust/PM10) itself, with the city typed in
  Settings rounded to 0.1°, on home show when the cache is over an hour old, never in the
  background; off until a city is set; credited in the day sheet and Settings. The city
  never enters the repo.
- **Paper follows the sun**, computed on the phone, inside the legibility band.
- **Clock line suffix** (shown even outside the clock's hours): the next calendar event
  within 60 min (opt-in READ_CALENDAR), sunset in the hour before, the next alarm after 22:00.
- **Typed** `w` and `sun` answer inline above the results; `day` (and `w`'s Go) opens the
  day sheet: text only, one screen.
- **Device sheet** in garden words (evergreen, awake, asleep, dormant); faults stay literal.
- **Grove** offers `written_today` and the nudge time through a signature-protected provider
  (`DiaryStateProvider`); Moss never reads its notification. **Immich** memories with a
  read-only key (`memory.read`), counts only.

