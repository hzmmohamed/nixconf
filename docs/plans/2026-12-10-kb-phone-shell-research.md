# kb phone shell: research (2026-12-10)

Research for the owner's decision on the phone shell before K2c and K2d are
planned. No code. Read for it: `2026-11-28-knowledge-core-design.md` (K2, D1 to D5),
`2026-12-06-knowledge-core-k2-revision.md` (§4 one core, §5.5 the gate, §7 K2d),
`docs/superpowers/specs/2026-12-09-kb-learning{,-canvas}-design.md`,
`design/kb-web/decision.md` and its appendix in `kb-web.html`, `apps/phone/`
(Pollen, Grove, Moss, Prune, `core/`), `modules/packages/phone-app.nix`,
`.github/workflows/phone.yml`; kb at main `8945f79` (read-only); routelab's
`apps/observer` (Effect 4 on React Native, for evidence only). Versions were
checked on npm, Maven Central and GitHub on 2026-12-10. "Measured" means I ran it,
"from memory" means I didn't check it. Everything else links to a source.

## 0. Answer

**Recommended: (C) a Kotlin shell around an Android WebView that runs kb's web
app.** That is `effect/ui/html` plus Pleat, the same code as the desktop. The TS core runs in the
page. Kotlin does what §4.4 of the revision already gives the shell: keys, the
envelope (age, zstd), files, transport, the share target and WorkManager. Background sync is
Kotlin moving bytes that are already sealed: no fold, no JS. The shell is a Gradle module in
`apps/phone/`, built by `phone-app`, with the web bundle passed in from the kb
flake input, the same way the sherpa AAR is.

Why, in one line each:

- **It is the only option that shares the UI, and not only its logic.** The web app
  already lays out for phones (`When.maxWidth("720px")`, decision 1A's stacking).
  The canvas is SVG with pointer input, and the tutor's components render to HTML
  and SVG. Under (B) all of that view code is rewritten. Under (A) it is rewritten
  in Compose.
- **The engine questions go away.** Chromium has WebCrypto (P-256, SHA-256,
  X25519 since 133 and Ed25519 since 137), `TextDecoder`, streams and WebAssembly,
  plus a JIT. Hermes has no WebCrypto and no WebAssembly. QuickJS has neither, and
  no `TextEncoder` either.
- **Nothing new enters the build.** There is no Node, Metro or NDK in nixconf.
  React Native would need all three: routelab's RN 0.88 app needs NDK 27 in its
  flake, and its `node_modules` is 4.6 GB on disk (measured).
- **Lean.** The bridge is the shell's ports as one Effect Layer over
  `postMessage`. kb's replica already runs on swappable Layers, so the phone is
  one more set of Layer implementations, not a framework.

D1 holds and grows: the meaning (the core) and the screens are both written once.

## 1. The question has three layers

| Layer | (A) Compose + QuickJS | (B) React Native + `@effect/ui-native` | (C) WebView + Kotlin |
|---|---|---|---|
| Screens | Compose, a second UI | Effect UI on the native host: logic shared, views rewritten | Effect UI on the DOM host: **the same code as the desktop** |
| Core engine | QuickJS (quickjs-kt), interpreter | Hermes (V1), bytecode interpreter | V8 in the WebView, JIT |
| Native shell | Kotlin, in-process | Kotlin native modules beside JS | Kotlin, in-process. The page runs in the WebView's renderer process |

The shell's native work (§3) is Kotlin under every option. Even (B) needs
custom Kotlin modules for D5. So the choice is about the screens and the engine.

## 2. What exists today

### 2.1 kb's web app: what is DOM-bound

kb main `8945f79`, `packages/web/src`, excluding tests (measured with `wc -l`):

| Part | Lines | Host |
|---|---|---|
| Views importing `effect/ui/html` or `@pleat/ui` | 5,133 | DOM only |
| `kit/` styles (`Style`, `Look`, `CanvasKit`: CSS through Pleat) | 1,384 | DOM only (CSS) |
| `domain/` (Desk, Facets, Table, Page, Time), `kb/services`, `learn` models and input reducers | about 2,000 | host-neutral |
| Pleat, vendored (`vendor/pleat`) | 3,903 | DOM only |
| `packages/learn` (14 kLOC across web and learn, with tests) and the core packages | — | host-neutral, except the agent SDK (desktop) |

Learn's canvas draws level-1 shapes and level-2 diagrams in **SVG**. Its input
handles wheel, Ctrl+wheel and Safari pinch (`learn/CanvasInput.ts`). The tutor
streams over Effect RPC as NDJSON over HTTP (`learn/Client.ts`).

**Shared versus rewritten:**

- **(C):** about 100% of the view code is shared. The new work is phone-specific:
  two-finger pinch through pointer events, safe-area insets and Back.
- **(B):** about 2 kLOC of domain and model code is shared. About 6.5 kLOC of views
  and styles, plus what Pleat provides, are rewritten against
  `@effect/ui-native`'s vocabulary.
- **(A):** the same 2 kLOC runs in QuickJS behind a bridge, and the 6.5 kLOC is
  rewritten in Kotlin.

### 2.2 `@effect/ui-native` (the native host)

Checked on npm and on GitHub `packages/ui/native`, 2026-12-10:

- **Version and status.** npm `4.2.1` (2026-12-06), the second release ever,
  after `4.2.0`. The changelog calls it "(experimental)". `effect/ui`'s API "may
  change in minor releases". Its peer `react-native` is `>=0.83` on npm, while the
  README on main says `>=0.88.0`. It needs the New Architecture (Fabric) and
  Hermes. Releases are pre-bundled by Vite and then bundled by Metro.
- **Vocabulary.** `view`, `text`, `scroll` and `input`. The kit adds `Image`,
  `Modal`, `SafeArea`, `Drawer`, `Pressable`, `Pan`, `Animation`, `Stack` and
  `VirtualList`, plus device APIs: `Share`, `Linking`, `BackHandler`,
  `PermissionsAndroid` and others.
- **No SVG or drawing primitive.** Custom views come through `Native.defineView`,
  which means writing a Fabric component. `Native.hostedView`, the easy path for
  app-defined views, is Swift-only: UIKit, AppKit and SwiftUI.
- **Touch.** "The core host recognizes one touch at a time". `Pan` handles drags
  and nothing handles pinch. W3C pointer events need a flag set at launch
  ([README](https://github.com/Effect-TS/effect/tree/main/packages/ui/native)).
- **Android is the fallback platform.** The 4.2.1 notes add `Glass`, `SFSymbol`,
  `Segmented`, `Button` and `Progress` "with Android fallbacks", and
  "On Android, `Segmented` renders an empty view"
  ([CHANGELOG](https://github.com/Effect-TS/effect/blob/main/packages/ui/native/CHANGELOG.md)).
  The recent work goes to macOS and iOS.
- **Streaming.** RN's `fetch` has no response body stream.
  `NativeHttpClient.layer` covers NDJSON RPC, so the tutor's stream would work.
- **Storage, biometrics** and similar: "a capability from another package … goes
  in a service the app defines". There is nothing for Keystore or BiometricPrompt.
- **No compatibility with the web views.** Styles are structured values, and
  `oklch()` colours are refused (`Css.color` returns `None`). Pleat's CSS rules
  and the kb tokens' CSS custom properties do not carry over.

For kb's screens under (B): the Desk list, statement rows and facets port as
view, text and scroll trees, as a rewrite. The canvas, with pan, pinch and SVG
pieces, needs a custom Fabric view, or a WebView inside the RN app, which is
(C) with more machinery. A second renderer for the tutor's component trees is
the expensive part, because that design system is meant to grow (levels 1 to 3).

### 2.3 Engines for the core

| | QuickJS (A) | Hermes (B) | Android WebView / V8 (C) |
|---|---|---|---|
| Binding / version | [quickjs-kt](https://github.com/dokar3/quickjs-kt) **1.1.3** (Maven Central, 2026-12-07; no longer alpha, unlike the revision's note), Android and JVM artifacts | Hermes shipped with RN; RN **0.89.0** on npm (hermes-compiler 260318099.0.9); 0.88's Gradle plugin enables Hermes V1 ([0.88.0](https://github.com/react/react-native/releases/tag/v0.88.0)) | the system WebView (Chromium, updated through Play) |
| `TextEncoder` / `TextDecoder` | none; the revision used a 35-line shim | both from RN 0.88 / Expo SDK 58 ([Expo encoding](https://docs.expo.dev/versions/latest/sdk/encoding)) | yes |
| WebCrypto (`crypto.subtle`, which `effect/crypto`'s `layerWebCrypto` and age's X25519 use) | none: provide `Digest`/`Signature` Layers over a Kotlin bridge or @noble | **none** built in; [react-native-quick-crypto](https://margelo.github.io/react-native-quick-crypto/docs/introduction/coverage) 1.1.10 (6 MB unpacked, C++/NDK) implements ECDSA sign/verify, with keygen, import and export partial | yes: P-256, SHA-256, X25519 since Chrome 133 ([intent](https://groups.google.com/a/chromium.org/g/blink-dev/c/A7lbRONS1lY)), Ed25519 since 137 ([intent](https://groups.google.com/a/chromium.org/g/blink-dev/c/T2kriFdjXsg)) |
| WebAssembly (zstd in JS) | no | **no** ([hermes#395](https://github.com/facebook/hermes/issues/395): not scheduled) | yes |
| zstd | Kotlin: zstd-jni | native module or Kotlin | Kotlin (zstd-jni), or wasm in the page |
| age (`age-encryption` 0.3.1) | Kotlin: kage | in JS it falls back to @noble when WebCrypto fails, but its encrypt path tests `file instanceof ReadableStream`, which throws where `ReadableStream` is undefined (read in `dist/index.js`; untested) | runs as on the desktop |
| Effect 4 | the fold and model ran, 38/38 vectors (revision §4.3) | runs in the owner's routelab `apps/observer`: RN 0.88.1, Expo 58, effect 4.1.1, Hermes and newArch on (read from its `package.json` and `gradle.properties`) | runs: kb-web today |
| Speed at 50k events | measured: decode 957 ms, project 324 ms, peak 170 MB (desktop, one thread) | **unmeasured** for this load: an interpreter like QuickJS, but with precompiled bytecode (faster load) | **unmeasured**; JIT: expect the same order as Bun's 87 ms decode and 59 ms project, times the phone's factor |
| Runs in JVM tests (`phone-app test`) | yes (quickjs-kt-jvm) | no | no (needs a device or emulator; JVM tests cover the Kotlin ports) |

Where kb itself depends on the host today (read in kb):

- `Bun.zstdCompressSync` and `Bun.zstdDecompressSync` in `segment/src/Frame.ts`.
- `crypto.subtle` ECDSA P-256 import in `keys/src/Enrolment.ts`.
- `effect/crypto` `Digest`, `Signature` and `SecureRandom` through `layerWebCrypto`,
  in `keys` and `segment`. `model/src/Event.ts` computes event ids with `Digest`, so
  **the core itself needs SHA-256**.

None of this blocks any option, because each is a Layer. But (A) and (B) must supply
SHA-256 from outside the JS engine, and (C) uses the browser's own.

### 2.4 The Kotlin that already exists in `apps/phone`

| Need | Already there | Note for kb |
|---|---|---|
| Keystore key that requires authentication | Grove `DeviceKeys.kt` (`setUserAuthenticationRequired`, `setUserAuthenticationParameters`) | Grove allows `AUTH_BIOMETRIC_STRONG or AUTH_DEVICE_CREDENTIAL` and keeps the key on new enrolments. D5 wants `AUTH_BIOMETRIC_STRONG` only and `setInvalidatedByBiometricEnrollment(true)`: a flag change |
| BiometricPrompt | Grove `DiaryActivity.kt` (platform `BiometricPrompt`) | reused as is |
| Device signing key (P-256, no auth) | Grove `sync/DeviceSigningKey.kt`, `Signing.kt` | the same shape as the revision's §5.5 table |
| WorkManager sync | Grove `sync/SyncWorker.kt` (`OneTimeWorkRequest` with a `CONNECTED` constraint), `UploadQueue.kt` | the pattern for K2d step 6 |
| Share-sheet receiver | Pollen `AndroidManifest.xml` (`ACTION_SEND` filters, `SpeakActivity`) | a capture activity is the same thing |
| Build | `phone-app` (Gradle, JDK 17, androidenv SDK 36, **`includeNDK = false`**); CI fetches the 1.3 GiB toolchain on GitHub, not on the metered link | — |

## 3. Native needs, costed per option

The costs are relative. "Reuse" means a Grove or Pollen pattern can be lifted into `:core`.

| Need | (A) Compose + QuickJS | (B) React Native | (C) WebView + Kotlin |
|---|---|---|---|
| Biometric-bound Keystore key, no fallback (D5) | reuse, change flags | a custom Kotlin module (Expo module or Turbo module): community ones such as react-native-keychain and react-native-biometrics don't expose a crypto-object-bound key with no device-credential fallback (from memory), so it is written anyway | reuse, plus one bridge call (`unlock`) |
| BiometricPrompt | reuse | inside the same module; RN is one Activity, so the prompt is hosted by `ReactActivity` | reuse; the WebView's Activity hosts it |
| Share-sheet receiver | an intent filter and a capture activity (Pollen's pattern) | intent filter, plus getting the intent into JS (`Linking` covers URLs, not `EXTRA_TEXT`/`EXTRA_STREAM`): a small module or an Expo plugin | an intent filter and the same WebView page opened on the capture route (2A asks "why" at capture, so capture is interactive anyway) |
| WorkManager background sync | a worker that can run QuickJS too (fold in the background possible) | a Kotlin worker; JS in the background means `HeadlessJsTaskService` with an RN host in the background: heavy | a Kotlin worker, **transport only**: upload segments already sealed and signed, list and download new ones. Acceptance and the fold run at the next open (incremental, revision §6) |
| Encrypted segment files and the local cache | Kotlin files | Kotlin, or expo-file-system, plus a module | Kotlin files behind the `Store` port; the page asks through the bridge |
| Envelope (age, zstd, frame) | Kotlin (kage, zstd-jni), as in revision §4.4 | Kotlin modules, or JS with noble plus a native zstd | Kotlin as in §4.4 (recommended: keys stay out of the renderer), or in the page (a single implementation; see Q4) |
| Streaming tutor chat | OkHttp SSE/NDJSON plus a Compose list | `NativeHttpClient` | as on the desktop |
| Canvas: pan, pinch, SVG pieces | rewrite: Compose `Canvas` and `transformable` | custom Fabric view or a nested WebView | as is, plus two-finger pinch through pointer events |

## 4. Build, Nix and the metered link

- **(A)** adds Maven artifacts only: quickjs-kt (a prebuilt `.so` per ABI, about 1 MB,
  from memory), kage and zstd-jni. The core bundle comes from the kb flake. No new
  toolchain.
- **(C)** adds `androidx.webkit` (`WebViewAssetLoader`, `addWebMessageListener`;
  small) and the web bundle. kb's flake already builds `kb-web` (nixconf
  `b683f477`), so the phone needs a phone entry of that bundle as a flake output,
  passed as `-PkbWeb=…` the way `-PsherpaAar` is. No new toolchain, and the APK
  grows by the bundle (a few MB).
- **(B)** adds a second build world:
  - Node and a package manager, and Metro plus the Vite pre-bundle.
  - RN's Gradle plugin and settings plugin, loaded from `node_modules`. So it is its
    own Android project, **not a module of `apps/phone`'s Gradle build**.
  - The NDK and CMake. RN's New Architecture compiles the app's C++. routelab's
    flake pins `ndkVersions = ["27.1.12297006"]` with `includeNDK = true`, and
    its `ndkVersion` comes from RN's root project (measured in the routelab tree).
    nixconf's `phone-app` has `includeNDK = false`.
  - Size: routelab `apps/observer/node_modules` is **4.6 GB** on disk (measured
    with `du`; pnpm, Expo, many modules). A bare RN plus `@effect/ui-native` app is
    smaller, but RN's Maven AARs (react-android, hermes-android) and the NDK
    (around 1 GB or more, from memory) remain.
  - In Nix, `node_modules` needs a fixed-output fetch (pnpm deps hash) maintained on
    every bump, and the Nix-provided NDK `ld.lld` has needed patching
    ([Discourse thread](https://discourse.nixos.org/t/building-expo-react-native-android-app-on-nixos/38194)).
  - CI can absorb the download on GitHub. Local iteration on hazel or butternut on
    the metered link cannot.
- **Capacitor 9.1.1** (npm), the packaged form of (C), also loads
  `@capacitor/android` from `node_modules` as a Gradle project and brings its CLI
  and plugin bridge. Its biometric plugins don't match D5 either. That is
  (C) plus a Node toolchain and a framework, to replace a bridge of a few hundred
  lines. **Rejected on leanness.**

## 5. Fit with the existing Kotlin apps

- Under (A) and (C) the kb shell is a Gradle module beside the others. It uses
  `:core` (fleet, theme bits) and lifts Grove's key and sync patterns into `:core`
  for both apps. Under (B) it is a separate project with its own CI job, and Pollen
  shares nothing with it at build time.
- **Pollen reaches kb by intent, under every option.** That is an `ACTION_SEND`
  with text (for example a dictation) to kb's capture activity, or an explicit
  intent. Intents are OS-level, so this doesn't depend on the shell.
- Recommended: **kb as its own app** (own process, own Keystore keys, own lock), not
  screens inside Pollen. The revision's §4.5 already keeps the core away from the
  IME service. A WebView inside the keyboard's process is the worst place for it,
  and a separate app gives that separation for free. This changes §9's "kb screens
  absent when the bundle is not there" into "the kb app is built when the bundle is
  there".

## 6. Comparison

| | (A) Compose + QuickJS | (B) RN + `@effect/ui-native` | **(C) WebView + Kotlin** |
|---|---|---|---|
| UI shared with the web | none (logic through the bridge) | logic about 2 kLOC; views about 6.5 kLOC rewritten | **all** |
| Canvas and tutor components | rewrite in Compose | rewrite plus a custom Fabric view (no SVG, no pinch) | as is |
| Core engine speed | measured on desktop; likely passes the gate (see §7) | unmeasured; probably like QuickJS | JIT; gate margin largest (unmeasured) |
| Web APIs the core and envelope use | none: shims and Layers | `TextDecoder` yes; no WebCrypto, no Wasm | all |
| Native work (D5, share, WorkManager, files) | Kotlin, mostly reuse | Kotlin modules anyway, plus RN glue | Kotlin, mostly reuse, plus a bridge |
| New toolchain in nixconf | none | Node, Metro, Vite, NDK, CMake; separate project | none |
| Dependency weight (metered) | small Maven artifacts | GBs (NDK, node_modules, RN AARs) | small (webkit) |
| Maturity risk | quickjs-kt 1.x; QuickJS stable | `@effect/ui-native` 4.2.1, experimental, iOS-first; RN monthly majors | `effect/ui/html` experimental, but kb already runs it; WebView stable |
| Native feel | best | native widgets | web scroll, keyboard and Back need care |
| JVM tests through the real engine | yes | no | no (Kotlin ports yes; page tests run in Bun as now) |
| Background fold possible | yes | heavy (headless JS) | no, by design (transport only) |
| Lean (owner's bar) | two UIs | two build worlds and a second UI host | one UI, one core, one shell |

## 7. Recommendation, what would change it, and the gate

**(C).** It keeps D1's principle of meaning written once, and stretches it to the
screens the owner already decided to share (2026-12-07). It is also the only
option that does so with no new toolchain. Phone-side code shrinks to the shell
§4.4 already defines, plus a capture activity. K2a to K2c are unchanged. K2d
changes as follows:

1. **The gate (step 1) runs in a WebView.**
2. **Step 2 (read path) and step 3 (keys) stay Kotlin.**
3. **The diagnostic screen is the web app on seed data.**
4. **Step 6 (WorkManager) moves bytes only.**

**First measured gate**, cheap and decisive, with no new toolchain, on the
owner's phone (HyperOS), in a throwaway activity:

1. Load the K2c bundle, or the revision's probe bundle (fold and model), in a bare
   WebView *and* in quickjs-kt. Fold 25,000 synthetic events in each. Record decode,
   project, peak memory (`Debug.getPss`), and cold start to the first fold. Use
   the revision's thresholds: re-projection within 1 s, decode within 3 s, 150 MB
   peak.
2. Open kb-web's seed prototype at phone width in that WebView. Judge the Desk
   stacking, scrolling, the FUTO keyboard with Arabic text, Back, and the canvas
   (pan, and pinch after a pointer-event fix).

Hermes is measured only if (B) stays in contention. That needs the RN toolchain, so
it should not come first.

**What would change it:**

- **The WebView feels wrong on HyperOS** (scroll, keyboard insets, jank), and
  styling can't fix it. Then (A) for the Desk and capture, with the canvas left to
  the desktop or a WebView pane. (B) stays out until the next point holds.
- **`@effect/ui-native` grows an Android story:** a drawing or SVG primitive,
  multi-touch, Android-hosted views, and a non-experimental release. Then (B)'s
  rewrite buys native widgets for real. Watch the CHANGELOG. The closed
  [effect#11332](https://github.com/Effect-TS/effect/issues/11332) (an Effect UI
  host on Jetpack Compose) would be a fourth route if it is ever built. Writing a
  custom `Renderer.Host` for Compose ourselves is not lean.
- **Background work needs the fold:** notifications from the graph, a home-screen
  widget, or Moss showing the tray. Then add QuickJS for that path, or prefer (A).
- **The owner rejects plaintext in the WebView renderer process.** It is
  sandboxed, but it is still the system WebView's code. Every UI shows plaintext
  somewhere; the question is whose binary.
- **The WebView provider on HyperOS lags far behind Chrome stable** (unchecked).
  X25519 needs 133 and Ed25519 needs 137, but kb's core needs only P-256 and
  SHA-256, which every WebView in use has.

## 8. Risks of (C)

- **Effect UI's DOM host is experimental.** That risk is already taken by the
  desktop app, and on (C) the phone adds none.
- **Bridge security.** Serve the bundle from `WebViewAssetLoader`
  (`https://appassets.androidplatform.net`) and set no `file://` access. Listen with
  `WebViewCompat.addWebMessageListener`, scoped to that origin. Navigation to any
  other origin is blocked, and JavaScript is enabled only for that origin. The page
  loads no remote code. The tutor calls the desktop's kb-learn over Tailscale with
  `fetch`.
- **Lifecycle.** The renderer can be killed in the background
  (`onRenderProcessGone`). The page must restore from the local cache, which K2d
  needs anyway (revision §6).
- **Two-finger pinch** on the canvas is new input code (pointer events), and small.
- **No JVM test through the real engine.** The Kotlin ports keep their JVM tests,
  the core's tests run in Bun and `qjs` as now, and one instrumented test on an
  emulator (butternut) runs the vectors in a WebView.

## 9. Open questions for the owner

1. **Shell:** (C) WebView + Kotlin (recommended), (A) Compose + QuickJS, or (B)
   React Native + `@effect/ui-native`?
2. **Run the gate first:** WebView and QuickJS side by side on the phone, plus the
   seed prototype's feel, before K2d is planned?
3. **kb as its own app** (recommended), with Pollen handing off by intent, or kb
   screens inside Pollen as the revision's §9 proposed?
4. **The envelope:** keep age and zstd in Kotlin (§4.4; the device and private
   identities never enter the page), or move them into the page (one
   implementation of the envelope as well; the identities then live in the
   renderer's heap during a session)? Recommended: Kotlin.
5. **Background:** is "sync moves bytes, the fold runs at open" acceptable? No
   notification or widget would read the graph while the app is closed.

## Sources

- kb (private), main `8945f79`: `packages/web/src` (line counts above),
  `segment/src/Frame.ts`, `keys/src/Enrolment.ts`, `keys/src/internal/Crypto.ts`,
  `model/src/Event.ts`, `learn/CanvasInput.ts`, `learn/Client.ts`; age-encryption
  0.3.1 `dist/x25519.js` and `dist/index.js`.
- nixconf: `modules/packages/phone-app.nix`, `.github/workflows/phone.yml`,
  `apps/phone/grove` (`DeviceKeys.kt`, `DiaryActivity.kt`, `sync/`),
  `apps/phone/app/src/main/AndroidManifest.xml`.
- routelab (private): `apps/observer/package.json`, `android/gradle.properties`,
  `android/app/build.gradle`, `flake.nix` (NDK).
- Effect UI: [`@effect/ui-native` README](https://github.com/Effect-TS/effect/tree/main/packages/ui/native),
  [CHANGELOG](https://github.com/Effect-TS/effect/blob/main/packages/ui/native/CHANGELOG.md),
  [npm](https://www.npmjs.com/package/@effect/ui-native) (4.2.1, peers),
  [effect#11332](https://github.com/Effect-TS/effect/issues/11332),
  [Effect-TS/ui#423](https://github.com/Effect-TS/ui/pull/423).
- React Native and Hermes: [RN 0.88.0](https://github.com/react/react-native/releases/tag/v0.88.0),
  npm `react-native` 0.89.0, [Expo encoding](https://docs.expo.dev/versions/latest/sdk/encoding),
  [hermes#395](https://github.com/facebook/hermes/issues/395),
  [react-native-quick-crypto coverage](https://margelo.github.io/react-native-quick-crypto/docs/introduction/coverage),
  [Nix + Expo Android](https://discourse.nixos.org/t/building-expo-react-native-android-app-on-nixos/38194).
- QuickJS: [quickjs-kt](https://github.com/dokar3/quickjs-kt), Maven Central
  `io.github.dokar3:quickjs-kt-android` 1.1.3.
- WebView and WebCrypto: [X25519 intent to ship](https://groups.google.com/a/chromium.org/g/blink-dev/c/A7lbRONS1lY),
  [Ed25519 intent to ship](https://groups.google.com/a/chromium.org/g/blink-dev/c/T2kriFdjXsg),
  [Jetpack WebKit](https://developer.android.com/jetpack/androidx/releases/webkit).
- Capacitor: npm `@capacitor/core` 9.1.1; [Capacitor 8 announcement](https://ionic.io/blog/announcing-capacitor-8).
