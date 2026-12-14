# `sharepoint snapshot`: re-running to update a snapshot

Status: design, awaiting approval (no code yet). Code: `modules/nixos/features/sharepoint/sp_snapshot*.py`.

## What the code does today

Paths below are relative to `modules/nixos/features/sharepoint/`.

- **A finished row is never revisited.** `next_action` skips a row that is `done` under the same or the
  app sign-in (`sp_snapshot_state.py:110-113`); `_todo` only takes rows that are `run`
  (`sp_snapshot.py:458-461`); `upsert` never lowers `done` (`sp_snapshot_state.py:104-105`). So once
  every row is done, a re-run re-discovers the sites (`sp_snapshot.py:216-226`), adds rows for new
  sites, libraries and lists as `pending`, copies those, and prints "Nothing to copy" for the rest
  (`sp_snapshot.py:494-497`). New or changed files in a done library are never fetched.
- **Inside one library, the comparison is by modification time.** `rclone copy` with `--ignore-size
  --ignore-checksum --modify-window 1s` (`sp_snapshot.py:25-29`, `:41-44`) lists both sides and copies
  every file missing locally or whose mtime differs by more than 1 s. So *if* a row ran again, rclone
  would fetch exactly the new and changed files. A changed file is overwritten in place: the older
  copy on the drive is lost (rclone `copy` never deletes, but it does replace).
- **Upstream deletions and renames are invisible.** Nothing compares local against upstream in that
  direction: `verify_library` only checks `upstream - local` by name (`sp_snapshot.py:93-98`). A file
  deleted on SharePoint stays on the drive; a renamed or moved file ends up twice (old and new
  name), and both count in the row's `files`/`bytes` (`_local_totals`, `sp_snapshot.py:404-416`).
- **Verification is by name only.** A local file with the right name but a stale mtime (an
  interrupted overwrite, say) passes `verify_library`.
- **Rows of sites or libraries that vanish upstream.** `_plan` drops markers of sites discovery no
  longer returns, unless done (`sp_snapshot.py:222-224`); a done library whose site or library is
  gone keeps its row, still `done`, so the README goes on counting it as copied.
- **Lists are re-exported whole** when their row runs (`export_list`,
  `sp_snapshot_discover.py:280-295`): the files are replaced atomically, so items deleted upstream
  disappear from the export. Today that only happens on a resume, since done lists are skipped.
- **`snapshot-status` only counts finished rows.** It sums `bytes` of `done` rows
  (`sp_snapshot.py:704-705`) and names the `copying` row without its progress, although the running
  copy writes rclone's stats line every minute to its log (`--stats 1m`, `sp_snapshot.py:29`), and
  `progress_line` already parses it (`sp_snapshot.py:68-75`). A 40 GiB library sits at "0 more"
  for a day.
- State lives in `<dest>/_snapshot/state.json` (`rows`, `folders`, `started`, `runs`;
  `sp_snapshot_state.py:51-79`); `manifest.csv` (one line per row) and `README.txt` are rewritten
  after every run (`sp_snapshot.py:503-518`). There is no per-file record.

## Answers

1. **Re-run.** No: a re-run never revisits a done row, so it neither lists nor downloads anything in
   finished libraries. Within a library that does run, the comparison is by mtime (±1 s), size and
   hash ignored. Deletions upstream are neither detected nor recorded; renames leave duplicates.
2. **Fingerprint.** rclone already has what we need without new Graph code:
   `rclone lsjson -R --files-only --hash --hash-type quickxor` on the remote gives, per file, `Path`
   (in rclone's standard naming, which is also what the local side lists as with `--local-encoding`),
   `ID` (the drive item id), `Size`, `ModTime` (SharePoint's `fileSystemInfo.lastModifiedDateTime`,
   what rclone sets locally) and `Hashes.quickxor`; `--onedrive-delta` makes that recursive listing
   use the delta API internally (fast, one call per page). It has no eTag/cTag. I'd leave those out:
   quickXorHash plus size and mtime already say "content changed", and the item id catches renames.
   Hash caveat: SharePoint can serve Office files that differ from the stored size/hash, so the hash
   is an upstream change signal only, never compared with the local file.
   **Graph delta with a stored token** (`/drives/{id}/root/delta`): not now. It would make each run
   cost only the changes and report deletions directly, but it needs its own paging, throttling and
   410-resync handling, mapping Graph paths onto rclone's name encoding, and still a full listing the
   first time. A full delta-backed listing per library per run is cheap at our size (≤ 180 GiB). The
   index keeps `id`, so a Graph-delta lister can fill the same rows later if runs become frequent
   (e.g. the S3 variant running daily); its token would go in the same per-library index header.
3. **Where.** One CSV per library under `<dest>/_snapshot/index/`, named like its log
   (`_log_name`), rewritten atomically after each library. Not SQLite: the drive is NTFS today,
   exFAT next time, and gets yanked (`DEST_GONE` handling); people at TfC open CSV in Excel; on S3 a
   CSV is one object replaced per library, whereas SQLite cannot live there at all. Size is fine
   (~200 bytes a row; 300 k files ≈ 60 MB across all libraries).

## Fit with the AWS route (PR #129, merged)

Built in `sp_snapshot_job.py`, `sp_snapshot_pack.py`, `sp_snapshot_fetch.py`; design
`2026-12-14-sharepoint-snapshot-aws-design.md`, runbook `…-aws-runbook.md`. What matters here:

- The EC2 job runs this same `sharepoint-core snapshot <root> --foreground --allow-not-mount`
  (`sp_snapshot_job.py:64-68`), seeded only with the drive's `state.json` (`:56-61`). Seeded done
  rows are skipped and their files are not on the box. So everything below that lives in
  `sp_snapshot*.py` also runs in AWS without changes to the job.
- `pack` makes one archive per top-level folder plus a last `_snapshot` + `README.txt` archive,
  excluding only `_snapshot/lock` and `_snapshot/incoming` (`sp_snapshot_pack.py:14-30`); `unpack`
  extracts in manifest order, `_snapshot` last, overlaying the drive with tar (`sp_snapshot_fetch.py:216-275`).
  **So `_snapshot/index/` (and `state.json`'s new `pass` fields) travel in the last archive and land on
  the drive only after every content archive has unpacked:** the drive's index and README never
  describe files that are still in `incoming/`. No change to pack or unpack is needed.
- Same fields work for both routes: `backed_up` is the pass whose files are on the drive once that
  pass's `_snapshot` archive is unpacked. The S3 archives are the off-site copy of that pass.
- tar keeps mtimes, so a drive filled by `snapshot-unpack` compares by mtime exactly like one filled by
  `rclone copy`: a later local `--update` fetches only what changed upstream.

Decision this forces: **updates run locally; the AWS route stays for bulk copies.** An update's bytes
are only the files changed since the last pass, and they come down the office line either way
(compression saves 5–15%), so AWS adds cost and a token in SSM for no gain. And an `--update` on
the AWS box would re-download every seeded library in full, because the box has none of the drive's
files to compare mtimes against. An incremental AWS run would need: the index seeded too, the transfer
driven by the index diff (`rclone copy --files-from <new or changed> --ignore-times`) instead of
local mtimes, per-pass archive keys (`archives/<pass>/…`, since a second job today reuses the same
keys and the first run's archives become noncurrent versions), and set-aside on unpack. All
possible on the index below; none of it now.

Also: the first full copy (local or AWS) is running on code without the index. Its rows will have no
index file; the first local `--update` builds it (listings both sides, files with matching mtimes
are `ok`, nothing re-downloaded). If `snapshot-unpack` would overwrite a `state.json` whose `pass`
is newer than the archive's, it should refuse (both routes mixed on one drive): a one-line check.

## Design

### A refresh pass: `sharepoint snapshot <dest> --update`

- `state.json` gains `pass` (the start time of the pass, also the run id) and each row `pass` (the
  pass it was last done in). Without `--update`, behaviour is unchanged: resume the current pass.
  `--update` starts a new pass: `next_action` runs every row whose `pass` is older, so resuming an
  interrupted update works exactly like resuming the first run. Explicit rather than automatic,
  because a snapshot with a not-accessible row is never "complete" and would otherwise never refresh.
- Existing snapshots (no `pass` yet): their rows read as pass `""`, so the first `--update` revisits
  them all; nothing to migrate.
- A done row whose library or list discovery no longer returns gets `gone_since=<pass>` in an update
  pass (still `done`: the files are on the drive), shown as such in the manifest and README.

### Per library, per pass

1. `rclone lsjson` the remote (`--onedrive-delta --hash-type quickxor`) → upstream listing U.
2. `rclone copy` as today (mtime-based, unchanged flags), plus
   `--backup-dir <dest>/_snapshot/replaced/<pass>/<folder>`: the older copy of a file changed upstream
   moves there instead of being overwritten (recommended; changed files are few, and a file
   ransomed or emptied upstream must not destroy the good copy. It costs space only for what changed).
3. `rclone lsjson` the local folder (`--local-encoding …`) → L. Replaces today's `lsf` pair in
   `verify_library`, so there are still two listings plus the copy's own.
4. Join U, L and the previous index on `path` (and on `id` to spot moves), write the index, set the row:
   `done` only if every file in U is in L with mtime within 1 s (stronger than today's name check);
   else `failed`/`missing` as today.

### Index: `_snapshot/index/<site>--<library>.csv`

| column | meaning |
|---|---|
| `path` | rclone standard name relative to the library (README already explains the full-width look-alikes on disk) |
| `id` | drive item id |
| `size`, `mtime`, `quickxor` | upstream, as listed in the pass that last saw the file |
| `first_seen` | pass that first listed it |
| `backed_up` | pass in which the local copy last matched this upstream version (empty: never) |
| `state` | `ok` (local matches upstream), `stale` (local mtime differs), `missing` (not on the drive), `gone` (no longer upstream; kept locally) |
| `gone_since` | pass that first missed it upstream; `moved_to` instead when the same `id` reappears under another path |

Rows of `gone` files stay in the index for good (the tool never deletes). Times are RFC 3339 UTC; a
pass id is its start time, matching `state.runs[].started`. On the AWS box the index is written by
the same code against the box's tree and reaches the drive in the `_snapshot` archive (above).

### Manifest and README, without overstating

- `manifest.csv` gains per row: `pass` (when that row was last refreshed), `files_upstream`,
  `files_ok`, `files_gone`, `gone_since`.
- README first line: the verdict as today, plus "as of": during an update pass the oldest row `pass`,
  e.g. "INCOMPLETE … 40 of 141 items refreshed in the update started 2027-01-10; the rest are as of
  2026-12-14". Never "complete" for a pass that has not finished every row.
- A new README paragraph: files deleted or moved on SharePoint are kept here and marked `gone` in
  `_snapshot/index/`; files changed upstream keep their earlier copy under `_snapshot/replaced/<pass>/`;
  lists show their state at the last refresh only (re-exported whole).
- `files`/`bytes` of a library count `ok` files only, so renamed duplicates and `gone` files no
  longer inflate "bytes copied"; their bytes are reported separately.

### `snapshot-status` fix

For the `copying` row, read its log (`_log_name(key, folder)`) with `progress_line`'s parsing and
add `bytes`/`totalBytes`/`transfers` of the latest stats line to the output: "Copying: Alpha/Documents
— 812 files, 12.3 GiB of 40.1 GiB so far", and fold the in-flight bytes into "Copied". During an
update pass, "Copied" counts rows done in this pass; `--json` gains `copying_bytes`,
`copying_total_bytes`, `pass`. Cheap: the log holds a stats line a minute and few others at NOTICE.

## Tests (fixtures only, `tests/fakebin.py` rclone stub)

- `next_action` with passes: done in the current pass skips, done in an older pass runs.
- Index join: new, unchanged, changed (mtime/hash), local stale, upstream deleted → `gone`, moved
  (same id, new path) → `moved_to`, and `gone` rows survive later passes.
- Row is `failed` when a local file exists with a stale mtime (today's name-only check would pass).
- README never says complete mid-update; shows the "as of" range.
- `snapshot-status` reports the copying row's bytes from a fixture log.

- Pack/unpack round trip (`test_snapshot_pack.py` fixtures) carries `_snapshot/index/` and lands it last.
- `snapshot-unpack` refuses an archive whose `state.json` pass is older than the drive's.

## Not doing

- `--update` in the AWS job (see "Fit with the AWS route" for what it would take).
- Graph delta tokens (above); eTag/cTag columns.
- Version history, or keeping more than one older copy beyond `replaced/<pass>/`.
- Touching the running first snapshot: `--update` is opt-in and only used after it ends.
