# Speak selection: implementation plan

> For agentic workers: executed natively in the design thread (user chose
> "plan and build"). Steps use checkboxes.

**Goal:** `Mod4+t` reads the selected text aloud with Kokoro v1.0 `af_river`, locally,
on hazel and butternut; the phone gets the same voice as its system engine.

**Architecture:** flake-level model pin (`self.ttsModels`), a stdlib Python
tool on sherpa-onnx's Python bindings that streams sentence by sentence into
`pw-cat`, and a feature module owning keys, launcher entry and a check.

**Tech stack:** sherpa-onnx 1.12.38 (nixpkgs), PipeWire `pw-cat`, `wl-paste`,
`notify-send`, home-manager.

**Spec:** `docs/plans/2026-12-06-speak-selection-design.md`

## Global constraints

- Model: `kokoro-int8-multi-lang-v1_0`, hash
  `sha256-csNHIwEH74oxCY7E1GimBSRL7vXx7QDbl++hNRiABlM=`, speaker `8` (`af_river`).
- Keys: `Mod4+t` toggle, `Mod4+Ctrl+t` pause; via `lib.mkOptionDefault`.
- Desktop only (`preferences.desktop.enable`); hosts hazel and butternut.
- No hardcoded user names, hostnames, hex colours.

## Review focus

1. Pressing `Mod4+t` twice fast: the second press must stop, never start a
   second voice (pidfile check + stale pid cleanup) — test in Task 2.
2. Empty selection and empty clipboard: notice, exit 0, no audio — Task 2.
3. Huge selection (a whole log): synthesis stays streaming, no upfront
   wait — chunking test in Task 1 (no chunk > 400 chars).
4. Text that is only code / only markdown symbols: speaks the cue, not
   silence or symbols — Task 1.
5. Stop while paused: SIGCONT before SIGTERM so the player actually exits
   — Task 2.

---

### Task 1: model pin + text preparation

**Files:** create `modules/tts-models.nix`,
`modules/nixos/features/speak-selection/textprep.py`,
`modules/nixos/features/speak-selection/tests/test_textprep.py`.

**Produces:** `self.ttsModels pkgs` → `{ kokoro = <dir>; voice = { speaker = 8; name = "af_river"; }; }`;
`textprep.clean(text: str) -> str`, `textprep.chunks(text: str) -> list[str]`
(first chunk cut at the first clause when the first sentence is > 12 words;
no chunk > 400 chars).

- [ ] Tests: markdown markers dropped; fenced code → "Code block."; URL →
  its domain; hard-wrapped lines joined; first chunk short; long run split
  under 400; empty/whitespace → `[]`.
- [ ] Implement; `python3 -m unittest discover -s modules/nixos/features/speak-selection/tests` passes.
- [ ] Commit.

### Task 2: the `speak-selection` tool + feature

**Files:** create `modules/nixos/features/speak-selection/speak-selection.py`,
`.../tests/test_control.py`, `modules/nixos/features/speak-selection.nix`;
modify hazel and butternut `configuration.nix` imports.

**Consumes:** Task 1. **CLI:** `speak-selection [toggle|stop|pause]`
(default toggle); env `SPEAK_MODEL`, `SPEAK_SPEAKER`, `SPEAK_SPEED`,
`SPEAK_THREADS`; pidfile `$XDG_RUNTIME_DIR/speak-selection.pid` (process
group leader).

- [ ] Tests (control logic, no model): toggle with live pid → stops it;
  stale pid → removed and starts; pause toggles SIGSTOP/SIGCONT and a state
  file; stop while paused sends SIGCONT then SIGTERM; empty input → exit 0
  with notice.
- [ ] Implement: read primary then clipboard; synth thread → queue →
  writer to `pw-cat --playback --rate <sr> --channels 1 --format f32 -`;
  replaceable notification.
- [ ] Feature: `preferences.speak-selection.{speed,threads}`; package via
  `writers.writePython3Bin`; launcher entry; keys; `checks.speak-selection`.
- [ ] `just check`; run on butternut against a sample text; commit.

### Task 3: phone hand-off

- [ ] Phone spike steps (k2-fsa Kokoro engine APK → VoxSherpa → custom)
  with the acceptance check, in the PR body for the user.
