# SharePoint snapshot in AWS, parts to the TfC drive (2026-12-14)

Status: **approved 2026-12-14; built (see the runbook)**.

## Why

The one-off TfC SharePoint snapshot (`sharepoint snapshot`, see
`modules/nixos/features/sharepoint.nix` and `sp_snapshot*.py`) runs on
butternut over the office line: a steady ~6 MiB/s, saturated, and subject to a
data quota. The user wants the SharePoint side done in AWS in one go, then the
result brought down to the `TfC` drive in parts, a few at a time, unpacked in
one go once everything is there.

Facts (2026-12-14, butternut): 82 sites, 112 libraries, 29 lists; upper bound
180.1 GiB (with old versions and recycle bin, so the real total is less;
100.6 GiB of the bound is one collection, GCCC E-Bus Demo). Locally 17 rows
done (8.6 GiB). Drive: NTFS `TfC`, `/run/media/hfahmi/TfC/SharePoint-backup`,
1.8 TB free.

Stated up front: AWS does not reduce the bytes over the office link. Every
byte still comes down from S3; compression saves ~5–15% on this data (Office
files are zip already, PDFs and images compressed). What AWS buys is the
SharePoint side finished in hours, and a fixed set of verified parts to pull
down on the user's schedule.

## Goals / non-goals / anti-goals

- Goal: a complete snapshot (same coverage as the user's sign-in today) taken
  in AWS, landing on the drive in **exactly today's layout**, `_snapshot/`
  state, manifest.csv and README included, so `sharepoint snapshot-status`
  keeps working.
- Goal: downloads in capped chunks (`--max-transfer`), each part checksummed,
  safe to stop and resume; unpack everything with one command.
- Goal: nothing left running in AWS afterwards. The archives stay in S3 as
  an off-site copy.
- Non-goal: encryption of the archives (company data, plain files, decided
  earlier); repeated/incremental backups; app-only auth (still not approved).
- Anti-goal: a backup that claims more coverage than it has (the manifest must
  never overstate); re-downloading what is already on the drive; long-lived
  credentials left in AWS.

## Speed estimate

Measured locally: the 10 libraries done so far hold 2,180 files and 8.6 GiB,
an average of **4 MiB per file**. At that size, 180 GiB is at most ~45k files.
The office line moves 6 MiB/s, so the whole bound takes ≥ 8.5 h of line time,
before the quota even comes in. In AWS the box's link (up to 12.5 Gbit/s) stops
being the limit. What limits it then is SharePoint: per-user throttling, plus
the tool's own `--transfers 4 --tpslimit 8`. Rough expectation: 50–150 MB/s
aggregate on big files, and a few files per second on small ones, so **about
2–5 h** for the whole snapshot. We have no measured SharePoint→EC2 figure:
the first run's `job.log` (rclone stats every minute) is the measurement. The
20 h deadline leaves wide margin.

## Account

The AWS Organization has a single account, the management account, which
also holds d_abm (`docs/plans/2026-11-17-aws-sso-runbook.md`). The bucket
and the job live there (user's decision), behind a role scoped to this
bucket and one SSM parameter.

## Approaches

| | Choice | Why |
|---|---|---|
| Runner | **One-off EC2 instance** (picked by the user) | Separate from fern (not created yet; its bring-up needs Tailscale OAuth, deploy key, state bucket). Fargate rejected: ephemeral storage caps at 200 GiB, too close to the 180 GiB bound, and needs a container image pushed to ECR. Batch adds nothing over Fargate for a single run. fern rejected for now: it waits on fern's bring-up |
| Archive format | **tar \| zstd -3 \| split into 1 GiB parts** (user asked for the best "decompress in one go" format) | streams on both ends (no staging disk on the box, no join step locally), keeps names and mtimes exactly, zstd decompresses at hundreds of MB/s. 7z volumes rejected: slower, must be written locally before upload. Split zip/rar: poor on Linux |
| Downloads | capped chunks over the office line, unpack once all parts are in | the user's call |

## Design

### AWS side (new IaC: `infra/aws/sharepoint-snapshot/`)

Two tofu roots, `bucket/` (state key `nixconf/sharepoint-snapshot-bucket.tfstate`)
and `job/` (`nixconf/sharepoint-snapshot-job.tfstate`), same state bucket as fern. The job can be destroyed on its own. The user runs
`tofu apply` / `destroy`; agents never do.

- **Bucket** `tfc-sharepoint-snapshot-<account id>`: public access blocked,
  SSE-S3, versioning on, `prevent_destroy`. **The archives never expire**
  (user's decision): they stay as the off-site copy. Lifecycle: abort
  incomplete multipart uploads after 1 day; `archives/` moves to Glacier Deep
  Archive after 90 days (noncurrent versions: 30 days; noncurrent job.log, manifest and seed expire after 30 days) (the builder's call, so the downloads have time to
  finish first; ~$0.27/month for 150 GB instead of ~$3.7, but restoring
  takes 12 h and costs ~$0.02/GB).
  The bucket lives in its own tofu root (`infra/aws/sharepoint-snapshot/bucket/`)
  so destroying the job's resources never touches it.
- **SSM parameter** `/sharepoint-snapshot/rclone-conf` (SecureString,
  Intelligent-Tiering: the rclone config may exceed Standard's 4 KB; a few cents if it goes Advanced): **not created by tofu** (it would land in the state); the user
  puts it with the AWS CLI (below).
- **Instance**: official NixOS AMI (same lookup as `infra/aws/main.tf`),
  on-demand (a spot interruption would kill the job), `m7i.large` (2 vCPU,
  8 GiB; rclone + zstd -3 need little), default VPC public subnet with a public
  IP (no NAT cost), SG with **no inbound**, IMDSv2 only,
  `instance_initiated_shutdown_behavior = "terminate"`. One encrypted gp3
  root volume of **270 GiB** (the NixOS AMI grows it on boot), no separate data
  volume, `delete_on_termination = true`.
- **Role**: `s3:PutObject/GetObject/ListBucket/AbortMultipartUpload` on that
  bucket, `ssm:GetParameter` on that one parameter (the AWS-managed `aws/ssm` key policy already allows decryption through SSM, so no KMS statement). Nothing else.
- **user-data**: a `#!` script (NixOS amazon-init runs it) that runs the job
  from this public repo pinned to a commit:
  `nix run github:<owner>/nixconf/<rev>#sharepoint-snapshot-job`. The rev is a
  tofu variable.

### The job (`sharepoint-snapshot-job`, new flake package)

1. `shutdown -h +1440` first: the box can never live longer than 24 h.
   The copy itself gets a **20 h deadline** (builder's call, below): at the
   deadline the job sends the snapshot SIGTERM (it stops cleanly and stays
   resumable), then packs what it has. Packing ~180 GiB at zstd -3 takes well
   under an hour, so the hard cap never cuts into packing.
2. Read the rclone remote from SSM into `~/.config/rclone/rclone.conf`.
3. Fetch `seed/state.json` from the bucket into `/var/lib/snapshot/_snapshot/`, so
   folder names stay the ones already assigned and the 17 done rows are
   skipped.
4. Run the existing `sharepoint-core snapshot /var/lib/snapshot --auth user`
   unchanged. If it exits 6 (sign-in refused: the tenant may block or flag a
   sign-in from an AWS IP through Conditional Access or risk policies, and we
   can't see those from here), the job uploads `job.log` and powers off at once,
   so a failed sign-in costs cents. That makes the first apply its own smoke test. It writes state, manifest.csv and README as today.
5. Pack: one archive per top-level folder under `/var/lib/snapshot` that the run
   wrote (seeded done folders aren't on the box, so they aren't packed), and
   a last archive `_snapshot` (state, plan, manifest.csv, logs; never `lock`)
   plus `README.txt`. Each archive is
   `tar -C /var/lib/snapshot -cf - <folder> | zstd -3 -T0 | split -b 1G -d -a 4 --filter '<sha256 + aws s3 cp - …>'`
   → `archives/<n>-<slug>.tar.zst.0000 …`.
6. Upload `manifest.json` **last**: snapshot exit code and verdict, then per
   archive the folder, part keys, sizes and sha256s. Its presence means the
   job finished. `job.log` is uploaded every few minutes and at the end.
7. Remove the rclone conf, then `poweroff` (→ terminate; the root volume goes
   with it).

If the snapshot ends incomplete (some libraries failed), the job still packs
and records the verdict. A second run is a new `tofu apply` with the AWS
`_snapshot/state.json` as the seed.

### Credentials: the user's sign-in, for the run only

App-only (`Sites.Read.All`) would see every site, but it's still unapproved
and has a bigger blast radius (tenant-wide read, a long-lived secret). The
user's rclone token has read-only scopes (`Files.Read.All Sites.Read.All
offline_access`) and the same coverage as today's run. It stays in AWS only
for the run: SSM SecureString → box memory and disk → deleted by the job →
the parameter is deleted by the user once the job starts. Optional hardening:
"Revoke sessions" in the user's Microsoft account afterwards (then
`sharepoint login` again on butternut).

The local run must be stopped first. Two runs would download twice and then
race on the state.

### Local side (new verbs on `sharepoint`)

- `sharepoint snapshot-fetch <dest> --bucket <bucket> [--max-transfer 20G]`:
  reads `manifest.json`, downloads the parts not yet verified into
  `<dest>/_snapshot/incoming/` (the user's AWS SSO profile on butternut), checks
  each sha256, and re-fetches a bad part. It stops cleanly at the budget (exit 7,
  "budget reached"; whole parts only) and prints parts and GiB left. Resumable:
  a verified part is never fetched again.
- `sharepoint snapshot-unpack <dest>`: refuses unless every part in the
  manifest is present and verified. Then, for each archive in order,
  `cat parts | zstd -d | tar -x -C <dest>`, with the `_snapshot` archive last.
  Its `state.json` supersedes the local one (a superset: it started from the
  seed). Deletes the parts of each archive once it has unpacked. After that,
  `snapshot-status` and the README describe the whole drive.
- Rows left partial on the drive (`copying`/`failed` locally) were copied
  again in full by the AWS run. Unpacking lays the archive over them, as a local
  re-run would (rclone copy never deletes). `snapshot-unpack` deletes nothing on
  the drive except its own parts in `incoming/`.
- Unpacking onto NTFS: names were already made NTFS-safe by the snapshot's
  local encoding.

### Steps for the user (paste-ready blocks written when this is built)

1. Stop the local run; upload the drive's `_snapshot/state.json` to `seed/`.
2. Put the rclone remote into SSM.
3. `tofu apply` in `infra/aws/sharepoint-snapshot/`.
4. Once `job.log` shows the copy running: delete the SSM parameter.
5. When `manifest.json` appears: `snapshot-fetch` in chunks, then
   `snapshot-unpack`.
6. `tofu destroy` in the job root (instance, role, SG). The bucket root stays.

## Cost (eu-central-1, rough)

| Item | Estimate |
|---|---|
| m7i.large on-demand, ~6–12 h | ~$1–2 |
| 270 GiB gp3 for that time | <$1 |
| S3 storage, ≤150 GB: Standard for 90 days, then Deep Archive | ~$3.7/month, then ~$0.27/month |
| Egress to Egypt, ≤180 GB at $0.09/GB, after 100 GB/month free | ~$0–8 |
| SharePoint → AWS ingress, SSM parameter (cents at most) | free |
| **Total** | **≈ $5–15** |

The budget in `infra/aws/budget.tf` (filtered on the `Project` tag) should
cover these resources: tag them the same way.

## Calls made in the design (check these)

- Copy deadline 20 h, hard cap 24 h. An unfinished copy ends as "incomplete",
  and a second apply finishes it.
- A refused sign-in ends the job at once. No separate smoke-test stage.
- Partial rows on the drive: overlay, no deletes.
- 1 GiB parts, zstd -3, on-demand m7i.large, one 270 GiB root volume, no
  expiry, Deep Archive after 90 days.

## Left to the builder

- How to expose `sharepoint-core` (today built inside the NixOS module with
  host config) as a flake package the job can `nix run` without host config.
- The exact `split --filter` pipeline for per-part sha256 + upload, and the
  slug rules for archive names.
- Whether `snapshot-fetch` shells out to `aws s3 cp` or uses presigned URLs.
- Tests: pack/unpack round trip on a fixture tree (names with fullwidth
  characters, empty folders), the fetch budget/resume logic, and the manifest
  check, in `modules/nixos/features/sharepoint/tests/`.
