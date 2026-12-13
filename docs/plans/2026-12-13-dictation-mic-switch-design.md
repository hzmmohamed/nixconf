# Dictation: switch the mic with one key (design)

2026-12-13 · small change · dictation feature only

## Why

On hazel, Mod4+d picked the soundcore earbuds (newest headset). Their mic
records only silence there: the AX201 controller doesn't deliver HFP audio
(mSBC: all-zero frames; CVSD: "corrupted SCO packet"; ruled out: phone
multipoint, USB autosuspend). The panel showed the right mic and a silence
warning, but the warning guessed the wrong cause ("busy with another
device?") and offered no way out except stopping, opening "Dictation
drafts" → Microphone, and starting again.

The user wants to see the mic and switch it themselves: no automatic
fallback.

## Goals

- **Mod4+m: next mic.** Cycles through `list_inputs` order (headsets
  first, then mics, as the picker lists them) after the current one.
  - In a live session: the running recorder moves to that mic, with no
    restart and no gap. What was recorded so far stays in the draft.
  - Always: saves the choice as the preferred input (same as `dictate
    input --set`), so the next session starts on it.
  - Outside a session: a short notice, "Next dictation: <label>".
- **Panel**: the mic line shows the key hint (`Mic: <label>   Mod4+M ⇄`).
  The silence warning names the fix instead of guessing a cause:
  "<mic> sends silence. Mod4+M: next mic".
- After a switch, the session's silence tracking starts over for the new
  mic (the 3 s warning, the `noSpeechSec` watchdog).

## Non-goals

- Automatic fallback when a mic is silent (the user picked manual).
- Fixing HFP on hazel's AX201 (user chose to leave it).
- Labelling DeepFilter's upstream mic outside dictation (pwvucontrol,
  waybar).

## Approaches (picked: move the live stream)

1. **Move the live stream** (picked). `dictate input next` finds the
   session's pw-record stream node (by the recorder's pid,
   `application.process.id` in `pw-dump`) and sets
   `pw-metadata <node> target.object <name>`; WirePlumber relinks it.
   No restart, no new PipeWire pieces. A headset left behind returns to
   A2DP by WirePlumber's autoswitch once nothing records from it.
2. Restart the recorder inside the session: under dictate-stream's
   control, but a ~0.2 s gap and changes to the recording loop.
3. New session per switch: least code, but one dictation becomes two
   drafts.

## How the session learns about a switch

The `input next` command writes the new input (`{name, label, kind}`) to
`$XDG_RUNTIME_DIR/dictate/switch`; the session's main loop (already waking
at least once a second) checks it, updates `INPUT`, the panel's mic line,
the draft's mic name, and resets the silence tracking. If the recorder
pid or its stream node isn't found, the command only saves the choice and
says so.

## Key

`preferences.dictation.micKey` (default `"Mod4+Mod1+m"`; `null` disables
it), bound to `dictate input next` like the existing mode key
(`Mod4+Mod1+d`).

Changed while building: Mod4+m turned out to be taken (sway.nix's
vim-style mark mode), so the user picked Mod4+Mod1+m. "Mod4+m"/"Mod4+M"
elsewhere in this doc and the plan means this key.

## Left to the builder

- Ordering edge cases (current mic not in the list → first entry).
- Tests: cycling order and the switch file round-trip in
  `dictation/tests`, against invented `pw-dump` fixtures.
