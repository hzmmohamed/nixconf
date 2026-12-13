# Dictation mic switch: implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Mod4+m switches dictation to the next mic: live during a session (no recorder restart), saved for the next sessions.

**Architecture:** `dictate-stream input --next` picks the next entry of `list_inputs`, saves it as the preferred input, and, when a session is recording, retargets the session's `pw-record` stream with `pw-metadata <node> target.object <name>` and drops a `switch` file in the state dir. The session's record loop (wakes ≥ 1/s) picks the file up, updates its mic and resets silence tracking. The panel shows the key hint.

**Tech Stack:** Python 3 stdlib (dictate-stream.py), GTK4 overlay, bash wrapper (dictate.sh), Nix (dictation.nix, home-manager Sway keybindings), PipeWire `pw-dump`/`pw-metadata`.

**Spec:** `docs/plans/2026-12-13-dictation-mic-switch-design.md`

## Global Constraints

- Key option: `preferences.dictation.micKey`, type `nullOr str`, default `"Mod4+m"`; `null` disables the binding. Bound to `dictate input next`.
- Panel mic line: `Mic: <label>   <Key> ⇄` (key shown as in the option, `Mod4+M` style is fine: upper-case the last part).
- Silence warning copy (panel): `"<mic> sends silence. <Key>: next mic"`; notification: `"No sound from <mic>. Press <Key> for the next mic."`.
- Outside a session, notice copy: `"Next dictation: <label>"`.
- No automatic fallback. No change to which mic a session starts on, other than the saved choice.
- Tests are stdlib `unittest` in `modules/nixos/features/dictation/tests/`, run by `nix build -L .#checks.x86_64-linux.dictation-capture`; fixtures use invented device names (public repo).
- Work on a worktree branch; commit per task; `just check` (or its raw commands) before the PR; PR body carries `nix run .#fleet -- affects` output.

## Review Focus

1. Session started on the *default source* (`INPUT["name"] is None`): `input --next` must still find the stream by recorder pid and move it; the next entry is computed from the default source's name.
2. Mod4+m pressed twice quickly: the second switch file overwrites the first; the session ends on the last one (test: write twice, `read_switch` returns the second).
3. Recorder stream not found (session just ending, pw-dump race): the choice is still saved, no traceback, exit 0, message says it applies next session.
4. Only one input connected: `next_input` returns that same input (no crash, no `None`).
5. Silence on any mic kind, not only headsets (DeepFilter fed by a dead headset also gives zeros): the warning must fire for `kind == "mic"` too.

---

### Task 1: cycle, save, and move the live stream (`input --next`)

**Files:**
- Modify: `modules/nixos/features/dictation/dictate-stream.py` (input section near `list_inputs`/`resolve_input`; `cmd_input`; arg parser at `sub.add_parser("input")`)
- Test: `modules/nixos/features/dictation/tests/test_capture.py` (class `Inputs`, already has `_node`/`_link` fixtures)

**Interfaces:**
- Produces:
  - `next_input(inputs: list[dict], current: str | None) -> dict`: the entry after the one whose `name == current`, wrapping; first entry when `current` is unknown/None. Raises nothing for a one-element list.
  - `recorder_node(objs: list, pid: int) -> int | None`: id of the `Stream/Input/Audio` node whose props `application.process.id` equals `str(pid)` (PipeWire stores it as a string).
  - `SWITCH_FILE = os.path.join(STATE_DIR, "switch")`, `RECORDER_PID_FILE = os.path.join(STATE_DIR, "recorder.pid")`.
  - `write_switch(inp: dict) -> None` (atomic write of `{"name","label","kind"}` JSON) and `read_switch() -> dict | None` (reads and unlinks; None when absent or unparsable).
  - CLI: `dictate-stream input --next` prints the new label; exit 0.

- [ ] **Step 1: failing tests** in `Inputs`:
  - `test_next_input_cycles_and_wraps`: inputs `[a, b, c]` → `next_input(..., "a")["name"] == "b"`, `next_input(..., "c")["name"] == "a"`.
  - `test_next_input_unknown_current_is_first`: `next_input(..., None)["name"] == "a"`, `next_input(..., "gone")["name"] == "a"`.
  - `test_next_input_single`: `next_input([a], "a")["name"] == "a"`.
  - `test_recorder_node_by_pid`: a `Stream/Input/Audio` node with `application.process.id: "4242"` id 50, another with `"1"` → `recorder_node(objs, 4242) == 50`, `recorder_node(objs, 7) is None`.
  - `test_switch_file_last_wins`: point `ds.SWITCH_FILE` at a temp path; `write_switch(x)`, `write_switch(y)`; `read_switch() == y`; `read_switch() is None`.
- [ ] **Step 2:** run `nix build -L .#checks.x86_64-linux.dictation-capture` (needs `git add -N` on new files); expect the five new tests to fail (AttributeError).
- [ ] **Step 3:** implement the four functions and constants above.
- [ ] **Step 4:** `cmd_input` `--next` branch: `objs = pw_dump()`; `inputs, default = list_inputs(objs)`; current = `read` of a running session's input name if `RECORDER_PID_FILE` exists and that pid is alive, else `resolve_input(objs, preferred_input())["name"] or default`; `nxt = next_input(...)`; save via the same path as `--set` (`atomic_write(INPUT_FILE, ...)`); if the recorder pid is alive and `recorder_node` finds the node: run `pw-metadata <id> target.object <nxt["name"]>` (binary from `CFG["bin"]`; add `"pw-metadata"` there and in dictation.nix's bin map next to `pw-dump`), then `write_switch(nxt)`; else `notify(f"Next dictation: {label}", "low", 3000)`. Print `nxt["label"]`. To know the session's current mic, the session also writes its live input name: reuse `write_switch`'s JSON shape in `STATE_DIR/input.json` (Task 2 writes it). If it's missing, use the resolve path.
- [ ] **Step 5:** tests pass (`dictation-capture` check: `Ran N tests … OK`).
- [ ] **Step 6:** commit `dictate: input --next cycles the mic and moves a live session`.

### Task 2: the session follows a switch, and the silence warning names the key

**Files:**
- Modify: `modules/nixos/features/dictation/dictate-stream.py` (record path: `start_recorder` call at module top for `record`, session loop around `heard`/`sess.warning`, `draft.save(input=mic)`)
- Test: `modules/nixos/features/dictation/tests/test_capture.py`

**Interfaces:**
- Consumes: `read_switch()`, `RECORDER_PID_FILE` (Task 1).
- Produces: `STATE_DIR/recorder.pid` and `STATE_DIR/input.json` (`{"name","label","kind"}`) written at record start, removed at session end; `CFG["mic_key"]` (str or None, from Task 3's config) used in copy; `silence_warning(mic: str, key: str | None) -> tuple[str, str]` returning (panel text, notification text).

- [ ] **Step 1: failing tests:**
  - `test_silence_warning_names_key`: `silence_warning("Earbuds", "Mod4+m") == ("Earbuds sends silence. Mod4+M: next mic", "No sound from Earbuds. Press Mod4+M for the next mic.")`.
  - `test_silence_warning_without_key`: key `None` → panel `"Earbuds sends silence. Pick another mic in “Dictation drafts” → Microphone."`, notification the same sentence prefixed by `"No sound from Earbuds. "`.
- [ ] **Step 2:** run the check; the two fail.
- [ ] **Step 3:** implement `silence_warning` (key display: last `+`-part upper-cased, e.g. `Mod4+m` → `Mod4+M`). Replace the current "busy with another device?" warning and notification with it. Track `heard` for every kind (`heard = False` regardless of `INPUT["kind"]`).
- [ ] **Step 4:** at record start write `recorder.pid` (`RECORDER.pid`) and `input.json` (`INPUT`'s `name` or the default source name, `label`, `kind`); remove both where the session ends (same place the state is set to a terminal state).
- [ ] **Step 5:** in the record loop, once per iteration (also in the `not ready` branch): `sw = read_switch()`; if set: `mic = sw["label"]`, update `INPUT`, `sess.input = mic`, `draft.save(input=mic)` (the draft names the last mic), rewrite `input.json`, `write_input(mic)`, reset `heard = False`, `started = now`, `last_sound = now`, clear `sess.warning`. `speech_seen` is kept.
- [ ] **Step 6:** tests pass; commit `dictate: follow a mic switch mid-session; silence warning names the key`.

### Task 3: key binding, config, panel hint, docs

**Files:**
- Modify: `modules/nixos/features/dictation.nix` (options next to `modeKey`; the JSON config the script reads; the `bin` map; Sway `keybindings` block with `modeKey`; header comment lines 3–10)
- Modify: `modules/nixos/features/dictation/dictate.sh` (`input)` case)
- Modify: `modules/nixos/features/dictation/dictate-overlay.py` (`update`, mic line; `DEMO`)

**Interfaces:**
- Consumes: `dictate-stream input --next` (Task 1); `CFG["mic_key"]` (Task 2).
- Produces: overlay message field `mic_key` (str or absent), sent by the session alongside `input`.

- [ ] **Step 1:** option `micKey` (constraints above) and `mic_key` in the generated config; Sway binding `${cfg.micKey} = "exec ${exe} input next";` under `lib.optionalAttrs (cfg.micKey != null)`, inside the same `mkOptionDefault` block as `modeKey`.
- [ ] **Step 2:** `dictate.sh`: `input next` → `exec "$cfg_stream" input --next` (before the existing `--set` branch).
- [ ] **Step 3:** session sends `"mic_key": CFG.get("mic_key")` in the overlay message; overlay mic line `Mic: <input>   <Key> ⇄` when `mic_key` is set, else as today. Add `"mic_key": "Mod4+m"` to `DEMO`.
- [ ] **Step 4:** header comment in dictation.nix: add `Mod4+m  next mic (live in a session, kept for the next ones)` under the key list.
- [ ] **Step 5:** verify: `just fmt`, `just lint`, `just eval hazel` and `just eval butternut` OK; `nix build -L .#checks.x86_64-linux.dictation-capture` OK; `nix eval .#nixosConfigurations.hazel.config.home-manager.users.<user>.wayland.windowManager.sway.config.keybindings --json | jq 'to_entries[] | select(.value|test("input next"))'` shows `Mod4+m`.
- [ ] **Step 6:** commit `dictation: Mod4+m switches the mic; panel shows the key`.

### Task 4: finish

- [ ] `just check` passes; `nix run .#fleet -- affects` → `Affects:` line in the PR body.
- [ ] `agent-push`; `gh pr create` titled `dictation: Mod4+m switches the mic (live)`, body: what/why (link both docs), how verified, the manual test for the user on hazel: start Mod4+d with the earbuds, see the silence warning, press Mod4+m until `Mic: DeepFilter … ← Built-in digital microphone`, speak, stop; text arrives; earbuds back on A2DP (`pactl list cards | grep "Active Profile"`).
