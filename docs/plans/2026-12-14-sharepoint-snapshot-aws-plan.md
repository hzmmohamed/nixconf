# SharePoint snapshot in AWS: implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Run today's `sharepoint snapshot` on a one-off EC2 box, stream it to
S3 as tar+zstd 1 GiB parts with a sha256 manifest, and bring it down to the
`TfC` drive in capped chunks, unpacked into exactly today's layout.

**Architecture:** Three new stdlib-Python modules next to `sp_snapshot.py`
(pack, fetch/unpack, job), registered as `sharepoint-core` verbs. A
`sharepoint-snapshot-job` flake package runs the job verb. Two new tofu roots
under `infra/aws/sharepoint-snapshot/` (`bucket/`, kept forever, and `job/`,
destroyed after the run).

**Tech Stack:** Python 3 stdlib, rclone, GNU tar, zstd, awscli2, OpenTofu
(aws provider as in `infra/aws/versions.tf`), Nix flake-parts.

**Spec:** `docs/plans/2026-12-14-sharepoint-snapshot-aws-design.md`

## Global Constraints

- Python is stdlib only; tests are `unittest` in `modules/nixos/features/sharepoint/tests/`, run by `checks.sharepoint` (`python3 -m unittest discover -s sharepoint/tests`).
- Archive stream: `tar -C <root> -cf - -- <folder> | zstd -3 -T0`, cut into parts of exactly `1 GiB` (2^30 bytes; the last part is shorter).
- Part keys: `archives/<NNN>-<slug>.tar.zst.<PPPP>` (3-digit archive index, 4-digit part index, both from 0).
- One archive per top-level folder under the snapshot root, in sorted order. The last archive is `_snapshot` (the `_snapshot/` dir **without** `lock` and without `incoming/`, plus `README.txt`).
- `manifest.json` is uploaded last; its presence means the job finished.
- New exit code `7` = "budget reached" (whole parts only). Existing codes keep their meaning (0 complete, 1 incomplete, 3 full, 4 drive gone, 5 already running, 6 sign-in).
- Copy deadline 20 h (SIGTERM to the snapshot), hard power-off at 24 h.
- Bucket: never expires; abort incomplete multipart uploads after 1 day; `archives/` → `DEEP_ARCHIVE` after 90 days; versioning on; public access blocked; SSE-S3; `prevent_destroy`.
- Account: the management account, eu-central-1. Tag everything `Project = var.cost_tag` (as in `infra/aws/`).
- Agents never run `tofu apply`/`destroy`, `aws` against the real account, or `git push` (use `agent-push`).
- `snapshot-unpack` deletes nothing on the drive except its own files under `_snapshot/incoming/`.

## Review Focus

1. A budget smaller than the next part: fetch downloads nothing, exits 7, and says how big the next part is (test in Task 2).
2. Fetch before the job finished (no `manifest.json`): a clear message and exit 1, with nothing written to the drive (Task 2).
3. Unpack interrupted halfway (drive unplugged, Ctrl-C): a re-run skips archives already unpacked and redoes the half-done one (Task 2).
4. Folder names starting with `-` or holding fullwidth or `␠` characters survive the round trip byte for byte (Task 1).
5. Fetch or unpack while a local `sharepoint snapshot` holds `_snapshot/lock`: refuse with exit 5 (Task 2).

---

### Task 1: Pack a snapshot tree into parts (`sp_snapshot_pack.py`)

**Files:**
- Create: `modules/nixos/features/sharepoint/sp_snapshot_pack.py`
- Test: `modules/nixos/features/sharepoint/tests/test_snapshot_pack.py`

**Interfaces:**
- Produces:
  - `PART_BYTES = 2**30`
  - `archives(root: Path) -> list[tuple[str, list[str]]]`: `(name, members)` per archive. `name` is `f"{i:03d}-{slug}"`, members are paths relative to `root`. The last entry is `("NNN-_snapshot", ["_snapshot", "README.txt"])`, with `README.txt` only if present.
  - `slug(folder: str) -> str`: `[A-Za-z0-9._-]` kept, everything else `_`, at most 60 chars, never empty.
  - `pack(root: Path, put: Callable[[str, BinaryIO], None], part_bytes: int = PART_BYTES) -> dict`: returns the manifest dict `{"version": 1, "created": iso, "part_bytes": n, "archives": [{"name", "members", "parts": [{"key", "bytes", "sha256"}]}]}`. `put(key, stream)` uploads one part; the stream yields exactly that part's bytes.
  - `s3_put(bucket: str) -> Callable`: `put` that pipes into `aws s3 cp - s3://<bucket>/<key> --expected-size <n>`.

- [ ] **Step 1: Write the failing tests**

`test_round_trip`: a fixture tree (`Site A/Documents/x.docx` random 3 MiB, `-dash/Docs/y`, `Ｑ？ name␠/z.txt`, an empty dir `Empty/Lib`, `_snapshot/{state.json,lock,incoming/p}`, `README.txt`). `pack(root, put_to_dir, part_bytes=1<<20)`, then for each archive `cat parts | zstd -d | tar -x -C out`. Assert: `out` has the same files with the same bytes and mtimes, plus the empty dir; `out/_snapshot/lock` and `out/_snapshot/incoming` don't exist.
`test_parts_sizes_and_hashes`: every part except each archive's last is exactly `part_bytes`; each `sha256` matches the bytes `put` received; keys follow `archives/NNN-slug.tar.zst.PPPP`.
`test_snapshot_archive_last`: `archives(root)[-1][1] == ["_snapshot", "README.txt"]`, and the other names are sorted.
`test_slug`: `slug("Ｑ？ a/b") == "___a_b"`-style mapping, never empty, ≤ 60 chars.

- [ ] **Step 2: Run them and see them fail**

Run: `cd modules/nixos/features/sharepoint && python3 -m unittest tests.test_snapshot_pack -v`
Expected: FAIL, `ModuleNotFoundError: sp_snapshot_pack`.

- [ ] **Step 3: Implement**

`pack` runs `tar --exclude=_snapshot/lock --exclude=_snapshot/incoming -C root -cf - -- <members>` piped into `zstd -3 -T0 -c`, reads zstd's stdout, and hands `put` one part at a time through a pipe-like reader that stops at `part_bytes` and hashes as it goes. It raises `RuntimeError` if tar or zstd exits non-zero.

- [ ] **Step 4: Run them and see them pass** (same command, expected: OK)

- [ ] **Step 5: Commit** `feat(sharepoint): pack a snapshot tree into tar+zstd parts`

### Task 2: Fetch and unpack on the drive (`sp_snapshot_fetch.py`) + verbs

**Files:**
- Create: `modules/nixos/features/sharepoint/sp_snapshot_fetch.py`
- Modify: `modules/nixos/features/sharepoint/sp_snapshot.py` (`register`: add `snapshot-fetch`, `snapshot-unpack`)
- Modify: `modules/nixos/features/sharepoint.nix` (core `extraPath` += `pkgs.zstd pkgs.gnutar pkgs.awscli2`; help text next to `snapshot-status`; header comment: one paragraph on the AWS route)
- Test: `modules/nixos/features/sharepoint/tests/test_snapshot_fetch.py`

**Interfaces:**
- Consumes: the Task 1 manifest format; `sp_snapshot._lock(dest)` / `_holder(dest)`; `state_mod.SNAP`.
- Produces:
  - `fetch(dest: Path, get: Callable[[str, Path], None], max_bytes: int | None) -> int` (exit code). `get(key, path)` downloads one object to a path.
  - `unpack(dest: Path) -> int`.
  - `s3_get(bucket: str) -> Callable`: `aws s3 cp s3://<bucket>/<key> <path>`.
  - Files under `<dest>/_snapshot/incoming/`: `manifest.json`, the parts, `progress.json` = `{"verified": {key: sha256}, "unpacked": [archive name]}`.
  - CLI: `snapshot-fetch <dest> --bucket B [--max-transfer SIZE] [--allow-not-mount]`; `snapshot-unpack <dest> [--allow-not-mount]`. SIZE accepts `20G`/`500M` (powers of 1024).

- [ ] **Step 1: Write the failing tests** (the `get` fake copies from a dir `pack` wrote into in the test, using Task 1)

`test_fetch_then_unpack_round_trip`: `fetch(max_bytes=None) == 0`, `unpack == 0`; the drive tree equals the source (same check as Task 1); `incoming/` holds only `manifest.json` and `progress.json` afterwards.
`test_budget_whole_parts`: 3 parts of 1 MiB, `max_bytes = 2.5 MiB`, so the first call returns 7 with 2 parts verified; the second returns 0 and only fetched the third (assert on the fake's call log).
`test_budget_below_one_part`: `max_bytes = 10` → 7, no part fetched, and the output names the next part's size.
`test_no_manifest`: the fake raises not-found for `manifest.json` → returns 1, and `incoming/` was not created.
`test_bad_part_refetched_once`: the first `get` of part 1 writes corrupt bytes → it is fetched again and verified; if both copies are corrupt → returns 1 and the part is not in `verified`.
`test_unpack_refuses_incomplete`: one part missing → returns 1 and nothing is extracted.
`test_unpack_resumes`: mark archive 000 in `unpacked`, delete its parts → `unpack == 0` and the other archives are extracted.
`test_lock_held`: hold `_snapshot/lock` through `sp_snapshot._lock` in the test → both `fetch` and `unpack` return 5.
`test_snapshot_state_superseded`: the drive has an older `_snapshot/state.json`; after unpack it equals the archived one.

- [ ] **Step 2: Run them and see them fail**

Run: `cd modules/nixos/features/sharepoint && python3 -m unittest tests.test_snapshot_fetch -v`
Expected: FAIL, `ModuleNotFoundError`.

- [ ] **Step 3: Implement `fetch`, `unpack`, `s3_get`, the CLI wiring**

`fetch` downloads `manifest.json` into a temp dir first, and creates `incoming/` only once that works. Parts are fetched in manifest order into `<key basename>.tmp`, hashed, renamed, and recorded in `progress.json` (atomic write). It stops before a part whose size would go over what's left of the budget. `unpack` takes `_lock`, and per archive not yet in `unpacked` it pipes the parts in order into `zstd -d -c | tar -x -C dest`; then it records the archive and deletes its parts.

- [ ] **Step 4: Run them and see them pass**, then run the whole suite: `python3 -m unittest discover -s tests -v` → OK.

- [ ] **Step 5: Commit** `feat(sharepoint): snapshot-fetch (capped, verified) and snapshot-unpack`

### Task 3: The AWS job (`sp_snapshot_job.py`) + `sharepoint-snapshot-job` package

**Files:**
- Create: `modules/nixos/features/sharepoint/sp_snapshot_job.py`
- Modify: `modules/nixos/features/sharepoint/sp_snapshot.py` (`register`: hidden verb `snapshot-job`)
- Modify: `modules/nixos/features/sharepoint.nix` (`perSystem.packages.sharepoint-snapshot-job` = `mkCore pkgs {} [pkgs.zstd pkgs.gnutar pkgs.awscli2]` wrapped by `writeShellApplication` that runs `sharepoint-core snapshot-job "$@"`)
- Test: `modules/nixos/features/sharepoint/tests/test_snapshot_job.py`

**Interfaces:**
- Consumes: `sp_snapshot_pack.pack`, `s3_put`; the `snapshot --foreground --allow-not-mount` CLI.
- Produces: `run_job(root: Path, bucket: str, param: str, deadline_s: int, run=subprocess.run, popen=subprocess.Popen) -> int`. CLI: `snapshot-job --bucket B --param P [--root /var/lib/snapshot] [--deadline-hours 20]`.

Steps of `run_job`, in this order: `shutdown -h +1440`; `aws ssm get-parameter --with-decryption` → write `~/.config/rclone/rclone.conf` (mode 600) and set `SHAREPOINT_ACCOUNT_REMOTE` to the `[name]` in it; `aws s3 cp s3://B/seed/state.json root/_snapshot/state.json` (a missing seed is fine); start `sharepoint-core snapshot root --foreground --allow-not-mount`, then SIGTERM it at the deadline; a background thread uploads `job.log` every 5 min. If the exit is 6, upload `job.log`, delete the conf and `poweroff`, with no pack. Otherwise `pack(root, s3_put(B))`, add `{"snapshot_exit": code}` to the manifest, upload `manifest.json` last, upload `job.log`, delete the conf, `poweroff`.

- [ ] **Step 1: Write the failing tests** (fakebin `aws`, `shutdown`, `poweroff`, and a fake `sharepoint-core` whose exit code and run time are set per test; `pack` replaced through injection)

`test_signin_refused_short_circuits`: snapshot exits 6 → no `pack` call, `job.log` uploaded, `poweroff` called, the conf file is gone.
`test_deadline_terminates_then_packs`: snapshot sleeps past `deadline_s=1` → it got SIGTERM, and `pack` was still called after it ended.
`test_manifest_last`: the last `aws s3 cp` to `manifest.json` comes after every part, and the manifest holds `snapshot_exit`.
`test_seed_missing_ok`: the `seed/state.json` copy fails → the job carries on.
`test_conf_permissions`: while the snapshot runs, the conf is mode 0600.

- [ ] **Step 2: Run them and see them fail** (`python3 -m unittest tests.test_snapshot_job -v`)
- [ ] **Step 3: Implement `run_job` + the verb + the package**
- [ ] **Step 4: Tests pass; `nix build --no-link .#sharepoint-snapshot-job .#checks.x86_64-linux.sharepoint` succeeds**
- [ ] **Step 5: Commit** `feat(sharepoint): snapshot-job for a one-off cloud run`

### Task 4: IaC (`infra/aws/sharepoint-snapshot/{bucket,job}/`)

**Files:**
- Create: `infra/aws/sharepoint-snapshot/bucket/{versions.tf,main.tf,variables.tf,outputs.tf}`. The backend is the same partial S3 backend as `infra/aws/versions.tf`, with key `nixconf/sharepoint-snapshot-bucket.tfstate`.
- Create: `infra/aws/sharepoint-snapshot/job/{versions.tf,main.tf,iam.tf,variables.tf,outputs.tf,user-data.sh.tftpl}`, key `nixconf/sharepoint-snapshot-job.tfstate`.
- Create: `infra/aws/sharepoint-snapshot/job.auto.tfvars.example`

**Decisions:**
- bucket: name `tfc-sharepoint-snapshot-${data.aws_caller_identity.current.account_id}`; the Global Constraints' bucket rules; output `bucket_name`.
- job: the NixOS AMI lookup copied from `infra/aws/main.tf` (owner `427812963091`); `m7i.large`, on-demand; **one root gp3 volume of 270 GiB** (`delete_on_termination = true`; the NixOS AMI grows its root on boot), so there's no separate data volume. This changes the design's 20 + 250 GiB split, and the design doc gets updated in this task. Default VPC and subnet via data sources, `associate_public_ip_address = true`, SG with egress only, `metadata_options { http_tokens = "required", http_put_response_hop_limit = 1 }`, `instance_initiated_shutdown_behavior = "terminate"`. Variables: `bucket_name`, `rev` (40-char commit, validated), `param_name` (default `/sharepoint-snapshot/rclone-conf`), `cost_tag`.
- IAM: `s3:PutObject`, `s3:GetObject`, `s3:AbortMultipartUpload` on `bucket/*`; `s3:ListBucket` on the bucket; `ssm:GetParameter` on that one parameter ARN; `kms:Decrypt` on `alias/aws/ssm` via `kms:ViaService = ssm.eu-central-1.amazonaws.com`.
- user-data: `#!/run/current-system/sw/bin/bash`, then `nix --extra-experimental-features 'nix-command flakes' run github:hzmmohamed/nixconf/${rev}#sharepoint-snapshot-job -- --bucket ${bucket} --param ${param}`, stdout+stderr to `/var/log/snapshot-job.log` (the path the job uploads).

- [ ] **Step 1:** Write both roots.
- [ ] **Step 2: Verify:** `nix shell --inputs-from . nixpkgs#opentofu -c sh -c 'for d in infra/aws/sharepoint-snapshot/*/; do tofu -chdir=$d init -backend=false -input=false >/dev/null && tofu -chdir=$d validate; done; tofu fmt -check -recursive infra/aws/sharepoint-snapshot'` → `Success!` twice, nothing from fmt.
- [ ] **Step 3: Commit** `infra(aws): sharepoint-snapshot bucket and one-off job`

### Task 5: Runbook, checks, PR

**Files:**
- Create: `docs/plans/2026-12-14-sharepoint-snapshot-aws-runbook.md`: paste-ready bash blocks for the user. (1) Stop the local run, `aws s3 cp <drive>/_snapshot/state.json s3://B/seed/state.json`. (2) `aws ssm put-parameter --type SecureString --name /sharepoint-snapshot/rclone-conf --value "$(rclone config show <account remote>)"`. (3) `tofu apply` for bucket, then for job with `rev=$(git rev-parse origin/main)`. (4) Watch `aws s3 cp s3://B/job.log - | tail`, then `aws ssm delete-parameter` once the copy shows progress. (5) `sharepoint snapshot-fetch … --max-transfer 20G` in rounds, then `snapshot-unpack`, then `snapshot-status`. (6) `tofu destroy` in `job/` only. (7) Optional: revoke sessions, then `sharepoint login`.
- Modify: `docs/plans/2026-12-14-sharepoint-snapshot-aws-design.md` (single 270 GiB volume, Task 4).

- [ ] **Step 1:** Write the runbook.
- [ ] **Step 2:** `just check` (or the raw `fmt`/`lint`/`eval-all` from `justfile`) → all OK; `python3 -m unittest discover -s modules/nixos/features/sharepoint/tests` → OK.
- [ ] **Step 3:** `nix run .#fleet -- affects` → put its `Affects:` line in the PR body. Commit, `agent-push`, `gh pr create`, link the PR.
