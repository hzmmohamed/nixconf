# sharepoint-snapshot as a standalone tool (2026-12-14)

Status: **approved 2026-12-14**; plan: `2026-12-14-sharepoint-snapshot-standalone-plan.md`.

## Why

Backing up SharePoint / Microsoft 365 turned out to be hard for a small
company. The market research (this thread, 2026-12-14) found:

- The SaaS options (Veeam Data Cloud, Keepit, AvePoint, CloudAlly, Druva,
  Datto…) run about $2–7 per user/month and keep the data in their own cloud.
- Microsoft 365 Backup ($0.15/GB/month) keeps the data inside Microsoft 365
  and restores only to the same or a new URL.
- The free self-hosted tools need a Synology NAS (Active Backup) or a Windows
  server (Veeam Community Edition: 10 users, 1 TB of SharePoint), and they
  store backups in their own format.
- Corso, the open-source Graph backup tool, was archived on 2024-10-11.
- In October 2026 a stolen ConnectWise Cloud Backup (formerly SkyKick) app
  secret gave attackers Graph access to about 170 customer tenants. A backup
  SaaS holds read access to the whole tenant.

Nothing covers **a one-off, complete copy of a tenant's SharePoint as plain
files on a drive you own, with no subscription, from a slow or metered
link.** nixconf's `sharepoint snapshot` does that for TfC. This project
publishes it as a tool other small companies can run.

## Goals

- `sharepoint-snapshot <dest>` copies every site a sign-in can see. It copies
  document libraries with `rclone copy` (never sync, nothing deleted), lists
  as JSON/CSV with attachments, and OneNote as exposed files. Copies are
  resumable, and names are NTFS/exFAT-safe.
- The same `_snapshot/{state.json,plan.json,manifest.csv,README,logs/}`
  layout as today. **The manifest never overstates coverage.**
- `plan` gives an upper bound and a fit check before anything is copied.
  `status` follows a run.
- Two sign-ins:
  - **app** (the company's own Entra app registration, app-only
    `Sites.Read.All`, client credentials). This is the one that gives a
    complete copy.
  - **delegated** (the user's own read-only sign-in). This covers only the
    sites that user belongs to, and the manifest and README say so.
- **The AWS route, in v0.1.**
  - A one-off EC2 box runs the snapshot and streams tar+zstd 1 GiB parts,
    with sha256s, to an S3 bucket. The parts stay in the bucket as an
    off-site copy.
  - `fetch --max-transfer` pulls whole, checked parts in capped rounds, and
    `unpack` restores plain files into the same layout.
  - The OpenTofu modules for the bucket and the job ship in the repo.
- Installable two ways from one source tree:
  - a Python package (`uv tool install` / `pipx`, with rclone on PATH);
  - a Nix flake (`nix run github:hzmmohamed/sharepoint-snapshot`, rclone
    pinned).
- MIT licence.

## Non-goals

- Repeat or incremental backups. A second run only resumes an unfinished
  copy (the user's pick: "one-off copy").
- Encryption of the copy or the S3 parts (plain files, as for TfC).
- Restoring into SharePoint. The output is files you open, not a restore
  source.
- Exchange, Teams chats, Entra objects.
- A GUI.

## Anti-goals

- A copy that claims more coverage than it has.
- Long-lived credentials left in AWS after a job.
- Anything that phones home, or a hosted service of our own.
- Company-specific data in the repo: TfC names, account ids, tenant ids,
  bucket names.

## Constraints

- Python stdlib only, plus rclone (≥ 1.76, the version the code is tested
  against) and, for the AWS route, the `aws` CLI and OpenTofu.
- Throughput is set by SharePoint/Graph throttling, not the link: about
  3.5–6.5 MiB/s with 4 transfers, measured on 2026-12-14. Since 2026-03-01
  Microsoft allows one backup app per use case, so the tool uses a single
  app registration and keeps `--transfers 4 --tpslimit 8` as defaults.
- Data barely compresses (5–15%). zstd -3 is for checksummed, streamable
  parts, not for size.
- Complete coverage needs a tenant admin to consent to `Sites.Read.All`. The
  tool can't remove that step; it documents it, with a checklist the admin
  can follow.
- The repo is **private until v0.1 works end to end**. So the EC2 job can't
  `nix run github:…` without a token (see the AWS design below).
- nixconf's TfC snapshot keeps running on nixconf's own copy of the code
  until the new tool is proven. Nothing here may disturb it.

## Approaches

| | Choice | Trade-off |
|---|---|---|
| **A. Python package + Nix flake** (picked) | `pyproject.toml` (hatchling, no runtime deps). The flake builds the same package with rclone, zstd and awscli2 wrapped onto PATH. The EC2 job keeps the tested NixOS AMI + `nix run` path. | Two install paths to keep working. Non-Nix users bring their own rclone. |
| B. Nix flake only | Least work: a near-direct port. | Excludes the target users (small companies on Windows or plain Ubuntu). |
| C. Container first | One image with everything; the job runs on stock Amazon Linux. | Awkward NTFS/USB access from Docker on Windows/macOS, a registry to maintain, and the AWS runner rebuilt from scratch. |

Decided with the user: a one-off copy (not refresh); the AWS route in v0.1;
the repo `hzmmohamed/sharepoint-snapshot`, private until v0.1, MIT;
packaging A.

## Design

### Repo layout

```
sharepoint-snapshot/
  pyproject.toml            name sharepoint-snapshot, console script `sharepoint-snapshot`
  flake.nix                 packages.default (wrapped), packages.job, devShells.default, checks (unit tests)
  src/sharepoint_snapshot/
    cli.py                  argparse: snapshot, plan, status, app-setup, account-setup, doctor,
                            job, job-upload, fetch, unpack
    run.py                  ← sp_snapshot.py (copy, verify, lock, signals, summary)
    discover.py             ← sp_snapshot_discover.py (sites, drives, lists; Graph paging + backoff)
    state.py                ← sp_snapshot_state.py (state.json, manifest, README, exfat_name)
    pack.py / fetch.py / job.py   ← sp_snapshot_{pack,fetch,job}.py
    graph.py                ← sp_graph.py
    rclone_log.py           the parts of sharepoint_core.py the snapshot uses:
                            read_log, parse_stats, classify, classify_msgs, line_class,
                            write_atomic, account_remote, load_remotes (and their helpers)
  tests/                    ← tests/test_snapshot_*.py, test_rclone.py, fakebin.py, fakegraph.py
  infra/aws/bucket/, infra/aws/job/   ← infra/aws/sharepoint-snapshot/*, parameterised
  docs/                     admin-consent.md, aws-route.md (from the runbook), how-it-works.md, this design
  LICENSE (MIT), README.md, CHANGELOG.md
```

Code comes over with its git history where cheap. If that's fiddly, a fresh
first commit that says where it came from (nixconf commit `381b8340`).
Module names lose the `sp_` prefix. Behaviour, exit codes (0 complete,
1 incomplete, 3 doesn't fit, 4 drive missing, 5 already running, 7 fetch
budget reached) and on-disk formats stay **identical**, so a drive started by
nixconf's tool can be finished by the new one.

### What changes from nixconf's code

- **Configuration.** Environment variables set by the NixOS module
  (`SHAREPOINT_ACCOUNT_REMOTE`, `SHAREPOINT_APP_REMOTE`, `SHAREPOINT_CORE`,
  `SHAREPOINT_LOGIN_URL`) become CLI flags, with the same environment
  variables honoured as overrides. No config file in v0.1: two remote names
  and a destination don't justify one.
  - Remotes default to `sharepoint-app` and `sharepoint-account` in the
    user's normal rclone.conf (or `--rclone-config`).
- **Sign-in setup.**
  - `app-setup` exists today. It gains `--tenant/--client-id` flags and reads
    the secret from stdin or a prompt.
  - New `account-setup` for the delegated sign-in. It replaces the NixOS
    module's bash `sharepoint login` (rclone's browser flow, read-only
    scopes).
  - `account-setup` uses rclone's built-in app by default; `--client-id`
    takes the company's own registration (a public client) instead (my call,
    as nixconf does today).
  - Many tenants block users from consenting to `Sites.Read.All` for a
    third-party app. When the sign-in is refused for that reason, `doctor`
    says so, and the admin checklist covers that case too.
- **Detaching.** Today a non-foreground run starts a `systemd-run --user`
  unit. v0.1: foreground by default, with a hint to use `tmux`/`nohup`. The
  systemd unit stays as `--detach` on Linux when `systemd-run` exists.
- **Platforms.** Linux and macOS (POSIX: `fcntl` locks, mount-point check).
  Windows through WSL, documented with the NTFS drive mounted under `/mnt`.
  Native Windows is out of v0.1 (my call: `fcntl`, signals and paths would
  need a second code path).
- **Mount check.** `--allow-not-mount` stays. The error text stops assuming
  `/run/media`.
- **`doctor`.** A short check:
  - rclone is present and its version;
  - the remotes exist and sign in;
  - the app has `Sites.Read.All`, from a test call to `/sites?search=*`;
  - free space at the destination against `plan`'s bound.
  - It replaces the parts of nixconf's `sp_doctor.py` that apply.

### AWS route

- **`infra/aws/bucket`**
  - Bucket name `<prefix>-<account id>`, where `prefix` is a required
    variable (no default).
  - Public access blocked, SSE-S3, versioning, `prevent_destroy`, the same
    lifecycle rules as today (Deep Archive after 90 days, noncurrent
    expiry). The `seed/` and `job/` prefixes are as today.
  - OpenTofu state: local by default, with an example `backend.hcl` for S3.
- **`infra/aws/job`**
  - Same as today: a one-off EC2 instance (NixOS AMI), an instance role
    scoped to the bucket and one SSM parameter (the rclone remote's config,
    SecureString), shutdown behaviour = terminate, a 24 h backstop.
- **Source fetching while the repo is private** (my call): the user runs
  `sharepoint-snapshot job-upload`, which uploads a source tarball of the
  checked-out revision (`git archive`) to `s3://<bucket>/job/src-<rev>.tar.gz`.
  The user-data copies it down and runs `nix run "tarball+file://…#job"`.
  This needs no GitHub token, works for private forks, and keeps working once
  the repo is public. A `source = "github"` variable switches to
  `nix run github:hzmmohamed/sharepoint-snapshot/<rev>#job`.
- **Sign-in on the box.** The job takes either remote from the SSM
  parameter (today it only supports delegated). For the app sign-in, the
  docs have the admin add a **dedicated client secret that expires in two
  days**, used only for the job, and delete it in Entra afterwards (my
  call). With that rule, no long-lived secret is left in AWS:
  - The SSM parameter is deleted once the copy shows progress, as in
    today's runbook.
  - The box terminates at the end.
  - The secret expires on its own even if the delete is forgotten.
  - Delegated sign-in in AWS stays as today.
- **Existing deployments.** The new modules are for new users. TfC's
  bucket and its OpenTofu state stay in nixconf untouched. Moving them is
  decided in the later nixconf PR, not here (my call).
- **`fetch` / `unpack`.** The same as today: capped rounds into
  `<dest>/_snapshot/incoming/`, whole parts only, each checked against its
  sha256 before use, and resumable. `unpack` deletes only its own parts.
- The user runs `tofu apply` / `destroy`; the docs give paste-ready commands.

### nixconf afterwards (separate PR, after v0.1)

- nixconf adds `sharepoint-snapshot` as a flake input. `sharepoint snapshot*`
  becomes a thin wrapper around it, and `sp_snapshot*.py`, their tests and
  `infra/aws/sharepoint-snapshot/` are removed.
- TfC's tfvars (account id, bucket) stay in nixconf, or move to a private
  place.
- Only once TfC's own run is finished, or the new tool has resumed a
  nixconf-started drive in a test.

### Testing and the v0.1 gate

- Unit tests come over unchanged in behaviour (`python -m unittest`), run by
  `nix flake check` and by a GitHub Actions workflow on push (Python 3.11 and
  3.13, Ubuntu; fake rclone and fake Graph, so no tenant is needed).
- **v0.1 is done when** (the user's pick: delegated sign-in only for the
  end-to-end gate, because TfC hasn't granted the app consent and no test
  tenant is available):
  1. A clean install by each path (`uv tool install` on a non-Nix Ubuntu VM
     or container, and `nix run`) passes `doctor`. Each then makes a
     complete copy, with the user's own delegated sign-in, of a small part
     of TfC's tenant (`--only` a few sites the user picks). The copy stays
     on the user's drive; nothing from it goes into the repo or its tests.
  2. One AWS job run on the same sites ends with fetch + unpack giving a
     tree identical to the local copy (file list and sizes).
  3. The app sign-in is covered by unit tests only (fake Graph, fake
     rclone). The README says plainly that it hasn't been run end to end
     yet. A real app-sign-in run becomes v0.2's gate once a tenant with
     consent exists.
  4. The README walks a stranger through admin consent → plan → snapshot.
  5. Then the user flips the repo public.

## Left to the builder

- Module and function names inside the package, the argparse layout, and
  hatchling versus setuptools.
- Whether git history is carried over (`git filter-repo` on the
  `sharepoint/` paths) or the code starts from a single attributed commit.
- Wording of the README and docs, kept short and in plain English.
- The exact flake structure (flake-parts or plain), as long as
  `nix run`, `nix flake check` and a dev shell with rclone, zstd, awscli2,
  opentofu and python3 work.
