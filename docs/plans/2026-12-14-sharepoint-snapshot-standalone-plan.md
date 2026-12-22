# sharepoint-snapshot standalone Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Extract nixconf's `sharepoint snapshot` into the private repo `hzmmohamed/sharepoint-snapshot`. It becomes a Python package plus a Nix flake that any small company can run: a complete copy of SharePoint as plain files, locally or through AWS.

**Architecture:** The snapshot modules move from `nixconf/modules/nixos/features/sharepoint/` into `src/sharepoint_snapshot/`, keeping their behaviour, exit codes and on-disk formats. NixOS-module environment variables become CLI flags, and the environment variables still work as overrides. The flake wraps the same package with rclone, zstd and awscli2. The OpenTofu modules come from `nixconf/infra/aws/sharepoint-snapshot/`, parameterised, and the EC2 job runs from a source tarball in S3 while the repo is private.

**Tech Stack:** Python ≥ 3.11 (stdlib only), hatchling, rclone ≥ 1.76, zstd, aws CLI v2, OpenTofu, Nix flakes, GitHub Actions.

**Spec:** `docs/plans/2026-12-14-sharepoint-snapshot-standalone-design.md` (nixconf; copied into the new repo's `docs/` in Task 1).

Source paths below are relative to nixconf: `SRC=modules/nixos/features/sharepoint`, `INFRA=infra/aws/sharepoint-snapshot`. Read source from nixconf **at commit `381b8340` or later**, and never edit it there: TfC's run uses it.

## Global Constraints

- Python stdlib only at runtime; external tools are `rclone`, `zstd`, `aws`, `git` (`job-upload` only), `tofu` (user-run).
- Exit codes are unchanged: 0 complete, 1 incomplete, 2 usage, 3 doesn't fit, 4 drive missing, 5 already running, 7 fetch budget reached.
- The `_snapshot/` layout (`state.json`, `plan.json`, `manifest.csv`, `README`, `lock`, `logs/`, `incoming/`) is byte-compatible with nixconf's. A drive started by nixconf's tool resumes in this one.
- The manifest never overstates coverage.
- Default rclone flags are `COPY_FLAGS` from `$SRC/sp_snapshot.py:24-29`, unchanged (`--transfers 4 --tpslimit 8`).
- Remote defaults are `sharepoint-account` (delegated) and `sharepoint-app` (app). Flags `--account-remote`, `--app-remote` and `--rclone-config` override them. So do the environment variables `SHAREPOINT_ACCOUNT_REMOTE`, `SHAREPOINT_APP_REMOTE` and `RCLONE_CONFIG`; a flag wins over its environment variable.
- No TfC names, account ids, tenant ids or bucket names anywhere in the repo, tests or fixtures (`rg -i -f .git/info/leak-patterns` must find nothing; the pattern file is local, never committed).
- Licence: MIT, copyright "Hazem Fahmi".
- Repo is private until the user flips it after Task 8.
- Platforms: Linux and macOS; Windows through WSL only.
- Commits end with `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`. Never `--no-verify`.

## Review Focus

1. **A destination path with spaces or non-ASCII characters** (`/mnt/d/Company Backup/Ölbilder`): every command works and `exfat_name` output is unchanged. Test in Task 3.
2. **A drive half-done by nixconf's tool** (state.json written by `sp_snapshot_state` at `381b8340`): `status` reads it, and `snapshot` resumes without re-copying finished rows. Test in Task 1 (fixture).
3. **rclone missing or older than 1.76:** `doctor` and `snapshot` exit 2 with "rclone ≥ 1.76 needed (found X)", rather than a traceback. Test in Task 4.
4. **The SSM parameter holds an app remote (`client_credentials = true`):** the job runs with `--auth app`, not delegated. Test in Task 5.
5. **A flag and its environment variable disagree:** the flag wins. Test in Task 3.

---

### Task 1: Repo, package skeleton, ported modules and tests

**Files:**
- Create: `pyproject.toml`, `LICENSE`, `.gitignore`, `README.md` (one paragraph; filled in by Task 7), `docs/design.md` (copy of the spec)
- Create: `src/sharepoint_snapshot/__init__.py` (`__version__ = "0.1.0.dev0"`)
- Create, ported:
  - `src/sharepoint_snapshot/run.py` ← `$SRC/sp_snapshot.py` (everything except `register`, `cmd_*`, `_detach`, `_unit_active`, `_core_argv`, `_size`, which go to Task 3)
  - `discover.py` ← `sp_snapshot_discover.py`, `state.py` ← `sp_snapshot_state.py`, `pack.py` ← `sp_snapshot_pack.py`, `fetch.py` ← `sp_snapshot_fetch.py`, `job.py` ← `sp_snapshot_job.py`, `graph.py` ← `sp_graph.py`
  - `rclone_log.py` ← from `$SRC/sharepoint_core.py`: `read_log`, `parse_stats`, `classify`, `classify_msgs`, `line_class`, `write_atomic`, `account_remote`, `load_remotes` and the private helpers they call. Nothing else.
- Create: `tests/` ← `$SRC/tests/{test_snapshot_discover,test_snapshot_fetch,test_snapshot_job,test_snapshot_pack,test_snapshot_run,test_snapshot_state,test_rclone,fakebin,fakegraph}.py`. From `test_rclone.py`, keep only the cases covering functions in `rclone_log.py`.
- Create: `tests/fixtures/nixconf-state/_snapshot/{state.json,manifest.csv}`. Generate them with nixconf's code at `381b8340` on a fake tenant from `fakegraph`, with two rows done and one pending. No real data.
- Create: `tests/test_compat.py`

**Interfaces:**
- Produces: package `sharepoint_snapshot`. Its modules import each other as `from sharepoint_snapshot import graph, state, rclone_log, discover`. `run.run(dest, auth, only, force_space, allow_not_mount, g=None) -> int` and `state.State.load(dest)` keep their nixconf signatures. `run.plan(dest, auth, g, only=None) -> dict` is unchanged.

- [ ] **Step 1:** `gh repo create hzmmohamed/sharepoint-snapshot --private --description "One-off complete copy of SharePoint Online as plain files, locally or via AWS" --license mit`. Then clone it to `~/projects/sharepoint-snapshot`, register it as a T3 project, and do all of v0.1 on the branch `feat/v0.1` (one thread, one branch). Expected: the repo exists, is private (`gh repo view --json visibility` → `PRIVATE`), and `main` holds only the LICENSE commit.
- [ ] **Step 2:** Copy the modules and tests. Rewrite the imports (`import sp_graph` → `from sharepoint_snapshot import graph`, `core.` → `rclone_log.`, and so on). Tests import the package with `src/` on `sys.path`, instead of `HERE.parent`.
- [ ] **Step 3:** Write `tests/test_compat.py::test_resumes_nixconf_drive`. It copies the fixture into a tmp dir and calls `state.State.load`, asserting that the two done rows are `done` and that `run._todo(...)` returns only the pending row's key.
- [ ] **Step 4:** Run `python3 -m unittest discover -s tests -t .`. Expected: all pass, with a test count equal to the ported cases plus 1.
- [ ] **Step 5:** Run `rg -i -f .git/info/leak-patterns`. Expected: no matches.
- [ ] **Step 6:** Commit with "port snapshot modules and tests from nixconf 381b8340", and say in the body which files came from where.

### Task 2: Flake, dev shell, CI

**Files:**
- Create: `flake.nix`, `flake.lock`, `.envrc` (`use flake`), `.github/workflows/test.yml`

**Interfaces:**
- Produces:
  - `packages.x86_64-linux.default` and `aarch64-darwin`/`x86_64-darwin`: `sharepoint-snapshot`, built with `python3Packages.buildPythonApplication` (`pyproject = true`, hatchling), with rclone, zstd and awscli2 on PATH via `makeWrapperArgs`.
  - `packages.<sys>.job`: the same package, with `meta.mainProgram` pointing at a `sharepoint-snapshot-job` script that runs `sharepoint-snapshot job "$@"`.
  - `checks.<sys>.unit`: the unit tests.
  - `devShells.default`: python3, rclone, zstd, awscli2, opentofu, git.
  - `formatter`: alejandra.

- [ ] **Step 1:** Write `flake.nix` on nixos-26.05 nixpkgs, with no flake-parts.
- [ ] **Step 2:** Run `nix flake check`. Expected: `checks.x86_64-linux.unit` builds and runs the tests.
- [ ] **Step 3:** Run `nix run . -- --help`. Expected: the usage text lists the verbs once Task 3 lands; for now, the argparse stub from Task 3 Step 1 is allowed to be minimal.
- [ ] **Step 4:** Write a workflow that runs `python -m unittest discover -s tests -t .` on ubuntu-latest with Python 3.11 and 3.13, with no rclone (tests use fakebin), plus a `nix flake check` job using `cachix/install-nix-action`.
- [ ] **Step 5:** Commit.

### Task 3: CLI

**Files:**
- Create: `src/sharepoint_snapshot/cli.py`, `src/sharepoint_snapshot/__main__.py`
- Modify: `pyproject.toml` (`[project.scripts] sharepoint-snapshot = "sharepoint_snapshot.cli:main"`)
- Test: `tests/test_cli.py`

**Interfaces:**
- Consumes: `run.run`, `run.plan`, `state.State.load`, `fetch.fetch`, `fetch.unpack`, `job.run_job` (Task 1).
- Produces: `cli.main(argv: list[str] | None = None) -> int`.
  - Verbs: `snapshot DEST`, `plan DEST`, `status DEST [--json]`, `fetch DEST --bucket B [--max-transfer SIZE] [--restart]`, `unpack DEST`, `job --bucket B --param P [--root] [--deadline-hours] [--log]`. Task 4 adds `app-setup`, `account-setup` and `doctor`; Task 5 adds `job-upload`.
  - `snapshot` flags: `--auth {user,app}` (default `user`), `--only S`, `--force-space`, `--allow-not-mount`, `--detach`.
  - Global flags: `--account-remote`, `--app-remote`, `--rclone-config`.
  - `cli.apply_globals(args) -> None` writes the chosen values into `os.environ`, so the ported modules (which read the environment) see them.

- [ ] **Step 1:** Write the tests in `tests/test_cli.py`:
  - `test_flag_beats_env`: with env `SHAREPOINT_ACCOUNT_REMOTE=envr` and `--account-remote flagr`, `rclone_log.account_remote()` returns `"flagr"` after `apply_globals`.
  - `test_env_used_without_flag`: returns `"envr"`.
  - `test_default_remote`: returns `"sharepoint-account"`.
  - `test_foreground_default`: `snapshot DEST` calls `run.run` (mocked) and never `systemd-run`.
  - `test_detach_uses_systemd_run`: with `--detach`, the argv starts `["systemd-run", "--user", "--unit", "sharepoint-snapshot"`.
  - `test_detach_without_systemd`: with `--detach` and no `systemd-run` on PATH, exit 2 and stderr mentions `tmux`.
  - `test_dest_with_spaces` (Review Focus 1): `plan "/tmp/x/Company Backup/Ölbilder"` with FakeGraph returns 0, and `plan.json` lands there.
  - `test_mount_message`: a non-mount dest gives exit 4, the message contains `--allow-not-mount`, and it does not contain `/run/media`.
- [ ] **Step 2:** Run them. Expected: they FAIL with "No module named sharepoint_snapshot.cli".
- [ ] **Step 3:** Implement `cli.py`. Port `register`/`cmd_*`/`_detach`/`_size` from `$SRC/sp_snapshot.py:607-854`, with the verb names above (no `snapshot-` prefix). `_detach` re-invokes `[sys.executable, "-m", "sharepoint_snapshot", "snapshot", ..., "--foreground-internal"]`. `--foreground-internal` is a hidden flag, and the old `--foreground` stays as a hidden alias.
- [ ] **Step 4:** Run `python3 -m unittest discover -s tests -t .`. Expected: all pass.
- [ ] **Step 5:** Commit.

### Task 4: Sign-in setup and doctor

**Files:**
- Create: `src/sharepoint_snapshot/setup.py`, `src/sharepoint_snapshot/doctor.py`
- Modify: `cli.py` (register `app-setup`, `account-setup`, `doctor`)
- Test: `tests/test_setup.py`, `tests/test_doctor.py`

**Interfaces:**
- Consumes: `graph.Graph`, `discover.AppGraph`, `discover.app_remote()`.
- Produces:
  - `setup.app_setup(tenant: str, client_id: str, secret: str, remote: str) -> int`. It is ported from `cmd_snapshot_app_setup` (`$SRC/sp_snapshot.py:731-776`). The CLI takes `--tenant` and `--client-id`, and reads the secret from `--secret-stdin` or `getpass`.
  - `setup.account_setup(remote: str, client_id: str | None, client_secret: str | None) -> int`. It runs `rclone config create <remote> onedrive access_scopes=<READ_SCOPES> drive_type=business description=sharepoint-snapshot-account [client_id=… client_secret=…]` in rclone's browser flow. `READ_SCOPES` is the read-only scope list from the `sharepoint login` script in `nixconf/modules/nixos/features/sharepoint.nix:483-560`; copy it verbatim.
  - `doctor.run(account_remote: str, app_remote: str, dest: str | None) -> int`. It prints one line per check, `ok:` or `FAIL:` followed by what to do. It returns 0 when every check is ok, 1 on any FAIL, and 2 when rclone is missing or too old.
  - `doctor.rclone_version() -> tuple[int, int] | None`.

- [ ] **Step 1:** Write the tests:
  - `test_rclone_missing`: with PATH empty, `doctor.run` returns 2 and prints `rclone ≥ 1.76 needed (found none)`.
  - `test_rclone_old`: a fakebin rclone that prints `rclone v1.70.3` gives 2 and `found 1.70`.
  - `test_snapshot_refuses_old_rclone`: `cli.main(["snapshot", d])` also returns 2 (Review Focus 3).
  - `test_app_consent_missing`: FakeGraph answers `/sites?search=*` with 403. The output has `FAIL: app has no Sites.Read.All consent` and a pointer to `docs/admin-consent.md`.
  - `test_user_consent_blocked`: when the rclone token refresh fails with `AADSTS65001`, the output says that an admin must consent for this app, or that `account-setup --client-id` should be used.
  - `test_space`: with a dest whose free space is below `plan`'s bound, `FAIL: … free, plan needs …`.
  - `test_app_setup_args`: the `rclone config create` argv includes `client_credentials=true`, `tenant=T`, `client_id=C` and `drive_type=business`, and the secret never appears in argv unobscured.
- [ ] **Step 2:** Run them. Expected: FAIL (no module).
- [ ] **Step 3:** Implement `setup.py` and `doctor.py`. Call the version check from `cli.main` before `snapshot`, `plan` and `doctor`.
- [ ] **Step 4:** Run the full suite. Expected: all pass.
- [ ] **Step 5:** Commit.

### Task 5: AWS job: either sign-in, source upload, OpenTofu modules

**Files:**
- Modify: `src/sharepoint_snapshot/job.py`
- Create: `src/sharepoint_snapshot/upload.py`
- Modify: `cli.py` (`job-upload --bucket B [--rev REV]`)
- Create: `infra/aws/bucket/{main.tf,variables.tf,outputs.tf,versions.tf,backend.hcl.example}` ← `$INFRA/bucket/*`
- Create: `infra/aws/job/{main.tf,iam.tf,variables.tf,outputs.tf,versions.tf,user-data.sh.tftpl,job.auto.tfvars.example,backend.hcl.example}` ← `$INFRA/job/*`
- Test: `tests/test_snapshot_job.py` (extend), `tests/test_upload.py`

**Interfaces:**
- Consumes: `job.run_job` (Task 1), `cli` (Task 3).
- Produces:
  - `job.remote_kind(conf_text: str) -> str`: returns `"app"` when the remote's section has `client_credentials = true`, otherwise `"user"`.
  - `job` gains `--only S`, passed through to `snapshot`; the tofu variable is `only` (default `""`).
  - `run_job` passes `--auth app` and sets `SHAREPOINT_APP_REMOTE` for app remotes, and keeps today's delegated path otherwise. It runs the snapshot as `[sys.executable, "-m", "sharepoint_snapshot", "snapshot", ...]` instead of `$SHAREPOINT_CORE`.
  - `upload.job_upload(bucket: str, rev: str, run=subprocess.run) -> str`: runs `git archive --format=tar.gz --prefix=src/ <rev>` and uploads it to `s3://<bucket>/job/src-<rev>.tar.gz`, then returns that key. `rev` defaults to `git rev-parse HEAD`. It refuses (exit 2) when the worktree is dirty.
  - OpenTofu variables:
    - bucket: `prefix` (string, required, no default), `region`.
    - job: `bucket_name`, `param` (default `/sharepoint-snapshot/rclone-conf`), `rev`, `source` (`"s3"` | `"github"`, default `"s3"`), `instance_type`, `region`, plus today's variables.
    - Backends: local by default; `backend.hcl.example` shows S3.

- [ ] **Step 1:** Write the tests:
  - `test_remote_kind_app` (Review Focus 4): a conf with `client_credentials = true` gives `"app"`, and `run_job` passes `--auth app` with env `SHAREPOINT_APP_REMOTE=<name>`.
  - `test_remote_kind_user`: a token-only conf gives `"user"`, and there is no `--auth app`.
  - `test_job_only`: `job --only Proj` puts `--only Proj` in the snapshot argv.
  - `test_job_upload_key`: with a mocked run, the argv sequence is `git status --porcelain` (empty), `git archive …`, then `aws s3 cp - s3://B/job/src-<rev>.tar.gz`, and the function returns `job/src-<rev>.tar.gz`.
  - `test_job_upload_dirty`: a non-empty porcelain gives exit 2, and nothing is uploaded.
- [ ] **Step 2:** Run them. Expected: FAIL.
- [ ] **Step 3:** Implement the job and upload changes.
- [ ] **Step 4:** Port the tofu modules:
  - Bucket name `"${var.prefix}-${data.aws_caller_identity.current.account_id}"`.
  - Lifecycle, versioning, `prevent_destroy` and the public-access block exactly as `$INFRA/bucket/main.tf`.
  - `user-data.sh.tftpl` branches on `source`:
    - `s3`: `aws s3 cp s3://${bucket}/job/src-${rev}.tar.gz /root/src.tgz`, then `nix run "tarball+file:///root/src.tgz#job" -- --bucket … --param …`.
    - `github`: `nix run github:hzmmohamed/sharepoint-snapshot/${rev}#job -- …`.
  - The instance role gets `s3:GetObject` on `job/*` in addition to today's permissions.
- [ ] **Step 5:** Run `tofu -chdir=infra/aws/bucket init -backend=false && tofu -chdir=infra/aws/bucket validate`, and the same for `job`. Expected: "Success! The configuration is valid." Never run `plan` or `apply`.
- [ ] **Step 6:** Run the full suite, then commit.

### Task 6: Port the AWS runbook

**Files:**
- Create: `docs/aws-route.md` ← `nixconf/docs/plans/2026-12-14-sharepoint-snapshot-aws-runbook.md`

- [ ] **Step 1:** Rewrite it for a stranger, with no `tfc-admin` profile and no fish-only syntax (give bash, and note fish where it differs). Steps:
  - bucket apply;
  - `job-upload`;
  - SSM put: `rclone config show <remote> | aws ssm put-parameter --type SecureString --name /sharepoint-snapshot/rclone-conf --value file:///dev/stdin`;
  - job apply;
  - follow progress;
  - delete the SSM parameter once progress shows;
  - `fetch --max-transfer`, then `unpack`;
  - job destroy.
  - For the app sign-in: before the job, add a dedicated client secret with a two-day expiry (`az ad app credential reset --id <client-id> --append --end-date <today+2d> --display-name snapshot-job`); after the job, delete it (`az ad app credential delete --id <client-id> --key-id <id>`).
- [ ] **Step 2:** Check that every command in it matches a verb or flag from Tasks 3–5 (`rg -o 'sharepoint-snapshot [a-z-]+' docs | sort -u` against `cli.main(["--help"])`).
- [ ] **Step 3:** Commit.

### Task 7: README and docs

**Files:**
- Modify: `README.md`
- Create: `docs/admin-consent.md`, `docs/how-it-works.md`, `CHANGELOG.md`

- [ ] **Step 1:** Write `README.md`:
  - what it is and who it's for;
  - why not SaaS: one paragraph, no vendor bashing; it links the ConnectWise incident coverage (BleepingComputer, Oct 2026) as the trust argument;
  - install: uv/pipx plus rclone, or `nix run`; Windows through WSL, with the drive under `/mnt/<letter>` and `--allow-not-mount`;
  - quick start: `doctor` → `account-setup` or `app-setup` → `plan` → `snapshot` → `status`;
  - the delegated-versus-app coverage warning, in bold;
  - **"App sign-in has unit tests but has not yet been run end to end"**;
  - the AWS route, as a link to `docs/aws-route.md`;
  - what's in `_snapshot/`;
  - exit codes;
  - non-goals;
  - licence.
- [ ] **Step 2:** Write `docs/admin-consent.md`: register an app in Entra, add the application permission `Sites.Read.All`, grant admin consent, create a secret, and run `app-setup`. Also cover allowing user consent for the delegated route, or using `account-setup --client-id`.
- [ ] **Step 3:** Write `docs/how-it-works.md`: the plan bound includes versions and the recycle bin, `rclone copy` never deletes, NTFS/exFAT name mapping, lists as JSON/CSV, OneNote, throttling and why `--transfers 4`, and manifest honesty.
- [ ] **Step 4:** Commit. Then `agent-push`, open a PR from `feat/v0.1` to `main` with `gh pr create --fill`, and link it. The user merges it after Task 8.

### Task 8: v0.1 gate (with the user)

The user runs the steps marked **user**. The agent prepares paste-ready commands and checks the results.

- [ ] **Step 1:** Clean install, non-Nix: in `docker run --rm -it ubuntu:24.04`, run `apt install pipx rclone` (or rclone's install script when the distro's is < 1.76), then `pipx install git+https://github.com/hzmmohamed/sharepoint-snapshot` (with a token, since the repo is private) and `sharepoint-snapshot doctor`. Expected: only sign-in checks fail.
- [ ] **Step 2 (user):** `account-setup`, then `snapshot /mnt/test --only <sites the user picks> --allow-not-mount`. Expected: exit 0, and `status` shows every row `done`.
- [ ] **Step 3 (user):** The same with `nix run github:hzmmohamed/sharepoint-snapshot -- snapshot …` on hazel or butternut. Expected: exit 0.
- [ ] **Step 4 (user):** The AWS run per `docs/aws-route.md` on the same `--only` sites, in a new bucket with prefix `sps-test`, then `fetch` + `unpack` into a second dir. Set the tofu variable `only` to the same sites.
- [ ] **Step 5:** Run `t() { (cd "$1" && find . -path ./_snapshot -prune -o -type f -printf '%P %s\n' | sort); }; diff <(t A) <(t B)`. Expected: no output.
- [ ] **Step 6:** Once the user has merged the PR, tag `v0.1.0`, move the CHANGELOG entry, and ask the user to flip the repo public (`gh repo edit hzmmohamed/sharepoint-snapshot --visibility public --accept-visibility-change-consequences`).
- [ ] **Step 7:** File a nixconf backlog item for the later PR, "nixconf consumes sharepoint-snapshot". Do not do it now.
