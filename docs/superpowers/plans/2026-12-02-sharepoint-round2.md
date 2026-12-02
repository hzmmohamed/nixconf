# SharePoint round 2 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build the round-2 picks `7A 8B 9A 10:yes 11A`: a pasted SharePoint link (or a name) leads to the local file; agents change files through a working copy and a checked upload; only allowed folders take an upload, through a second, read-write sign-in; Thunar's right-click offers what to do about the lock; each project site becomes one folder `~/work/tfc/<project>/`.

**Architecture:** The stdlib Python core stays the owner of all state. New code goes in sibling modules next to `sharepoint_core.py`, each registering its own subcommands. The bash CLI only dispatches to the core, plus rclone/systemd. A small Graph client (urllib) gets its access token from rclone, as `sharepoint-login` does today. It points at `$SHAREPOINT_GRAPH_URL`, so tests can run a local fake Graph server. Uploads go through Graph, never rclone, so each one carries `If-Match`. Mounts, copies and backups keep the read-only remote and `--read-only`.

**Tech Stack:** Nix (flake-parts), bash `writeShellApplication`, Python 3 stdlib + `unittest` (flake check `checks.sharepoint`), rclone 1.76, systemd user units, Microsoft Graph v1.0, vicinae extension (TypeScript, `@vicinae/api` 0.23.2), Thunar 4.20 custom actions.

**Spec:** `design/sharepoint/decision.md` ("Round 2 (decided)") and `design/sharepoint/sharepoint.html` (decisions 7–11, their frames and Notes, and the Appendix "Round 2, for engineering"). The round-1 plan `docs/superpowers/plans/2026-12-02-sharepoint-ux.md` holds the state formats this plan extends.

## Global Constraints

- The read-only account remote (`auth.accountRemote`, scopes `auth.scopes`) and every mount, copy and backup stay read-only. Only `send`, `undo` and `doctor`'s probe use the write remote.
- The write remote is `auth.writeRemote` (default `sharepoint-write`), with scopes `auth.writeScopes` (default `Files.ReadWrite.All Sites.Read.All offline_access`), and rclone `description=sharepoint-write`. That description doesn't start with `sharepoint-nix`, so `login` never hands it the read token, and `check` and the index skip it.
- No delete and no rename anywhere in `send`. The one exception is `doctor`, which deletes the probe file it created itself in the same run.
- Agents never sign in: only the user runs `sharepoint login` and `sharepoint login --write`.
- Exit codes for the new commands are: 0 ok; 1 other failure; 2 bad input or not a SharePoint link; 3 library not connected (`open`), or SharePoint's file changed or the name is taken (`send`); 4 no access (`open`), or writing not allowed here (`edit`, `send`); 5 queued because the file is open in Word (`send`); 6 the read or write sign-in is missing or expired. Exit 3 from `sharepoint sites`/`add` (round 1) is unchanged.
- Python is stdlib only. The extension uses only `@vicinae/api`. There are no new flake inputs (the link is metered).
- Ad hoc template instances are linked by hand (the CLI's `want()`). Templates get no `[Install]`, and nothing uses `systemctl add-wants`.
- Tests never touch `~/.config/rclone` or the live `~/.local/state/sharepoint`: everything runs in temp dirs, with a fake `rclone` and a fake Graph server.
- Existing paths keep working: `~/<mountDir>/<remote>` and `~/data/sharepoint/<name>`.
- Before every commit run `just check` and `python3 -m unittest discover -s modules/nixos/features/sharepoint/tests`. When the core or runners change, also run `nix build .#checks.x86_64-linux.sharepoint`. When the extension changes, run `nix build .#checks.x86_64-linux.sharepoint-launcher` and build the extension.
- Commit messages end with `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. New files get `git add -N`. Never use `--no-verify`.

## Review Focus

1. **A send races a colleague's save.** The eTag is re-checked right before the upload, and the upload carries `If-Match`. A 412, or any eTag/cTag mismatch, sends nothing and exits 3 with the frame's "stopped … choose" text. Tests (Task 4): `test_send_refuses_when_etag_changed`, `test_send_412_from_server`.
2. **A tenant behaviour isn't what we assumed.** `/shares` refused (403/400) → `open` exits 4 and says to paste the address-bar link or search by name. If-Match ignored on upload sessions → the eTag is re-checked after the session is created and before any chunk goes up. Tests: Task 1 `test_open_share_link_refused_is_exit_4`, Task 4 `test_large_send_rechecks_before_chunks`.
3. **Paths with spaces, `#`, `%`, quotes or Arabic letters** in links, project folder names, draft paths and uca.xml commands. Tests: Task 1 `test_open_plain_link_arabic_and_percent`, Task 2 `test_project_slug_collision_and_arabic_site`, Task 7 `test_uca_command_quotes_path`.
4. **Project folder names collide** with existing entries in `~/work/tfc` (`repos/`, the old `sharepoint/` mount root, a file). A suffix is used and nothing existing is touched. Old paths become symlinks only when they are empty mount points. Test: Task 2 `test_project_slug_collision_and_arabic_site`, `test_legacy_mount_dir_becomes_symlink_only_when_empty`.
5. **An agent widens its own access.** `allow-write` without a terminal and without `SHAREPOINT_FROM_LAUNCHER=1` refuses. `edit`/`send` outside the allow-list exit 4. The check is by path prefix, case-insensitive, segment-wise (`Proposals` doesn't allow `Proposals-old`). Tests (Task 3): `test_allow_write_refuses_without_tty`, `test_writable_prefix_is_segment_wise`.

---

## File Structure

New Python modules sit beside `sharepoint_core.py` in `modules/nixos/features/sharepoint/`. Each one exposes `register(sub)`, which adds its argparse subcommands, and imports helpers with `import sharepoint_core as core`. `sharepoint_core.parser()` imports each module and calls `register` inside the function. To keep one module instance, the top of `sharepoint_core.py` gets `if __name__ == "__main__": sys.modules.setdefault("sharepoint_core", sys.modules[__name__])`. `mkCore` changes from `--add-flags ${./sharepoint/sharepoint_core.py}` to `--add-flags ${./sharepoint}/sharepoint_core.py`, so the siblings are importable.

- `sp_graph.py`: the Graph client and token (Task 1).
- `sp_links.py`: link parsing, `open`, `search` (Task 1).
- `sp_projects.py`: the project layout, `mount-dir`, `project-sync`, `migrate-projects`, `AGENTS.md`, local roots (Task 2).
- `sp_write.py`: the allow-list, `allow-write`, `deny-write`, `writable` (Task 3).
- `sp_drafts.py`: `edit`, `send`, `drafts`, `discard`, the queue, the journal, `sent`, `undo`, sent notifications (Tasks 4–5).
- `sp_doctor.py`: `doctor` (Task 6).
- `sp_thunar.py`: the uca.xml merge and the right-click dispatcher (Task 7).
- Tests: `tests/fakegraph.py` (a fake Graph server, Task 1), plus `tests/test_links.py`, `test_projects.py`, `test_write.py`, `test_drafts.py`, `test_doctor.py`, `test_thunar.py`.
- `sharepoint.nix`: new options, CLI verbs, the mount runner, the send-queue timer, the uca and bookmark activation, `login --write` in `sharepoint-login`.
- `modules/nixos/hosts/butternut/configuration.nix`: `projectsDir = "work/tfc"`, with the bookmark renamed "TfC projects".
- The extension (`src/`): a link/search/open flow, Sent by agents, allowing a folder, projects (Task 8).
- `modules/nixos/features/agent-env/guidelines.md`: the SharePoint section (Task 4).

## State formats (decided here; every task uses them)

- `remotes.json` per remote gains `drive_id`, `site_id`, `site_url` (the site's address, e.g. `https://t.sharepoint.com/sites/x`) and `project` (slug, or absent before migration). `remember` takes `--drive-id --site-id --site-url`. Missing fields are fine everywhere (round-1 entries).
- `~/.config/sharepoint/writable.json` (`$XDG_CONFIG_HOME`): `[{"remote": "<remote>", "path": "<folder in the drive, no leading slash; '' = whole library>", "added": "<iso>"}]`. Nix-declared entries come in `SHAREPOINT_NIX_WRITABLE` (newline-separated `remote:path`) and can't be denied by hand.
- `$state/drafts.json`, keyed by the draft's absolute path: `{"remote", "path", "drive_id", "item_id" (null for a new file), "etag", "ctag", "modified", "modified_by", "size", "edited_at", "state": "editing|sent|behind|queued", "note"?, "queued_at"?, "sent_at"?}`.
- `$state/sent.jsonl`, one JSON per line: `{"id": "<epoch_ms>-<8 hex>", "time", "draft", "remote", "path", "drive_id", "item_id", "version_before", "version_after", "note", "by", "size_before", "size_after", "new_file": bool, "as_copy": bool, "undone": false}`. `by` is `$T3_THREAD_ID` if set, else the cwd. It is rewritten atomically under `sent.lock` only to set `undone`.
- `$state/doctor.json`: `{"checked": iso, "read_signin": ..., "write_signin": ..., "shares": "ok|refused|untested", "if_match_session": "honoured|ignored|untested", "if_match_put": "honoured|ignored|untested", "word_web": {"status": int|null, "etag_changed": bool|null} | "untested"}`.
- Project folder marker: `<projectsDir>/<slug>/.sharepoint-project.json`, holding `{"slug", "site_url", "site_name"}`.

## Layout (11A, decided here)

- With `projectsDir` (abs: `SHAREPOINT_PROJECTS_DIR`) set and `remotes.json[r].project` set, the remote is mounted at `<projectsDir>/<project>/<library display name>`. The display name is `remotes.json[r].library` with `/` replaced by `-` and leading dots stripped. A name that clashes with `offline`, `drafts`, `AGENTS.md` or `CLAUDE.md` gets ` (library)` appended. Otherwise (no project) the mount stays at `~/<mountDir>/<remote>`, as today.
- The legacy `~/<mountDir>/<remote>` becomes a relative symlink to the project mount. That happens only when it is missing or an empty directory (`rmdir`, then link). A non-empty real directory is left alone and logged.
- **Deviation (decided):** offline copies keep their data at `~/data/sharepoint/<name>`. `<project>/offline/<name>` is a symlink to them. Moving gigabytes and every running copy's `dir` is riskier than the gain. The spec drew it the other way round.
- `<project>/drafts/<library display name>/<path in drive>` holds the working copies. Without a project, drafts go in `~/<draftsDir>/<remote>/<path>` (option `draftsDir`, default `sharepoint-drafts`). `drafts/` and `offline/` are created only when there is something in them.
- `AGENTS.md` (with `CLAUDE.md -> AGENTS.md`) is generated per project. It is written only when its content changed.
- Slug: the site display name, slugified as `sharepoint add` does (`[^a-z0-9]+ → -`), falling back to the last segment of `site_url`, then to `project`. If `<projectsDir>/<slug>` exists and isn't our marker for the same `site_url`, try `<slug>-2`, `-3`, and so on. A remote with a project keeps it: no renames.
- Every path comparison (where, edit, send, Thunar) works on `os.path.realpath`, so old and new paths both resolve.

---

### Task 1: Graph client, link resolution, `open` and `search` (7A backend)

**Files:**
- Create: `modules/nixos/features/sharepoint/sp_graph.py`, `sp_links.py`, `tests/fakegraph.py`, `tests/test_links.py`
- Modify: `sharepoint_core.py` (the `__main__` alias, `parser()` registering the modules, `cmd_remember` extra fields), `sharepoint.nix` (`mkCore` path; CLI verbs `open`, `search`; `remember` call in `sharepoint-login add` passing `--drive-id "$id" --site-id "$site" --site-url <site webUrl>`; the `sinfo` query adds `webUrl`)

**Interfaces:**
- Produces `sp_graph`:
  - `token(kind: str = "read") -> str` takes the read remote from `SHAREPOINT_ACCOUNT_REMOTE` and the write remote from `SHAREPOINT_WRITE_REMOTE` (default `sharepoint-write`). It runs `rclone lsf --max-depth 1 <remote>:` (timeout 60 s; this refreshes the token), then `rclone config dump`, and reads `json[remote]["token"]` (itself a JSON string), returning `access_token`. Any failure raises `SignInError(kind)`.
  - `class Graph(kind="read")` with `request(method, path_or_url, body=None, headers=None, data: bytes|None=None, timeout=60) -> (status: int, headers: dict, json_or_bytes)`. It never raises on HTTP status codes, but raises `GraphError` on network failures. The base is `SHAREPOINT_GRAPH_URL` (default `https://graph.microsoft.com/v1.0`). Absolute URLs (upload URLs, nextLink) are used as given, and `Authorization` is added only for URLs under the base.
  - `share_id(url) -> str`: `"u!" + base64url(url)` with the `=` padding stripped.
  - `drive_id(remote) -> str|None`: `remotes.json` first, then `rclone config dump`.
- Produces `sp_links`:
  - `parse(text) -> dict|None`, with `{"kind": "local", "path"}`, `{"kind": "path", "host", "path": "<unquoted server-relative path>"}` (plain addresses, `/:x:/r/` redirect forms with the `:x:/r` stripped, and `?id=`/`&id=` forms; query strings dropped) or `{"kind": "share", "url"}` (`/:x:/s/`, `/:x:/g/`, `/:f:/…` other than `/r/`). It returns None for anything that isn't a SharePoint host. A host counts when it ends in `.sharepoint.com`, or equals the host of any `remotes.json` `web_url`/`site_url`.
  - `match_local(host, path) -> (remote, rel)|None`: the longest `remotes.json` `web_url` whose unquoted host+path is a segment-wise, case-insensitive prefix.
  - `resolve(text, connect=False) -> (exit_code, info)`. The order is local, then offline match, then Graph `/shares/{id}/driveItem?$select=id,name,webUrl,file,folder,size,lastModifiedDateTime,lastModifiedBy,parentReference,sharepointIds`. A `path` kind falls back to `/sites/{host}:{/sites/x}` → `/drives` → the drive whose webUrl is a prefix → `/drives/{d}/root:/{rel}`. `info` keys: `kind` ("file"|"folder"), `name`, `remote`|null, `rel`, `local`|null, `copies` (local paths of copies whose source contains it), `web_url`, `versions_url` (`{site_url}/_layouts/15/Versions.aspx?list={listId}&ID={listItemId}` when sharepointIds are known), `modified`, `modified_by`, `size`, `site`, `library`, `connected`, `drive_id`, `site_id`.
  - `cmd_open(a)`: `open <link|path|name> [--print|--json] [--connect]`. `--print` prints only the local path (copies first). `--connect`, when the library isn't connected, runs `$SHAREPOINT_CLI add "" <site_id> <library name>` (remote from its `X → …` first line) and then `mount <remote>`, and resolves again.
  - `cmd_search(a)`: `search <text> [--json] [--limit 25]`, POSTing `/search/query` with `{"requests":[{"entityTypes":["driveItem"],"query":{"queryString":text},"from":0,"size":limit}]}`. Each hit is `{name, web_url, modified, modified_by, drive_id, connected, remote, rel, local}`. Connected hits are mapped offline through `match_local` on their webUrl.

- [ ] **Step 1: Write `tests/fakegraph.py`.** `FakeGraph()` is a context manager: it starts `http.server.ThreadingHTTPServer` on 127.0.0.1:0 in a thread, sets `.url`, and has `.routes: dict[(method, path_with_query), (status, body_dict|bytes, headers)]` and `.calls` (method, path, headers, body). An unknown route returns 404 `{"error":{"code":"itemNotFound"}}`. Add a `fake_rclone(fb, dump: dict, lsf_exit=0)` helper that writes a fake `rclone` answering `config dump` with `dump` and `lsf` with `lsf_exit`.
- [ ] **Step 2: Write the failing tests** in `test_links.py`. They run the core as a subprocess with `SHAREPOINT_GRAPH_URL` pointed at the fake server, and `remotes.json` holding `alex: web_url https://t.sharepoint.com/sites/x/Shared Documents, site_url https://t.sharepoint.com/sites/x, drive_id b!D`, mounted at `$HOME/sharepoint/alex`.
  - `test_parse_shapes`: plain, `/:w:/r/sites/x/Shared%20Documents/a.docx?d=w1&csf=1`, `Forms/AllItems.aspx?id=%2Fsites%2Fx%2FShared%20Documents%2FA`, `/:f:/s/x/EaBc` → share, `https://example.com/x` → None.
  - `test_open_plain_link_arabic_and_percent`: `https://t.sharepoint.com/sites/x/Shared%20Documents/Q1%20%232%20%25/%D9%85%D9%84%D9%81.xlsx` with `--print` gives exit 0 and `$HOME/sharepoint/alex/Q1 #2 %/ملف.xlsx`, with no Graph call.
  - `test_open_share_link_resolves_through_graph`: the `/shares/u!…/driveItem` route returns parentReference `{driveId: "b!D", path: "/drive/root:/Deliverables"}`, name `D1.docx` → local `$HOME/sharepoint/alex/Deliverables/D1.docx`. Assert the `Authorization: Bearer R` header.
  - `test_open_share_link_refused_is_exit_4`: 403 → exit 4, and stderr names "address bar" and "search".
  - `test_open_not_connected_is_exit_3`: driveId `b!OTHER`, then `/drives/b!OTHER` returns `name Documents`, and the site name comes through `/sites/{siteId}` → exit 3, JSON `connected: false`, `library: "Documents"`.
  - `test_open_not_sharepoint_is_exit_2`, `test_open_signed_out_is_exit_6` (fake rclone lsf exits 1).
  - `test_open_copy_listed_first`: a copy `field` of `alex:Deliverables` at `$HOME/data/sharepoint/field` → `copies[0]` is the copy path, and `--print` prints it.
  - `test_search_groups_connected`: two hits, one under alex's web_url and one elsewhere → `connected` true/false, and the first has a `local`.
  - `test_remember_keeps_new_fields`: `remember alex --site X --library Docs --web-url U --drive-id b!D --site-id S --site-url SU` → all stored.
- [ ] **Step 3: Run** `python3 -m unittest discover -s modules/nixos/features/sharepoint/tests`. Expected: the new tests FAIL.
- [ ] **Step 4: Implement `sp_graph.py`, `sp_links.py`, the core hooks and the nix changes.** `local` of a match is `os.path.join(core.remote_mount_dir(remote), rel)`. Add `remote_mount_dir(remote) -> str` to `sharepoint_core.py`, returning `<mount_root()>/<remote>` (Task 2 extends it). Exit-4 message: `"No access through this link with the read-only sign-in. Paste the address-bar link of the folder, or search by name (sharepoint search <name>)."`
- [ ] **Step 5: Run the tests, `just check` and `nix build .#checks.x86_64-linux.sharepoint`.** Expected: PASS.
- [ ] **Step 6: Commit** `sharepoint: open a pasted link or path, search by name (7A backend)`.

### Task 2: Projects (11A): layout, mounts, migration, AGENTS.md

**Files:**
- Create: `sp_projects.py`, `tests/test_projects.py`
- Modify: `sharepoint_core.py` (`remote_mount_dir`, `cmd_where` and `cmd_status` through `sp_projects.local_roots()`, `cmd_remember` assigning a project to a new entry when projectsDir is set, `record-end` of a copy calling `project_sync()` best effort), `sharepoint.nix` (options `projectsDir` (nullOr str, relative to home, default null) and `draftsDir` (default `sharepoint-drafts`); `coreEnv` gains `SHAREPOINT_PROJECTS_DIR` (abs or "") and `SHAREPOINT_DRAFTS_DIR`; a `sharepoint-mount-run` script used by both `mountUnit` and `sharepoint-mount@`; CLI verbs `projects`, `migrate-projects`, `add-project`; `check` ends with `sharepoint-core project-sync || true`; bookmark activation), `modules/nixos/hosts/butternut/configuration.nix` (`projectsDir = "work/tfc"`; `bookmark = "TfC projects"`; comments updated)

**Interfaces:**
- Consumes: `remotes.json` fields from Task 1.
- Produces `sp_projects`:
  - `projects_dir() -> str|None`, `drafts_dir() -> str` (abs).
  - `library_dirname(name) -> str`
  - `assign(remote, remotes) -> str|None`: picks or reuses a slug, following Layout.
  - `remote_mount_dir(remote) -> str`: core's version delegates here.
  - `drafts_root(remote) -> str`
  - `local_roots() -> list[(realpath_root, remote, kind)]` with kind `mount|draft|copy`, longest first. Copies give `(dir, remote, "copy", base_path)`, so it is really a list of dicts `{"root", "remote", "kind", "base"}`.
  - `locate(path) -> dict|None`: `{"remote", "rel", "kind", "root"}` for any path under a root, after realpath.
  - `project_sync() -> None`: for each project, ensure the dir and marker, the `offline/<copy>` symlinks (for copies whose remote is in the project; stale ones under `offline/` that we made are removed), and `AGENTS.md` plus `CLAUDE.md`.
  - `cmd_mount_dir(a)`: `mount-dir <remote> [--prepare]` prints the dir. `--prepare` mkdirs it, makes the legacy symlink, and writes `$XDG_RUNTIME_DIR/sharepoint/mount-<remote>` holding the dir.
  - `cmd_migrate(a)`: `migrate-projects [--dry-run]` assigns a project to every remote without one (`site_url` derived from `web_url` up to `/sites/<x>` or `/teams/<x>` when missing; `site_name` from `site`), prints `remote → <dir>`, then runs `project_sync()`. The CLI then restarts the mounts (`start_units`).
  - `cmd_projects(a)`: `projects [--json]` lists `{slug, dir, site_url, site_name, libraries: [{remote, dir, mounted}], copies, writable}`.
- `sharepoint-mount-run start <remote> <size> <age> [extra…]` runs `dir=$(sharepoint-core mount-dir --prepare "$remote")`, then `exec rclone mount "$remote:" "$dir" --read-only …` (the same flags as `mountArgs` today). `sharepoint-mount-run stop <remote>` runs `fusermount3 -uz` on the runtime file's dir, or else on both the computed dir and `~/<mountDir>/<remote>`, ignoring errors, then `notifyAfter`.
- CLI `add-project <site link> [--library <name>]… [--all]` runs `sharepoint-login libraries <link> --json`. By default it skips `Site Assets`, `Form Templates`, `Style Library`, `Site Pages` and `Preservation Hold Library`. For each library it runs `sharepoint-login add "" <link> <name>` (the project is assigned in `remember`), then `mount`, then `project-sync`, and prints the project dir.
- Bookmark activation: with `projectsDir` set, the entry points at `~/<projectsDir>`. It drops any line for `~/<mountDir>`, for `~/<projectsDir>`, or with the bookmark's name, so the old "TfC SharePoint" line goes.

AGENTS.md text (exact; one line per library, copy and allowed folder):

```
# <site name>: written by `sharepoint`, refreshed at each sign-in check. Do not edit.

Site        <site_url>
<Library>   ./<Library>   SharePoint's files, read-only, opened on demand
offline     ./offline     full copies for bulk reading: <copy> (<remote path>, last copied <YYYY-MM-DD HH:MM>), …
drafts      ./drafts      your working copies. The only place to write.

To change a file: sharepoint edit <file>, then sharepoint send <working copy> -m "what changed"
send exit 3: SharePoint's file changed meanwhile. Run sharepoint edit --refresh <file> and redo; never force.
Agents may write: <Library>/<path>, … | nowhere yet (only the user can allow a folder)
Never: delete, rename, write under ./<Library> or ./offline, run sharepoint login
Given a link: sharepoint open <link> --print prints the local path
Check age first: sharepoint fresh <copy> --within 2h
```
(The `offline` line appears only when there are copies. Absolute timestamps replace the frame's "9 min ago", since the file is written hourly.)

- [ ] **Step 1: Write the failing tests** in `test_projects.py`. Use a temp HOME with `SHAREPOINT_PROJECTS_DIR=$HOME/work/tfc`, `SHAREPOINT_MOUNT_DIR=$HOME/work/tfc/sharepoint`, and `remotes.json` holding `32-wri-numo` (`site "WRI NUMO"`, `library "Documents"`, `web_url https://t.sharepoint.com/sites/WRINUMO/Shared Documents`):
  - `test_migrate_assigns_project_and_mount_dir`: after `migrate-projects`, `mount-dir 32-wri-numo` = `$HOME/work/tfc/wri-numo/Documents`, and the marker exists.
  - `test_project_slug_collision_and_arabic_site`: `$HOME/work/tfc/wri-numo` exists as a plain dir (or a file) → `wri-numo-2`, and the existing entry is untouched. A site named `مشروع` with `site_url …/sites/Mashrou3` gets slug `mashrou3`.
  - `test_legacy_mount_dir_becomes_symlink_only_when_empty`: `mount-dir --prepare` with an empty `$HOME/work/tfc/sharepoint/32-wri-numo` dir makes it a symlink resolving to the project mount. When the dir holds a file, it stays a dir and stderr warns.
  - `test_new_remote_gets_project_on_remember` / `test_existing_remote_keeps_legacy_until_migrate`.
  - `test_agents_md_content_and_claude_link`: with one copy `counts` of `32-wri-numo:Data/Counts` (status.json `last_ok`) → `offline/counts` links to the copy dir, AGENTS.md contains `./Documents`, `counts (Data/Counts, last copied` and `nowhere yet`, and `CLAUDE.md` is a symlink to `AGENTS.md`. A second `project-sync` leaves the mtime unchanged.
  - `test_where_through_old_and_new_paths`: `where` on `$HOME/work/tfc/sharepoint/32-wri-numo/a b.docx` and on `$HOME/work/tfc/wri-numo/Documents/a b.docx` (files created in the plain dir standing in for the mount) gives the same `source`.
  - `test_status_json_mount_paths`: `status --json` has `mount_paths: {remote: dir}` and `projects`.
  - `test_drafts_root_with_and_without_project`.
- [ ] **Step 2: Run them.** Expected: FAIL.
- [ ] **Step 3: Implement** `sp_projects.py`, the core hooks, the mount runner, the CLI verbs, the options, the bookmark and the butternut config.
- [ ] **Step 4: Run the tests, `just check` and the sharepoint check build. Also `nix eval --raw .#nixosConfigurations.butternut.config.home-manager.users.<user>.home.activation.sharepointBookmark.data` (user from `modules/user.nix`), and confirm the projects root is in it.** Expected: PASS, and the bookmark points at `$HOME/work/tfc`.
- [ ] **Step 5: Commit** `sharepoint: a folder per project under ~/work/tfc (11A)`. In the body, name the copies-as-symlinks deviation.

### Task 3: Where agents may write (9A) and the write sign-in

**Files:**
- Create: `sp_write.py`, `tests/test_write.py`
- Modify: `sharepoint_core.py` (`cmd_where` adds `write` and `changed`, plus `--offline`), `sharepoint.nix` (options `auth.writeRemote`, `auth.writeScopes` and `writable` (listOf str, `"remote:path"`); `coreEnv` gains `SHAREPOINT_WRITE_REMOTE` and `SHAREPOINT_NIX_WRITABLE`; `sharepoint-login login --write`, which creates or updates the write remote: `rclone config create <writeRemote> onedrive access_scopes=<writeScopes> description=sharepoint-write` (plus the client id/secret as for the account), or `config update … config_refresh_token=true` when it exists, with text saying it asks for full access and is used only to send; CLI `login --write`, `allow-write`, `deny-write`, `writable`; `allow-write`/`deny-write`/`project-sync` after a change)

**Interfaces:**
- Consumes: `sp_projects.locate`, `sp_projects.project_sync` (Task 2).
- Produces `sp_write`:
  - `allowed(remote, rel) -> (bool, str|None)`, the second being the allowing entry's path. A file's rel is checked by its parent folder. Matching is case-insensitive and segment-wise.
  - `entries() -> list[dict]` (the file plus nix, with `"nix": bool`).
  - `refusal(remote, rel) -> str` is exactly `write no: agents may not write in <first segment of rel's folder or the library>. Ask the owner, or put a new file in a folder that allows it.`
  - `cmd_allow(a)`/`cmd_deny(a)` take `<path|remote:path>`. They refuse (exit 4, `"allow-write is for you, from a terminal or the launcher, not for agents"`) unless `sys.stdin.isatty()` or `SHAREPOINT_FROM_LAUNCHER=1`. A local path must be a directory under a mount or copy (or a draft dir). Denying a nix entry exits 1.
  - `cmd_writable(a)`: `writable [--json]`.
  - `write_signed_in() -> bool` is true when the write remote exists in `rclone listremotes`.
- `where` JSON adds `"write": {"allowed": bool, "how": "sharepoint edit <file>, then sharepoint send" | null, "why": refusal | null, "signed_in": bool}` and `"changed": {"when": iso|null, "by": name|null}`. `by` comes from one Graph GET (5 s timeout) unless `--offline` is passed. Any failure gives null.

- [ ] **Step 1: Failing tests:** `test_allow_write_refuses_without_tty` (subprocess with stdin not a tty and no env → exit 4, file unchanged); `test_allow_from_launcher_env_and_deny`; `test_writable_prefix_is_segment_wise` (`Proposals` allows `proposals/x.docx` and `Proposals/2026/y.md`, but not `Proposals-old/z` or `Contracts/a.pdf`); `test_nix_entries_cannot_be_denied`; `test_where_reports_write_and_refusal_text` (with `--offline`); `test_allow_write_rejects_file_and_outside_paths`.
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement.** Check the login change by eval only: `nix eval` the butternut toplevel drvPath.
- [ ] **Step 4: Tests, `just check`, check build.** Expected: PASS.
- [ ] **Step 5: Commit** `sharepoint: folders agents may write in, a separate write sign-in (9A)`.

### Task 4: `edit` and `send` with a checked upload (8B core), agent guidelines

**Files:**
- Create: `sp_drafts.py`, `tests/test_drafts.py`
- Modify: `sharepoint.nix` (CLI `edit`, `send`, `drafts`, `discard`), `modules/nixos/features/agent-env/guidelines.md` (replace the "SharePoint data" section)

**Interfaces:**
- Consumes: `sp_graph.Graph`, `sp_graph.drive_id`, `SignInError`, `sp_projects.locate`, `sp_projects.drafts_root`, `sp_projects.project_sync`, `sp_write.allowed`, `sp_write.refusal`.
- Produces `sp_drafts`:
  - `cmd_edit(a)`: `edit <path> [--refresh] [--json]`. The path is under a mount or copy (or is a draft: then it re-prints that draft). The order:
    1. Allowed? If not, exit 4.
    2. GET `/drives/{d}/root:/{quoted rel}?$select=id,name,eTag,cTag,size,lastModifiedDateTime,lastModifiedBy,file,folder`. A folder exits 2.
    3. Download `/drives/{d}/items/{id}/content` to a temp file in the draft's dir, then `os.replace`.
    4. Record in `drafts.json`.
    5. Print the frame's lines: `working copy <path>`, `from <HH:MM date>, by <name> (<age>)`, `write yes : you allowed agents to write in <folder>`, `note Send checks again.`
    An existing draft that differs from its recorded size/mtime, without `--refresh`, exits 1 (`a working copy with changes exists: <path>; use it, or --refresh`). With `--refresh`, the agent's version is kept as `<stem>.mine<ext>` (made unique with `core.unique_dest`).
  - `send_one(draft, note, as_copy=False, wait=True) -> int`, and `cmd_send(a)` for `send <draft> -m <note> [--as-copy] [--no-wait]`. Order:
    1. Locate the draft (kind `draft`). Anything else exits 2.
    2. Allowed? If not, exit 4.
    3. Get the write token. If missing, exit 6 with `Writing needs the second sign-in; ask the user to run: sharepoint login --write`.
    4. For an existing item, GET it by id with the write token. A 404 exits 3 (`gone or moved on SharePoint`). If `eTag != recorded` or `cTag != recorded`, set state `behind` and exit 3, printing the frame text (`stopped <who> saved a newer version at <HH:MM>. You started from <HH:MM>. Nothing was sent.`, then the two `choose` lines with the `--as-copy` name).
    5. Read `version_before` = the first id of `GET …/items/{id}/versions?$top=1` (null on failure).
    6. Upload. Up to 4 MiB: `PUT /drives/{d}/items/{id}/content` with `If-Match: <etag>`. Over 4 MiB: `POST /drives/{d}/items/{id}/createUploadSession` with `If-Match`, then **GET the item again and compare the eTag before sending any chunk** (cancel the session with DELETE uploadUrl on a mismatch → exit 3), then PUT 10 MiB chunks (multiples of 320 KiB) with `Content-Range`.
       A new file (no `drafts.json` entry) or `--as-copy` uses `PUT /drives/{d}/root:/{quoted rel}:/content?@microsoft.graph.conflictBehavior=fail`, or `createUploadSession` on `root:/{rel}:` with body `{"item":{"@microsoft.graph.conflictBehavior":"fail"}}`. `--as-copy` names the file `<stem> (agent <D Mon HH.MM>)<ext>` in the same folder.
    7. Status handling: 412 behaves as step 4's refusal (exit 3); 409 on a new file gives `a file of that name exists on SharePoint` (exit 3); 423 goes to Task 5's wait/queue (until then, exit 5 with `open in Word: not sent`); any other non-2xx exits 1 with the Graph error message.
    8. After a 2xx: re-download the content into the draft (Office files change on upload), GET the metadata again, update `drafts.json` (`state sent`, new eTag/cTag/size, `sent_at`), and read `version_after` from versions `$top=1`. Then call `journal_append(entry)` (a no-op stub here, filled in by Task 5), and print `checked unchanged on SharePoint since <HH:MM>`, `sent <HH:MM>, <site> › <library> › <path>`, `previous kept in SharePoint's version history`, `link <webUrl>`.
  - `cmd_drafts(a)`: `drafts [--json]` prints the frame's `STATE FROM FILE` table. `editing` shows `changed here` when the draft's mtime is after `edited_at`.
  - `cmd_discard(a)`: `discard <draft>` moves the file to `$state/discarded/<stamp>/<rel>` and drops the entry.
- Guidelines: the "SharePoint data" section becomes (keeping `guidelines.md` ≤ 170 lines; the cap stays unless this doesn't fit):
  ```
  - Copies (`~/data/sharepoint`) and mounts are read-only; never write under them.
  - Before relying on a copy, check `sharepoint fresh <copy> --within <age>`; cite `sharepoint where <file>` for provenance. Given a SharePoint link, `sharepoint open <link> --print` prints the local path.
  - To change a SharePoint file: `sharepoint edit <file>`, change the working copy it prints, then `sharepoint send <working copy> -m "<what changed>"`. Exit 3: it changed on SharePoint meanwhile; `edit --refresh` and redo, never force. Exit 4: not a folder agents may write in; say so. No deletes, no renames.
  - Never run `sharepoint login` (or `--write`) or `allow-write`: when a sign-in has expired or writing isn't set up, ask the user.
  ```

- [ ] **Step 1: Failing tests** (fake Graph, fake rclone holding both remotes, `writable.json` allowing `alex:Proposals`, a fake mount dir standing in for the mount):
  - `test_edit_creates_draft_and_records_etag`
  - `test_edit_refuses_outside_allow_list_exit_4` (exact refusal text)
  - `test_edit_existing_changed_draft_needs_refresh`
  - `test_edit_refresh_keeps_mine`
  - `test_send_happy_path_if_match_and_redownload`: assert the PUT carried `If-Match: "{E1}"`, and that the draft afterwards holds the server's re-download bytes, not the sent ones.
  - `test_send_refuses_when_etag_changed`: exit 3, no PUT call, stdout has `Nothing was sent`.
  - `test_send_412_from_server`
  - `test_send_new_file_conflict_fail` (the PUT URL has `conflictBehavior=fail`; a 409 gives exit 3)
  - `test_send_as_copy_name`
  - `test_large_send_rechecks_before_chunks`: a 5 MiB file; the GET after createUploadSession returns another eTag, so exit 3, the session is DELETEd, and no chunk PUT happens.
  - `test_send_without_write_signin_exit_6`
  - `test_drafts_table`, `test_discard_moves_aside`
  - In `agent-env/tests` (unchanged test file): run `python3 -m unittest discover -s modules/nixos/features/agent-env/tests`. It must pass.
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement.** Quote the drive path with `urllib.parse.quote(rel, safe="/")`.
- [ ] **Step 4: Tests (both suites), `just check`, check build.** Expected: PASS.
- [ ] **Step 5: Commit** `sharepoint: agents edit a working copy and send it back, checked (8B)`.

### Task 5: Locked files, the queue, the "Sent by agents" journal, undo, notifications

**Files:**
- Modify: `sp_drafts.py`, `tests/test_drafts.py`, `sharepoint_core.py` (`problems()` gains `queued:<draft>`; `act()` gains `send-copy`, `undo-sent`, `review`; argparse choices to match), `sharepoint.nix` (CLI `sent`, `undo`; user units `sharepoint-send-queue.service`, which runs `sharepoint-core send-queued`, and `.timer` (hourly, `Persistent`, WantedBy timers.target); both get `coreEnvUnit`)

**Interfaces:**
- Consumes: Task 4's `send_one`, `journal_append`.
- Produces:
  - **423 handling in `send_one`.** With `wait=True`, retry every `SHAREPOINT_LOCK_RETRY_S` (default 60) for `SHAREPOINT_LOCK_WAIT_S` (default 600), printing `waiting <who if known> has this file open in Word. Trying again every minute for 10 minutes.` Each retry repeats the eTag check. Then set state `queued` (with `note`, `queued_at`), print the `queued …` line, start `systemctl --user start --no-block sharepoint-notify.service`, and exit 5.
  - `cmd_send_queued(a)`: one `send_one(wait=False)` per queued draft. A 423 leaves it queued, and any other outcome is recorded. Entries queued more than 7 days are left alone and flagged in `drafts`.
  - `journal_append(entry)`: writes the line (format above), then runs `systemd-run --user --collect --quiet --on-active=10s --unit=sharepoint-sent-notify -- <core> notify-sent`. Failure is fine: a unit that already exists means a batch is pending.
  - `cmd_notify_sent(a)`: the entries after `$state/sent-notified` (an iso stamp) are the batch. Title: `An agent sent <n> file(s) to <site>`. Body: the names and folder, then `The earlier versions are kept on SharePoint.` Actions: `review=Review` (runs `vicinae deeplink 'vicinae://launch/@hfahmi/sharepoint/sent'`) and `undo=Undo` (or `Undo both`/`Undo all`). It blocks on `notify-send --wait` (it runs in its own transient unit), and updates the stamp before waiting.
  - `cmd_sent(a)`: `sent [--json] [--since 7d]` lists newest first, and `--json` includes queued drafts as `{"waiting": true, …}`.
  - `cmd_undo(a)`: `undo <id>`.
    - A `new_file` entry gets exit 1: `undo of a new file would be a delete: remove it on SharePoint`.
    - No `version_before`: exit 1.
    - Current version (versions `$top=1`) ≠ `version_after`: exit 3, `changed since the agent's send; open the version history instead`.
    - Otherwise POST `/drives/{d}/items/{id}/versions/{version_before}/restoreVersion` with the write token, mark `undone: true`, and print `undone: <name> is back to the version of <time>`.
  - `problems()`: per queued draft, key `queued:<draft path>`, title `1 file is waiting: open in Word`, body `<name> is open on someone's PC. It will be sent when it's closed, or send it as a copy.`, actions `send-copy=Send as a copy`, `keep=Keep waiting`. `act("send-copy", key)` runs `send_one(draft, note, as_copy=True)`.

- [ ] **Step 1: Failing tests:**
  - `test_send_423_waits_then_queues_exit_5` (`SHAREPOINT_LOCK_RETRY_S=0`, `SHAREPOINT_LOCK_WAIT_S=0`; the fake returns 423)
  - `test_send_queued_retries_and_sends`
  - `test_journal_line_and_sent_list` (`by` from `T3_THREAD_ID`)
  - `test_undo_restores_version`
  - `test_undo_refuses_new_file_and_changed_since`
  - `test_queued_problem_and_send_copy_action`
  - `test_notify_sent_batches` (a fake `notify-send` records its argv; two entries → one call with `Undo both`)
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Tests, `just check`, check build.** Expected: PASS.
- [ ] **Step 5: Commit** `sharepoint: wait for Word, queue, sent-by-agents journal with undo (8B)`.

### Task 6: `sharepoint doctor`, the one-time tenant probe

**Files:**
- Create: `sp_doctor.py`, `tests/test_doctor.py`
- Modify: `sharepoint.nix` (CLI `doctor`, help text for every new verb)

**Interfaces:**
- Consumes: `sp_graph`, `sp_write.allowed`, `sp_links.parse`.
- Produces `cmd_doctor(a)`: `doctor [--share-link <url>] [--probe-folder <path|remote:path>] [--word] [--json]`. It writes `$state/doctor.json` (format above) and prints one line per check, `ok|refused|ignored|honoured|untested|missing` followed by what it means for `open`/`send`.
  1. Read sign-in: token or not.
  2. Write sign-in: token or not.
  3. `--share-link`: GET `/shares/{id}/driveItem` with the read token. A 2xx gives `shares ok`, and 401/403/400 give `refused` (open falls back to plain links and search).
  4. `--probe-folder` (must be allowed and write-signed-in): PUT a new `.sharepoint-doctor-<stamp>.txt` (conflictBehavior fail).
     - Then PUT `items/{id}/content` with `If-Match: "bogus"`: a 412 means `if_match_put honoured`, a 2xx means `ignored`.
     - Then POST `createUploadSession` with `If-Match: "bogus"`: a 412 means `honoured`, a 2xx means `ignored` (DELETE the uploadUrl).
     - Finally DELETE the probe item (the only delete in the feature), and say so.
  5. `--word` (needs a tty and `--probe-folder`): upload `.sharepoint-doctor-<stamp>.docx`, a minimal valid docx built with `zipfile` (`[Content_Types].xml`, `_rels/.rels`, `word/document.xml`). Print its webUrl, ask the user to open it in Word for the web, type a word and press Enter here. Then read the eTag, wait 60 s (`SHAREPOINT_DOCTOR_WAIT_S`), read again (`etag_changed`), and PUT with `If-Match: <current eTag>`. Record the status (423 expected), then DELETE the probe.
  Without flags it runs checks 1–2 and prints the exact commands for the untested ones. Exit 0 unless a sign-in is missing (exit 6).

- [ ] **Step 1: Failing tests:** `test_doctor_reports_untested_without_flags`; `test_doctor_share_refused`; `test_doctor_if_match_honoured_and_cleans_up` (the fake returns 412 to both bogus requests; assert a DELETE of the probe id); `test_doctor_if_match_ignored_session_cancelled`; `test_doctor_probe_folder_must_be_allowed`; `test_doctor_word_needs_tty`.
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Tests, `just check`, check build.** Expected: PASS.
- [ ] **Step 5: Commit** `sharepoint: doctor probes the three tenant behaviours once`.

### Task 7: Thunar right-click (decision 10)

**Files:**
- Create: `sp_thunar.py`, `tests/test_thunar.py`
- Modify: `sharepoint.nix` (`home.activation.sharepointThunar`, after `writeBoundary` and gated on `config.preferences.desktop.enable`, running `<core> thunar-install`; `wl-clipboard` added to the core's PATH)

**Interfaces:**
- Consumes: `sp_projects.locate`, `cmd_where` logic, `sp_drafts.send_one`/`cmd_edit`/`discard`.
- Produces:
  - `merge_uca(xml_text: str|None, actions: list[dict]) -> str` removes every `<action>` whose `<unique-id>` starts with `sharepoint-`, appends ours, and keeps every other action byte-for-byte in order. Thunar's own format: tab-indented children, `<?xml version="1.0" encoding="UTF-8"?>`, an `<actions>` root. A missing or unparsable file starts from an empty `<actions>`; when the file was unparsable it is first copied aside to `uca.xml.bak-<stamp>`.
  - `cmd_thunar_install(a)` writes `$XDG_CONFIG_HOME/Thunar/uca.xml` atomically, only on change.
  - Actions, all in `<submenu>SharePoint</submenu>`, all with `<patterns>*</patterns>` and `<other-files/><text-files/><image-files/><audio-files/><video-files/>` (plus `<directories/>` for the first two). Each command is `<abs core> thunar <verb> %f`:
    - `sharepoint-open-web` "Open on SharePoint"
    - `sharepoint-copy-link` "Copy SharePoint link"
    - `sharepoint-edit` "Edit a copy"
    - `sharepoint-send` "Send to SharePoint"
    - `sharepoint-open-original` "Open the original on SharePoint"
    - `sharepoint-discard` "Discard this copy"
  - `cmd_thunar(a)`: `thunar <verb> <path>`. It works out where the path is.
    - Not under a SharePoint root: `notify-send "Not a SharePoint file"`, exit 0.
    - Verbs that don't fit (edit on a draft, send on a mount file): a notification saying which entry applies.
    - `open-web` and `open-original`: `xdg-open <web_url>`.
    - `copy-link`: `wl-copy <web_url>`.
    - `edit`: `edit`, then show the draft (FileManager1 `ShowItems` via `busctl --user call org.freedesktop.FileManager1 /org/freedesktop/FileManager1 org.freedesktop.FileManager1 ShowItems ass 1 file://<quoted> ""`).
    - `send`: `send_one(note="Sent from the file manager")`, with one notification for the result. Exit 3, 4 and 5 messages are the CLI's text.
    - `discard`: discard.
- **Deviation (decided):** Thunar's custom actions can filter by file type and name pattern, not by location. The entries are therefore grouped in one "SharePoint" submenu shown on every file, and the command says "Not a SharePoint file" elsewhere. The spec's "only inside SharePoint and drafts folders" can't be met with uca.xml.

- [ ] **Step 1: Failing tests:** `test_merge_keeps_user_actions_and_replaces_ours` (with a fixture copied from Thunar's default action above, run twice: idempotent); `test_merge_missing_and_broken_file`; `test_uca_command_quotes_path` (the command uses `%f`, which Thunar quotes itself; the dispatcher gets a path holding spaces, quotes and Arabic letters through argv); `test_thunar_not_sharepoint_notifies`; `test_thunar_copy_link` (a fake `wl-copy` gets the encoded link).
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Tests, `just check`, check build. Also eval butternut's `home.activation.sharepointThunar.data`.** Expected: PASS.
- [ ] **Step 5: Commit** `sharepoint: right-click entries in Thunar, merged into uca.xml (10)`.

### Task 8: The launcher: paste a link, search, sent by agents, allow a folder, projects

**Files:**
- Modify: `modules/nixos/features/vicinae/extensions/sharepoint/src/{lib.ts,sharepoint.tsx,ui.tsx,lib.test.ts}`, `package.json` (a command `sent`, "Sent by Agents"; a command `add-project`, "Add a SharePoint Project")
- Create: `src/sent.tsx`, `src/project.tsx`

**Interfaces:**
- Consumes the CLI only: `open <x> --json [--connect]`, `search <t> --json`, `sent --json`, `undo <id>`, `allow-write <remote:path>` / `deny-write` (with env `SHAREPOINT_FROM_LAUNCHER=1`), `writable --json`, `projects --json`, `libraries <site> --json`, `add-project <link> --library …`, `edit <path> --json`, `status --json` (`mount_paths`, `projects`), and `login --write` (detached like `signIn()`).
- Produces in `lib.ts`:
  - `isSharePointLink(text: string, s: Status): boolean` is the same host rule as the core's `parse`.
  - `openLink(text, connect=false): Promise<{code: number, info: OpenInfo}>`. It parses the JSON on exits 0 and 3, and a `CommandError` carries the code for 2/4/6.
  - `search`, `sent`, `undo`, `allowWrite`, `denyWrite`, `writable`, `projects`, `addProject`, `editCopy`.
  - `agentText(info): string`, three lines: `local <path>`, `link <web_url>`, `changed <modified> by <who>`.
  - `showInFolder(path)` uses the FileManager1 `ShowItems` busctl call.
  - `exec` gains an optional `env` parameter.
- Behaviour, following frames 7A, 8B "What you see", 9A and 11A:
  - The SharePoint command's placeholder is `Search, or paste a SharePoint link`. A query that is a SharePoint link resolves once (throttled), and a "From the pasted link" section shows the item. Its detail has On this PC, On SharePoint, Offline copy, and Agents (`read only` or `may write`).
  - The actions, in this order: Show in Folder (Enter), Open the File (Ctrl Enter), Copy Local Path (Ctrl C), Copy for an Agent (Ctrl G), Open on SharePoint (Ctrl O), Version History on SharePoint, Keep This Folder Offline, Edit a Copy.
  - Exit 3 shows "Connect and Show" (Enter, `--connect`) and "Open in Browser" (Ctrl O). Exit 4 shows the refusal and Open in Browser. Exit 6 shows Sign In.
  - On open, read the clipboard once (`Clipboard.readText()`; if that API is missing in 0.23.2, check `node_modules/@vicinae/api` in the extension's build and skip the feature if it's absent). A SharePoint link shows a "Copied link" row at the top.
  - A query of three or more characters that isn't a link adds a "On SharePoint" section from `search` (throttled), connected first, then "In sites not connected yet". The local index search stays.
  - Libraries and copies are grouped under their project when `projects` is non-empty. A "Sent by agents" row shows `n sent this week · n waiting` and pushes `SentView`.
  - `FolderBrowser` gets "Let Agents Write in This Folder" (Ctrl W) and "Stop Agents Writing Here". Folders that allow it get the accessory `agents may write`. The first time without a write sign-in, a "First time only: one more sign-in" view shows the 9A text with "Sign In to Allow Writing" (Enter), which runs `login --write`.
  - `sent.tsx`: the Waiting and Sent sections (today, earlier this week), with the detail from frame 8B: Note, By, Replaced, Size, Working copy, plus the undo explanation. Actions: Open on SharePoint (Enter), Undo (Ctrl Z, with a confirm), and Send as a Copy for waiting entries.
  - `project.tsx`: paste a site link, then a list of its libraries ticked with Space. System libraries start unticked and marked `skip`. The detail shows Creates, Inside, Offline, Agents may write, Sign-in. Enter runs `add-project`.
- `lib.test.ts` adds `isSharePointLink` cases (plain, `/:w:/r/`, a non-SharePoint URL, a remotes host) and `agentText`.

- [ ] **Step 1: Write the failing `lib.test.ts` cases.** Run `nix build .#checks.x86_64-linux.sharepoint-launcher`. Expected: FAIL.
- [ ] **Step 2: Implement `lib.ts`, then the views.**
- [ ] **Step 3: Run the launcher check. Build the extension:** `nix build --no-link` of the butternut home-manager `programs.vicinae.extensions` element named `sharepoint` (find the attr with `nix eval`). This must compile. Run `just check`.
- [ ] **Step 4: Commit** `sharepoint launcher: paste a link, search, sent by agents, allow folders, projects`.

### Task 9: Hand-back

- [ ] Run the whole suites (sharepoint and agent-env), `just check`, `nix build .#checks.x86_64-linux.sharepoint .#checks.x86_64-linux.sharepoint-launcher`, and `nix run .#fleet -- affects`.
- [ ] Update the header comment of `sharepoint.nix` (layers, write path, projects) and the `butternut` comment. Add a "Round 2 (built)" note to `design/sharepoint/decision.md` that lists the deviations.
- [ ] Commit, `agent-push`, `gh pr create`. The body lists the user's steps: deploy butternut; `sharepoint login --write`; `sharepoint doctor --share-link <link> --probe-folder <allowed folder> --word`; `sharepoint migrate-projects`; then try each feature. It ends with the `Affects:` line and the Claude Code footer.
