# diary-brain plan (D0b′, server side)

**Goal:** diary-brain on peacelily receives Grove's sealed entries directly
over Tailscale, keeps them sealed, transcribes them with open-weight
Whisper and serves upload state and transcripts back.

**Spec:** voice-diary design §11 (amendment 2026-11-29), §5.13, §5.16;
protocol: `2026-11-29-diary-brain-protocol.md`.

**Architecture:** one Python process (stdlib `ThreadingHTTPServer` on
127.0.0.1, published by `tailscale serve`), one worker thread, one SQLCipher
database, sealed files on disk as uploaded, an admin Unix socket for the
`diary-brain` CLI, Prometheus text on a second loopback port.

**Tech stack:** Python 3.13 (nixpkgs 26.05), `cryptography` (RSA-OAEP,
AES-GCM, ECDSA P-256), `sqlcipher3`, `faster-whisper` 1.2 + PyAV + numpy
(CUDA builds from the CUDA package set on peacelily), stdlib otherwise.

## Global constraints

- Tests use synthetic data only: the golden fixture (test key), keys
  generated in the test, sine tones encoded to Opus. Never real speech.
  Whisper is mocked (a fake model object).
- No plaintext at rest: sealed files on disk, everything else in SQLCipher;
  decrypted audio only in memory. Logs: route templates, status, sizes,
  job/run ids, timings; never entry ids, text or language.
- No network from the service but loopback (`IPAddressDeny=any`); the
  model is a Nix store path.
- The PDY1 reader is `apps/phone/grove/tools/diary_recover.py`, used as is
  (symlinked into the package, copied in by the Nix build), not forked.
- Public repo: no keys, no secrets, no hostnames beyond what's public.

## Layout

```
modules/packages/diary-brain.nix         perSystem package (CPU), checks.diary-brain,
                                         flake.diaryBrain.{package, models}
modules/packages/diary-brain/
  pyproject.toml
  diary_brain/
    diary_recover.py -> apps/phone/grove/tools/diary_recover.py (symlink; the build copies the file)
    sealed.py        PDY1 validation, open, re-wrap, append-only check, fingerprints
    auth.py          DIARY-SIG-1 canonical string, verification, enrol codes
    db.py            SQLCipher schema + all queries (one lock)
    store.py         sealed files on disk (atomic writes, purge)
    audio.py         sealed audio -> float32 16 kHz in memory (Opus via Ogg + PyAV, PCM)
    segment.py       words -> sentences
    transcribe.py    faster-whisper wrapper, lazy load / idle unload
    worker.py        job loop
    api.py           HTTP handlers
    admin.py         admin socket server + client
    metrics.py       Prometheus text
    config.py        JSON config
    cli.py           `diary-brain serve | enrol | devices | runs | rerun | purge | jobs | status`
  tests/             unittest, run at build time
modules/nixos/features/diary-brain.nix   services.diary-brain.*, user, sops, tailscale serve,
                                         hardening, Prometheus scrape
scripts/diary-brain-key.sh               the user's key ritual (sops, vault)
```

## Tasks

- [x] **1. Docs.** Design §11, protocol spec, this plan.
- [x] **2. `sealed.py`** on top of `diary_recover`: strict validation
  (header, `brain:<fp>` recipient, every frame authenticates, EOF exactly,
  meta = one frame of JSON with the path's id), `rewrap()` (reference for
  the phone), audio growth check (same key + nonce prefix, frames prefix).
  Tests: golden fixture opened through the recovery recipient, re-wrapped to
  a fresh brain key, tampered/truncated/wrong-recipient files rejected.
- [x] **3. `auth.py`**: canonical string, header parsing, ECDSA verify,
  clock window, nonce replay (via db), enrol codes (Crockford, normalised).
  Tests: test vector, bad signature, skew, replay, revoked.
- [x] **4. `db.py` + `store.py`**: schema v1 (devices, enrol requests,
  nonces, entries, purged, runs, jobs, transcripts, sentences), a global
  `seq` change counter, crash recovery for jobs. Tests: wrong key can't
  open, no plaintext marker in the file, job requeue after restart.
- [x] **5. `audio.py`, `segment.py`, `transcribe.py`, `worker.py`**:
  in-memory decode, sentence cutting, per-sentence language, runs, retries
  with backoff, hide during a job. Tests: synthetic Opus tone round trip
  (skipped if PyAV can't encode Opus), PCM, segmentation cases, worker with
  a fake model, transcript never in logs.
- [x] **6. `api.py`, `admin.py`, `cli.py`, `metrics.py`**: every route of
  the protocol, admin socket commands. Tests: full flow over a real socket
  (enrol → approve → upload audio + meta → worker → change feed →
  transcript → hide → purge request → purge), error codes.
- [x] **7. Nix**: package (tests in `checkPhase`), pinned model, NixOS
  feature, peacelily wiring (CUDA), `.sops.yaml` rule written by the key
  script, user actions, secrets README.
- [x] **8. Verify**: unit tests locally, `nix build .#checks.x86_64-linux.diary-brain`,
  `just check`, `just eval peacelily`. No CUDA build.

## Choices made while planning (my call)

- **GPU**: model loaded on the first job, unloaded after
  `idleUnloadSec` (300 s); one worker. Avoids holding 1.5 GB of VRAM next to
  llama-swap all day; a cold load costs a few seconds per batch.
- **Port**: `tailscale serve --https=8443` (443 stays free for Immich's move
  to peacelily). The tailnet policy gets a `tag:phone → tag:gpu tcp:8443`
  grant (members already reach tagged servers on every port).
- **Model pin**: `dropbox-dash/faster-whisper-large-v3-turbo` (the repo
  faster-whisper's `large-v3-turbo` alias resolves to, renamed from
  mobiuslabsgmbh) at a fixed revision, five files by sha256.
- **Per-sentence language** by Whisper's own detector on the sentence's
  audio: Whisper often writes code-switched speech in one script, so the
  script of the text is a poor signal.
- **Corrections** (D6) are not built: the schema keeps sentences per run
  with times, which is what time-overlap re-attachment needs.

## Grove client (D0b′, phone side; 2026-11-29)

- `apps/phone/grove/src/main/java/nixconf/grove/sync/`: signing
  (`Signing.kt`), the calls (`BrainClient.kt`, `Transport.kt`), the queue's
  pure rules (`UploadQueue.kt`), one pass (`SyncEngine.kt`), the transcript
  cache (`Transcripts.kt`), pairing (`Pairing.kt`), the Android glue
  (`BrainSync.kt`, `SyncWorker.kt`: WorkManager, network constraint, 30 s
  doubling to 1 h, a kick when a VPN (Tailscale) comes up;
  `DeviceSigningKey.kt`). Re-wrap: `EntryStore.addRecipients`.
- Tests: JVM tests per piece against `FakeBrain`; `BrainE2ETest` against
  the real server, run by `apps/phone/grove/tools/brain-dev.sh e2e`, which
  starts `modules/packages/diary-brain/dev/dev_brain.py`: a throwaway
  loopback brain with a fake transcriber, outside the installed package, so
  the NixOS service can't run it.
- Pairing UI: waits for a pick from `design/grove-sync/grove-sync.html`.

