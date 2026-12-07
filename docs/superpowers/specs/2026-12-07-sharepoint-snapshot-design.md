# SharePoint snapshot: a one-off offline copy of every site

Date: 2026-12-07. Status: approved (drive: 1 TB or more).

## Intent

A one-time, offline copy of the company's SharePoint on an external exFAT
drive, as a company backup: insurance against losing the tenant, the
subscription, an account, or files to ransomware. Microsoft's recycle bin
and version history already cover everyday deletes and overwrites; this
covers what they don't.

It has to be **resilient**: a run takes hours to days, and the laptop,
network, sign-in or drive can fail along the way. And it has to be
**provably complete**: the drive must say exactly what it holds and what
it doesn't, so nobody trusts a partial copy as whole.

## Goals

- Every document library on every reachable site, current version of each
  file, into `<drive>/<site>/<library>/`.
- Every (non-hidden, non-library) SharePoint list exported as JSON and CSV.
- Resume after any interruption by running the same command again; never
  re-download what's already complete.
- Size check before copying: upstream total vs the drive's free space.
- A manifest and README on the drive stating coverage, exclusions, failures,
  the date and the sign-in used.
- Runs with the user's existing read-only sign-in now (84 sites), and with
  an admin-approved app-only registration (`Sites.Read.All`, client
  secret) once the admin grants it, without code changes.

## Non-goals

- Version history (decided: latest only; old versions stay in SharePoint).
- Site pages, Teams chat/channel messages, permissions/sharing metadata.
- Other people's OneDrives (needs `Files.Read.All`; the company's call, not
  requested). The user's own OneDrive is out too, unless trivially added as
  one more drive (builder's call, see below).
- Recurring backups, timers, notifications, the launcher, waybar. This is a
  one-off command; the existing daily `backups` stay as they are.
- Restoring to SharePoint.
- Encryption (decided: plain files on exFAT; the README says so).

## Anti-goals (a failure even if it "works")

- A manifest that says "complete" when a library, a list or files are
  missing or failed.
- A re-run that deletes or overwrites good files on the drive with nothing.
- Writing the app secret anywhere other than rclone.conf (obscured), e.g.
  into the repo, the drive, logs or the manifest.
- Writing company data into this public repo (site names in tests, etc.).

## Constraints

- Host: butternut (has the `sharepoint` feature, rclone 1.76, always on).
- Destination: an exFAT drive mounted by udisks (`/run/media/<user>/<label>`).
  No symlinks, no permissions, forbidden characters `\ : * ? " < > |`,
  trailing space/dot, 255 UTF-16 units per name.
- Read-only on SharePoint, always.
- Microsoft throttling (429/503 with Retry-After) must be respected.
- The delegated sign-in can die mid-run (refresh token lifetime,
  Conditional Access); app-only tokens are refreshed by rclone itself.
- Stdlib Python, like the rest of `features/sharepoint/`; tests under its
  `tests/` with the existing `fakebin.py`/`fakegraph.py`.

## Approaches considered

- **A. New `sharepoint snapshot` command (picked).** A Python module next
  to the existing ones, reusing `sp_graph` and rclone; per-library state on
  the drive; manifest at the end. Testable now on the delegated sign-in.
- **B. Reuse the daily `backups` units.** Rejected: designed for recurring
  per-library runs with versions/ and budgets, one Nix entry per library
  (84+), no app-only auth, no site discovery.
- **C. A throwaway rclone shell loop.** Rejected for the company copy: no
  list export, no manifest, weak resume; fine only as a spike.

## Design

### Command

```
sharepoint snapshot <dest> [--auth user|app] [--plan] [--only <site-substring>]
                           [--retry-failed] [--foreground]
sharepoint snapshot-status <dest>
sharepoint snapshot-app-setup        # one-time: creates the app remote
```

- `--plan`: discover sites/libraries/lists, sum sizes, compare with free
  space on `<dest>`, write `_snapshot/plan.json`, copy nothing.
- Default: runs detached as a transient user unit
  (`systemd-run --user --unit sharepoint-snapshot …`, refusing if it is
  already running), so a closed terminal or dropped SSH doesn't stop it;
  `--foreground` runs inline (tests, debugging). `snapshot-status` reads the
  state file and prints progress (libraries done/total, bytes, failures,
  whether the unit is running).
- Refuses to start when `<dest>` isn't a mount point, or when the plan's
  total exceeds free space (with an override flag).

### Auth

- `--auth user` (default until the app exists): the existing account
  remote and `sp_graph` token, as today.
- `--auth app`: an rclone remote `sharepoint-app` (onedrive backend,
  `client_credentials = true`, `tenant`, `client_id`, `client_secret`
  obscured, `drive_type = business`). `snapshot-app-setup` creates it, the
  secret entered through a hidden prompt (the agent collects it via T3's
  `request_secret`). Graph calls get a token by the client-credentials
  flow from those values (scope `https://graph.microsoft.com/.default`).
- Site discovery: app → `GET /sites/getAllSites` (app-only only);
  user → `GET /sites?search=*` (what `sharepoint sites` uses). Both
  paginated; personal OneDrive sites (`/personal/`) excluded.
- Personal sites skipped by URL (`/personal/`).
- Each library is copied with an on-the-fly remote
  (`<remote>,drive_id=<id>,drive_type=documentLibrary:`), so no per-library
  rclone.conf entries are created.

### Layout on the drive

```
<dest>/
  README.txt                    what this is, date, auth, in/out, how to read it
  _snapshot/
    state.json                  per library/list: status, bytes, files, errors, timestamps
    manifest.csv                one row per library and list (final)
    plan.json                   discovery + sizes
    logs/<site>--<library>.jsonl  rclone JSON log of the last attempt
  <Site name>/
    <Library name>/…            files
    _lists/<List name>.json     items with all fields
    _lists/<List name>.csv      flattened fields
```

Names: site/library/list display names, sanitised for exFAT with the same
substitution rclone uses (fullwidth look-alikes), de-duplicated with a
` (2)` suffix on collision (case-insensitive). `state.json` records the
mapping display name / web URL / id → folder.

### Copying a library

`rclone copy` (never `sync`) per library, with
`--local-encoding` set to rclone's Windows set
(`Slash,LtGt,DoubleQuote,Colon,Question,Asterisk,Pipe,BackSlash,Ctl,RightSpace,RightPeriod,InvalidUtf8,Dot`),
`--ignore-size --ignore-checksum` (SharePoint rewrites Office files; same
as the existing syncs), `--modify-window 1s`, `--transfers 4`,
`--tpslimit` (around 8), `--retries 5 --low-level-retries 20`,
`--use-json-log --stats 24h`. rclone's partial-file rename means an
unplugged drive leaves at most `.partial` files, which the next attempt
replaces.

Status per library: `pending → copying → done | failed`. `done` only when
rclone exits 0 with zero errors; the file count and bytes come from its
final stats. On re-run: `done` is skipped, everything else re-runs
(`copying` means interrupted); `--retry-failed` is implied (a re-run always
retries failed ones; the flag name can go if it adds nothing).

Sign-in death (core classifier says `signin`) stops the whole run cleanly
(no point burning through 80 libraries), marks the current library failed
with class `signin`, and prints what to do (`sharepoint login`, then re-run).
Drive gone (ENOENT/EIO on dest, not a mount point any more) stops the run
the same way.

### Lists

`GET /sites/{id}/lists?$select=id,displayName,list,webUrl` minus hidden
lists and `template == documentLibrary`; items via
`/lists/{id}/items?$expand=fields` (paginated, throttling honoured). JSON
keeps every field as returned; CSV flattens to one column per field name
seen. Attachments: Graph v1.0 doesn't expose list-item attachments; the
SharePoint REST API does, but app-only access to it requires a certificate.
So attachments are **not copied**; the manifest records per list whether it
has attachments enabled (`list.contentTypesEnabled`/item `Attachments`
field where present), so the gap is visible.

### Manifest and README

Written at the end of every run (complete or not), so the drive always
describes itself. `manifest.csv`: site, site URL, kind (library/list),
name, folder, upstream bytes, files/items copied, status, error class,
last attempt. README: date range of the run, auth mode, site count
reached, totals, explicit exclusions (versions, pages, chats, OneDrives,
list attachments, permissions), the exFAT name substitution note, "not
encrypted", and, when any row isn't `done`, a first line saying the
snapshot is **incomplete** and which rows.

### Verification

After a library is `done`, a cheap check: `rclone check --one-way
--size-only` would flag every Office file (rewritten metadata), so instead
compare file listings (`rclone lsf -R --files-only` upstream vs local,
names through the same encoding): any upstream name missing locally flips
the row to `failed` (`missing`). Counts go in the manifest.

## Settled after the builder check

- **One snapshot, carried on across sign-ins.** `state.json` is keyed by
  site id + drive id (lists: site id + list id), never by auth mode; each
  row records the auth mode it was copied under. Folder names, once
  assigned, never change: a new site can't take an existing folder or its
  ` (2)`. When `--auth app` runs on a drive started under `--auth user`,
  rows `done` under user auth are re-run (`rclone copy` only fetches what's
  missing, e.g. files hidden from the user by broken inheritance); rows
  `done` under app auth are skipped. Re-runs under the same auth never
  refresh `done` rows (it's a snapshot, not a mirror).
- **Status set:** `pending | copying | done | failed | not-accessible`.
  403/404 on a site's drives/lists or a library is `not-accessible`, which
  like `failed` makes the snapshot incomplete. Under `--auth user` the
  README never says "complete": at best "complete for what this account
  can see (N sites); sites and folders it can't see are not included".
  Only an app-auth run with every row `done` may say complete.
- **Subsites are included,** discovered by walking `/sites/{id}/sites`
  recursively (both auth modes; don't rely on getAllSites listing them).
  Layout: nested under the parent's folder, `<Site>/_subsites/<Sub>/...`.
  (None exist among the 83 sites the user sees today.)
- **System libraries:** copy every drive `/sites/{id}/drives` returns,
  **except Preservation Hold Library** (retained old copies: against
  "latest only", possibly huge); the README lists it as excluded. Site
  Pages, if returned as a drive, is copied as files, and the README notes
  those `.aspx` files aren't readable pages.
- **OneNote notebooks are included:** `--onedrive-expose-onenote-files` on
  both the copy and the listing check; per-file download failures land in
  the row's errors (the row becomes `failed`, retried on the next run).
- **Doesn't fit:** no spanning across drives. `--plan` and the start
  refuse when the estimate exceeds free space; the user gets a bigger
  drive or narrows with `--only`. The estimate is the sum of drive
  `quota.used` (cheap, overstates: includes versions and the recycle bin),
  shown as an upper bound; the real total is reported per row as copied.
- **Measured 2026-12-07 (user sign-in):** 83 sites (+1 error), 112
  libraries, 0 subsites, `quota.used` total 347 GiB, three sites hold
  ~97% of it. Files alone will be less.

## Decided by the user

- Admin app planned (request written outside the repo:
  `~/work/tfc/sharepoint-backup/admin-request.md`); build and test on the
  user's sign-in meanwhile.
- Latest versions only. Plain (unencrypted) exFAT. Approach A.

## Builder's calls

- Module split (e.g. `sp_snapshot.py`) and how it plugs into the
  `sharepoint` CLI dispatch and `features/sharepoint.nix` wrapper.
- Exact rclone flag values (`--tpslimit`, transfers) after a test run.
- Whether to include the user's own OneDrive as one more drive with
  `--auth user` (cheap; skip if it complicates).
- Whether `--only` is needed beyond testing.
- Test fixtures: invented site/library names only (public repo).
