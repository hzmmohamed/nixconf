# Speak selection: highlight any text and hear it

Design, 2026-12-06. Status: **awaiting approval** (no code yet).

## Why

Reading long agent output, mostly in T3 Code, is tiring. Hearing it should
take one action: select the text, then press one key or tap once. Today the
only way is to copy it into a TTS app, which is too clunky to use. The same
action should work on both Sway laptops and on the Android phone, with one
consistent voice.

## Decisions (by the user, 2026-12-06)

- **Voice: Kokoro v1.0, `af_river`** (American female, speaker id 8 in
  sherpa-onnx's `kokoro-int8-multi-lang-v1_0`). Chosen by ear from 27
  samples (Piper GB/US, Kokoro v0.19 and v1.0). It is clear without
  breaths, mouth noises or fake cadence.
- **Synthesis runs locally on every device**: no server, no tailnet
  traffic. It works offline and on metered links, and every device has the
  same voice, because it is the same model file and the same speaker.

## Goals

1. Sway (hazel, butternut): select text anywhere, press **`Mod4+t`**, and
   speech starts within about 2 s. Press `Mod4+t` again to stop.
   **`Mod4+Ctrl+t`** pauses and resumes.
2. It works inside T3 Code with no T3 changes: selecting text in an
   Electron/Chromium window already sets the Wayland *primary* selection,
   which is what the tool reads.
3. Android: an offline system TTS engine speaks with the same voice, so
   Android's **Select to Speak** works in every app. T3's upcoming
   read-aloud "System voices" option uses it too, with no work here.
4. One pinned model on every device: the same file, hash and speaker.

## Non-goals

- No T3 changes (read-aloud lands upstream in ~0.1.15; the "driving mode"
  fork is another thread's work).
- No server-side TTS, and no change to peacelily's Kokoro (it stays
  LibreChat's, on 127.0.0.1).
- No other languages in v1 (the model has them; the tool reads English).
- No keybindings beyond the two above; nothing on maple or peacelily
  (headless).

## Anti-goals

These would count as failures even if the feature works:

- **Silent voice changes.** If a device can't run `af_river` fast enough,
  it must not quietly fall back to a different voice. That decision goes
  back to the user.
- **Copy-paste friction.** Any step between "selected" and "speaking" that
  touches the clipboard or needs the mouse.
- **Hyper-real voices** (breaths, fillers): ruled out by the voice choice;
  don't swap in a "more natural" model later without asking.

## Approaches considered

| | Approach | Trade-off | |
|-|----------|-----------|-|
| A | **Same model, local on every device** | Works offline, nothing to run on a server, same voice everywhere; costs CPU on the device (Kokoro RTF ≈ 0.7 on one butternut core) | **chosen** |
| B | Server first (butternut, like dictation), local fallback | Light on battery, but the voice changes whenever the server can't be reached, and it needs a new tailnet service | rejected |
| C | Peacelily's Kokoro on the tailnet, local fallback | Reuses a running model, but waits on peacelily's redeploy and has B's voice switch | rejected |

Why not mirror dictation: Whisper large needed butternut's GPU. TTS models
of this size run faster than real time on a CPU (measured on butternut,
sherpa-onnx 1.12.38: Piper medium RTF 0.04, Kokoro int8 RTF 0.6–0.73).

## Design

### The model (shared)

- A new flake-level data module, `modules/tts-models.nix`, exposes
  `self.ttsModels pkgs` and follows `modules/dictation-models.nix`:
  `fetchurl` of
  `https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-int8-multi-lang-v1_0.tar.bz2`
  (content-pinned by hash, because the release tag is mutable), unpacked
  into a derivation (~175 MB: `model.int8.onnx`, `voices.bin`,
  `tokens.txt`, `espeak-ng-data`, `lexicon-us-en.txt`, `dict/`).
- The voice is one place of truth, also in that module:
  `{ model = "kokoro-int8-multi-lang-v1_0"; speaker = 8; name = "af_river"; }`.
  sherpa-onnx's id→name table is in the model's ONNX metadata, which is
  how id 8 was confirmed.

### Sway: `speak-selection`

New feature, `modules/nixos/features/speak-selection.nix` plus
`speak-selection/` (script and `tests/`), imported by hazel and butternut.
It owns its keybindings, the launcher entry and the package.

- **Engine**: a stdlib Python script on `python3.withPackages
  (p: [p.sherpa-onnx])` (1.12.38 in our nixpkgs). It loads the model in
  0.7 s, splits the text into sentences, synthesizes them in order on a
  background thread, and writes float PCM (24 kHz mono) to `pw-cat
  --playback` as each sentence is ready. Measured: 4 threads on butternut
  give the first short sentence in 1.3 s. To start sooner, the first chunk
  is cut at the first clause (≤ ~12 words).
- **Input**: `wl-paste --primary --no-newline`. If the primary selection is
  empty, it falls back to the clipboard; if both are empty, it shows a
  notice and does nothing.
- **Text cleanup** (small and tested): collapse whitespace and hard-wrapped
  lines, drop markdown markers (`#`, `*`, backticks, table pipes), say a
  link's domain instead of the full URL, and replace fenced code blocks
  with a short "code block" cue rather than reading code aloud.
- **Controls** (one instance, a pidfile in `$XDG_RUNTIME_DIR`):
  - `speak-selection` (`Mod4+t`): if speaking, stop; otherwise, speak.
  - `speak-selection pause` (`Mod4+Ctrl+t`): SIGSTOP/SIGCONT on the
    player's process group. PipeWire tolerates the gap.
  - `speak-selection stop`: for scripts.
- **Feedback**: one replaceable notification (`notify-send
  --replace-id`), "Speaking · Mod4+t to stop" (or "Paused"), closed when
  speech ends. No overlay or bar module in v1.
- **Launcher**: an `xdg.desktopEntries` entry, "Speak selection", running
  the toggle. Because the primary selection survives the focus change to
  vicinae, the entry also works without the key.
- **Keys**: both are free on hazel and butternut (`Mod4+Shift+t` is
  darkman, `Mod4+Ctrl+s` is the T3 snapshot). Set in Sway's `keybindings`
  with `lib.mkOptionDefault`, as other features do.
- **Settings**: `preferences.speak-selection.{enable,speed,threads}`
  (speed 1.0, threads 4). The voice is not a per-host option: it comes
  from `self.ttsModels`.

### Android: system TTS engine

Prefer an existing app. The plan's first task is a spike on the phone, in
this order:

1. **k2-fsa's sherpa-onnx TTS engine APK** for `kokoro-multi-lang-v1_0`
   (the apk-engine list on k2-fsa.github.io): the same engine and model
   build as the laptops. Check that speaker 8 can be selected and stays
   selected as the system engine.
2. **VoxSherpa TTS** (open source, ships Kokoro v1.0), if (1) can't pin the
   speaker.
3. Only if neither works: a small `TextToSpeechService` module in
   `apps/phone/`, on the sherpa-onnx AAR the apps already bundle. It
   fetches the model from butternut's phone profile, the way Parakeet
   comes from `self.dictationModels`, so the pin is the same.

Not Kokoro-server drivers (`dev.kokoro.tts`): they need a server, which
contradicts decision 2. SherpaTTS (F-Droid) is documented for Piper and
Coqui only.

**Acceptance on the phone**: Select to Speak reads a T3 paragraph in
`af_river`, the first audio comes within 2 s, and a long paragraph plays
without gaps (RTF < 1). If the phone is too slow, stop and ask the user;
don't change the voice (see the anti-goals).

### Hosts touched

hazel and butternut (the new feature). `modules/tts-models.nix` is
flake-level data and changes no host by itself. Nothing on maple,
peacelily or fern.

## Left to the builder

- The sentence splitter and clause cut heuristics, and the exact cleanup
  rules (keep them tested in `speak-selection/tests/`, run with `python3
  -m unittest`).
- Whether pause uses SIGSTOP or a pause flag in the feeder thread,
  whichever leaves no audio glitch.
- The notification's wording and icon.

## Open risks

- **Start time on hazel** (i5-1135G7, 4 cores) may exceed 2 s, since the
  measurements were on butternut. If it does, the fix is a warm user
  service (socket-activated, model kept loaded, idle exit after a few
  minutes, like dictation's idle unload). It isn't built up front.
- **Phone speed** for Kokoro is unmeasured; see the acceptance check above.
- **Later, not v1**: a speech-dispatcher module on the same model, so
  Chromium/T3's desktop "System voices" also use `af_river`.
