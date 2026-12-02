# SharePoint daily UX Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Turn the working SharePoint backend into the decided daily experience: a launcher extension (1A), actionable notifications (2), an agent view (4), a backups section (5) and a list-driven connect flow (6). Decision 3 (ad hoc folders) is already built.

**Architecture:** A stdlib Python core, `sharepoint-core`, owns all state. It keeps `status.json` and `remotes.json`, classifies runs from rclone's JSON log, answers `where`/`fresh`/`changes`/`restore`, drives notifications, and renders the bar. The shell scripts in `sharepoint.nix` keep running rclone and systemd, and call the core before and after every run. The vicinae extension and the waybar module only read `status --json` and call the `sharepoint` CLI, so they hold no logic of their own.

**Tech Stack:** Nix (flake-parts module), bash `writeShellApplication`, Python 3 stdlib with `unittest` (run as a flake check), rclone 1.76, systemd user units, vicinae extension (TypeScript, `@vicinae/api` 0.23.2), waybar custom module, `notify-send` with actions (swaync).

**Spec:** `design/sharepoint/decision.md` (the picks and what's already built) and `design/sharepoint/sharepoint.html` (the frames; the Appendix "For engineering" section is the backend spec).

## Global Constraints

- Every SharePoint access stays read-only: no writable mounts, no uploads, no two-way sync.
- No new dependencies beyond nixpkgs. The Python core is stdlib only. The extension uses only `@vicinae/api` (as the wallpaper extension does).
- Usernames come from `config.preferences.user.name`, and colours from `preferences.theme.palette`. Never hardcode either (repo CLAUDE.md).
- A GUI tool gets a launcher entry, never a keybinding unless asked (repo CLAUDE.md).
- Notifications: one per problem, replaced rather than repeated, closed when the problem clears.
- Agents must never trigger a sign-in. Only the user starts `sharepoint login`, from the CLI, the launcher or a notification button.
- The waybar signal for this module is `SIGRTMIN+14` (9–13 are taken).
- Existing paths stay as they are: `~/sharepoint/<remote>`, `~/data/sharepoint/<name>`, `~/backup/sharepoint/<name>`, `~/.local/state/sharepoint/{status,synced-<name>,backup-<name>}` (the line formats stay for compatibility).
- Run `just check` and `python3 -m unittest discover -s modules/nixos/features/sharepoint/tests` before every commit that touches them.

## Review Focus

1. **A copy runs while the sign-in is dead.** The run fails with error class `signin`, there is exactly one "Sign in again" notification (not one per copy), and it closes once a check passes. Tests: Task 3 `test_signin_dedup_one_notification`, Task 1 `test_classify_signin`.
2. **An upstream folder rename trips the delete guard.** rclone has already deleted up to the limit when it aborts. Those files must sit in the set-aside folder, and the notification offers "Copy anyway" and "Open on SharePoint". Test: Task 2 `test_delete_guard_sets_aside_and_classifies` (real rclone on local folders).
3. **Paths with spaces, quotes, `#`, `%` or Arabic letters** in `where` links, copy names shown in the launcher, and `restore`. Tests: Task 1 `test_where_encodes_path`, Task 4 `test_restore_unicode_path`.
4. **`status.json` is read while a run is writing it.** Readers never see a partial file (atomic replace), and two runs finishing together don't lose each other's entry (lock). Test: Task 1 `test_concurrent_record_keeps_both`.
5. **The backup budget is smaller than upstream alone.** The run refuses and alerts. Over budget only because of kept versions, it prunes the oldest versions and runs, and never touches `current/`. Tests: Task 4 `test_budget_prunes_oldest_versions_first`, `test_budget_refuses_when_upstream_too_big`.

---

## File Structure

- Create `modules/nixos/features/sharepoint/sharepoint_core.py`: the Python core. It's one CLI with subcommands, built from small functions; it is the state owner.
- Create `modules/nixos/features/sharepoint/tests/test_core.py`: unit tests, with no rclone needed.
- Create `modules/nixos/features/sharepoint/tests/test_rclone.py`: integration tests with real rclone on local folders (skipped when `rclone` isn't on PATH).
- Create `modules/nixos/features/sharepoint/tests/fakebin.py`: a copy of `agent-env/tests/fakebin.py` (fake `notify-send`, `busctl`, `agent-net`).
- Modify `modules/nixos/features/sharepoint.nix`: package the core, wire runners, check and login into it, add units, a timer and options, and add `perSystem.checks.sharepoint`.
- Create `modules/nixos/features/vicinae/extensions/sharepoint/` (package.json, package-lock.json, tsconfig.json, assets/icon.svg, src/*.tsx): the launcher.
- Modify `modules/nixos/features/sharepoint.nix` to register the extension through `programs.vicinae.extensions` when `config.home-manager.users.${user}.programs.vicinae.enable` (the feature stays independent).
- Modify `modules/nixos/features/waybar.nix` to add `custom/sharepoint`, gated on `lib.hasAttrByPath ["preferences" "sharepoint"] config`.
- Modify `modules/nixos/features/agent-env/guidelines.md` to add a short "SharePoint data" section.

## State formats (decided here; every task uses them)

`~/.local/state/sharepoint/status.json` (`version: 1`), replaced atomically under `flock` on `status.lock`:

```json
{"version": 1, "updated": "<iso>", "paused": false,
 "remotes": {"<remote>": {"state": "ok|signin|error|unset", "checked": "<iso>", "error": null}},
 "copies":  {"<name>": {"kind": "nix|adhoc", "source": "<remote>:<path>", "dir": "<abs>",
             "state": "ok|running|failed|paused|never", "last_ok": null, "last_attempt": null,
             "duration_s": 0, "transferred": 0, "bytes": 0, "deleted": 0,
             "edits_set_aside": 0, "error_class": null, "error": null}},
 "backups": {"<name>": {"source": "<remote>:<path>", "dir": "<abs>", "state": "ok|running|failed|never",
             "last_ok": null, "last_attempt": null, "duration_s": 0,
             "bytes_current": 0, "bytes_versions": 0, "budget_bytes": null, "keep_days": 90,
             "versions": 0, "oldest_version": null, "added": 0, "changed": 0, "deleted": 0,
             "error_class": null, "error": null}}}
```

`error_class` is one of `signin`, `delete-guard`, `throttled`, `network`, `budget`, `other`.

`~/.local/state/sharepoint/remotes.json`: `{"<remote>": {"site": "<display name>", "library": "<name>", "web_url": "<drive webUrl>"}}`, written by `sharepoint add`.

`<copy dir>/.sharepoint.json`: `{"source": "<remote>:<path>", "web_url": "<url or null>", "last_ok": "<iso>", "kind": "nix|adhoc", "note": "Read-only mirror of SharePoint; local edits are replaced on the next copy."}`.

---

### Task 1: The core: state, classification, `where`, `fresh`, `status --json`, `bar`

**Files:**
- Create: `modules/nixos/features/sharepoint/sharepoint_core.py`
- Create: `modules/nixos/features/sharepoint/tests/test_core.py`, `tests/fakebin.py`
- Modify: `modules/nixos/features/sharepoint.nix`: `perSystem.checks.sharepoint` (pattern: `agent-env.nix` lines 149-155, with `pkgs.rclone` added to `nativeBuildInputs`), and a `core` package built like `mkTool` in `agent-env.nix:19-28` (makeWrapper, `--suffix PATH` with rclone, util-linux, libnotify, systemd).

**Interfaces:**
- Produces (CLI, every subcommand exits 0 on success):
  - `sharepoint-core record-start copy|backup <name> --source S --dir D [--kind nix|adhoc]`: marks the entry `running` and stamps `last_attempt`.
  - `sharepoint-core record-end copy|backup <name> --log <json-log> --exit <rc> [--started <epoch>]`: parses rclone's JSON log and sets state, counts, error class and `last_ok`; on success it also writes `<dir>/.sharepoint.json` (copies only) and the legacy `synced-<name>` stamp.
  - `sharepoint-core record-remote <remote> ok|signin|error|unset [--error TEXT]`
  - `sharepoint-core status --json`: prints status.json, with `mounts` added live from `systemctl --user is-active` for each nix mount (`$SHAREPOINT_NIX_MOUNTS`, space-separated) and each enabled `sharepoint-mount@*`.
  - `sharepoint-core where <path>`: prints `{"source", "kind", "web_url", "last_ok", "age_s"}` as JSON (exit 1 if the path isn't under a mount or copy).
  - `sharepoint-core fresh <copy> --within <dur>`: exit 0 when `last_ok` is within the duration, 1 when older or never, 2 when the copy is unknown. `dur` accepts `90s`, `15m`, `2h`, `3d`.
  - `sharepoint-core bar`: waybar JSON `{"text", "class", "tooltip"}`.
- Produces (Python, for tests): `classify(log_lines: list[dict]) -> tuple[str|None, str|None]` (class and message), `parse_stats(log_lines) -> dict`, `web_link(web_url: str, rel: str) -> str`, `parse_duration(s: str) -> int`.
- Env: `XDG_STATE_HOME`, `HOME`, `SHAREPOINT_MOUNT_DIR` (abs), `SHAREPOINT_SYNC_DIR` (abs), `SHAREPOINT_NIX_MOUNTS`. The Nix wrapper sets the last three from the options.

- [ ] **Step 1: Write the failing tests** in `test_core.py`:
  - `test_classify_signin`: lines whose `msg` contains `invalid_grant`, `AADSTS700082` or `401 Unauthorized` → `"signin"`.
  - `test_classify_delete_guard`: a `msg` of `"Got fatal error on delete: --max-delete threshold reached"` → `"delete-guard"`.
  - `test_classify_throttled`: `429` or `activityLimitReached` → `"throttled"`.
  - `test_classify_network`: `no such host`, `i/o timeout`, `connection refused` → `"network"`.
  - `test_classify_ok`: no error-level lines → `(None, None)`.
  - `test_parse_stats`: from `{"level":"notice","stats":{"transfers":3,"bytes":42,"deletes":1,"errors":0}}` → `{"transferred":3,"bytes":42,"deleted":1}`.
  - `test_record_roundtrip`: `record-start` then `record-end` with a fixture log and `--exit 0` → state `ok`, `last_ok` set, and `.sharepoint.json` written with the `note` text above.
  - `test_concurrent_record_keeps_both`: 20 parallel `record-end` processes for names `a0`…`a19` → all 20 present, and the JSON parses.
  - `test_where_encodes_path`: with remotes.json `web_url` `https://t.sharepoint.com/sites/x/Shared Documents` and a copy `field` of `alex:Field Data`, `where ~/data/sharepoint/field/Q1 #2 %/ملف.xlsx` → `web_url` equals `https://t.sharepoint.com/sites/x/Shared%20Documents/Field%20Data/Q1%20%232%20%25/%D9%85%D9%84%D9%81.xlsx`.
  - `test_fresh_exit_codes`: `last_ok` 1 h ago with `--within 2h` → 0, `--within 30m` → 1, unknown copy → 2.
  - `test_bar_states`: everything ok → `class` `"ok"` and empty `text`; one `signin` → class `"attention"`, text `"1"`, and tooltip naming `sharepoint login`; a copy running → class `"busy"`.

- [ ] **Step 2: Run** `python3 -m unittest discover -s modules/nixos/features/sharepoint/tests -v`. Expected: FAIL (`sharepoint_core` not found).

- [ ] **Step 3: Implement `sharepoint_core.py`.** Use `argparse` subcommands, `fcntl.flock` on `status.lock` around read-modify-write, and atomic write (`tempfile` in the same dir, then `os.replace`). `web_link` uses `urllib.parse.quote(path, safe="/")` per segment, appended to `web_url` with its own spaces quoted. Classification takes the first matching class over error-level `msg` texts, in the order signin, delete-guard, throttled, network, other.

- [ ] **Step 4: Run the tests.** Expected: all PASS. Then `nix build .#checks.x86_64-linux.sharepoint`. Expected: builds.

- [ ] **Step 5: Commit** `sharepoint: core for state, run classification, where/fresh/bar`.

### Task 2: Wire runs, check and connect into the core

**Files:**
- Modify: `modules/nixos/features/sharepoint.nix` (syncRun, check, login, cli, units, timer)
- Create: `modules/nixos/features/sharepoint/tests/test_rclone.py`

**Interfaces:**
- Consumes: Task 1 CLI.
- Produces:
  - syncRun keeps its signature `sharepoint-sync-run <name> <src> <maxdel> [extra…]`, and also:
    - runs `record-start` first and `record-end` last (exit code passed through);
    - logs with `--use-json-log --stats-log-level NOTICE --stats 0` to `$state/logs/copy-<name>.jsonl` (last run only);
    - passes `--exclude /.sharepoint.json`;
    - sets aside deleted and replaced files with `--backup-dir $state/set-aside/<name>/<stamp>`, pruned after 30 days.
  - `sharepoint status --json`, `sharepoint where <path>`, `sharepoint fresh <copy> --within <dur>` (exec into the core).
  - `sharepoint-login sites --json` → `[{"id","name","web_url"}]`; `sharepoint-login libraries <site-id-or-url> --json` → `[{"id","name","web_url"}]`; `sharepoint-login add <remote> <site-id-or-url> <library>` stays non-interactive when all three are given, and writes the library's `web_url` to remotes.json.
  - The check writes `record-remote` per remote, and its timer becomes `OnCalendar=hourly`.
  - The CLI exports `SHAREPOINT_MOUNT_DIR`, `SHAREPOINT_SYNC_DIR` and `SHAREPOINT_NIX_MOUNTS` for the core (one `coreEnv` attrset reused by the units).

- [ ] **Step 1: Write the failing integration tests** in `test_rclone.py`. Each runs the real syncRun script (path from `$SHAREPOINT_SYNC_RUN`; skip if unset) with local folders as the source (`src` is a plain path), with `XDG_STATE_HOME` and `HOME` in a tempdir:
  - `test_copy_records_ok`: 3 files → status `ok`, `transferred` 3, `.sharepoint.json` present, and a second run leaves `.sharepoint.json` alone (excluded).
  - `test_delete_guard_sets_aside_and_classifies`: dest has 5 extra files, `maxdel` 1 → exit non-zero, `error_class` `delete-guard`, and every file removed from the dest exists under `set-aside/<name>/`.
- [ ] **Step 2: Wire the check** to export `SHAREPOINT_SYNC_RUN` from the built script (`checks.sharepoint` runs the tests with it). Run `nix build .#checks.x86_64-linux.sharepoint`. Expected: FAIL on the two new tests.
- [ ] **Step 3: Implement the syncRun, check, login (`sites --json`, `libraries --json`, remotes.json) and CLI changes** listed under Produces. The backup runner joins in Task 4.
- [ ] **Step 4: Run** the unit tests and `nix build .#checks.x86_64-linux.sharepoint`. Expected: PASS. Then `just check`. Expected: every host OK.
- [ ] **Step 5: Add the "SharePoint data" section** to `modules/nixos/features/agent-env/guidelines.md` (three lines: copies under `~/data/sharepoint` are read-only mirrors; check `sharepoint fresh <copy> --within <age>` before relying on one and cite `sharepoint where <file>` for provenance; never run `sharepoint login`, ask the user). Run `python3 -m unittest discover -s modules/nixos/features/agent-env/tests`. Expected: PASS.
- [ ] **Step 6: Commit** `sharepoint: runs and checks report to status.json; where/fresh; list-driven connect`.

### Task 3: Notifications with actions (decision 2)

**Files:**
- Modify: `sharepoint_core.py` (subcommands `notify-scan`, `act`), `tests/test_core.py`
- Modify: `sharepoint.nix`: `sharepoint-alert@` becomes `sharepoint-notify.service`, triggered by `ExecStopPost` of every copy, backup, mount and check unit and by a path unit on `status.json`; the pause flag in ExecCondition; `preferences.sharepoint.pauseOnMetered` (bool, default true).

**Interfaces:**
- Produces:
  - `sharepoint-core notify-scan`: diffs status.json against `$state/notified.json` (`{problem_key: notification_id}`).
    - For each new problem it runs `notify-send -p -a SharePoint -u critical [-r id] --action=KEY=Label … --wait` in a detached child, records the id, and runs `act <key> <problem>` on click.
    - For each cleared problem it closes the notification through `busctl --user call org.freedesktop.Notifications /org/freedesktop/Notifications org.freedesktop.Notifications CloseNotification u <id>`.
  - Problem keys, titles and actions:
    - `signin`: "Sign in to SharePoint again". One for all remotes. Action `login`: runs `sharepoint login` via `systemd-run --user --collect`, which opens the browser.
    - `delete-guard:<copy>`: "<copy> stopped itself: N files would be deleted". Actions `force` (one run with `--max-delete none`) and `open-web`.
    - `edits:<copy>`: "<copy>: N local edits set aside". Action `show` (`xdg-open` the set-aside folder). Raised when `edits_set_aside > 0`.
    - `paused`: "Copying paused on a metered link". Action `force-all`.
    - `budget:<backup>`: "<backup> backup at P% of its budget" (80 or 95). Action `open`.
  - `sharepoint-core paused`: exit 0 when copying should pause, i.e. `$state/paused` exists, or `pauseOnMetered` and `agent-net --json` reports `"metered": true`. It is the `ExecCondition` of `sharepoint-copy@` and the nix sync units, and sets `paused` in status.json.
  - "Edits set aside" counting, in syncRun: before the run, list dest files newer than `synced-<name>`. After the run, count those found under this run's set-aside folder, and pass the count as `record-end --edits N`.

- [ ] **Step 1: Write the failing tests** in `test_core.py`, with fakebin `notify-send` (prints an id, logs argv) and `busctl`:
  - `test_signin_dedup_one_notification`: three remotes in `signin` → exactly one `notify-send` call; a second `notify-scan` → no new call.
  - `test_cleared_problem_closes`: signin, then all ok → one `busctl … CloseNotification u <id>`.
  - `test_delete_guard_actions`: a copy with `error_class` `delete-guard` → argv contains `--action=force=Copy anyway` and `--action=open-web=Open on SharePoint`.
  - `test_paused_metered`: fake `agent-net` printing `{"metered": true}` → `paused` exits 0; with the option off (`SHAREPOINT_PAUSE_ON_METERED=0`) → exits 1.
- [ ] **Step 2: Run the tests.** Expected: FAIL.
- [ ] **Step 3: Implement** `notify-scan`, `act` and `paused`, the edits counting in syncRun, and the unit changes. Delete the old `sharepoint-alert@` and `onFailure` wiring.
- [ ] **Step 4: Run the tests and `just check`.** Expected: PASS and every host OK.
- [ ] **Step 5: Commit** `sharepoint: actionable notifications, one per problem; pause on metered`.

### Task 4: Backups: journal, changes, restore, budget (decision 5 backend)

**Files:**
- Modify: `sharepoint.nix` (backupRun), `sharepoint_core.py` (subcommands `changes`, `restore`, `versions`, `budget-plan`), `tests/test_core.py`, `tests/test_rclone.py`

**Interfaces:**
- Produces:
  - backupRun:
    - logs JSON;
    - passes `--combined <dir>/journal/<stamp>.txt` (keeping only lines starting `+`, `-`, `*`);
    - calls `record-start`/`record-end backup …`;
    - calls `budget-plan` before syncing.
  - `sharepoint-core budget-plan <backup> --upstream-bytes N`: deletes the oldest `versions/<stamp>` folders (and their journals) until upstream + versions fit the budget, and prints the removed stamps. Exit 3 (class `budget`) when upstream alone exceeds the budget. It never touches `current/`.
  - `sharepoint-core changes [--backup B] --since <dur> [--json]`: lines `<iso stamp> <+|-|*> <path>` from journals.
  - `sharepoint-core versions <backup> [query]`: `[{"path","stamp","size"}]` across `versions/*/`, case-insensitive substring match.
  - `sharepoint-core restore <backup> <path> [--version <stamp>]`: copies from `versions/<stamp>/<path>` (or `current/<path>`) to `~/Restored/<backup>/<path>`, never overwriting (it appends ` (2)`). Prints the destination.
  - `sharepoint changes|versions|restore …` in the CLI exec into the core.

- [ ] **Step 1: Write the failing tests:**
  - `test_budget_prunes_oldest_versions_first`: versions `2026-11-01T0000` (60 B), `2026-11-15T0000` (60 B) and current 100 B, budget 200 B, upstream 100 B → removes only `2026-11-01T0000`.
  - `test_budget_refuses_when_upstream_too_big`: upstream 300 B and budget 200 B → exit 3, nothing removed.
  - `test_changes_since`: two journals 2 days and 10 days old → `--since 7d` returns only the first's lines.
  - `test_restore_unicode_path`: `versions/2026-11-15T0000/تقارير/ملف 1.xlsx` → restored to `~/Restored/b/تقارير/ملف 1.xlsx`; a second restore → `ملف 1 (2).xlsx`.
  - `test_rclone.py::test_backup_journal_and_versions` (real rclone, local folders): a changed and a deleted file → the journal has `*` and `-` lines, and both files are under `versions/<stamp>/`.
- [ ] **Step 2: Run the tests.** Expected: FAIL.
- [ ] **Step 3: Implement** the above. Raise `budget:<backup>` at 80% and 95% via the status fields (`bytes_current + bytes_versions` against `budget_bytes`); Task 3's scan picks it up.
- [ ] **Step 4: Run the tests, `nix build .#checks.x86_64-linux.sharepoint` and `just check`.** Expected: PASS.
- [ ] **Step 5: Commit** `sharepoint: backup journal, changes, restore, budget pruning oldest-first`.

### Task 5: The bar glyph

**Files:**
- Modify: `modules/nixos/features/waybar.nix` (module `custom/sharepoint` in `modules-right`, before `cpu`)
- Modify: `sharepoint.nix` (`pkill -RTMIN+14 waybar || true` after each `status.json` write, done in the core's atomic writer with the signal number from `SHAREPOINT_BAR_SIGNAL`)

**Interfaces:**
- Consumes: `sharepoint-core bar`.
- The module follows `custom/removable`'s shape: `return-type = "json"`, `hide-empty-text = true`, `signal = 14`, `interval = 300`, `on-click` = the launcher deeplink from Task 6, `on-click-right` = `xdg-open ~/data/sharepoint`. The glyph is `󰏊` from the font the bar already uses. CSS classes are `ok` (hidden), `busy` and `attention`, coloured from the palette tokens the bar already uses for warning and info.

- [ ] **Step 1: Add the module and the signal.** Gate it with `lib.hasAttrByPath ["preferences" "sharepoint"] config`.
- [ ] **Step 2: Verify.** Run `just eval butternut` and `just eval hazel`; both should be OK (hazel has no sharepoint, so the module is absent). Then `nix eval --raw .#nixosConfigurations.butternut.config.home-manager.users.<user>.programs.waybar.settings.mainBar.modules-right --apply builtins.toJSON | grep custom/sharepoint`.
- [ ] **Step 3: Commit** `waybar: SharePoint glyph, quiet when all is well`.

### Task 6: The launcher extension (1A, decisions 5 and 6 in the launcher)

**Files:**
- Create `modules/nixos/features/vicinae/extensions/sharepoint/` with `package.json` (name `sharepoint`, author `hfahmi`, same deps and scripts as the wallpaper extension), `package-lock.json` (`npm install --package-lock-only` with the dev shell's node), `tsconfig.json` (copied), `assets/icon.svg`, and `src/lib.ts`, `src/sharepoint.tsx`, `src/connect.tsx`, `src/backups.tsx`.
- Modify `sharepoint.nix` to register the extension (`config.lib.vicinae.mkExtension { name = "sharepoint"; src = ./vicinae/extensions/sharepoint; }`, path relative to the feature) inside the `home-manager.users.${user}` block when vicinae is enabled. Add a `sharepoint-index` service and a daily timer (`rclone lsf -R --files-only <remote>:` → `~/.cache/sharepoint/index/<remote>.txt`) for each remote in status.json.

**Interfaces:**
- Consumes:
  - `sharepoint status --json`, `sharepoint where`, `sharepoint changes --since 7d --json`, `sharepoint versions <b> <q>`, `sharepoint restore`;
  - `sharepoint-login sites --json`, `libraries <site> --json` and `add <remote> <site> <library>`;
  - `sharepoint copy|uncopy|mount|unmount|sync|login`.
- `lib.ts`: `run(args: string[]): Promise<string>` (execFile `sharepoint`, as `lib.ts:268` in the wallpaper extension does), `status(): Promise<Status>` (types mirror the State formats section), `ago(iso: string|null): string` ("4 min ago", "never").
- Commands (package.json `mode: "view"`):
  - **`sharepoint` "SharePoint"**, the frame `1A` on the page. Sections in order:
    - Needs attention: rows whose state isn't ok; the first row's primary action is the fix.
    - Copies: each with age, nix or ad hoc, and source.
    - Mounts.
    - Backups: one summary row that opens the backups command.
    - Libraries: each from remotes.json.

    Row actions:
    - Copy again now (`sync <name>`);
    - Open folder;
    - Open on SharePoint (`where` → `Action.OpenInBrowser`);
    - Copy link;
    - Stop keeping offline (`uncopy`, after a confirm alert, files stay);
    - Sign in again (`login`).

    Typing searches row names, then the index files for file names (first 50 hits, each with "Open on SharePoint" and "Copy link"). A library row pushes a folder browser (`rclone lsjson --max-depth 1 <remote>:<path>` through `run`) with "Keep this folder offline" (`copy <slug> <remote>:<path>`). The footer shows total cache size (`du -sb ~/.cache/rclone-sharepoint/vfs`) and an action "Show cache", which lists the 20 largest cached files (view only).
  - **`connect` "Connect SharePoint Library"**, frame `6A`. Three steps:
    1. A sign-in line stating "Read-only: this PC can read your SharePoint files, never change them", with a "Sign in" action when no account remote exists.
    2. Site list (searchable).
    3. Library list, then a name prefilled from the site slug, then `add`, then a toast with "Mount now" and "Keep a folder offline" actions.
  - **`backups` "SharePoint Backups"**, frame `5A`:
    - per backup: size against budget (a progress accessory), last run, versions kept;
    - "Changed this week" section;
    - search box → `versions` hits with "Restore" (→ `restore`, toast with the destination, "Open folder");
    - "nearly full" state at ≥ 80%.
- Deeplink for the bar's `on-click`: check vicinae's extension deeplink form with `vicinae deeplink --help` or its docs (expected `vicinae://extensions/hfahmi/sharepoint/sharepoint`), and put the verified string in Task 5's module.

- [ ] **Step 1: Write `lib.ts`** with `ago()`, plus a tiny `node --test` file `src/lib.test.ts` (compiled by the extension build, or run with `node --experimental-strip-types`): `ago(null)` → `"never"`, 90 s → `"1 min ago"`, 2 h → `"2 h ago"`.
- [ ] **Step 2: Build the three commands** against the frames on the review page (`design/sharepoint/sharepoint.html` views 1A, 5A, 6A; their Notes list the exact behaviour).
- [ ] **Step 3: Verify** `nix build .#nixosConfigurations.butternut.config.home-manager.users.<user>.programs.vicinae.extensions` (or the derivation `mkExtension` returns) builds, and `just check` passes.
- [ ] **Step 4: Ask the user to try it after deploying.** It can't run headless: list the three commands and what each should show, in the hand-back.
- [ ] **Step 5: Commit** `vicinae: SharePoint extension (copies, connect, backups)`.

### Task 7: Hand-back

- [ ] **Step 1: Run** `just check`, the sharepoint and agent-env test suites, and `nix build .#checks.x86_64-linux.sharepoint`. Expected: all pass.
- [ ] **Step 2: Update** `ARCHITECTURE.md`'s sharepoint row and the header comment of `sharepoint.nix` (core, status.json, notifications, launcher).
- [ ] **Step 3: Run** `nix run .#fleet -- affects` and put its `Affects:` line in the PR body. Expected: butternut, and hazel only for the guidelines and waybar changes.
- [ ] **Step 4:** `agent-push`, then `gh pr create`, with the deploy steps for the user (`just deploy butternut`, `sharepoint login`, `sharepoint add`, open "SharePoint" in the launcher).
