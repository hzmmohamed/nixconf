# SharePoint: daily UX, decided

Picked by the user on 2026-12-02: `1A 2:yes 3:yes 4:yes 5:yes 6:yes`.
Review page: `sharepoint.html` (same folder). Backend:
`modules/nixos/features/sharepoint.nix`.

## Decisions

1. **1A Launcher.** One vicinae command lists every copy with its age, with
   whatever needs attention first, and holds every action (copy again, open
   folder, open on SharePoint, copy link, sign in again, keep offline / stop,
   browse a library, cache). A bar glyph only says whether to look. It is
   packaged like the wallpaper extension (`features/vicinae-wallpapers.nix`).
   - *Taken from others:* none. The page suggested taking 1B's two Thunar
     right-click entries ("Open on SharePoint", "Copy SharePoint link"); the
     user picked plain 1A. They are cheap, so they can be added later if the
     launcher's file search turns out not to be enough.
   - *Rejected:* 1B Files (a dot can't say how old or why; per-file dots
     are fragile). 1C Console (a whole program to maintain; `sharepoint
     status` covers SSH).
2. **Notifications with a one-step fix: yes.** Four messages: sign-in
   expired ("Sign in again"), a copy stopped itself (delete guard), your
   local edits were replaced, copying paused on a metered link. One
   notification per problem, replaced rather than repeated, and closed when
   the problem clears.
3. **Ad hoc folders without a deploy: yes.** *Already built* (commit
   4eef36f): `sharepoint mount|unmount`, `sharepoint copy|uncopy`, template
   units `sharepoint-mount@` and `sharepoint-copy@`, and `ls` marking each
   one nix or ad hoc. This differs from the page's sketch (a `syncs.json`
   list merged with Nix): one env file per copy under
   `~/.local/state/sharepoint/adhoc/`. Declared ones keep their own units.
   The launcher's "Keep this folder offline" calls `sharepoint copy`.
4. **Agent's view: yes.** `sharepoint where <path>` (library, SharePoint
   link, age), `sharepoint fresh <copy> --within <age>` (exit code),
   `sharepoint status --json`, and a `.sharepoint.json` at each copy's root
   (excluded from the sync). Plus three lines in the agent guidelines.
5. **Backups as their own section: yes.** In the launcher: size against
   budget, last run, versions kept, restore a deleted or older file by name,
   what changed this week, and a nearly-full state. Backend on top of
   `preferences.sharepoint.backups`: per-run change journal,
   `sharepoint restore`, `sharepoint changes --since`, budget warnings at
   80% and 95% with oldest versions pruned first, and a version index for
   name search.
6. **Sign in by picking from lists: yes.** *Mostly built* (commits
   3c7b774, c94e365): `sharepoint login` (one sign-in, token handed to
   every library), `sharepoint add` (site, then library pickers),
   read-only scopes. Still to do: the launcher's three-step connect flow
   and "Sign in again" button (decision 2), an hourly check that also runs
   before each copy, and read-only access stated up front in the flow.

## Shared base (every decision needs it)

- `~/.local/state/sharepoint/status.json`, written atomically by the check
  and by every run. It holds per-remote state and per-copy and per-backup
  state, times, counts and error class (sign-in, delete guard, throttled,
  network, other). The line status file and `synced-<name>` stamps stay.
- Each remote's web address stored once (from Graph at `add`), so a local
  path maps to a browser link. Not `rclone link`, which creates a sharing
  link.
- A waybar custom module reading `status.json`, refreshed by signal.

## Open questions

- Whether TfC's tenant lets rclone's default app sign in with read-only
  scopes, or whether it needs admin consent or its own app registration
  (`auth.clientId`). The first real `sharepoint login` answers it.
- Copies of one refresh token: Microsoft documents that redeeming one
  doesn't revoke it. Confirm in practice after a week of hourly refreshes.
- Isolated T3 agents (`agent-<name>` users) can't read the copies; that is
  a separate change (a dedicated `sharepoint` system user).

## Tokens

The kit (`kit.css`, here rather than `design/_kit/`) mirrors the desktop
palette. Its `NEW` classes (`.badge`, `.meter`) are mockup-only: the
launcher draws with vicinae's own theme, and `.emb` (Thunar emblems) went
with 1B.

## Round 2 (decided, 2026-12-02)

Picked by the user: `7A 8B 9A 10:yes 11A` (all recommended; about 9.5 days).

- **7A** Paste a link, path or name in the launcher's search; an unconnected
  library gets "Connect and show". Agents get `sharepoint open <link>`.
- **8B** Agents edit a working copy (`sharepoint edit`) and send it back
  (`sharepoint send`) only if SharePoint's file is unchanged since; no
  delete or rename; a "Sent by agents" list with undo.
- **9A** Nothing is writable until a folder is allowed (launcher); writing
  uses a second, separate read-write sign-in; mounts, copies and backups keep
  the read-only one. The folder limit is enforced locally (a guard against
  mistakes, not a security boundary).
- **10 yes** The lock stays; Thunar's right-click on SharePoint files gets
  "Open on SharePoint", "Copy SharePoint link", "Edit a copy", and on a
  working copy "Send to SharePoint". (This brings back 1B's right-click
  entries.)
- **11A** `~/work/tfc/<project>/` per site: its libraries, offline copies,
  drafts and a generated `AGENTS.md`; a new project is paste the site link,
  tick libraries, Enter. Old paths stay as links.

Built on `feat/sharepoint-ux-round2` (plan
`docs/superpowers/plans/2026-12-02-sharepoint-round2.md`). Deviations:
offline copies keep their data in `~/data/sharepoint/<name>` and
`<project>/offline/<name>` links to them (not the other way round);
Thunar's entries sit in one "SharePoint" submenu shown on every file,
because uca.xml has no location condition; AGENTS.md shows absolute
"last copied" times instead of ages; no separate "TfC drafts" bookmark
(drafts live in each project). Not built (the CLI has no data for them):
11A "Rename folder", 7A "After connecting" and "Matched". Unverified on
the tenant until `sharepoint doctor` runs: /shares with read-only scopes,
If-Match on upload sessions, an upload while open in Word for the web.

Round 2 was drawn before any picks; the context it was drawn from: Real use since round 1: the
libraries were found in the launcher but not in the file manager (fixed with
the "TfC SharePoint" sidebar entry), and the lock Thunar draws on every
mounted file was a surprise.

| # | Question | Options (recommended first) | Cost |
|---|----------|-----------------------------|------|
| 7 | A pasted SharePoint link becomes the local file | **7A** paste in the launcher / 7B offer on copy / 7C catch every click (not recommended) | 2 / 3 / 3 days |
| 8 | How an agent changes a SharePoint file | **8B** edit a copy, send it back / 8A in place (writable mount) / 8C drafts beside the original | 3.5 / 1.5 / 2 days |
| 9 | Where agents may write | **9A** only folders you mark / 9B whole libraries | 1 / 0.5 day |
| 10 | Confirm: the lock stays, right-click offers what to do | **yes** / no | 1 day |
| 11 | A project (site) as the unit | **11A** a folder per project / 11B grouped in the launcher only | 2 / 0.5 days |

Dependencies: 9A needs 8B or 8C (a writable mount is writable as a whole);
10's "Edit a copy" and "Send to SharePoint" entries need 8B or 8C.

To verify on the tenant before building 7 and 8: `/shares/{id}/driveItem`
with read-only scopes for organisation-scoped links; `If-Match` on upload
sessions; what an upload returns while the file is open in Word for the web.

Kit: six glyphs and a stand-in for Thunar's read-only emblem were added;
nothing `NEW`. Links to `#10A`/`#11A` are percent-encoded in the page
because the mockup checker reads them as colour literals.
