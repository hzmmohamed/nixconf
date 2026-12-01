# Grove pause, resume and quiet recording: decision (2026-12-01)

Reference page: `design/grove-pause/grove-pause.html` (layout, spacing, copy),
direction **A**. Plan: `docs/superpowers/plans/2026-12-01-grove-pause-quiet.md`
(Task 7 builds against this).

## Chosen: A Same places, with Resume in the centre

| Area | Pick | In one line |
|---|---|---|
| Record screen, recording | A | Pause takes Cancel's old slot beside the 96 dp Stop; Cancel moves to an ✕ in the top line; Mark as today |
| Record screen, paused | **changed from A** | **Resume takes the big centre button** (ink); **Stop moves to Pause's old slot**; Mark goes grey. Cancel stays the ✕ with the inline confirm |
| Chips | A | Labelled row under the top line: Quiet on/off, Airplane, Wi-Fi, on the record, Write and paper screens |
| Quiet not available | A | A quiet "not silenced" chip; recording works as before |
| User's own DND on | A | A "Your DND" chip; Grove doesn't touch it |
| Do Not Disturb access | **user's answer** | Asked **the first time you start capturing, just before recording begins**. If declined, show the "not silenced" chip and record anyway |
| Home | A | The paused entry is an inked row in Today with its own Resume |
| Resume-or-new prompt | A | "Resume the paused entry, or save it and start new?" |
| Paused notification | shared | "Diary paused · m:ss" with Resume / Stop; reason-specific copy (you, mic taken, crash) |
| After a crash | **user's answer** | **"Paused" with no length** until unlock; Resume/Stop ask for the device unlock first. No plaintext length hint |
| Mic taken | **user's answer** | The message **names the app** when Android can tell; otherwise "another app" |
| Pause markers | A | A gap with a dashed line on the entry's waveform and scrubber |
| Settings | shared | Settings · Capture gets the "Quiet while capturing" switch |

## Taken from other variants

- B's big-centre Resume while paused (Stop moves to Pause's slot instead of staying in the centre).

## Rejected

- B Pause in the middle: re-learning the Stop position while recording; icon-only chips need explaining.
- C A resting page: the most work (about 3 days), and a separate paused page moves every control.

## Open questions

- None from the user. On-phone checks are listed in the PR.
