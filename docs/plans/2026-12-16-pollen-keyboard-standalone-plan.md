# Pollen keyboard standalone: implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A public, server-free Pollen dictation keyboard (`io.github.hzmmohamed.pollen`) in its own repo `hzmmohamed/pollen-keyboard`, which nixconf's private Pollen later builds on.

**Architecture:** A new Gradle repo at `~/work/oss/pollen-keyboard` with three modules: `:audio` (mic code from nixconf's `:core`), `:keyboard` (IME, engines, segmenter, drafts, settings, model catalog, and the hooks object) and `:app` (the public app: onboarding, settings, drafts). The code is imported from nixconf as one fresh commit, with no history. Settings live on the phone; a profile URL is only an optional import. nixconf consumes the repo later as a flake input via Gradle `includeBuild` (Task 10, a separate PR).

**Tech Stack:** Kotlin, Compose, AGP from nixconf's `apps/phone/gradle/libs.versions.toml`, minSdk 31 / targetSdk 36, arm64-v8a, sherpa-onnx 1.12.38 AAR, Silero VAD, OkHttp, kotlinx.serialization, JUnit + MockWebServer, Nix flake (androidenv, JDK 17), GitHub Actions, fdroidserver.

**Spec:** `docs/plans/2026-12-16-pollen-keyboard-standalone-design.md` (nixconf). Read it before any task.

## Global Constraints

- App name "Pollen", applicationId and root package `io.github.hzmmohamed.pollen`; modules `io.github.hzmmohamed.pollen.{audio,keyboard}`. MIT licence.
- **No network calls** except the model download (URLs from `ModelCatalog`, plus mirror URLs from an imported profile) and the user's own Whisper server. No analytics, crash reporting or update checks.
- **Nothing personal in the repo**: no nixconf host names (`hazel`, `butternut`, `maple`, `peacelily`, `fern`, `wildflower`), no tailnet name, no `100.64.0.0/10` IPs, no personal emails, no `nixconf.phone`. Test fixtures use `example.com` / `192.0.2.x`. Enforced by `scripts/leak-check.sh` against `.git/info/leak-patterns`.
- No signing material is committed. Keys are passed as `-PreleaseStoreFile`/`-PsigningProperties` and `-PalphaStoreFile`/`-PalphaSigningProperties`, as in nixconf.
- Models: one installed at a time. English only → Parakeet TDT 0.6B v2 int8. Any other v3 language in the set → Parakeet TDT 0.6B v3 int8. Each catalog entry is pinned by URL, size and sha256.
- Whisper server APIs: `openai` (`POST <base>/v1/audio/transcriptions`, multipart `file`, `model`, `language`, `prompt`, `response_format=json`, optional `Authorization: Bearer`) and `whispercpp` (`POST <base>/inference`, as today's `WhisperClient`).
- The network is metered. Android builds and tests run on butternut or on GitHub Actions, never on hazel. The ~630 MB model is never downloaded during development (MockWebServer only).
- `gh repo create` and any visibility change wait for the user's explicit confirmation in that moment.
- nixconf's own Pollen must keep building and working unchanged until Task 10 merges.

## Review Focus

1. **The model download is interrupted** (Wi-Fi drops, the app is killed) → the next start resumes from the `.part` file. A truncated or corrupted archive is never treated as ready. Test in Task 4.
2. **The language set changes while a model is already installed** → the old model stays usable until the new one is ready and hash-checked, and only then is it deleted. Test in Task 4.
3. **A Whisper server URL is set but unreachable, or answers 401** → the session falls back to the phone's model and the panel says why, with no endless retry. Test in Task 5.
4. **The selected language isn't covered by the installed model and there is no server** → the engine is `Unavailable` with a reason. Audio is never sent to the wrong model. Test in Task 4.
5. **An imported profile JSON from an older or newer server** (unknown fields, missing fields, `version` 1) → it parses with defaults and never crashes the IME. Test in Task 4.

---

### Task 0: UX mockups (gate before any UI code) — done 2026-12-16: `design/pollen-public/decision.md` (1B 2A 3A 4A)

**Files:**
- Create (nixconf): `design/pollen-public/` via the `ui-mockups` skill

- [x] **Step 1:** Load the `ui-mockups` skill. Inputs: the spec's "UX" section, `docs/plans/2026-11-29-pollen-ui-ux-audit.md`, `docs/plans/2026-11-29-pollen-keyboard-ux-rethink.md` §4–6 (settled decisions stand), and the current panel code (`apps/phone/app/src/main/java/nixconf/phone/ime/Panel.kt`, `PanelLayout.kt`, `PanelText.kt`).
- [x] **Step 2:** Produce 2–3 directions for **first run** (privacy promise → language → model download → enable keyboard → mic permission → test field). Then options for the **panel's newcomer states** (model missing, downloading, busy, offline, language unavailable), **drafts/retry**, and **settings** (language/model, server URL + token + API + Test, advanced).
- [x] **Step 3:** The user picks a direction per surface. Record the picks in the review page and in the spec's UX section. Commit in nixconf.
- [x] **Gate:** Task 7 doesn't start until the picks are recorded.

### Task 1: Repo scaffold and leak check (local only) — done 2026-12-16 (local commit `cc6e130`)

**Files:**
- Create: `~/work/oss/pollen-keyboard/{settings.gradle.kts,build.gradle.kts,gradle.properties,gradle/libs.versions.toml,LICENSE,README.md,.gitignore,scripts/leak-check.sh}`, `.git/info/leak-patterns` (not committed)

**Interfaces:**
- Produces: `scripts/leak-check.sh [--staged]`: exit 0 when clean, 1 with `file:line:pattern` lines. It reads `.git/info/leak-patterns`, one extended regex per line, `#` comments allowed.

- [x] **Step 1:** `git init ~/work/oss/pollen-keyboard` (branch `main`). Copy `gradle/libs.versions.toml` and `gradle.properties` from `apps/phone/`. `settings.gradle.kts`: `rootProject.name = "pollen-keyboard"`, `include(":audio", ":keyboard", ":app")`, the same repositories block as nixconf's.
- [ ] **Step 2:** Write `.git/info/leak-patterns` with the host names, the tailnet name (from `grep -o 'tail[0-9a-f]*\.ts\.net' -r apps/phone | sort -u` in nixconf), `100\.(6[4-9]|[7-9][0-9]|1[01][0-9]|12[0-7])\.`, `nixconf\.phone`, the user's emails (from `git log --format='%ae' | sort -u` in nixconf), `phone-profile`, `dictation-server`.
- [ ] **Step 3:** Write `scripts/leak-check.sh` (bash, `git grep -nE -f`, over tracked files, or the index with `--staged`). Add it as a `pre-commit` and `pre-push` hook in `.git/hooks/`.
- [ ] **Step 4:** Verify: put `butternut` in a scratch tracked file. Run: `scripts/leak-check.sh` → exit 1 naming it. Remove the file → exit 0.
- [ ] **Step 5:** Commit: `chore: scaffold pollen-keyboard (MIT)`.

### Task 2: `:audio` module — done 2026-12-16 (pollen-keyboard main)

**Files:**
- Create: `audio/build.gradle.kts` (android library, namespace `io.github.hzmmohamed.pollen.audio`), `audio/src/main/java/io/github/hzmmohamed/pollen/audio/*` ← nixconf `apps/phone/core/src/main/java/nixconf/core/audio/*`; tests ← `core/src/test/java/nixconf/core/audio/*`

**Interfaces:**
- Produces: the same public classes as nixconf's `nixconf.core.audio` (`Mic`, `MicRoute`, `MicInputs`, `Recorder`, `AudioSource`, `PcmSink`, `WavWriter`), under the new package, unchanged otherwise.

- [ ] **Step 1:** Copy the files and rewrite `package`/`import` lines with a stdlib Python script (show it in the commit message body).
- [ ] **Step 2:** Run on butternut: `./gradlew :audio:testDebugUnitTest` → `WavWriterTest`, `MicTest`, `RecorderSilencedTest` pass.
- [ ] **Step 3:** `scripts/leak-check.sh` → 0. Commit: `feat(audio): mic and recorder from Pollen`.

### Task 3: `:keyboard` import, private parts stripped — done 2026-12-16 (pollen-keyboard main)

**Files:**
- Create: `keyboard/build.gradle.kts` (library, namespace `io.github.hzmmohamed.pollen.keyboard`, `-PsherpaAar`, `-PvadAssets` as in nixconf `app/build.gradle.kts`), and `keyboard/src/main/java/io/github/hzmmohamed/pollen/keyboard/{ime,session,segment,engine,model,drafts,ui}/` ← nixconf `app/src/main/java/nixconf/phone/` same dirs. Tests come with them.
- Not copied: `butternut/`, `lab/`, `speak/`, `update/`, `engine/PowerClient.kt`, `ime/Tier.kt`, `AppServices.kt`, `ui/MainActivity.kt`, and their tests.
- Theme (decision 4A): add a Pollen target to nixconf's `phone-design` (Linen + `inks.pollen`, light/dark → `pollen_palette.xml`), copy its output and `res/font/plex_*` into `keyboard/src/main/res/`; `keyboard/ui/PollenTheme.kt` maps those colours to a Material 3 `ColorScheme` (replacing `NixconfTheme`'s dynamic colour).

**Interfaces:**
- Produces: `Draft` without `tier`/`uploadedMs`; `DraftStore.create(language: String, app: String? = null, promptSha: String? = null): Draft`; `DraftStore.prune(keepDays: Int)`; no `toUpload`. `DraftSummary(id, createdMs, status)`.

- [ ] **Step 1:** Copy and rename packages with the same script as Task 2.
- [ ] **Step 2:** Remove tier/lab fields and their call sites in `DraftStore`, `DictationIme`, `Panel`, `PanelText`. Fix `DraftStoreTest`, `PanelTextTest`. Replace real host names in fixtures: `PanelTextTest` uses `http://asr.example.com:8178` → label `asr.example.com`, and `http://192.0.2.7:8178` → `192.0.2.7`.
- [ ] **Step 3:** Run on butternut: `./gradlew :keyboard:testDebugUnitTest` → all imported tests pass. Expected failures before Step 2: compile errors on `tier`.
- [ ] **Step 4:** `scripts/leak-check.sh` → 0. Commit: `feat(keyboard): import the dictation keyboard from Pollen`.

### Task 4: Settings, model catalog, one-model rule — done 2026-12-16 (pollen-keyboard main)

**Files:**
- Create: `keyboard/.../settings/Settings.kt`, `settings/SettingsStore.kt`, `model/ModelCatalog.kt`
- Modify: `engine/EngineChooser.kt`, `model/ModelDownloader.kt`; delete `profile/`
- Test: `settings/SettingsTest.kt`, `model/ModelCatalogTest.kt`, `engine/EngineChooserTest.kt`, `model/ModelDownloaderTest.kt`

**Interfaces:**
- Produces:
  - `@Serializable data class Settings(val languages: List<String> = listOf("en"), val defaultLanguage: String = "en", val mode: String = MODE_BATCH, val pauseMs: Int = 550, val maxSegmentSec: Int = 25, val noSpeechSec: Int = 20, val keepDays: Int = 7, val modelId: String? = null, val servers: List<Server> = emptyList(), val prompt: String = "", val profileUrl: String? = null, val mirrors: Map<String, List<String>> = emptyMap())`
  - `@Serializable data class Server(val url: String, val api: ServerApi = ServerApi.AUTO, val token: String? = null)`; `enum class ServerApi { AUTO, OPENAI, WHISPERCPP }`
  - `fun parseSettings(text: String): Settings` (ignoreUnknownKeys; also reads a nixconf `profile.json`: `servers: [String]` → `Server(url)`, `localModel.archive.url` + `localModel.files[].url` → `mirrors[modelId]`)
  - `data class CatalogModel(val id: String, val languages: Set<String>, val archiveUrl: String, val size: Long, val sha256: String, val files: List<String>)`; `object ModelCatalog { val all: List<CatalogModel>; fun forLanguages(langs: Set<String>): CatalogModel?; fun byId(id: String): CatalogModel? }`
  - `chooseEngine(servers: List<Server>, language: String, localReady: Boolean, localLanguages: Set<String>, where: Where = Where.AUTO, onBattery: …, onBatteryLastResort: Boolean = true, probe: suspend (Server) -> Boolean): Engine`. `Engine.Remote(server: Server)`. `Engine.Unavailable(reason: Unavailable)` with `enum class Unavailable { NO_MODEL, LANGUAGE, NO_SERVER }`.
  - `ModelDownloader.download(model: CatalogModel, mirrors: List<String>, force: Boolean = false, progress: (Long, Long) -> Unit): Result<File>`. It tries the mirrors first, then `archiveUrl`, and keeps the `.part`/resume/hash logic.

- [ ] **Step 1:** Pin the catalog without downloading the archives: `gh api repos/k2-fsa/sherpa-onnx/releases/tags/asr-models --jq '.assets[] | select(.name|test("parakeet-tdt-0.6b-v[23]-int8.tar.bz2")) | {name,size,digest}'`. Take v2's sha256 from nixconf `modules/dictation-models.nix` and cross-check it against the digest. v3's language set: the 25 languages on the model card (`bg cs da de el en es et fi fr hr hu it lt lv mt nl pl pt ro ru sk sl sv uk`), checked against the sherpa-onnx docs page.
- [ ] **Step 2:** Failing tests:
  - `ModelCatalogTest`: `forLanguages(setOf("en")).id == "parakeet-tdt-0.6b-v2-int8"`; `forLanguages(setOf("en","de")).id == "parakeet-tdt-0.6b-v3-int8"`; `forLanguages(setOf("ar")) == null`; `forLanguages(setOf("en","ar")).id == "parakeet-tdt-0.6b-v2-int8"` (the best for what it covers; `ar` → server).
  - `SettingsTest`: `parseSettings("{}") == Settings()`. A nixconf-shaped profile fixture (servers, localModel with archive, unknown `tts`/`lab`/`workApps`) gives `servers.map{it.url}` and a mirror list for v2. `parseSettings("{\"version\":1,\"future\":true}")` doesn't throw.
  - `EngineChooserTest`: `language="de"`, `localLanguages=v2.languages`, no servers → `Unavailable(LANGUAGE)`. Same with a server that probes false → `Unavailable(LANGUAGE)`. `localReady=false`, no servers → `Unavailable(NO_MODEL)`. Existing cases ported.
  - `ModelDownloaderTest` (MockWebServer): a mirror that 404s falls through to `archiveUrl`. An archive cut off mid-body then resumed with `Range` ends ready. A wrong hash → `HashMismatch` and not `isReady`. **Swap:** with v2 ready, downloading v3 leaves v2's dir intact until v3 hashes. A failed v3 download leaves v2 ready.
- [ ] **Step 3:** Run them on butternut → they fail for the expected reasons (missing symbols, then assertions).
- [ ] **Step 4:** Implement. `SettingsStore(dir: File)` has `load(): Settings`, `save(Settings)`, and `importFrom(url: String, http: OkHttpClient): Result<Settings>` (it merges the imported fields, and keeps local `modelId` and `token`s). Removing the old model after a swap is `ModelDownloader.removeExcept(id: String)`, called by the caller only after `download` succeeds.
- [ ] **Step 5:** Tests pass. Commit: `feat(keyboard): on-phone settings and pinned model catalog`.

### Task 5: Two Whisper server APIs — done 2026-12-16 (pollen-keyboard main)

**Files:**
- Modify: `engine/WhisperClient.kt`
- Test: `engine/WhisperClientTest.kt`

**Interfaces:**
- Consumes: `Server`, `ServerApi` (Task 4).
- Produces: `RemoteTranscriber.transcribe(server: Server, wav: File, language: String, prompt: String): Transcript`; `WhisperClient.probe(server: Server, …): ProbeResult` with `enum class ProbeResult { UP, DOWN, UNAUTHORIZED }`; `WhisperClient.detect(server: Server): ServerApi?` (used by Settings' Test button).

- [ ] **Step 1:** Failing tests (MockWebServer):
  - `openai`: the request goes to `/v1/audio/transcriptions`, is multipart with `file`/`language`/`prompt`/`response_format=json`, has a `Bearer` header when `token` is set, and parses `{"text":"hi"}` → `Transcript("hi")`.
  - `whispercpp`: today's `/inference` tests, ported.
  - `probe`: openai probes `GET /v1/models`, 200 → UP and 401 → UNAUTHORIZED. whispercpp probes `GET /`.
  - `detect`: answers `OPENAI` when `/v1/models` is 200, `WHISPERCPP` when only `/` is, `null` when neither.
  - The session test: 401 → falls back to Local, with no second probe in the same session.
- [ ] **Step 2:** Run → fail. **Step 3:** Implement (AUTO = detect once per session, cached in memory). **Step 4:** Pass.
- [ ] **Step 5:** Commit: `feat(keyboard): OpenAI-compatible Whisper servers`.

### Task 6: Hooks for host apps — done 2026-12-16 (pollen-keyboard main)

**Files:**
- Create: `keyboard/.../Pollen.kt`
- Modify: `ime/DictationIme.kt`, `ime/Panel.kt`, `session/DictationSession.kt`
- Test: `PollenHooksTest.kt`

**Interfaces:**
- Produces: `object Pollen { var onDraftDelivered: ((Draft, String) -> Unit)?; var panelExtras: (@Composable (targetPackage: String?) -> Unit)?; var onBattery: (suspend (Server) -> Boolean?)?; var defaultProfileUrl: String? }`. Default: all null. `String` is the delivered text. `open class DictationIme` so a host can subclass it and keep its own manifest class name.

- [ ] **Step 1:** Failing test: a session that delivers calls `onDraftDelivered` once with the final text. With the hook null, nothing breaks. `chooseEngine` gets `Pollen.onBattery` when set.
- [ ] **Step 2:** Run → fail. **Step 3:** Implement. Add only these four hooks; each is used by Task 10. **Step 4:** Pass.
- [ ] **Step 5:** Commit: `feat(keyboard): hooks for host apps`.

### Task 7: Public app screens (after Task 0's picks) — done 2026-12-16 (pollen-keyboard main)

**Files:**
- Create: `app/build.gradle.kts` (application `io.github.hzmmohamed.pollen`, the alpha build type as in nixconf with suffix `.alpha`, the signing config pattern copied), `app/src/main/AndroidManifest.xml` (IME service `io.github.hzmmohamed.pollen.keyboard.ime.DictationIme`, `KeepOnService`, main activity, `RECORD_AUDIO`, `INTERNET`, `FOREGROUND_SERVICE_MICROPHONE`), `app/.../onboarding/`, `app/.../settings/`, `app/.../drafts/`, `app/.../MainActivity.kt`, an icon from nixconf's Pollen assets
- Test: `app/src/test/.../OnboardingStateTest.kt`, `SettingsViewModelTest.kt`

**Interfaces:**
- Consumes: `SettingsStore`, `ModelCatalog`, `ModelDownloader`, `WhisperClient.detect`, `DraftStore`.
- Produces: `sealed interface OnboardingStep { Welcome; Language; Download; EnableKeyboard; MicPermission; TryIt; Done }`; `fun nextStep(state: OnboardingState): OnboardingStep` (pure, so it's testable).

- [ ] **Step 1:** Failing tests for `nextStep`:
  - A fresh install → `Welcome`.
  - Languages chosen but no model → `Download`.
  - Model ready but the IME not enabled → `EnableKeyboard`.
  - Everything but the mic → `MicPermission`.
  - All granted → `TryIt` → `Done`.
  - Reopening mid-download resumes at `Download`.
- [ ] **Step 2:** Failing `SettingsViewModelTest`:
  - Changing languages from `{en}` to `{en,de}` offers a swap to v3 (with its size), without starting it.
  - The Test button maps `detect` → `OPENAI`/`WHISPERCPP`/"not reachable".
  - Saving a server never logs its token.
- [ ] **Step 3:** Run → fail. **Step 4:** Implement the screens per `design/pollen-public/decision.md` (1B checklist setup, 2A waiting panel, 3A one-page home, 4A Linen + Pollen gold); the download is Wi-Fi only by default with a visible override. **Step 5:** Pass.
- [ ] **Step 6:** Build the alpha APK on butternut and install it on the user's test phone (with the user present). Walk through first run with MockWebServer-free real settings, but **don't download the model on a metered link**: ask the user first.
- [ ] **Step 7:** Commit: `feat(app): first run, settings and drafts`.

### Task 8: Flake, CI, releases, F-Droid repo — done 2026-12-16 (pollen-keyboard main)

**Files:**
- Create: `flake.nix` (`packages.default` = a build script adapted from nixconf `modules/packages/phone-app.{nix,sh}`: `build [--release|--alpha]`, `test`, `install`; sherpa AAR + Silero VAD by hash; no `profileUrl`), `scripts/fetch-natives.sh` (the same two files by sha256, into `natives/`, for plain Gradle), `.github/workflows/ci.yml` (tests + alpha pre-release per branch, adapted from nixconf `.github/workflows/phone.yml` without the private `nix-setup`/deploy keys), `.github/workflows/release.yml` (`v*` tag → release-signed APK on GitHub releases → `fdroid update` → `gh-pages`), `fdroid/README.md`, `fdroid/metadata/io.github.hzmmohamed.pollen.yml`, `PRIVACY.md`, `CHANGELOG.md`, `docs/{how-it-works,whisper-server}.md`

- [ ] **Step 1:** `nix flake check` passes (on butternut). `nix run .#default -- test` runs all modules' JVM tests.
- [ ] **Step 2:** On a non-Nix Ubuntu container on butternut: `scripts/fetch-natives.sh && ./gradlew test` passes.
- [ ] **Step 3:** The release workflow reads `RELEASE_KEYSTORE_B64`, `RELEASE_SIGNING_PROPERTIES`, `ALPHA_KEYSTORE_B64`, `ALPHA_SIGNING_PROPERTIES` and `FDROID_KEYSTORE_B64` secrets. Give the user paste-ready `keytool` + `gh secret set` commands; they generate the keys. versionCode comes from the tag (`v0.1.N` → `N + 100`, my call). No build timestamps.
- [ ] **Step 4:** `fdroid/README.md`: the path to F-Droid main (sherpa-onnx and onnxruntime as srclibs built from source; what blocks it today).
- [ ] **Step 5:** Commit: `build: flake, CI, releases and F-Droid repo`.

<!-- Execution notes (2026-12-16): Tasks 2–8 ran as a subagent-driven delegate; deviations (hand-copied palette, archive-only mirrors, `ready` marker, models change only on request, server-only languages, OpenAI requests send model=whisper-1, signing files under ~/.config/pollen-keyboard) are listed in that repo's commit messages. Not yet run: phone walkthrough (Task 7 Step 6), Ubuntu container check (Task 8 Step 2), fdroid update (first tag). -->

### Task 9: First push, v0.1 gate, public — Steps 1–3 done 2026-12-16 (history rewritten to the GitHub noreply author; repo created **private**, main pushed)

- [ ] **Step 1:** `scripts/leak-check.sh` over the whole tree → 0. Also `git log -p | grep -nEf .git/info/leak-patterns` → nothing.
- [ ] **Step 2:** **Ask the user** (AskUserQuestion): create `hzmmohamed/pollen-keyboard` **private until v0.1 passes** (recommended: CI runs before strangers see it, as with sharepoint-snapshot), or public now. Then `gh repo create hzmmohamed/pollen-keyboard --private|--public --source . --push`.
- [ ] **Step 3:** Register the repo as a T3 project (`t3_project_create` with `~/work/oss/pollen-keyboard`).
- [ ] **Step 4:** CI is green on GitHub. The user sets the signing secrets and tags `v0.1.0`. The release and the F-Droid repo are published.
- [ ] **Step 5:** The v0.1 gate, with the user and their phone (spec "Testing and the v0.1 gate", items 1–4): a fresh install from the F-Droid repo, no server set → English via v2 → add German → swap to v3 → dictate both. Then an OpenAI-compatible server and a whisper.cpp server: each used, and the fallback when unplugged.
- [ ] **Step 6:** If the repo was private: **ask the user**, then `gh repo edit --visibility public --accept-visibility-change-consequences`.

### Task 10: nixconf builds its Pollen on the public repo (separate nixconf PR)

**Files (nixconf):**
- Modify: `flake.nix` (`inputs.pollen.url = "github:hzmmohamed/pollen-keyboard"; flake = false`), `modules/packages/phone-app.{nix,sh}` (`-PpollenSrc=${inputs.pollen}`), `apps/phone/settings.gradle.kts` (`providers.gradleProperty("pollenSrc").orNull?.let { includeBuild(it) }`), `apps/phone/app/build.gradle.kts` (`implementation("io.github.hzmmohamed.pollen:keyboard")`), `apps/phone/grove/build.gradle.kts` (`implementation("io.github.hzmmohamed.pollen:audio")`), `.github/workflows/phone.yml`
- Delete: `apps/phone/app/src/main/java/nixconf/phone/{ime,session,segment,engine/{EngineChooser,LocalEngine,SileroVad,WhisperClient}.kt,model,drafts,profile}` and their tests; `apps/phone/core/src/main/java/nixconf/core/audio/`
- Keep, rewired to the hooks: `speak/`, `lab/` (via `Pollen.onDraftDelivered`; the tier chip via `Pollen.panelExtras` + `ime/Tier.kt`), `butternut/`, `update/`, `engine/PowerClient.kt` (via `Pollen.onBattery`), `AppServices.kt`, `ui/MainActivity.kt`; `class DictationIme : io.github.hzmmohamed.pollen.keyboard.ime.DictationIme()` at `nixconf.phone.ime.DictationIme`; `Pollen.defaultProfileUrl = BuildConfig.PROFILE_URL`

- [ ] **Step 1:** Check that `includeBuild` works from a read-only store path (Gradle writes `.gradle/` into an included build's dir). If it doesn't, `phone-app.sh` copies the input to a temp dir first.
- [ ] **Step 2:** `nix run .#phone-app -- test` (CI) → the remaining private tests (lab, speak, update, butternut, Tier, PowerClient) pass against the library.
- [ ] **Step 3:** Release note in the PR: no migration (the user's call). Flush lab drafts before updating, re-select the keyboard after; the model is reused if its hash matches.
- [ ] **Step 4:** `nix run .#fleet -- affects` → `Affects:` line in the PR body. `just check`. `agent-push` and `gh pr create`.
