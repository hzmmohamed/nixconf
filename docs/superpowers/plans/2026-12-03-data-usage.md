# Data usage accounting Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Per-process, per-container and per-T3-thread accounting of butternut's quota traffic, with a Waybar cell, a static report, warnings and a tailnet route indicator (butternut, hazel, phone).

**Architecture:** A bpftrace probe counts socket bytes per cgroup, tgid and remote address. A root Python collector labels each cgroup (T3 thread / container / unit), decides whether the minute is a quota minute, and writes SQLite. A user-side CLI (stdlib Python) builds the bar JSON, the forecast, the report page and the notifications. It also ingests Claude tokens and T3 metadata into a user database. Phone and hazel read routes from a small HTTP endpoint on butternut.

**Tech Stack:** NixOS module (flake-parts), bpftrace, Python 3 stdlib (sqlite3, http.server, unittest), Waybar custom module, Kotlin (Pollen app: TileService, ConnectivityManager).

**Spec:** `docs/superpowers/specs/2026-12-03-data-usage-design.md`; UI in `design/data-usage/decision.md` and `design/data-usage/data-usage.html`.

## Global Constraints

- **Privacy (strict, user decision).**
  - `data-usage` prints no usage figures when any of `T3CODE_THREAD_ID`, `CLAUDECODE`, `AGENT_DEVSHELL` is set. It exits 3 with `data-usage: usage data is not shown to agents`. Exception: `routes` without byte figures.
  - Both databases are mode 0640, readable only by root and the user's group.
  - The implementing agent never reads `/var/lib/data-usage`, `~/.local/state/data-usage`, or real `bar`/`report` output. Tests use fixtures only.
- No model is involved in any summary: the verdict and forecast are arithmetic.
- Private settings live only in `~/.config/data-usage/settings.json`. Defaults: `quota_gb` 200, `share_pct` 60, `reset_day` unset.
- Quota minutes:
  - the active default-route connection is `home`, or
  - it is `lan` **and** `/run/trusted-networks/<dev>` exists (trusted-networks' gateway IP+MAC check).
- Not quota traffic: loopback, RFC1918, link-local, 100.64.0.0/10, ULA (fc00::/7), multicast. The class `tailnet` is 100.64.0.0/10 and fd7a:115c:a1e0::/48.
- Working day: expected use ≥ 25% of the busiest weekday's. The profile uses the last 8 weeks.
- Notifications: over pace, then 80%, then 95% of budget; once per cycle each; one tag, so each replaces the last.
- Colours come from the palette (`preferences.theme.palette`). New series roles are added to `modules/theme.nix`. Never hex literals in feature code.
- Repo:
  - usernames via `config.preferences.user.name`
  - a feature owns its firewall ports, units and launcher entry
  - `git add -N` new files before eval
  - `just check` (or the raw commands from the `justfile`) passes before the PR
- Hosts:
  - **the PR:** its body includes the `Affects:` line from `nix run .#fleet -- affects`
  - **butternut** imports `data-usage`
  - **hazel** gets only the 7A change (via battery-notify), plus the metered home Wi-Fi

## Review Focus

1. **A cgroup that disappears between the probe flush and labelling** (short CI job, finished agent): its bytes must land under a stored or fallback label (`unknown cgroup <id>`), never be dropped. Test: `test_vanished_cgroup_keeps_bytes` in Task 3.
2. **Reset day 31 in February / reset day today:** the cycle bounds must not skip or double a day. Tests: `test_cycle_reset_31_feb` and `test_cycle_reset_today` in Task 2.
3. **No history yet** (first day, fewer than 2 samples per weekday): the forecast falls back to "today's pace × days left" rather than dividing by zero, and the tooltip says "learning your week". Test: `test_forecast_no_history` in Task 2.
4. **Collector restart mid-minute / probe crash:** the counts already flushed are kept; a probe restart doesn't double count. The minute row is upserted (`ON CONFLICT … DO UPDATE SET tx=tx+excluded.tx`). Test: `test_upsert_accumulates` in Task 3.
5. **Network switch mid-minute (home → office)** is assigned by the connection at flush time. That's documented, not exact, and accepted. Test: `test_minute_gate_uses_flush_connection` in Task 3.

---

### Task 1: Metered home connections

**Files:**
- Modify: `modules/nixos/features/wifi-home.nix` (option `preferences.wifi.home.metered`, default `true`; adds `connection.metered = 1` to the home profile)
- Modify: `modules/nixos/features/cable-link.nix` (option `preferences.cableLink.homeLanMetered`, default `true`; an NM dispatcher script: on `up|reapply|dhcp4-change`, when `$CONNECTION_ID` = the lan profile id and `/run/trusted-networks/$1` exists, it runs `nmcli device modify "$1" connection.metered yes`)

- [ ] **Step 1:** Add the options and settings as above. In the dispatcher, use `lib.getExe' pkgs.networkmanager "nmcli"`.
- [ ] **Step 2:** Run `nix eval --raw .#nixosConfigurations.butternut.config.system.build.toplevel.drvPath` and `…hazel…`. Expected: a drv path, no error.
- [ ] **Step 3:** `nix eval .#nixosConfigurations.butternut.config.networking.networkmanager.ensureProfiles.profiles.home.connection.metered` → `1`.
- [ ] **Step 4:** Commit `wifi-home, cable-link: home connections are metered (household quota)`.

### Task 2: `core.py`: settings, cycle, forecast, address classes

**Files:**
- Create: `modules/nixos/features/data-usage/core.py`
- Test: `modules/nixos/features/data-usage/tests/test_core.py`

**Interfaces (Produces):**
- `@dataclass Settings(reset_day: int|None=None, quota_gb: float=200, share_pct: float=60, topups: list[tuple[date, float]] = [])`
- `load_settings(path: Path) -> Settings` (missing or invalid file gives the defaults); `save_settings(path, s)`
- `cycle_bounds(today: date, reset_day: int) -> tuple[date, date]`: start inclusive, next reset exclusive. Reset day > month length falls on the month's last day.
- `budget_gb(s: Settings, start: date, end: date) -> float` = `quota_gb*share_pct/100 + Σ topup_gb*share_pct/100` for top-ups with `start ≤ date < end`
- `weekday_profile(daily: dict[date, float], today: date, weeks: int = 8) -> dict[int, float|None]` (Mon=0; `None` if fewer than 2 samples)
- `working_weekdays(profile) -> set[int]`
- `@dataclass Forecast(verdict: str, used_gb: float, budget_gb: float|None, runout: date|None, per_working_day_gb: float|None, learning: bool)`. Verdict is one of `unset`, `on_track`, `over_pace`, `used_up`.
- `forecast(daily: dict[date, float], today: date, day_fraction: float, s: Settings) -> Forecast`
- `classify(addr: str) -> str`: `local` | `tailnet` | `public`
- `in_agent_session(env: Mapping[str, str]) -> bool`
- `fmt_gb(bytes_or_gb) -> str`: bar format: `0.4G`, `6.2G`, `12G` (≥10 has no decimal)

- [ ] **Step 1: Write failing tests** (use the spec's values):
  - `test_cycle_reset_31_feb`: `cycle_bounds(date(2027,2,15), 31) == (date(2027,1,31), date(2027,2,28))`
  - `test_cycle_reset_today`: `cycle_bounds(date(2026,12,14), 14) == (date(2026,12,14), date(2027,1,14))`
  - `test_budget_topup_share`: Settings(reset 14, 200, 60, topups=[(date(2026,12,20),100)]) gives budget 180.0
  - `test_working_days_learned`: 8 weeks with Sun–Thu at 10 GB and Fri/Sat at 1 GB → `working_weekdays == {6,0,1,2,3}`
  - `test_forecast_over_pace`: the mockup's numbers (used 54 on day 6 of 30, weekday 10, weekend 1, budget 120) → `over_pace`, `runout` before the reset, `per_working_day_gb` ≈ (120−54−quiet)/workdays_left within 0.1
  - `test_forecast_no_history` → `learning=True`, no ZeroDivisionError, verdict from today's pace
  - `test_forecast_unset`: `reset_day=None` → verdict `unset`
  - `test_classify`: `127.0.0.1`, `192.168.100.1`, `10.42.0.2`, `fe80::1`, `fd00::1` → local; `100.105.41.75`, `fd7a:115c:a1e0::1` → tailnet; `160.79.104.10`, `2606:4700::1` → public
  - `test_in_agent_session`: each of the three variables → True; empty env → False
  - `test_fmt_gb`: `0.42→"0.4G"`, `6.24→"6.2G"`, `12.3→"12G"`
- [ ] **Step 2:** `python3 -m unittest discover -s modules/nixos/features/data-usage/tests -v`. Expected: FAIL (module missing).
- [ ] **Step 3:** Implement with the `ipaddress` module for `classify`. Forecast algorithm: see spec §5 (today = max(used so far, expected_today × day_fraction) for the cumulative; walk forward per weekday).
- [ ] **Step 4:** Tests PASS.
- [ ] **Step 5:** Commit `data-usage: core (settings, cycle, forecast, address classes)`.

### Task 3: Probe and collector

**Files:**
- Create: `modules/nixos/features/data-usage/probe.bt`. Prints one JSON object per line every 60 s: `{"cg":<u64>,"pid":<tgid>,"comm":"…","dir":"tx|rx","addr":"<ip>","bytes":<n>}`. Then it clears its maps.
- Create: `modules/nixos/features/data-usage/collector.py`
- Create: `modules/nixos/features/data-usage/store.py`, holding the SQLite schema and writes (shared with the CLI read side)
- Test: `tests/test_collector.py`, `tests/test_store.py`

**Interfaces (Produces):**
- `store.SCHEMA` tables:
  - `consumers(id INTEGER PK, cgroup_id INTEGER, kind TEXT, name TEXT, thread_id TEXT, session_id TEXT, cwd TEXT, config_dir TEXT, ci_job TEXT, ci_ref TEXT, ci_project TEXT, image TEXT, first_seen INTEGER)`
  - `traffic(ts INTEGER, quota INTEGER, conn TEXT, consumer INTEGER, program TEXT, rclass TEXT, peer TEXT, tx INTEGER, rx INTEGER, PRIMARY KEY(ts,consumer,program,rclass,peer,conn))`
  - `iface(ts INTEGER, conn TEXT, dev TEXT, quota INTEGER, tx INTEGER, rx INTEGER, PRIMARY KEY(ts,dev))`
  - `remotes(hour INTEGER, consumer INTEGER, prefix TEXT, tx INTEGER, rx INTEGER, PRIMARY KEY(hour,consumer,prefix))`
  - `backfill(day TEXT, dev TEXT, tx INTEGER, rx INTEGER, PRIMARY KEY(day,dev))`
  - `tokens_root(session_id TEXT, day TEXT, input INTEGER, cache_read INTEGER, cache_write INTEGER, output INTEGER, PRIMARY KEY(session_id,day))`
  - `ts` is a minute epoch. Rows older than 14 days are rolled into `ts = hour start`.
- `store.Store(path)`:
  - `.upsert_traffic(rows)` and `.upsert_iface(row)` accumulate on conflict
  - `.consumer_id(Consumer) -> int`
  - `.rollup(now: int)`
  - `.daily_quota_gb(days: int) -> dict[date, float]` (uses `iface` where `quota=1`, plus `backfill`)
- `collector.Sample` (namedtuple: `cg, pid, comm, dir, addr, bytes`); `parse_probe_line(line: str) -> Sample|None`
- `collector.Consumer` (dataclass, the `consumers` columns minus `id`); `label_cgroup(path: str, environ: dict, cmdline: list[str], cwd: str|None, docker: dict|None) -> Consumer`
  - kinds: `thread` (T3 scope, or isolation `agents-*.slice`), `container`, `unit`, `unknown`
- `collector.nix_client_pid(cmdline: list[str]) -> int|None`: `["nix-daemon","253850"]` → 253850; the bare daemon → None
- `collector.is_quota_minute(conn_id: str|None, dev: str|None, trusted_dir: Path) -> bool`
- `collector.ci_from_labels(labels: dict) -> dict`, keyed by GitLab runner labels `com.gitlab.gitlab-runner.job.id`, `.job.ref`, `.project.id`, `.job.name`
- `collector.Collector.flush(samples, now)`: label, attribute (nix worker → client cgroup; CI ref → thread with that branch; docker build heuristic), classify, write

- [ ] **Step 1: Write failing tests:**
  - `test_parse_probe_line`: valid line → Sample; garbage → None
  - `test_label_t3_scope`: path `…/app-t3code-agents-x.slice/t3code-claude-77bcd3e0.scope`, environ `{"T3CODE_THREAD_ID":"t1","CLAUDE_CONFIG_DIR":"/home/u/.claude-work"}`, cmdline with `--resume=abc` → kind `thread`, thread_id `t1`, session_id `abc`
  - `test_label_isolated_agent`: `/agents.slice/agents-nixconf.slice/run-x.scope` → kind `thread`, name `nixconf`
  - `test_label_docker_ci`: `system.slice/docker-<id>.scope` plus labels → kind `container`, ci_ref `feature-x`
  - `test_label_unit`: `system.slice/nix-daemon.service` → kind `unit`, name `nix-daemon`
  - `test_nix_client_pid`
  - `test_quota_minute`: `home` → True; `lan` with the marker file → True; `lan` without → False; `office` → False
  - `test_vanished_cgroup_keeps_bytes` (Review Focus 1)
  - `test_upsert_accumulates` (Review Focus 4)
  - `test_minute_gate_uses_flush_connection` (Review Focus 5)
  - `test_tailnet_counted_not_quota`: a sample to 100.105.41.75 is stored with rclass `tailnet` and peer set, and is excluded from the quota totals
  - `test_rollup`: minute rows older than 14 days merge into hour rows, sums preserved
- [ ] **Step 2:** Run the tests. Expected: FAIL.
- [ ] **Step 3:** Implement.
  - The collector main loop spawns `bpftrace probe.bt` and reads its stdout.
  - Every flush it also reads `/sys/class/net/<dev>/statistics/{tx,rx}_bytes` deltas for the default-route dev (`ip -j route show default`) and the NM connection (`nmcli -t -g GENERAL.CONNECTION device show <dev>`).
  - A `docker events --format '{{json .}}'` thread caches container labels on `start`.
  - On first start: vnstat backfill (`vnstat --json d`) into `backfill` for `wlo1`, `eno2`.
  - It also scans isolated agents' transcripts (`/var/lib/agent-*/…/projects/**/*.jsonl` per the agent-scheduling homes; the builder confirms the path from `agents.nix`) into `tokens_root`.
  - Probe symbols are the builder's call, and must be verified on butternut with `bpftrace -l`. The agent may run `bpftrace -l` (it lists symbols, no data).
- [ ] **Step 4:** Tests PASS.
- [ ] **Step 5:** Commit `data-usage: probe, collector, store`.

### Task 4: User CLI: settings, bar, today, report text, threads

**Files:**
- Create: `modules/nixos/features/data-usage/cli.py` (entry `data-usage`)
- Test: `tests/test_cli.py`

**Interfaces:**
- Consumes: Task 2 (`forecast`, `fmt_gb`, `in_agent_session`, settings) and Task 3 (`Store` read side).
- Produces subcommands: `bar`, `today [--json]`, `report [--cycle|--days N] [--json]`, `threads [--cycle|--today] [--json]`, `set reset-day N|quota GB|share PCT`, `topup GB [--date YYYY-MM-DD]`, `refresh` (Task 5/6), `routes [--json]` (Task 7).
- Bar JSON: `{"text": "<glyph>\n<span size=…>6.2G</span>", "tooltip": <2A text>, "class": ["on_track"|"over_pace"|"used_up"|"unset"]}`.
  - The tooltip copy follows `design/data-usage/data-usage.html#2A`, with Pango spans.
  - Glyph: Nerd Font `󰕒`-style up/down (the builder picks one from the bar's font).

- [ ] **Step 1: Write failing tests** (fixture DBs built through `Store`):
  - `test_agent_refusal`: `T3CODE_THREAD_ID=x data-usage today` → exit 3, stderr exact text, empty stdout
  - `test_routes_allowed_in_agent`: `routes` doesn't refuse
  - `test_bar_shape`: keys `text`, `tooltip`, `class`; text contains `6.2G` for 6.2 GB today; class `over_pace` for the mockup numbers
  - `test_bar_unset_hint`: no reset day → tooltip contains `data-usage set reset-day N`
  - `test_set_and_topup_roundtrip`
  - `test_threads_rollup`: parent p with child c (from the user DB's threads table) → p's total = p + c, c nested
- [ ] **Step 2:** FAIL. **Step 3:** Implement. **Step 4:** PASS.
- [ ] **Step 5:** Commit `data-usage: CLI (bar, today, report, threads, settings)`.

### Task 5: Tokens and T3 metadata (user DB)

**Files:**
- Create: `modules/nixos/features/data-usage/userdb.py`
- Test: `tests/test_userdb.py`, `tests/fixtures/session.jsonl`

**Interfaces (Produces):**
- `UserDB(path)` with tables:
  - `tokens(session_id, day, input, cache_read, cache_write, output, config_dir, cwd, PK(session_id,day))`
  - `offsets(file TEXT PK, pos INTEGER)`
  - `threads(thread_id PK, title, parent_id, project, branch)`
  - `notified(cycle_start TEXT, level TEXT, PK(cycle_start, level))`
- `scan_transcripts(db, roots: list[Path])`: incremental by offset. Sums `message.usage.{input_tokens, cache_read_input_tokens, cache_creation_input_tokens, output_tokens}` per `sessionId` per local day.
- `sync_threads(db, run=subprocess.run)`: calls `t3ctl thread list --project <id> --json` per project from `t3ctl project list --json`. It maps `threadId, title, parentThreadId, projectId` and the branch if present. On any failure it keeps the previous rows (no exception).
- **Verify first:** the flags of `t3ctl project list` / `thread list`. The agent sandbox can't reach T3, so that call is mocked in tests; the user verifies it at deploy.

- [ ] **Step 1: Failing tests:**
  - `test_scan_sums_usage` (fixture: 3 assistant lines, one on the next day)
  - `test_scan_incremental` (append a line, rescan, no double count)
  - `test_sync_threads_maps_parent` (fake `run` returning fixture JSON)
  - `test_sync_threads_failure_keeps_rows`
- [ ] **Steps 2–4:** FAIL → implement → PASS.
- [ ] **Step 5:** Commit `data-usage: Claude tokens and T3 thread metadata`.

### Task 6: Report page and notifications (`refresh`)

**Files:**
- Create: `modules/nixos/features/data-usage/report.py`, `report.html.tmpl`
- Modify: `cli.py`: `refresh` = scan_transcripts + sync_threads + write the report + notify
- Test: `tests/test_report.py`, `tests/test_notify.py`

**Interfaces:**
- `build_report_data(store, userdb, today, settings) -> dict`: keys `tiles`, `burnup`, `days` (14 rows × 5 series: agents, ci, nix, desktop, untraced), `programs`, `threads` (nested), `tailnet` (per peer), `counted_pct`.
- `render_report(data, palette: dict) -> str`: a self-contained HTML string, layout `design/data-usage/data-usage.html#4A`, inline SVG, data embedded as JSON. The palette comes from the theme state file (`preferences.theme.stateDir/current/…`; the builder finds the existing palette JSON the other features read). Light and dark via `prefers-color-scheme`.
- `notify_level(f: Forecast, used_pct: float) -> str|None`: `over_pace`, `80`, `95` or None; `maybe_notify(userdb, cycle_start, level, send)` sends once per (cycle, level).
- Notification: `notify-send -a "Data usage" -h string:x-canonical-private-synchronous:data-usage -A open="Open report" -A threads="Today by thread"`. The copy follows `design/data-usage/data-usage.html#5`.

- [ ] **Step 1: Failing tests:**
  - `test_report_series_order`: the order is agents, ci, nix, desktop, untraced, and `untraced = iface − attributed`
  - `test_report_is_self_contained`: no `http://`/`https://` `src`/`href`, no hex colours outside the palette block
  - `test_notify_once_per_cycle`
  - `test_notify_levels` (79% → None unless over pace; 80 → "80"; 95 → "95")
- [ ] **Steps 2–4:** FAIL → implement → PASS.
- [ ] **Step 5:** Commit `data-usage: report page and notifications`.

### Task 7: Tailnet routes

**Files:**
- Create: `modules/nixos/features/data-usage/routes.py`
- Modify: `collector.py` (serves `GET /routes` from a `ThreadingHTTPServer` on port `preferences.data-usage.routesPort`, default 8193; firewall via `preferences.trustedNetworks.allowedTCPPorts`)
- Modify: `modules/nixos/features/network-ui.nix` (6A: when `data-usage routes --json` exists on PATH, the Tailscale tooltip line lists peers, and the tailscale cell gets the class `costly` and a `net`/`relay` caption)
- Modify: `modules/nixos/features/battery-notify/battery-alert.py` + `.nix` (7A: the remote daemon also fetches `http://<remote>:8193/routes`; `bar()` adds the caption and class `costly`/`relayed` only for internet/relay; the tooltip gets the line "Reached over LAN (ip)" / "Reached over the internet: spends quota" / "Reached via relay (DERP <region>)")
- Test: `tests/test_routes.py`; extend battery-notify tests if present (else test `bar()` via a new `battery-notify/tests/test_bar_route.py`)

**Interfaces:**
- `route_of(peer: dict) -> str`: `lan` | `internet` | `relay` | `idle`, from tailscale status `CurAddr`, `Relay`, `Active`/`LastHandshake`
- `routes(status: dict, today_bytes: dict[str, int]) -> list[dict]`: `{name, route, addr, relay, gb_today}`
- `/routes` response: `{"host": "butternut", "peers": [...], "you": <entry for the requester's tailnet IP or null>}`. `gb_today` is included (served only to the tailnet's own devices).

- [ ] **Step 1: Failing tests:**
  - `test_route_lan` (CurAddr `192.168.100.8:41641`)
  - `test_route_internet` (CurAddr `41.x.x.x:…`)
  - `test_route_relay` (CurAddr "", Relay "fra")
  - `test_route_idle`
  - `test_routes_you_matches_requester`
  - battery: `test_bar_lan_unchanged` (no caption), `test_bar_internet_caption`
- [ ] **Steps 2–4:** FAIL → implement → PASS.
- [ ] **Step 5:** Commit `data-usage: tailnet routes (butternut tooltip, hazel item)`.

### Task 8: Nix feature module and desktop wiring

**Files:**
- Create: `modules/nixos/features/data-usage.nix` (`flake.nixosModules.data-usage`; options `preferences.data-usage.{enable, routesPort}`). It contains:
  - `data-usage-collector.service`: root; `StateDirectory=data-usage`; `UMask=0027`; group of the user; `AmbientCapabilities`/`CapabilityBoundingSet` = CAP_BPF CAP_PERFMON CAP_SYS_ADMIN CAP_SYS_PTRACE CAP_NET_ADMIN; `ProtectSystem=strict`; `Restart=always`
  - user `data-usage-refresh.service` + `.timer` (`OnUnitActiveSec=5min`, `OnStartupSec=1min`)
  - the CLI package (`pkgs.writers.writePython3Bin` or a `runCommand` wrapper with the module dir)
  - the launcher entry `xdg.desktopEntries.data-usage` ("Data usage", `xdg-open ~/.local/state/data-usage/report.html`)
  - Waybar `custom/data-usage` via `home-manager.users.${user}.programs.waybar.settings.mainBar` (`modules-right = lib.mkBefore`, placed before the network cells, if `mkBefore` ordering allows; otherwise the builder adds a `lib.optional dataUsage` in `waybar.nix` next to `sharepoint`), `interval = 60`, `on-click` opens the report, `on-click-right` runs a terminal with `data-usage threads --today`; its CSS classes take the palette status colours
  - `services.vnstat` interfaces including `tailscale0` (if vnstat is configured with an interface list; else nothing)
  - `perSystem.checks.data-usage`: runs `python3 -m unittest discover -s data-usage/tests`
- Modify: `modules/theme.nix`: series roles `series1..series4`, `seriesOther` (light/dark values from `design/_kit/kit.css`)
- Modify: `modules/nixos/hosts/butternut/configuration.nix`: import `data-usage`, `preferences.data-usage.enable = true`
- `git add -N` every new file

- [ ] **Step 1:** Write the module.
- [ ] **Step 2:** `nix eval --raw .#nixosConfigurations.butternut.config.system.build.toplevel.drvPath`. Expected: a drv path.
- [ ] **Step 3:** `nix build --no-link .#checks.x86_64-linux.data-usage`. Expected: success (all unittests).
- [ ] **Step 4:** `nix build --no-link .#nixosConfigurations.butternut.config.systemd.units."data-usage-collector.service".unit`. Expected: success; read the unit and check the ExecStart paths exist in the build.
- [ ] **Step 5:** Commit `data-usage: NixOS feature, waybar cell, launcher, timer; butternut enables it`.

### Task 9: Pollen tile and notice (8B + 8C)

**Files:**
- Create: `apps/phone/app/src/main/java/nixconf/phone/butternut/ButternutRoute.kt`:
  - `data class Route(val route: String, val gbToday: Double?)`
  - `fun parseRoutes(json: String): Route?` (the `you` entry)
  - `fun tileLabel(r: Route?): Pair<String, Boolean>` (subtitle, active)
  - `fun shouldNotify(r: Route?): Boolean`
- Create: `…/butternut/ButternutTile.kt` (TileService; fetches `/routes` in `onStartListening`), `…/butternut/RouteReceiver.kt` (network change → fetch once → notify or cancel), registration in `AppServices.kt` (`registerNetworkCallback(request, pendingIntent)`)
- Modify: `apps/phone/app/src/main/AndroidManifest.xml` (tile service, receiver), strings
- Test: `apps/phone/app/src/test/java/nixconf/phone/butternut/ButternutRouteTest.kt`
- Butternut URL: `http://butternut.<tailnet domain>:8193/routes`. The domain comes from the existing app config, if it already has one for Grove's sync; otherwise a BuildConfig field.

- [ ] **Step 1: Failing JVM tests:**
  - `parseRoutes` picks `you`
  - `tileLabel(lan) == ("LAN", false)`
  - `tileLabel(internet, 0.9) == ("Internet · 0.9 GB", true)`
  - `tileLabel(null) == ("Not reachable", false)`
  - `shouldNotify(internet) == true`, `shouldNotify(relay) == true`, `shouldNotify(lan) == false`
- [ ] **Step 2:** `nix run .#phone-app -- test`. Expected: FAIL.
- [ ] **Step 3:** Implement. **Step 4:** Tests PASS.
- [ ] **Step 5:** Commit `pollen: butternut route tile and notice`.

### Task 10: Finish

- [ ] Run `nix fmt`, then `just check` (raw: `nix build --no-link .#checks.x86_64-linux.treefmt`, deadnix, `eval-all`). Expected: OK for every host but the known SKIP.
- [ ] Run `nix run .#fleet -- affects`. Copy its `Affects:` line.
- [ ] Do a whole-branch review: one fresh reviewer subagent, given the spec and plan.
- [ ] Rebase onto main if behind, `agent-push`, then `gh pr create`. The body has the summary, the user steps (deploy butternut; set the reset day; first real check against vnstat; fill `flake.networks.home.gatewayMac`), the `Affects:` line and the attribution footer. Link the PR.
