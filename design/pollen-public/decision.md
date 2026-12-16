# Pollen for everyone: UX decisions (2026-12-16)

Review page: `pollen-public.html` (round 1). Picked by the user on 2026-12-16: **1B 2A 3A 4A**,
all as recommended. Implements the "UX" part of
`docs/plans/2026-12-16-pollen-keyboard-standalone-design.md`.

## 1. First run: 1B Checklist

One setup page, the privacy line on top ("transcribed on this phone, nothing is sent anywhere"),
four checklist rows and a Try it field:

1. Languages (switches; "23 more" opens the full v3 list; a line for languages only a server covers)
   → "Get the model · <size>".
2. Speech model: progress, MB, Wi-Fi only (mobile data as an explicit override); runs in a
   foreground worker, independent of the screen.
3. Switch the keyboard on (opens Android's keyboard list) — available while 2 runs.
4. Allow the microphone ("only while you dictate").

Try it: a field, enabled when all four are done. The state is derived (languages saved, model
ready, IME enabled, RECORD_AUDIO granted), never a stored step, so reopening resumes. After setup
the checklist becomes home's status line (decision 3).

Rejected: **1A Steps** — five screens, and the download either blocks "Next" or is left out of sight.

## 2. Keyboard before the model: 2A Wait

Mic greyed out; the status row says "Getting the speech model · 41%" with "Open Pollen"; the
settings strip shows the progress bar instead of chips. Waiting for Wi-Fi: "Speech model waits for
Wi-Fi · 41%" in warning text with "Use data". With a server configured, Auto uses it meanwhile.
Replaces today's "No profile: connect to the tailnet…" notice.

Rejected: **2B Record now** — words land minutes later, often after the field is gone; reads as broken.

## 3. Home: 3A One page

Title, a status card ("Ready · English · on this phone", Test), "Drafts · N" only when there are
drafts (row actions Copy / Retry, reason in the second line), then Settings rows opening sub-pages:
Languages and model · Your server (optional) · Dictation (mode, silence stop, segment length) ·
Privacy and about. Your server page: address, token, API (Detect / OpenAI-compatible /
whisper.cpp), Test with the answer time and detected API.

Rejected: **3B Tabs** — two near-empty tabs; a failed draft hides behind the other tab.

## 4. Look: 4A Linen, Pollen gold

The public app and its keyboard use Linen (`palettes.linen`) with Pollen's ink (`inks.pollen`,
"Pollen gold") instead of Material You dynamic colour. IBM Plex as the UI font. The panel's
surfaceContainer, chips and keys take the Linen roles; the mic is the ink.

Rejected: **4B Follows your phone** — contrast and look vary per phone maker; no recognisable Pollen.

## Open

- The exact generated colour file for the public repo: `nix run .#phone-design` gains a Pollen
  target (Linen + `inks.pollen`, light and dark), copied into `:keyboard`'s resources once.

## Tokens marked NEW (design/_kit/pollen.css)

Setup steps/checklist rows (`.steps`, `.check`), the progress bar (`.bar`), the tab bar (unused
after 3A). Everything else mirrors existing Pollen or paper components.
