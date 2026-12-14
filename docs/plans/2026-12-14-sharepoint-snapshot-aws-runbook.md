# SharePoint snapshot in AWS: runbook (2026-12-14)

Design: `2026-12-14-sharepoint-snapshot-aws-design.md`. Code: `infra/aws/sharepoint-snapshot/`
(`bucket/` stays, `job/` is destroyed after), `snapshot-job` / `snapshot-fetch` / `snapshot-unpack`
in `modules/nixos/features/sharepoint/`. Run from butternut in the repo checkout; the PR must be
merged and `origin/main` fetched before step 4. `tofu` comes from the dev shell (`nix develop` in
the repo) or `nix shell nixpkgs#opentofu`.

Your shell is fish; blocks that need bash say so (`bash <<'EOF'`). Used throughout (fish):

```fish
set -x AWS_PROFILE tfc-admin          # aws sso login --profile tfc-admin  (IAM role + SSM + EC2)
set -x D /run/media/hfahmi/TfC/SharePoint-backup
set -x B (tofu -chdir=infra/aws/sharepoint-snapshot/bucket output -raw bucket_name)   # after step 2
```

## 0. Smoke test: tar + zstd onto the NTFS drive (before anything exists in AWS)

Open question from review: does GNU tar exit 0 when it restores mtimes on ntfs3/ntfs-3g?

```fish
bash <<'SMOKE'
set -u
D=/run/media/hfahmi/TfC/SharePoint-backup
T=$(mktemp -d); mkdir -p "$T/a/b"; echo hi > "$T/a/b/f.txt"; touch -d '2020-01-01' "$T/a/b/f.txt"
U="$D/_unpack-test"; mkdir -p "$U"
tar -C "$T" -cf - a | zstd | zstd -d | tar -x -C "$U"
echo "tar exit: ${PIPESTATUS[*]}"; ls -l "$U/a/b/f.txt"
rm -r "$U" "$T"
SMOKE
```

All exit codes must be 0 and the file present. If tar exits non-zero, stop: tell Claude before step 1.

## 1. Stop the local run

```fish
systemctl --user stop sharepoint-snapshot
```

The state goes up in step 3, once the bucket exists. The job downloads `seed/state.json`, so it
does not redo what the drive already has.

## 2. Bucket root (first apply creates the bucket)

```fish
cd infra/aws/sharepoint-snapshot/bucket
cp backend.hcl.example backend.hcl      # edit: the state bucket from infra/aws/backend.hcl
tofu init -backend-config=backend.hcl
tofu apply
set -x B (tofu output -raw bucket_name)
cd -
```

## 3. Seed and the SharePoint token

```fish
aws s3 cp "$D/_snapshot/state.json" "s3://$B/seed/state.json"
rclone config show sharepoint-account | aws ssm put-parameter --type SecureString \
  --tier Intelligent-Tiering --name /sharepoint-snapshot/rclone-conf --value file:///dev/stdin
# re-run: add --overwrite
```

`sharepoint-account` is the module's default account remote (`auth.accountRemote` in
`modules/nixos/features/sharepoint.nix`). If you changed it, check with
`systemctl --user cat sharepoint-snapshot | grep SHAREPOINT_ACCOUNT_REMOTE` and use that name.
The token never touches argv or a file. Intelligent-Tiering because the config may exceed the
Standard tier's 4 KB (a few cents if it goes Advanced).

This is your live SharePoint read token. Delete the parameter as soon as `job.log` shows the copy
running (step 5). Never paste it anywhere.

## 4. Job root (starts the instance)

`rev` must already be on GitHub: the box runs `nix run github:hzmmohamed/nixconf/<rev>`.

```fish
cd infra/aws/sharepoint-snapshot/job
cp backend.hcl.example backend.hcl                 # edit: state bucket
cp job.auto.tfvars.example job.auto.tfvars         # edit: bucket_name = "$B", rev below
git -C ../../../.. fetch origin; and git -C ../../../.. rev-parse origin/main
tofu init -backend-config=backend.hcl
tofu apply
cd -
```

The box runs `nix run github:...#sharepoint-snapshot-job`; the flake's private SSH inputs are not
fetched that way. If the console shows a fetch error about them, the box has already powered itself
off (see step 5 for reading the console).

## 5. Watch, then delete the token

```fish
aws s3 cp "s3://$B/job.log" - | tail -30
aws ssm delete-parameter --name /sharepoint-snapshot/rclone-conf     # once the copy shows progress
aws ec2 describe-instances --filters Name=tag:Name,Values=sharepoint-snapshot-job \
  --query 'Reservations[].Instances[].State.Name'                     # running / terminated
```

No `job.log` after a few minutes: `aws ec2 get-console-output --instance-id <id from tofu output> --latest --output text`.
Rule: no `job.log` and nothing on the console 30 min after apply: `tofu destroy` in `job/`.
The box packs, uploads and terminates itself (also at the 20 h deadline). When it exits non-zero
it logs "snapshot-job exited N (1 = incomplete snapshot; see job.log), powering off".

**Never `tofu apply` in `job/` again while fetching**: it starts a new job that overwrites the
bucket's `manifest.json`.

## 6. Fetch to the drive, in rounds

Once `manifest.json` has appeared, destroy the job root right away, before any fetch round
(step 7's command; the bucket stays). Then, each round:

```fish
aws sso login --profile $AWS_PROFILE
sharepoint snapshot-fetch $D --bucket $B --max-transfer 18G --allow-not-mount
```

Pick `--max-transfer` from what the office quota leaves for the day. Sizes are binary
(18G = 19.3 GB) and TLS overhead (a few %) isn't counted, so leave a margin. Exit 7 = budget
reached: run it again another day. (AWS egress: first 100 GB/month free, then $0.09/GB.)
Exit 1 with "not the one on the drive": a different run is in the bucket; add `--restart` only if
that is intended. When it exits 0:

```fish
sharepoint snapshot-unpack $D --allow-not-mount
sharepoint snapshot-status $D
```

## 7. Destroy the job root only

```fish
cd infra/aws/sharepoint-snapshot/job; and tofu destroy; cd -
```

The bucket keeps the archives (`prevent_destroy`; Deep Archive after 90 days; noncurrent versions after 30). Do not destroy `bucket/`.

## If the verdict was "incomplete": a second run

Seed from what AWS got (unpack first, step 6), re-put the token, apply the job with a new `rev`
(or `tofu -chdir=infra/aws/sharepoint-snapshot/job apply -replace=aws_instance.job`):

```fish
aws s3 cp "$D/_snapshot/state.json" "s3://$B/seed/state.json"
# then step 3's put-parameter with --overwrite, then step 4
```

## Optional: revoke the token that went to AWS

Sign out sessions at myaccount.microsoft.com (Security info → Sign out everywhere), then on butternut:

```fish
sharepoint login
```

## Cost (eu-central-1, rough)

| Item | Estimate |
|---|---|
| m7i.large on-demand, ~6-12 h | ~$1-2 |
| 270 GiB gp3 for that time | <$1 |
| S3, ≤150 GB: Standard 90 days, then Deep Archive | ~$3.7/month, then ~$0.27/month |
| Egress to Egypt, ≤180 GB at $0.09/GB, after 100 GB/month free | ~$0-8 |
| **Total** | **≈ $5-15** |
