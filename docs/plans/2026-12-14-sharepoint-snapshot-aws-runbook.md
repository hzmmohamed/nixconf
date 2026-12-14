# SharePoint snapshot in AWS: runbook (2026-12-14)

Design: `2026-12-14-sharepoint-snapshot-aws-design.md`. Code: `infra/aws/sharepoint-snapshot/`
(`bucket/` stays, `job/` is destroyed after), `snapshot-job` / `snapshot-fetch` / `snapshot-unpack`
in `modules/nixos/features/sharepoint/`. Run from butternut in the repo checkout; the PR must be
merged and `origin/main` fetched before step 4.

Used throughout:

```bash
export AWS_PROFILE=tfc-admin          # aws sso login --sso-session tfc  (IAM role + SSM + EC2)
export D=/run/media/hfahmi/TfC/SharePoint-backup
```

## 0. Smoke test: tar + zstd onto the NTFS drive (before anything exists in AWS)

Open question from review: does GNU tar exit 0 when it restores mtimes on ntfs3/ntfs-3g?

```bash
bash <<'SMOKE'
set -u
T=$(mktemp -d); mkdir -p "$T/a/b"; echo hi > "$T/a/b/f.txt"; touch -d '2020-01-01' "$T/a/b/f.txt"
U="$D/_unpack-test"; mkdir -p "$U"
tar -C "$T" -cf - a | zstd | zstd -d | tar -x -C "$U"
echo "tar exit: ${PIPESTATUS[*]}"; ls -l "$U/a/b/f.txt"
rm -r "$U" "$T"
SMOKE
```

All exit codes must be 0 and the file present. If tar exits non-zero, stop: tell Claude before step 1.

## 1. Stop the local run

```bash
systemctl --user stop sharepoint-snapshot
```

The state goes up in step 3, once the bucket exists. The job downloads `seed/state.json`, so it
does not redo what the drive already has.

## 2. Bucket root (first apply creates the bucket)

```bash
cd infra/aws/sharepoint-snapshot/bucket
cp backend.hcl.example backend.hcl      # edit: the state bucket from infra/aws/backend.hcl
tofu init -backend-config=backend.hcl
tofu apply
export B=$(tofu output -raw bucket_name)
cd -
```

## 3. Seed and the SharePoint token

```bash
aws s3 cp "$D/_snapshot/state.json" "s3://$B/seed/state.json"
acct=$(rclone config dump | jq -r 'to_entries[] | select(.value.description=="sharepoint-nix-account") | .key')
aws ssm put-parameter --type SecureString --name /sharepoint-snapshot/rclone-conf \
  --value "$(rclone config show "$acct")"        # re-run: add --overwrite
```

This is your live SharePoint read token. Delete the parameter as soon as `job.log` shows the copy
running (step 5). Never paste it anywhere.

## 4. Job root (starts the instance)

`rev` must already be on GitHub: the box runs `nix run github:hzmmohamed/nixconf/<rev>`.

```bash
cd infra/aws/sharepoint-snapshot/job
cp backend.hcl.example backend.hcl                 # edit: state bucket
cp job.auto.tfvars.example job.auto.tfvars         # edit: bucket_name = "$B", rev below
git -C ../../../.. fetch origin && git -C ../../../.. rev-parse origin/main
tofu init -backend-config=backend.hcl
tofu apply
cd -
```

## 5. Watch, then delete the token

```bash
aws s3 cp "s3://$B/job.log" - | tail -30
aws ssm delete-parameter --name /sharepoint-snapshot/rclone-conf     # once the copy shows progress
```

No `job.log` after a few minutes: `aws ec2 get-console-output --instance-id <id from tofu output> --latest --output text`.
The box packs, uploads and terminates itself (also at the 20 h deadline).

## 6. Fetch to the drive, in rounds

```bash
sharepoint snapshot-fetch "$D" --bucket "$B" --max-transfer 20G --allow-not-mount
```

Exit 7 = budget reached: run it again another day (egress is $0.09/GB after 100 GB/month).
Exit 1 with "not the one on the drive": a different run is in the bucket; add `--restart` only if
that is intended. When it exits 0:

```bash
sharepoint snapshot-unpack "$D" --allow-not-mount
sharepoint snapshot-status "$D"
```

## 7. Destroy the job root only

```bash
cd infra/aws/sharepoint-snapshot/job && tofu destroy; cd -
```

The bucket keeps the archives (`prevent_destroy`; Deep Archive after 90 days). Do not destroy `bucket/`.

## If the verdict was "incomplete": a second run

Seed from what AWS got (unpack first, step 6), re-put the token, apply the job with a new `rev`
(or `tofu -chdir=infra/aws/sharepoint-snapshot/job apply -replace=aws_instance.job`):

```bash
aws s3 cp "$D/_snapshot/state.json" "s3://$B/seed/state.json"
# then step 3's put-parameter with --overwrite, then step 4
```

## Optional: revoke the token that went to AWS

Sign out sessions at myaccount.microsoft.com (Security info → Sign out everywhere), then on butternut:

```bash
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
