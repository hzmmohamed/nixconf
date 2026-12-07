# SharePoint Snapshot Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** `sharepoint snapshot <dest>`: a resumable one-off copy of every reachable SharePoint site (libraries + lists) onto an exFAT drive, ending with a manifest and README that never overstate coverage.

**Architecture:** Three new stdlib Python modules in `modules/nixos/features/sharepoint/`, registered with the `sharepoint-core` argparse like `sp_doctor`/`sp_links`: `sp_snapshot_state.py` (pure: names, state.json, verdict, manifest/README), `sp_snapshot_discover.py` (Graph: auth, sites/subsites/drives/lists, list export), `sp_snapshot.py` (run loop around `rclone copy`, verification, CLI, detaching). The shell `sharepoint` CLI passes the new verbs through to `sharepoint-core`.

**Tech Stack:** Python 3 stdlib, rclone 1.76 (onedrive backend), Microsoft Graph v1.0, systemd user transient units, Nix (`features/sharepoint.nix`).

**Spec:** `docs/superpowers/specs/2026-12-07-sharepoint-snapshot-design.md` (read it first; it holds the why and the settled decisions).

## Global Constraints

- Stdlib only. Tests: `python3 -m unittest discover -s modules/nixos/features/sharepoint/tests -v` (also the flake check `checks.x86_64-linux.sharepoint`); fakes from `tests/fakegraph.py` (`SHAREPOINT_GRAPH_URL`) and `tests/fakebin.py` (fake `rclone`, `systemd-run`, `systemctl`).
- Read-only on SharePoint: no Graph call other than GET (plus the token POST to `login.microsoftonline.com` for app auth).
- `rclone copy`, never `sync`; nothing ever deletes on `<dest>`.
- Statuses exactly: `pending`, `copying`, `done`, `failed`, `not-accessible`.
- Auth modes exactly: `user` (remote from `SHAREPOINT_ACCOUNT_REMOTE`, default `sharepoint-account`), `app` (remote `sharepoint-app`, env `SHAREPOINT_APP_REMOTE` overrides).
- Layout: `<dest>/README.txt`, `<dest>/_snapshot/{state.json,manifest.csv,plan.json,lock,logs/}`, `<dest>/<Site>/<Library>/`, `<dest>/<Site>/_lists/<List>.{json,csv}`, subsites at `<dest>/<Site>/_subsites/<Sub>/…`.
- Library exclusion: drive named `Preservation Hold Library` (exact, case-insensitive). Personal sites: webUrl containing `/personal/`.
- rclone copy flags (values pinned, tune only after the live trial in Task 7): `--local-encoding Slash,LtGt,DoubleQuote,Colon,Question,Asterisk,Pipe,BackSlash,Ctl,RightSpace,RightPeriod,InvalidUtf8,Dot --ignore-size --ignore-checksum --modify-window 1s --transfers 4 --tpslimit 8 --retries 5 --low-level-retries 20 --onedrive-expose-onenote-files --use-json-log --log-level NOTICE --stats 24h --stats-log-level NOTICE --log-file <log>`.
- Exit codes: 0 ok (every row done), 1 finished with failed/not-accessible rows, 2 usage, 3 doesn't fit, 4 destination gone / not a mount point, 5 already running, 6 sign-in missing or expired (same meaning as `sp_graph.SignInError` callers).
- Public repo: test fixtures use invented names only ("Alpha Site", "Beta Site"); never real site names.
- The app secret lives only in rclone.conf (obscured by rclone); never in state, logs, manifest, argv of a long-running process, or the repo.

## Review Focus

1. Drive unplugged mid-library: run stops with exit 4, the row stays `copying` (re-run redoes it), no traceback; manifest written if `<dest>` still writable. Test in Task 6.
2. Sign-in dies mid-run: run stops at that library with exit 6, row `failed` class `signin`, later rows untouched `pending`, manifest written. Test in Task 6.
3. Second snapshot started while one runs: refuses with exit 5, doesn't touch state. Test in Task 6.
4. Two sites with the same (or case-only different) display name, and a new site appearing on a later run that sorts first: folders distinct and unchanged across runs. Test in Task 1.
5. Graph answers 429/503 with `Retry-After` during discovery or list export: waits that long (capped at 120 s, max 8 tries), then succeeds; persistent 403 → `not-accessible`, not a crash. Test in Task 3.

---

### Task 1: Names and state (pure)

**Files:**
- Create: `modules/nixos/features/sharepoint/sp_snapshot_state.py`
- Test: `modules/nixos/features/sharepoint/tests/test_snapshot_state.py`

**Interfaces:**
- Produces:
  - `exfat_name(display: str) -> str`: rclone's Windows encoding applied to one name: `/ \ : * ? " < > |` → fullwidth `／ ＼ ： ＊ ？ ＂ ＜ ＞ ｜`; control chars c → `chr(0x2400 + ord(c))`; one trailing space → `␠`; one trailing `.` → `．`; `"."`/`".."` → `．`/`．．`; empty → `_`.
  - `class State` with `State.load(dest: Path) -> State` (missing file → empty), `.save()` (atomic: write `state.json.tmp`, `os.replace`), `.rows: dict[str, dict]`, `.folders: dict[str, str]` (key → relative folder), `.started`, `.runs: list[dict]` (each `{"started","ended","auth","exit"}`).
  - Row keys: library `f"lib:{site_id}:{drive_id}"`, list `f"list:{site_id}:{list_id}"`, site `f"site:{site_id}"`. Row fields: `kind` (`library`|`list`), `site`, `site_url`, `name`, `web_url`, `folder`, `upstream_bytes`, `files`, `bytes`, `status`, `error_class`, `errors` (≤ 20 strings), `auth`, `last_attempt`, `attachments` (lists only: bool).
  - `State.folder_for(key: str, display: str, parent: str = "") -> str`: returns the existing assignment if `key` has one; else `exfat_name(display)` under `parent`, suffixed ` (2)`, ` (3)`, … when any assigned folder under the same parent matches case-insensitively; records and returns it.
  - `State.upsert(key: str, **fields) -> dict`: creates the row as `pending` if new; never downgrades an existing `done` row's status.
  - `next_action(row: dict, auth: str) -> str`: `"skip"` iff `status == "done"` and (`row["auth"] == auth` or `row["auth"] == "app"`); else `"run"`.
  - `verdict(state: State, auth_modes: set[str]) -> tuple[str, list[dict]]`: `("incomplete", bad)` when any row isn't `done`; else `("complete", [])` only if `auth_modes == {"app"}`-complete (every row's `auth == "app"`); else `("complete-visible", [])`.

- [ ] **Step 1: Write the failing tests** in `test_snapshot_state.py`:
  - `test_exfat_name`: `exfat_name('a:b?c') == 'a：b？c'`, `exfat_name('x|y"z') == 'x｜y＂z'`, `exfat_name('Report. ') == 'Report.␠'`, `exfat_name('End.') == 'End．'`, `exfat_name('..') == '．．'`, `exfat_name('ok') == 'ok'`.
  - `test_folder_dedupe_case_insensitive`: `folder_for("site:1","Documents")=="Documents"`, `folder_for("site:2","documents")=="documents (2)"`, `folder_for("site:3","DOCUMENTS")=="DOCUMENTS (3)"`.
  - `test_folder_stable_across_runs`: assign `site:B`→"Beta Site", save, load, then assign a new `site:A` "Beta Site" → `"Beta Site (2)"` and `site:B` still `"Beta Site"`.
  - `test_folder_under_parent`: same display under two parents both get the bare name.
  - `test_upsert_never_downgrades_done`.
  - `test_next_action`: done/user + user → skip; done/user + app → run; done/app + user → skip; failed → run; copying → run.
  - `test_verdict`: all done by app → complete; all done, one by user → complete-visible; one `not-accessible` → incomplete with that row.
  - `test_save_atomic`: after `save()` no `state.json.tmp` remains and JSON loads.
- [ ] **Step 2: Run** `python3 -m unittest modules/nixos/features/sharepoint/tests/test_snapshot_state.py -v` from the repo root (or `-s` discover); expect ImportError.
- [ ] **Step 3: Implement** the interfaces above in `sp_snapshot_state.py`.
- [ ] **Step 4: Run** the tests; expect all PASS.
- [ ] **Step 5: Commit** `feat(sharepoint): snapshot names and state`.

### Task 2: Manifest and README

**Files:**
- Modify: `modules/nixos/features/sharepoint/sp_snapshot_state.py`
- Test: `modules/nixos/features/sharepoint/tests/test_snapshot_state.py`

**Interfaces:**
- Consumes: `State`, `verdict` (Task 1).
- Produces:
  - `write_manifest(dest: Path, state: State) -> None`: `_snapshot/manifest.csv`, columns exactly `site,site_url,kind,name,folder,upstream_bytes,files_or_items,bytes,status,error_class,auth,last_attempt`, rows sorted by folder; atomic.
  - `render_readme(state: State) -> str` and `write_readme(dest, state)` (atomic, `README.txt`, CRLF line endings so Notepad shows it right).
- README content, in order: first line by verdict: `INCOMPLETE: N of M items were not copied (see the list below and _snapshot/manifest.csv).` / `Complete for what the account used could see (S sites). Sites and folders it cannot see are not included.` / `Complete: every site in the tenant, as seen by the backup app.`; then run dates, auth modes, site/library/list counts, totals; "Not included:" list exactly: older file versions, site pages as pages, Teams chat and channel messages, OneDrives, list item attachments, permissions and sharing, the Preservation Hold Library; then "File names: characters exFAT cannot store (: ? * \" < > | \\) were replaced with full-width look-alikes (：？＊＂＜＞｜＼)."; then "This drive is not encrypted."; then, if incomplete, one line per bad row (`folder — status — error_class`).

- [ ] **Step 1: Failing tests**: `test_manifest_columns_and_order`, `test_readme_incomplete_first_line` (one failed row → starts with `INCOMPLETE: 1 of 3`), `test_readme_visible_never_says_complete_tenant` (user-auth all done → contains `Complete for what the account used could see`, not `every site in the tenant`), `test_readme_lists_exclusions` (each exclusion phrase present), `test_readme_crlf`.
- [ ] **Step 2: Run**, expect FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run**, expect PASS.
- [ ] **Step 5: Commit** `feat(sharepoint): snapshot manifest and README`.

### Task 3: Discovery and list export (Graph)

**Files:**
- Create: `modules/nixos/features/sharepoint/sp_snapshot_discover.py`
- Test: `modules/nixos/features/sharepoint/tests/test_snapshot_discover.py`

**Interfaces:**
- Consumes: `sp_graph.Graph`, `sp_graph.SignInError`, `sp_graph.rclone_dump`, `sp_graph.base_url`.
- Produces:
  - `class AppGraph(sp_graph.Graph)`: `ensure_token` does the client-credentials flow from `rclone_dump()[app_remote]` (`tenant`, `client_id`, `client_secret` revealed with `rclone reveal`), POST `https://login.microsoftonline.com/{tenant}/oauth2/v2.0/token` (base overridable by env `SHAREPOINT_LOGIN_URL` for tests), scope `https://graph.microsoft.com/.default`; refreshes when < 5 min left. Missing remote or a 400/401 from the token endpoint → `SignInError("app")` (extend `SignInError` so kind `app` says "run `sharepoint snapshot-app-setup`").
  - `graph_for(auth: str) -> sp_graph.Graph`.
  - `get_all(g, path: str, sleep=time.sleep) -> tuple[int, list[dict]]`: follows `@odata.nextLink`; on 429/503 sleeps `Retry-After` (default 10, cap 120) up to 8 tries; returns `(status, values)`; 401 → `SignInError`; other non-2xx → `(status, [])`.
  - `discover(g, auth: str) -> list[dict]`: sites (`user`: `/sites?search=*&$select=id,displayName,webUrl`; `app`: `/sites/getAllSites?$select=id,displayName,webUrl`), minus `/personal/`; each site recursively expanded with `/sites/{id}/sites?$select=id,displayName,webUrl` (subsites carry `parent_id`; dedupe by id, as getAllSites may list them too). Per site: `drives` from `/sites/{id}/drives?$select=id,name,webUrl,quota` minus Preservation Hold Library, each `{id,name,web_url,bytes}`; `lists` from `/sites/{id}/lists?$select=id,displayName,webUrl,list` minus `list.hidden` and `list.template == "documentLibrary"`; `access`: `"ok"` or `"not-accessible"` when drives answers 403/404.
  - `export_list(g, site_id: str, list_id: str, out_base: Path) -> dict`: items via `/sites/{site_id}/lists/{list_id}/items?$expand=fields` (get_all); writes `out_base.with_suffix(".json")` (the raw `value` items) and `.csv` (one column per field name seen, sorted, `id` first; nested values JSON-encoded); returns `{"items": n, "attachments": any(item.fields.Attachments)}`; atomic writes.

- [ ] **Step 1: Failing tests** with FakeGraph (route keys are unquoted paths with query, as in `test_links.py`):
  - `test_discover_user_sites_drives_lists`: two sites, one personal (excluded), drives incl. `Preservation Hold Library` (excluded), lists incl. a hidden one and a documentLibrary (both excluded).
  - `test_discover_subsites_nested_and_deduped`: site A has subsite A1 which also appears in the top-level listing; result has A1 once with `parent_id == A`.
  - `test_discover_403_site_not_accessible`.
  - `test_get_all_retry_after` (Review Focus 5): route answers `[429 Retry-After: 3, 200]`; injected `sleep` called with 3; values returned.
  - `test_get_all_pagination`.
  - `test_app_token_flow`: fake login route returns `{"access_token":"T","expires_in":3600}`; a following Graph GET carries `Authorization: Bearer T`; the POST body contains `grant_type=client_credentials` and the scope; fake `rclone` serves `config dump` and `reveal`.
  - `test_app_missing_remote_signin_error`.
  - `test_export_list_json_csv`: two items, fields `{Title, Status, Attachments}`; CSV header `id,Attachments,Status,Title`; return `{"items":2,"attachments":True}` when one has `Attachments: true`.
- [ ] **Step 2: Run**, expect FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run**, expect PASS.
- [ ] **Step 5: Commit** `feat(sharepoint): snapshot discovery and list export`.

### Task 4: Copying and verifying one library

**Files:**
- Create: `modules/nixos/features/sharepoint/sp_snapshot.py`
- Test: `modules/nixos/features/sharepoint/tests/test_snapshot_run.py`

**Interfaces:**
- Consumes: `sharepoint_core.classify` (error class from rclone JSON log lines).
- Produces:
  - `COPY_FLAGS: list[str]` (the Global Constraints flag list, minus `--log-file`).
  - `remote_spec(auth: str, drive_id: str) -> str`: `f"{remote},drive_id={drive_id},drive_type=documentLibrary:"` with the auth's remote.
  - `copy_library(spec: str, dest_dir: Path, log: Path, popen=subprocess.Popen) -> dict`: runs `rclone copy spec dest_dir *COPY_FLAGS --log-file log`; returns `{"exit", "files", "bytes", "error_class", "errors"}` from the final stats line and `classify` of the log's error lines. Keeps the child handle on a module-level so a SIGTERM handler can terminate it.
  - `verify_library(spec: str, dest_dir: Path) -> list[str]`: `rclone lsf -R --files-only --onedrive-expose-onenote-files` on `spec` and on `dest_dir` (with the same `--local-encoding`, which decodes local names back); returns upstream names missing locally (≤ 20 shown, count separately is fine).

- [ ] **Step 1: Failing tests** with FakeBin `rclone`: `test_copy_args_exact` (argv equals `["copy", spec, str(dir), *COPY_FLAGS, "--log-file", str(log)]`, and contains no `sync`), `test_copy_parses_stats` (fake writes a JSON log with a final stats line `{"stats":{"transfers":3,"bytes":1234,"errors":0}}` → files 3, bytes 1234), `test_copy_signin_class` (error line with `invalid_grant` → `error_class == "signin"`), `test_verify_reports_missing`.
- [ ] **Step 2: Run**, expect FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run**, expect PASS.
- [ ] **Step 5: Commit** `feat(sharepoint): snapshot library copy and check`.

### Task 5: Plan and space check

**Files:**
- Modify: `modules/nixos/features/sharepoint/sp_snapshot.py`
- Test: `modules/nixos/features/sharepoint/tests/test_snapshot_run.py`

**Interfaces:**
- Consumes: `discover`, `State`, `folder_for`, `upsert`.
- Produces: `plan(dest: Path, auth: str, g, only: str | None) -> dict`: discovers, assigns folders (site folders at top level; subsites under `<parent folder>/_subsites`; libraries and `_lists` under the site folder), upserts rows (sites with `access == "not-accessible"` get one row `site:<id>` with that status), writes `_snapshot/plan.json` (`{"sites","libraries","lists","upper_bound_bytes","free_bytes","fits"}`), saves state; `only` keeps sites whose display name contains it (case-insensitive). `free_bytes` via `shutil.disk_usage(dest)`. `fits = upper_bound_bytes - already_copied_bytes <= free_bytes`.

- [ ] **Step 1: Failing tests**: `test_plan_writes_plan_and_rows`, `test_plan_only_filter`, `test_plan_fits_false` (mock disk_usage small), `test_plan_preserves_folders_on_rerun` (a new site appears sorting first; old folders unchanged — Review Focus 4 end to end).
- [ ] **Step 2: Run**, expect FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run**, expect PASS.
- [ ] **Step 5: Commit** `feat(sharepoint): snapshot plan and space check`.

### Task 6: The run loop

**Files:**
- Modify: `modules/nixos/features/sharepoint/sp_snapshot.py`
- Test: `modules/nixos/features/sharepoint/tests/test_snapshot_run.py`

**Interfaces:**
- Consumes: Tasks 1–5.
- Produces: `run(dest: Path, auth: str, only: str | None, force_space: bool, allow_not_mount: bool) -> int` (exit codes from Global Constraints).
- Behaviour:
  1. `dest` must exist and be `os.path.ismount` (unless `allow_not_mount`), else 4.
  2. Lock `_snapshot/lock` with `fcntl.flock(LOCK_EX | LOCK_NB)`; held elsewhere → print who/when (pid, start) and return 5 without touching state.
  3. `plan(...)`; not `fits` and not `force_space` → return 3.
  4. For each library row in folder order where `next_action == "run"`: set `copying`, `auth`, `last_attempt`, save; `copy_library`; then `verify_library` when exit 0 and no errors; `done` only if exit 0, zero errors, nothing missing; else `failed` with `error_class` (`missing` when verification found gaps). Lists: `export_list`, `done` / `failed` / `not-accessible` (403) likewise. Save after every row.
  5. Stop conditions: `error_class == "signin"` or `SignInError` → stop, return 6. `dest` no longer a mount / `OSError` with errno ENOENT, EIO or ENODEV on dest → stop, return 4, leave the row `copying`.
  6. SIGTERM/SIGINT: terminate the rclone child, leave the row `copying`, write manifest, exit 143/130.
  7. Always (in `finally`, when `dest` is still writable): append to `state.runs`, `write_manifest`, `write_readme`.
  8. Return 0 if verdict isn't `incomplete`, else 1.

- [ ] **Step 1: Failing tests** (FakeGraph + FakeBin rclone; `allow_not_mount=True`):
  - `test_run_happy_path`: two libraries + one list → all `done`, README first line `Complete for what the account used could see`, exit 0.
  - `test_run_resume_skips_done`: second run calls `rclone copy` zero times.
  - `test_run_app_reruns_user_done`: rows done under user; run with `auth="app"` copies them again; a further app run copies none.
  - `test_run_signin_stops` (Review Focus 2): first library's fake log has `invalid_grant` → exit 6, row `failed`/`signin`, second row still `pending`, README starts `INCOMPLETE`.
  - `test_run_dest_gone` (Review Focus 1): fake rclone removes `dest/_snapshot`'s parent mount marker (use `allow_not_mount=False` with `os.path.ismount` patched to flip to False after the first copy) → exit 4, row `copying`.
  - `test_run_already_running` (Review Focus 3): hold the flock in the test → exit 5, state.json unchanged (mtime).
  - `test_run_refuses_when_not_fitting`: exit 3, no `rclone copy` call.
  - `test_run_verify_missing_marks_failed`.
- [ ] **Step 2: Run**, expect FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run**, expect PASS.
- [ ] **Step 5: Commit** `feat(sharepoint): snapshot run loop`.

### Task 7: CLI, detaching, app setup, Nix wiring, docs, live trial

**Files:**
- Modify: `modules/nixos/features/sharepoint/sp_snapshot.py` (`register(sub)`, `cmd_snapshot`, `cmd_snapshot_status`, `cmd_snapshot_app_setup`)
- Modify: `modules/nixos/features/sharepoint/sharepoint_core.py` (import + `sp_snapshot.register(sub)` next to `sp_doctor.register(sub)`, ~line 1325)
- Modify: `modules/nixos/features/sharepoint.nix`: dispatch `snapshot | snapshot-status | snapshot-app-setup` → `exec sharepoint-core "$@"` (next to the `open | search | doctor` case, ~line 996); usage text; one paragraph in the header comment; add `pkgs.systemd` is already on the core's PATH (check).
- Modify: `ARCHITECTURE.md` (sharepoint row: mention `snapshot`).
- Test: `modules/nixos/features/sharepoint/tests/test_snapshot_run.py`

**Interfaces:**
- `sharepoint snapshot <dest> [--auth user|app] [--plan] [--only S] [--force-space] [--allow-not-mount] [--foreground]`: without `--foreground`, re-execs itself via `systemd-run --user --unit sharepoint-snapshot --collect --property=KillMode=mixed --setenv=SHAREPOINT_ACCOUNT_REMOTE=… sharepoint-core snapshot <abs dest> … --foreground` (refuse with 5 if `systemctl --user is-active sharepoint-snapshot` says active), prints how to follow (`sharepoint snapshot-status <dest>`, `journalctl --user -u sharepoint-snapshot -f`). `--plan` always runs in the foreground and prints the plan summary (sites, libraries, lists, upper bound, free, fits).
- `sharepoint snapshot-status <dest> [--json]`: from state.json: counts per status, bytes copied vs upper bound, current `copying` row, last 5 failures, whether the unit is active.
- `sharepoint snapshot-app-setup`: prompts (getpass for the secret; plain input for tenant and client id; refuses without a terminal), runs `rclone config create sharepoint-app onedrive client_credentials=true tenant=… client_id=… client_secret=… drive_type=business config_refresh_token=false --non-interactive`, then tests with `AppGraph.ensure_token()` and a `GET /sites/getAllSites?$top=1`; prints the site count it can see.

- [ ] **Step 1: Failing tests**: `test_cli_detaches_via_systemd_run` (fake `systemd-run` argv starts with `--user --unit sharepoint-snapshot` and ends with `--foreground`), `test_cli_refuses_when_unit_active` (exit 5), `test_status_json_counts`.
- [ ] **Step 2: Run**, expect FAIL.
- [ ] **Step 3: Implement** the CLI and the wiring above.
- [ ] **Step 4: Run** the whole suite: `python3 -m unittest discover -s modules/nixos/features/sharepoint/tests -v`, all PASS; then `nix build --no-link .#checks.x86_64-linux.sharepoint` and `just check` (or the raw commands in `justfile`), all green.
- [ ] **Step 5: Live trial (read-only, on butternut, user sign-in):** `nix run .#…` isn't needed; run the module directly with the env the wrapper sets: `SHAREPOINT_ACCOUNT_REMOTE=sharepoint-account python3 modules/nixos/features/sharepoint/sharepoint_core.py snapshot <scratch>/trial --plan --allow-not-mount` → prints ~83 sites, ~112 libraries, upper bound ~347 GiB. Then copy one small site: `… snapshot <scratch>/trial --only "<a site under 1 GB from the plan>" --allow-not-mount --foreground` → exit 0 or 1 with reasons in the manifest; read README.txt and manifest.csv. Delete the trial dir afterwards (`rm -r` is denied to agents: leave it in the scratchpad and say so). Report any flag tuning in the PR body. Never paste real site names into the repo.
- [ ] **Step 6: Commit** `feat(sharepoint): snapshot command, detaching and app setup`; then `nix run .#fleet -- affects`, `agent-push`, `gh pr create` with the `Affects:` line.
