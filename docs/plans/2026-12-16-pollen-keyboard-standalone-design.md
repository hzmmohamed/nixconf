# Pollen keyboard as a standalone public app (2026-12-16)

Status: **approved 2026-12-16**; plan:
`2026-12-16-pollen-keyboard-standalone-plan.md`.

## Why

Pollen's dictation keyboard (`apps/phone/app`) is a private, offline-capable
speech-to-text keyboard that works well for the user. Others could use it
too, but it can't be handed over in its current form:

- **It only works with the user's server.** Everything comes from a profile
  that `dictation-server` serves (`profile.json`): Whisper servers, languages,
  the on-phone model's URLs (butternut first, upstream as fallback), the Speak
  voice, the lab inbox, the updater's `appUrl`. The profile URL is built in
  (`BuildConfig.PROFILE_URL`, from the hosts registry). A stranger's install
  has no model and nothing to talk to.
- **`:app` is wider than the keyboard**: Speak/Kokoro TTS, the butternut route
  tile, the training-lab uploader and work/personal tier chip, and a
  self-updater sit next to the IME.
- **Personal infrastructure is in the code and its history**: the tailnet
  name, Tailscale IPs and host names show up about 88 times in today's
  sources and in older diffs.

The user wants **a private, high-quality and reliable speech-to-text keyboard
that anyone can install**, published from a public repo on their GitHub
(`hzmmohamed`), with its own T3 project. It should be ready for F-Droid.

## Goals

- A public app **Pollen**, id `io.github.hzmmohamed.pollen`, repo
  `hzmmohamed/pollen-keyboard`, MIT.
- **It works with no server at all.** On first run, the user picks a language
  and Pollen downloads a pinned offline model straight from the sherpa-onnx
  releases, with its size shown up front, resumable, and checked against a
  sha256. After that, dictation is fully on the phone.
  - English → Parakeet TDT 0.6B v2 int8 (today's model).
  - The other 24 European languages → Parakeet TDT 0.6B v3 int8.
- **An optional Whisper server**: a URL plus an optional bearer token in
  settings, used when it is reachable. It falls back to the phone's model,
  as `EngineChooser` does today. Two server APIs are supported (my call):
  OpenAI-compatible `POST /v1/audio/transcriptions` (faster-whisper-server,
  LocalAI, and others: what most people run, and the one the docs lead with)
  and whisper.cpp's `POST /inference` (what the user's server speaks today).
  The API is a setting with auto-detect on "Test". The reachability probe
  is per API, since OpenAI-compatible servers may not answer `GET /`.
- **UX revised for newcomers**, through mockups first (see "UX" below).
- **Reliability**: a recording is never lost. Drafts are kept until the text
  is delivered, and a failed transcription can be retried.
- **nixconf's own Pollen keeps every feature it has today**, rebuilt on top
  of the public code (see "nixconf afterwards").
- Distribution: release-signed APKs on GitHub releases plus the user's own
  F-Droid repo on GitHub Pages, both from CI (as Cellmates does).

## Non-goals

- Speak / Kokoro TTS in the public app. It stays in the private build. It
  might later become its own public module.
- Languages that Parakeet doesn't cover (Arabic and others) on the phone.
  For those, the documented route is a Whisper server. On-phone Whisper is
  out for v0.1.
- F-Droid main inclusion in v0.1: it would need sherpa-onnx built from source
  instead of the prebuilt AAR. The repo is kept ready for it (no
  proprietary dependencies, no trackers), and the path is written down in
  `fdroid/README.md`.
- An iOS version, Play Store listing, or hosted server of our own.
- Carrying git history over (see "History").

## Anti-goals

- Anything that phones home: no analytics, crash reporting, or update checks
  against a server of ours. The only network calls are the model download
  and the user's own Whisper server.
- Audio or text leaving the phone without the user having set up a server.
- Any of the user's personal data or infrastructure in the public repo:
  host names, tailnet names, IPs, profile URLs, lab endpoints, signing
  material.
- A keyboard that silently drops what was said.
- Two keyboard codebases drifting apart (the reason for approach A).

## Constraints

- Today's stack stays: Kotlin, Compose, minSdk 31, targetSdk 36, arm64-v8a
  only, sherpa-onnx 1.12.38 AAR (JNI, so no minification), Silero VAD in
  assets, OkHttp.
- The public repo builds without nixconf: a Nix flake (Gradle, JDK 17,
  androidenv SDK, sherpa AAR and Silero VAD fetched by hash) **and** plain
  Gradle with the Android SDK, for contributors who don't use Nix. The plain
  Gradle build fetches the AAR and VAD through a small documented script or
  Gradle task, also pinned by hash.
- Android builds and tests run on GitHub Actions (the user is often on a
  metered link). Local builds happen on butternut only when the user asks.
- The model download is about 630 MB (v2) or a similar size (v3). First run
  says so and defaults to Wi-Fi only.
- The release key is new and lives outside git (CI secret plus the user's
  `~/.config/`). No signing material is ever committed.
- A local leak check (`.git/info/leak-patterns`, the same mechanism as
  sharepoint-snapshot) runs before every push to the public repo.

## Approaches

How the public repo and the user's private Pollen fit together:

| | Choice | Trade-off |
|---|---|---|
| **A. Flake input + Gradle `includeBuild`** (picked) | The public repo has a `:keyboard` Android library and the public `:app`. nixconf takes the repo as a flake input. `phone-app` passes its store path to `includeBuild`, and the private Pollen depends on `:keyboard` and adds its extras through hooks. | One keyboard codebase and no registry. nixconf builds against a pinned revision (`nix flake update pollen`). The public API of `:keyboard` must stay stable enough for one consumer. |
| B. Published AAR (JitPack / GitHub Packages) | nixconf pins a released version. | A release step for every change. GitHub Packages needs a token even to read. That's machinery for one consumer. |
| C. Private code injected into the public build | The public build has a "private source set" slot that nixconf fills. | One build, but the public repo carries hooks shaped around the user's setup, which works against "for anyone". |

Decided with the user (2026-12-16): the audience is anyone (F-Droid-ready);
the keyboard only (Speak stays private); the name Pollen with id
`io.github.hzmmohamed.pollen`; Parakeet v2 + v3 offered at first run;
approach A; no data migration for the private build (a reset is fine);
and the UX revised for newcomers, with the pain points taken from
the existing audits.

## Design

### Repo layout (`~/work/oss/pollen-keyboard`)

```
pollen-keyboard/
  settings.gradle.kts         rootProject "pollen-keyboard"; include(":audio", ":keyboard", ":app")
  audio/                      Android library, io.github.hzmmohamed.pollen.audio:
                              ← apps/phone/core audio/ (Mic, MicRoute, MicInputs, Recorder,
                              AudioSource, PcmSink, WavWriter). Its own module (my call)
                              so Grove can use it without pulling in sherpa-onnx and the IME
  keyboard/                   Android library, package io.github.hzmmohamed.pollen.keyboard
    ime/                      DictationIme, Panel, PanelLayout, PanelText, Fields, Haptics,
                              InputTokens, KeepOnService (Tier removed, see hooks)
    session/ segment/         as today
    engine/                   LocalEngine, SileroVad, WhisperClient, EngineChooser
                              (PowerClient moves to the private build: it reads
                              the user's hosts' battery state)
    model/                    ModelDownloader + ModelCatalog (pinned v2/v3 entries)
    drafts/                   DraftStore
    settings/                 Settings (replaces the server-fed Profile, see below)
    ui/                       the keyboard's theme (palette + Plex fonts, checked in)
    Pollen.kt                 the hook points (below)
  app/                        public app, id io.github.hzmmohamed.pollen:
                              onboarding, settings screen, drafts screen, IME manifest entry
  flake.nix                   packages.default (phone-app-like build script), devShells, checks
  scripts/fetch-natives.sh    sherpa AAR + silero_vad.onnx by sha256, for non-Nix builds
  .github/workflows/          test, alpha APK per branch, release on tag → GH release + F-Droid repo
  fdroid/                     own-repo metadata and README (path to F-Droid main)
  docs/                       how-it-works, privacy, using a Whisper server, this design's summary
  LICENSE (MIT), README.md, CHANGELOG.md, PRIVACY.md
```

### Settings instead of a server-fed profile

- `Profile` (served JSON) becomes `Settings`, stored on the phone and edited
  in the app. Its fields: language(s), mode (stream/batch), pauseMs,
  maxSegmentSec, noSpeechSec, keepDays, the local model id, and an optional
  Whisper server list (URL + optional token) with a prompt.
- Defaults are built in, so a fresh install needs nothing.
- **A profile URL is an optional import** (my call): settings can be loaded
  once, or kept in sync, from a URL pointing at a JSON with the same fields.
  The parser keeps `ignoreUnknownKeys`, so today's `profile.json` still
  works. This is how the private build keeps being configured by
  `dictation-server`, and it is useful for anyone who runs their own
  server.
- **One on-phone model is installed at a time** (my call: about 630 MB
  each, and v3 also covers English). It follows from the languages chosen:
  English only → v2 (the best for English); any other European language in
  the set → v3, which also handles English. Changing the languages offers to
  swap the model (download the new one, then delete the old). In the panel,
  a language the installed model can't handle goes to the server if there is
  one, and is otherwise shown as unavailable, never silently sent to the
  wrong model. `EngineChooser`'s "phone model only for its language" check
  becomes "phone model only for languages in its catalog entry".
- `ModelCatalog` pins each model's archive URL, size and sha256 in code
  (sherpa-onnx's GitHub release). A profile may add extra mirror URLs for the
  same hash, which is how the private build keeps butternut first.

### Hook points (what the private build plugs in)

A small `Pollen` object in `:keyboard` where the host app registers
optional extras. It has no knowledge of any of them:

- `onDraftDelivered(draft)`: the lab uploader (with the tier decided in
  the private build).
- `panelExtras`: an optional composable slot in the panel. The private
  build puts the work/personal tier chip there.
- `engineFilter`: lets the private build pass over a server whose host is on
  battery (PowerClient).
- Settings sources: the private build sets the default profile URL.

The exact shape is the builder's, but the rule holds: **only add a hook the
private build actually uses**, and name it generically.

### UX (mockups before code)

The newcomer experience is designed with the `ui-mockups` skill. The user
picks a direction before any UI code is written. Inputs: the 2026-11-29
UI/UX audit and the keyboard UX rethink (its settled panel decisions stand),
plus the screens that didn't exist before:

1. **First run**: what Pollen is and its privacy promise (on the phone,
   nothing sent anywhere) → language → model download (size, Wi-Fi only,
   progress, resumable) → enable the keyboard in system settings → mic
   permission → a test dictation in a field on the same screen.
2. **The panel** for someone who has never seen it: what each state
   means, with no host names (today's engine label shows `butternut`), and
   clear "busy / offline / model missing" states.
3. **Reliability surfaces**: drafts (undelivered or failed recordings, retry,
   copy), and what happens when the model or the server fails mid-session.
4. **Settings**: language and model (switch, delete, re-download), and an
   optional server (URL, token, test button). Advanced: pause and segment
   length.

The mockups lead with first run (the user's call: "judge from the audits").
**Decided 2026-12-16** (`design/pollen-public/decision.md`):
- **1B, a checklist setup page.** The model downloads while the user
  switches the keyboard on.
- **2A, the panel waits.** The mic is off and the panel shows the download
  progress until the model is in.
- **3A, a one-page home.** Status, then drafts, then settings sub-pages.
- **4A, Linen with Pollen gold.**

### Theme

Today Pollen has no colours of its own: `NixconfTheme` uses Material You
(dynamic colour from the wallpaper). The public app instead uses **Linen with
Pollen's gold ink** (`palettes.linen` + `inks.pollen` in `modules/theme.nix`,
the user's pick 4A on 2026-12-16) and IBM Plex, the same on every phone.
`nix run .#phone-design` gains a Pollen target (Linen + `inks.pollen`, light
and dark). Its output is copied into `:keyboard`'s resources at import and
**checked in** to the public repo. nixconf's generator never writes into the
public repo; if the palette changes, the files are copied over by hand.

### History and the first push

- **A fresh repo** with one import commit that says where it came from
  (nixconf commit sha, no links to private endpoints). The 86 commits of
  history contain the tailnet name and IPs, so they aren't carried over.
- Before the first push:
  - the leak check passes (`.git/info/leak-patterns`: host names, the
    tailnet name, Tailscale IP ranges, the user's emails, profile/lab URLs,
    `nixconf.phone`);
  - tests that used real host names are rewritten with `example.com` names.
- `gh repo create hzmmohamed/pollen-keyboard --public` happens only after the
  user confirms, right before that first push.
- The repo is registered as a T3 project.

### Distribution

- CI on every push: JVM tests, and an alpha APK (`.alpha` suffix, its own
  key) as a pre-release per branch, as Pollen does today.
- On a `v*` tag: a release-signed APK on GitHub releases, and the F-Droid
  repo (`fdroidserver` in CI) published to GitHub Pages. Reproducible-build
  settings are on from the start (fixed versionCode from the tag, no build
  timestamps).

### nixconf afterwards (separate PR, after v0.1 runs on the user's phone)

- `inputs.pollen = { url = "github:hzmmohamed/pollen-keyboard"; }`.
  `phone-app` passes `-PpollenSrc=<store path>`, and apps/phone's
  `settings.gradle.kts` does `includeBuild(pollenSrc)`.
- `apps/phone/app` shrinks to the private extras: Speak, the lab, the
  butternut tile, the updater, PowerClient, the tier chip. Its id stays
  `nixconf.phone`, so the user's installed Pollen and its data carry over.
- Grove (and Moss, if it uses it) takes its mic code from the public
  `:audio` module. `:core` keeps fleet and the Grove UI kit only.
- `phone-design` stops generating Pollen's copy of the palette.
- **No data migration** (the user's call: a reset is fine). Before
  updating, the user delivers or flushes unsent lab drafts. After the
  update, Pollen starts with an empty draft store and lab ledger and has to
  be selected as the keyboard again. The downloaded model is reused if its
  directory and hash match the catalog entry; otherwise it is downloaded
  again. The release notes for that build say so.

## Testing and the v0.1 gate

- The existing JVM tests come over with the code (segmenter, framer, profile
  parsing → settings parsing, PanelText, downloader against MockWebServer).
  New tests cover the model catalog (hash pins) and the settings defaults.
- **v0.1 is done when:**
  1. A release-signed APK installed on a phone that has never had Pollen,
     **with no server configured**, goes through first run. It downloads v2,
     dictates English into another app. After German is added to the
     languages, it swaps to v3 and dictates both.
  2. With a Whisper server set (one OpenAI-compatible, one whisper.cpp),
     it uses the server and falls back to the phone's model when the server
     is unreachable.
  3. The leak check is clean over the whole repo.
  4. The README takes a stranger from the F-Droid repo or the APK to their
     first dictation.
  5. The nixconf PR builds the private Pollen against the public repo, and
     the user's phone keeps working.

## Left to the builder

- The Kotlin API of the hooks and the internal package names.
- Whether `ModelCatalog` lives in code or in a bundled JSON asset (pinned
  either way).
- The Gradle task versus the shell script for fetching natives without Nix.
- The flake's structure, as long as `nix run .#pollen -- build|test` (or
  similar), `nix flake check` and a dev shell work.
- README and docs wording: short, plain English.
