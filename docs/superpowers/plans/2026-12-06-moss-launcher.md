# Moss Launcher Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build Moss (`nixconf.moss`), a default home app for the user's HyperOS phone: type-to-open over apps, commands and hosts; drawn gestures; quiet status hints; a device sheet; plus the small host-side fields it reads.

**Architecture:** New Compose module `apps/phone/moss` on `:core`'s paper theme with a teal ink. Pure Kotlin logic (ranking, hints, gestures, clock schedule, command specs) sits in `nixconf.moss.model` with JVM tests over fixtures. Shared fleet code (the `/routes` client moved out of Pollen, a battery client, the generated fleet file) moves into `:core` as `nixconf.core.fleet`. Status is pulled when home is shown, never in the background.

**Tech Stack:** Kotlin 2.2, Compose (BOM 2025.12.01), AGP 8.13, kotlinx-serialization 1.9, OkHttp 4.12 (+ mockwebserver), JUnit 4; Nix (flake-parts) for generators and checks; Python stdlib for host services.

**Spec:** `docs/superpowers/specs/2026-12-06-moss-launcher-design.md` (with `design/moss/decision.md` and the review page `design/moss/moss.html`, views 1D 2B 3A 4A 5A)

## Global Constraints

- Application id `nixconf.moss`; alpha `nixconf.moss.alpha` ("Moss α"); minSdk 31, compile/target 36, buildTools 36.0.0 (copy `apps/phone/prune/build.gradle.kts`).
- Moss is the default home app; the phone uses **three-button navigation**. No background work, services, alarms or WorkManager in Moss.
- Status refresh: on home shown (`onResume`), at most every **30 s**; HTTP call timeout **3 s**; a failed fetch keeps the last value **10 min**, then the hint drops.
- Hints: text only, hue-fixed — muted informative, `warning` costs/needs you, `error` failure; fixed order 1–8 (spec §5.3).
- Ink teal: light `#097277`, dark `#94e2d5`, only via generated `paper_accent` resources in the moss module; no hex in Kotlin.
- Usage figures are personal data: **fixtures only** in tests, previews and screenshots; never read `/var/lib/data-usage` or a real `/routes` answer.
- SSH port **7654**; `/routes` port **8193**; battery port **7655**; tailnet domain from the registry (`tail1a9f7c.ts.net`).
- Termux: permission `com.termux.permission.RUN_COMMAND`, service `com.termux/.app.RunCommandService`, action `com.termux.RUN_COMMAND`.
- Olauncher is GPL-3.0: write everything from scratch, copy nothing.
- Repo rules: `git add -N` new files before Nix eval; `just check` (or raw commands from `justfile`) before hand-back; phone tests `nix run .#phone-app -- test` (we are on butternut, unmetered).

## Review Focus

1. **An app whose label is empty, duplicated, or Arabic** — search shows it, ranks by its label, and direction follows the text (`TextDirection.Content`). Test in Task 5.
2. **Butternut unreachable (phone off the tailnet / café Wi-Fi)** — no error hints appear, last values stay ≤10 min, then hints 1/3/4/5/6/8 drop silently; `tailnet off` still shows. Test in Task 7.
3. **An app uninstalled while it's a favourite or bound to a gesture** — the favourite disappears, the gesture binding shows "missing" in settings and does nothing on draw. Test in Task 5 and Task 10.
4. **A tap or a very short stroke in the middle** — not a gesture (stroke < 48 dp); a double tap locks only when the accessibility service is on. Test in Task 10.
5. **Termux missing, permission denied, or `allow-external-apps` off** — `ssh b` opens Termux's app page / Moss's setup hint instead of crashing. Test in Task 6.

---

### Task 1: Fleet data in the registry, generated for the phone

**Files:**
- Modify: `modules/hosts-registry.nix` (add `alwaysOn` and `services` per host; document both in the header comment)
- Create: `modules/packages/phone-fleet.nix`, `modules/packages/phone-fleet.py`
- Modify: `modules/checks.nix` (add `phone-fleet` check beside `phone-design`)
- Create (generated, checked in): `apps/phone/core/src/main/assets/fleet.json`
- Create: `apps/phone/core/src/main/java/nixconf/core/fleet/Fleet.kt`
- Test: `apps/phone/core/src/test/java/nixconf/core/fleet/FleetTest.kt`
- Modify: `apps/phone/core/build.gradle.kts` (add `kotlin.serialization` plugin, `serialization-json`, `okhttp` as `api`, `okhttp-mockwebserver` test)

**Interfaces:**
- Produces: registry attrs `alwaysOn :: bool` (default false; true for butternut, maple) and `services :: [{name, port, scheme ? "http", path ? "/", serve ? false}]`; `fleet.json` = `{"domain": str, "sshPort": 7654, "hosts": [{"name", "tailnetName", "roles": [str], "alwaysOn": bool, "services": [{"name","url"}]}]}`; Kotlin `data class Fleet(val domain: String, val sshPort: Int, val hosts: List<FleetHost>)`, `data class FleetHost(val name: String, val tailnetName: String, val roles: List<String>, val alwaysOn: Boolean, val services: List<FleetService>)`, `data class FleetService(val name: String, val url: String)`, `fun parseFleet(json: String): Fleet`, `fun Fleet.host(name: String): FleetHost?`, `fun FleetHost.service(name: String): FleetService?`, `fun Fleet.Companion.load(context: Context): Fleet` (reads the asset).

- [ ] **Step 1:** Add the registry attrs. Services to list: butternut `routes` 8193 `/routes`, `battery` 7655 `/battery`, `t3` (butternut's T3 web port from `agent-t3code`); peacelily `t3` 443 https serve, `immich` 8444 https serve, `librechat` 3080, `grafana` 3000, `llama` 9292 `/running`. Read the real ports from the modules named in the spec's builder notes; a value you can't find goes in as a `# TODO(user)` comment, not a guess.
- [ ] **Step 2:** `just eval-all` → every host OK (data-only change).
- [ ] **Step 3: Write the failing test** `FleetTest.parsesGeneratedShape` — parse a fixture string with two hosts; assert `fleet.host("butternut")!!.alwaysOn == true`, `fleet.host("peacelily")!!.service("immich")!!.url == "https://peacelily.tail1a9f7c.ts.net:8444/"`, `fleet.sshPort == 7654`; `parseFleet("{}")` throws `IllegalArgumentException`.
- [ ] **Step 4:** Run `nix run .#phone-app -- test` → FAIL (`parseFleet` unresolved).
- [ ] **Step 5:** Implement `Fleet.kt` (kotlinx-serialization, `ignoreUnknownKeys`).
- [ ] **Step 6:** Implement `phone-fleet` like `phone-design`: Nix renders `builtins.toJSON` of the registry subset → python formats URLs (`<scheme>://<host>.<domain>[:port]<path>`, port omitted for 443 https) → `nix run .#phone-fleet` installs `apps/phone/core/src/main/assets/fleet.json`. The check compares the checked-in file to a fresh render.
- [ ] **Step 7:** `nix run .#phone-fleet`, `git add -N` new files, `nix build --no-link .#checks.x86_64-linux.phone-fleet` → success; `nix run .#phone-app -- test` → PASS.
- [ ] **Step 8: Commit** `phone-fleet: registry services + alwaysOn, generated fleet.json, core Fleet`.

### Task 2: Move the route client into core; full `/routes` and battery parsing

**Files:**
- Create: `apps/phone/core/src/main/java/nixconf/core/fleet/Routes.kt`, `.../fleet/Battery.kt`
- Modify: `apps/phone/app/src/main/java/nixconf/phone/butternut/ButternutRoute.kt` (keep only Pollen's tile/notice functions; import `Route`, `parseRoutes`, `RouteClient` from core), `ButternutTile.kt`, `RouteNotice.kt`
- Move tests: parsing cases from `apps/phone/app/src/test/.../ButternutRouteTest.kt` to `apps/phone/core/src/test/java/nixconf/core/fleet/RoutesTest.kt`

**Interfaces:**
- Consumes: `Fleet` (Task 1) for URLs.
- Produces: `data class Route(val route: String, val gbToday: Double?)` (unchanged), `data class Peer(val name: String, val route: String)`, `data class RoutesAnswer(val host: String, val peers: List<Peer>, val you: Route?, val verdict: String?, val waiting: Int?, val serverMode: Boolean?)`, `fun parseRoutesAnswer(body: String): RoutesAnswer?`, `fun parseRoutes(body: String): Route?` (= `parseRoutesAnswer(body)?.you`), `class RouteClient(http: OkHttpClient, url: String)` with `suspend fun fetch(): Route?` and `suspend fun fetchAnswer(): RoutesAnswer?`; `data class BatteryState(val onAc: Boolean, val percent: Int?)`, `fun parseBattery(body: String): BatteryState?`, `class BatteryClient(http: OkHttpClient, url: String)` with `suspend fun fetch(): BatteryState?`. Timeout 3 s for Moss; Pollen keeps passing 5 s via a `timeoutSeconds: Long = 5` parameter.

- [ ] **Step 1: Failing tests** in `RoutesTest`: the moved Pollen cases still pass against core; `parseRoutesAnswer` on a fixture with `"verdict":"over_pace","waiting":2,"server_mode":false` returns those; missing fields → null; `parseBattery` on the battery JSON shape (read `battery-alert.py` `snapshot()` keys; build the fixture from them) → `BatteryState(onAc=false, percent=64)`; `{}` → null. `BatteryClient`/`RouteClient` against MockWebServer: 500 → null, slow (4 s) → null.
- [ ] **Step 2:** `nix run .#phone-app -- test` → FAIL.
- [ ] **Step 3:** Implement; delete moved code from Pollen.
- [ ] **Step 4:** `nix run .#phone-app -- test` → PASS (app, core, grove, prune).
- [ ] **Step 5: Commit** `core/fleet: routes and battery clients, shared by Pollen and Moss`.

### Task 3: Host side — verdict, waiting, server mode in `/routes`

**Files:**
- Modify: `modules/nixos/features/data-usage/routes.py`, `modules/nixos/features/data-usage.nix`
- Create: `modules/nixos/features/phone-status.nix` (user path unit + exporter), `modules/nixos/features/phone-status/export.sh`
- Test: `modules/nixos/features/data-usage/tests/test_routes.py`
- Modify: `modules/nixos/hosts/butternut/configuration.nix` (import `phone-status`)

**Interfaces:**
- Produces: `routes_body(status, today_bytes, requester, figure_clients=frozenset(), verdict=None, extras=None) -> dict`; `you.verdict` (`"on_track" | "over_pace" | "used_up" | "unset"`, only when `gb_today` is present); top-level `waiting: int` and `server_mode: bool` from `extras`, given to **every** tailnet requester (counts only). Exporter writes `/run/phone-status/<user>.json` = `{"waiting": int, "server_mode": bool}`; `routes.py` sums `waiting` and ORs `server_mode` over the files.

- [ ] **Step 1: Failing tests:** `test_verdict_only_with_figures` (allowlisted phone gets `verdict`, other peers don't); `test_extras_summed` (two files `{"waiting":1}`/`{"waiting":2,"server_mode":true}` in a temp dir → `waiting == 3`, `server_mode is True`); `test_extras_missing_dir` → keys absent; malformed file ignored.
- [ ] **Step 2:** `python3 -m unittest discover -s modules/nixos/features/data-usage/tests` → FAIL.
- [ ] **Step 3:** Implement in `routes.py`: verdict from the same forecast the bar uses (`cli.py` `ctx.forecast()` / `core`), extras reader with a `--status-dir` flag (default `/run/phone-status`).
- [ ] **Step 4:** Implement `phone-status`: tmpfiles `d /run/phone-status 1733 root root`; per-user `systemd.user.paths` on `%t/agent-status` and a 60 s user timer → `export.sh` runs `agent-status input` (jq `.text // "0"`) and `server-mode status`, writes `<user>.json` atomically (mode 0644). Feature owns its tmpfiles; routes unit gets `ReadOnlyPaths=/run/phone-status`.
- [ ] **Step 5:** Tests → PASS; `just eval butternut` → OK; `just lint` clean.
- [ ] **Step 6: Commit** `data-usage/routes: verdict, waiting and server mode for the phone`.

### Task 4: Moss module skeleton, teal ink, build and CI wiring

**Files:**
- Create: `apps/phone/moss/build.gradle.kts` (from prune: namespace/appId `nixconf.moss`, gradle props `mossVersionCode`/`mossVersionName`, signing props `mossReleaseStoreFile`/`mossSigningProperties`), `apps/phone/moss/src/main/AndroidManifest.xml`, `apps/phone/moss/src/main/java/nixconf/moss/HomeActivity.kt`, `apps/phone/moss/src/main/java/nixconf/moss/ui/MossTheme.kt`
- Modify: `apps/phone/settings.gradle.kts` (`:moss`), `modules/packages/phone-app.sh` (add `moss` everywhere prune is listed), `.github/workflows/phone.yml` (tests + `moss-alpha-apk` artifact + `moss-alpha-<branch>` pre-release, as prune), `modules/packages/phone-design.nix` + `phone-design.py` (also render `apps/phone/moss/src/main/res/values{,-night}/palette.xml` holding only `paper_accent`/`paper_on_accent` with teal: light `ansiCyan` `#097277` from `modules/theme.nix`, dark `teal` `#94e2d5`, onAccent = the status pole), `modules/checks.nix` (`phone-design` covers the moss files)

**Interfaces:**
- Produces: `HomeActivity` (launchMode `singleTask`, `stateNotNeeded`, `excludeFromRecents`, `clearTaskOnLaunch`, intent filter `MAIN` + `HOME` + `DEFAULT` + `LAUNCHER`); `@Composable fun MossTheme(content: @Composable () -> Unit)` = core `GroveTheme` (reads `paper_accent`, so the moss resource override gives teal). Manifest: `<uses-permission com.termux.permission.RUN_COMMAND>`, `<queries>` for `MAIN/LAUNCHER` intents and packages `com.termux`, `org.kde.kdeconnect_tp`, `com.github.catfriend1.syncthingandroid`, `com.kunzisoft.keepass.free`.

- [ ] **Step 1:** Write the module; `HomeActivity` shows `MossTheme { Box(Modifier.fillMaxSize().background(surface)) }`; `enableEdgeToEdge()`; `onBackPressed` does nothing on home.
- [ ] **Step 2:** `nix run .#phone-design` → writes moss palettes; `nix build --no-link .#checks.x86_64-linux.phone-design` → success.
- [ ] **Step 3:** `nix run .#phone-app -- test` → PASS incl. `:moss:lintAlpha`; `nix run .#phone-app -- build --alpha moss` → `apps/phone/moss/build/outputs/apk/alpha/moss-alpha.apk` exists.
- [ ] **Step 4: Commit** `moss: module skeleton, home intent filter, teal ink` (the workflow change in its own commit `phone.yml: Moss tests and alpha APK`; the user merges workflow changes).

### Task 5: Search — entries, ranking, frecency, favourites

**Files:**
- Create: `apps/phone/moss/src/main/java/nixconf/moss/model/Entry.kt`, `Rank.kt`, `Frecency.kt`, `Favourites.kt`; `apps/phone/moss/src/main/java/nixconf/moss/data/Apps.kt` (LauncherApps/PackageManager source + package-change receiver)
- Test: `apps/phone/moss/src/test/java/nixconf/moss/model/RankTest.kt`, `FrecencyTest.kt`, `FavouritesTest.kt`

**Interfaces:**
- Produces: `sealed interface Entry { val id: String; val label: String; val alias: String?; val kind: Kind }` with `data class AppEntry(id = "app:<pkg>/<activity>", …)`, `data class CommandEntry(id = "cmd:<alias>", spec: CommandSpec)` (Task 6), `data class HostEntry(id = "host:<name>")`, `data class ShortcutEntry(id = "sc:<pkg>/<shortcutId>")`; `enum class Kind { APP, COMMAND, HOST, SHORTCUT }`; `data class Hit(val entry: Entry, val matched: List<IntRange>)`; `fun rank(query: String, entries: List<Entry>, frecency: Map<String, Double>): List<Hit>` (best first; UI reverses so the best sits nearest the thumb); `class Frecency(now: () -> Long)` with `fun record(id: String)`, `fun scores(): Map<String, Double>`, `fun toJson()/fromJson()` (half-life 7 days); `fun favourites(stored: List<String>, installed: Set<String>, max: Int = 6): List<String>` (drops missing ids).
- Ranking tiers, highest first: exact alias (case-insensitive) → label prefix → word prefix (word starts after space/`-`/`.`) → subsequence; ties by frecency then label. Matching is case- and diacritic-insensitive (`Normalizer` NFD, strip marks) on label and alias; Arabic labels match as-is.

- [ ] **Step 1: Failing tests:** `"ssh b"` → first hit `cmd:ssh b`; `"ss"` with equal frecency → exact order `ssh butternut`, `ssh maple`, `ssh peacelily`, `Signal` (label-prefix tier, ties by label); after `record("cmd:ssh p")` → `ssh peacelily` first; `"yt"` matches `YouTube` by subsequence with `matched == [0..0, 3..3]`; `"me"` finds `Météo`; an Arabic label `"واتساب"` is found by `"وات"`; empty-label app is excluded from hits but not from the list; duplicate labels both kept with distinct ids; frecency halves after 7 days (`FrecencyTest`); `favourites(listOf("app:a","app:gone"), setOf("app:a"))` → `["app:a"]`.
- [ ] **Step 2:** `nix run .#phone-app -- test` → FAIL.
- [ ] **Step 3:** Implement model files; `Apps.kt` builds `AppEntry` list from `LauncherApps.getActivityList(null, myUser)` and app shortcuts via `LauncherApps.getShortcuts` (pinned + manifest), refreshed on `LauncherApps.Callback`.
- [ ] **Step 4:** Tests → PASS.
- [ ] **Step 5: Commit** `moss: search ranking, frecency, favourites`.

### Task 6: Commands and how they launch

**Files:**
- Create: `apps/phone/moss/src/main/java/nixconf/moss/model/Commands.kt`, `apps/phone/moss/src/main/java/nixconf/moss/launch/Launch.kt`
- Test: `apps/phone/moss/src/test/java/nixconf/moss/model/CommandsTest.kt`

**Interfaces:**
- Consumes: `Fleet` (Task 1).
- Produces: `sealed interface CommandSpec` = `Termux(val args: List<String>, val label: String)`, `Url(val url: String)`, `ShareText(val pkg: String)` (clipboard text supplied at launch), `Shortcut(val pkg: String, val id: String)`, `App(val pkg: String)`; `fun commands(fleet: Fleet): List<CommandEntry>` giving exactly the spec §5.4 v1 rows: `ssh b|p|m` → `Termux(listOf("ssh","-p","7654","<host>"), "ssh <host>")`, `t3` → peacelily `t3` URL, `d` → `Shortcut("nixconf.grove", "record")` (Task 12), `kp` → `App("com.kunzisoft.keepass.free")`, `ph` → `ShareText("org.kde.kdeconnect_tp")`, `photos`/`chat`/`graf` → immich/librechat/grafana URLs, `play` → `App("org.kde.kdeconnect_tp")` (builder's call per spec §8: open KDE Connect's media pane if an intent exists, else the app); `sealed interface LaunchResult { Ok; NeedsSetup(val what: Setup); Missing(val pkg: String) }`, `enum class Setup { TERMUX_PERMISSION, TERMUX_EXTERNAL_APPS }`; `fun launch(context: Context, spec: CommandSpec): LaunchResult`.
- Termux intent: `Intent("com.termux.RUN_COMMAND").setClassName("com.termux","com.termux.app.RunCommandService")`, extras `com.termux.RUN_COMMAND_PATH = "/data/data/com.termux/files/usr/bin/ssh"`, `RUN_COMMAND_ARGUMENTS = args.drop(1)`, `RUN_COMMAND_BACKGROUND = false`, `RUN_COMMAND_SESSION_ACTION = "0"`; `startForegroundService`; `SecurityException` → `NeedsSetup(TERMUX_PERMISSION)`; Termux not installed → `Missing("com.termux")`.

- [ ] **Step 1: Failing tests:** `commands(fixtureFleet)` contains alias `ssh b` with args `["ssh","-p","7654","butternut"]`; `t3` URL equals the fleet's peacelily t3 URL; no command for a service missing from the fleet (drop peacelily `grafana` from the fixture → no `graf`); aliases unique.
- [ ] **Step 2:** FAIL → **Step 3:** implement → **Step 4:** PASS (`nix run .#phone-app -- test`).
- [ ] **Step 5: Commit** `moss: command catalogue and launchers (Termux, URLs, KDE Connect, shortcuts)`.

### Task 7: Hints and device rows from a status snapshot

**Files:**
- Create: `apps/phone/moss/src/main/java/nixconf/moss/model/Status.kt`, `Hints.kt`, `Devices.kt`
- Test: `apps/phone/moss/src/test/java/nixconf/moss/model/HintsTest.kt`, `DevicesTest.kt`

**Interfaces:**
- Consumes: `RoutesAnswer`, `BatteryState` (Task 2), `Fleet` (Task 1).
- Produces: `data class Timed<T>(val value: T, val at: Long)`; `data class Snapshot(val now: Long, val vpnUp: Boolean?, val routes: Timed<RoutesAnswer>?, val battery: Timed<BatteryState>?, val syncBehind: Timed<Boolean>?, val modelsLoaded: Timed<Boolean>?)`; `enum class Tone { MUTED, WARNING, ERROR }`; `data class Hint(val key: HintKey, val strong: String?, val text: String, val tone: Tone)`; `enum class HintKey { DATA, TAILNET, ROUTE, BATTERY, WAITING, DOWN, SYNC, SERVER }` (this order is display order); `fun hints(s: Snapshot, fleet: Fleet): List<Hint>`; `data class DeviceRow(val name: String, val role: String, val states: List<Pair<String, Tone?>>)` (null tone = faint); `fun devices(s: Snapshot, fleet: Fleet): List<DeviceRow>`.
- Exact copy: `2.4G today` (one decimal, `Locale.ROOT`); `tailnet off`; strong `butternut` + ` relay` / ` net`; strong `butternut` + ` on battery 64%`; strong `2` + ` waiting`; strong `maple` + ` down`; `sync behind`; `server mode`. DATA tone WARNING when verdict `over_pace` or `used_up`, else MUTED. Stale: a `Timed` older than 600 000 ms counts as absent. DOWN only for `alwaysOn` hosts missing from `routes.peers` **while routes is fresh**. Sheet: hosts in registry order; off-by-design host missing → `"off"` faint; peacelily present and `modelsLoaded == false` → `"models cold"` faint; `"Checked HH:MM"` is the UI's job.

- [ ] **Step 1: Failing tests (table):** all-fine fixture → `[DATA muted]` only; busy fixture (relay, on battery 64%, waiting 2) → keys `[DATA, ROUTE, BATTERY, WAITING]` with tones `[MUTED, WARNING, ERROR, WARNING]`; `vpnUp=false` → `TAILNET` ERROR present; routes 11 min old → no DATA/ROUTE/WAITING/DOWN/SERVER, TAILNET still computed; route `lan` → no ROUTE; peacelily missing & not alwaysOn → no hint, device row `off`; maple missing & routes fresh → `maple down` WARNING; verdict `over_pace` → DATA WARNING; `gb_today` null → no DATA.
- [ ] **Step 2:** FAIL → **Step 3:** implement → **Step 4:** PASS.
- [ ] **Step 5: Commit** `moss: hints and device rows (fixtures only)`.

### Task 8: Status repository — fetch on show

**Files:**
- Create: `apps/phone/moss/src/main/java/nixconf/moss/data/StatusRepo.kt`, `Vpn.kt`, `Syncthing.kt`, `Llama.kt`
- Test: `apps/phone/moss/src/test/java/nixconf/moss/data/StatusRepoTest.kt`

**Interfaces:**
- Consumes: `RouteClient`, `BatteryClient` (Task 2), `Snapshot`/`Timed` (Task 7).
- Produces: `class StatusRepo(routes: suspend () -> RoutesAnswer?, battery: suspend () -> BatteryState?, sync: suspend () -> Boolean?, models: suspend () -> Boolean?, vpn: () -> Boolean?, now: () -> Long)` with `val snapshot: StateFlow<Snapshot>` and `suspend fun refresh(force: Boolean = false)` (fetches in parallel; skips when last refresh < 30 000 ms unless `force`; a null result keeps the previous `Timed`). `fun vpnUp(cm: ConnectivityManager): Boolean?` (any network with `TRANSPORT_VPN`; null when unknown). Syncthing: `GET http://127.0.0.1:8384/rest/db/completion` with header `X-API-Key` (key from settings; absent key → null); behind = completion < 100. Llama: `GET <fleet llama url>` → true when any model other than the resident embedder/reranker/4B is running (names from `modules/nixos/features/ai-server.nix`; fixture in test).

- [ ] **Step 1: Failing tests:** refresh twice within 30 s → each fetcher called once; `force=true` → called again; a fetcher returning null after a value keeps the old `Timed` (same `at`); fetches run concurrently (two 1 s fakes finish in < 1.5 s with `runTest` virtual time).
- [ ] **Step 2:** FAIL → **Step 3:** implement → **Step 4:** PASS.
- [ ] **Step 5: Commit** `moss: status repository, pulled when home shows`.

### Task 9: Day clock schedule

**Files:**
- Create: `apps/phone/moss/src/main/java/nixconf/moss/model/DayClock.kt`
- Test: `apps/phone/moss/src/test/java/nixconf/moss/model/DayClockTest.kt`

**Interfaces:**
- Produces: `data class ClockSchedule(val from: LocalTime = LocalTime.of(9,0), val to: LocalTime = LocalTime.of(17,0), val days: Set<DayOfWeek>)`; `fun showClock(now: LocalDateTime, s: ClockSchedule): Boolean` (from inclusive, to exclusive; `from > to` spans midnight); `fun defaultWorkdays(locale: Locale): Set<DayOfWeek>` (first day of week from `WeekFields.of(locale)`; five days from it — Egypt gives Sun–Thu).

- [ ] **Step 1: Failing tests:** Sun 09:00 with Sun–Thu → true; Sun 17:00 → false; Fri 10:00 → false; 22:00–02:00 schedule at 01:00 next day → true; `defaultWorkdays(Locale("ar","EG"))` == Sun..Thu.
- [ ] **Step 2:** FAIL → **Step 3:** implement → **Step 4:** PASS.
- [ ] **Step 5: Commit** `moss: day clock schedule`.

### Task 10: Gesture recogniser and bindings

**Files:**
- Create: `apps/phone/moss/src/main/java/nixconf/moss/model/Gesture.kt`, `Bindings.kt`
- Test: `apps/phone/moss/src/test/java/nixconf/moss/model/GestureTest.kt`, `BindingsTest.kt`

**Interfaces:**
- Produces: `data class Pt(val x: Float, val y: Float)`; `class Recognizer(templates: List<Template>)`, `data class Template(val name: String, val points: List<Pt>)`; `fun recognise(stroke: List<Pt>, density: Float): Match?`, `data class Match(val name: String, val score: Float)`; `fun isStroke(stroke: List<Pt>, density: Float): Boolean` (path length ≥ 48 dp); `fun normalise(stroke: List<Pt>): List<Pt>` (resample to 64, scale to unit box keeping aspect for thin strokes, translate centroid; **no rotation**); `data class Binding(val gestureName: String, val samples: List<List<Pt>>, val targetId: String)`; `fun resolve(b: Binding, entries: Map<String, Entry>): Entry?` (null = missing target); JSON (de)serialisation for bindings.

```text
Recognition: point-cloud distance ($P-style greedy matching) between the
normalised stroke and each template sample; best template wins if its
score ≥ threshold (builder tunes; start at 0.80 on a 0..1 scale where
1 = identical). Two samples per binding, both used as templates.
```

- [ ] **Step 1: Failing tests:** synthetic Y (two diagonals + stem, as one stroke) recognised as `Y` against templates {Y, S, G, M} built from slightly perturbed copies (±4 % jitter, seeded); N vs Z distinguished (no rotation invariance); a 30 px stroke at density 2.75 → `isStroke == false`; random scribble → null; `resolve` with the target uninstalled → null.
- [ ] **Step 2:** FAIL → **Step 3:** implement → **Step 4:** PASS.
- [ ] **Step 5: Commit** `moss: gesture recogniser and bindings`.

### Task 11: Home UI, sheet, settings, touch zones

**Files:**
- Create: `apps/phone/moss/src/main/java/nixconf/moss/ui/Home.kt` (top band: clock + hint stack; favourites; type box), `Search.kt` (results above the box, IME), `Sheet.kt` (device sheet), `GestureCanvas.kt` (trail, plate), `Settings.kt` (favourites, hidden apps, clock schedule, Syncthing key, gestures list + record two samples, setup checklist), `HomeViewModel.kt`, `Prefs.kt` (DataStore or SharedPreferences JSON)
- Modify: `HomeActivity.kt` (hook `onResume` → `repo.refresh()`, `onNewIntent` with HOME while showing → clear query, close IME, close sheet)
- Create: `apps/phone/moss/src/main/java/nixconf/moss/ui/Previews.kt` (fixture snapshots only)

**Interfaces:**
- Consumes: everything above. Copy, sizes and colours exactly as `design/moss/moss.html` views 1D (states "During set hours"/"Outside them"), 2B, 3A, 4A (both states), 5A: hints 13 sp, favourites 24 sp, type box 56 dp, gutter 24 dp top band, trail 6 dp round fading 210 ms, inverse plate for the matched gesture name and the selected result row.
- Touch zones (spec §5.1): drag down starting in the top band (height = band content + 16 dp) → sheet; swipe up starting on favourites/type box → focus box; any stroke starting in the middle → gesture; double tap in the middle → `GLOBAL_ACTION_LOCK_SCREEN` via `nixconf.moss.LockService` (an `AccessibilityService` with no event types, declared with `android:canPerformGestures="false"`; enabled by the user) else nothing. Long-press a hint → its target (spec §5.3). Long-press a favourite → remove/move; long-press a result → favourite/hide.
- Back pressed while searching → clear; on home → nothing.

- [ ] **Step 1:** Build screens against previews (light + dark) with fixture snapshots; compare side by side with the review page frames.
- [ ] **Step 2:** `nix run .#phone-app -- test` → PASS (lint clean); `nix run .#phone-app -- build --alpha moss`.
- [ ] **Step 3:** Install on the user's phone is the user's step: ask them to install the alpha from the branch pre-release and run the checklist in Task 13; record what they report.
- [ ] **Step 4: Commit** `moss: home, search, device sheet, gestures and settings UI`.

### Task 12: Grove publishes a "Record" shortcut

**Files:**
- Create: `apps/phone/grove/src/main/res/xml/shortcuts.xml` (static shortcut id `record`, short label "Record", intent → `nixconf.grove.RecordActivity` with Grove's own package as `targetPackage`)
- Modify: `apps/phone/grove/src/main/AndroidManifest.xml` (`<meta-data android:name="android.app.shortcuts" android:resource="@xml/shortcuts"/>` on the launcher activity)

- [ ] **Step 1:** Add the shortcut (alpha builds use `nixconf.grove.alpha`: use `${applicationId}` placeholder via manifest placeholders, or a build-type `res/xml` copy).
- [ ] **Step 2:** `nix run .#phone-app -- test` → PASS (Grove lint).
- [ ] **Step 3: Commit** `grove: static Record shortcut (Moss's "d")`.

### Task 13: Docs and user steps

**Files:**
- Modify: `CLAUDE.md` (layout line: `apps/phone/` lists Moss), `ARCHITECTURE.md` (phone-fleet, phone-status), `docs/plans/2026-11-17-user-actions.md` (Moss steps), memory is the agent's own
- Create: `apps/phone/moss/README.md` (what it is, how to set up, link to spec)

- [ ] **Step 1:** User steps, paste-ready where a shell applies (Termux) and click paths for HyperOS: install Moss α; Settings → Apps → Default apps → Home app → Moss α; accept three-button navigation; Moss α → Battery saver → No restrictions; recents → long-press Moss → lock; Termux: `mkdir -p ~/.termux && echo 'allow-external-apps = true' >> ~/.termux/termux.properties && termux-reload-settings`; Android settings → Moss α → Permissions → "Run commands in Termux environment" → Allow; Syncthing-Fork → Settings → API key → paste into Moss settings; optional: Accessibility → Moss lock → on; optional Second Space trick (spec §3).
- [ ] **Step 2:** `just check` → OK; `nix run .#fleet -- affects` → note the `Affects:` line for the PR body.
- [ ] **Step 3: Commit** `docs: Moss setup steps and layout`.
