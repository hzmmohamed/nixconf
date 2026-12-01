# Grove paper entries and photos: decision (2026-12-01)

Reference page: `design/grove-paper/grove-paper.html` (layout, spacing, copy),
direction **A**. Plan: `docs/superpowers/plans/2026-12-01-grove-paper-entries.md`
(Tasks 9–10 build against this).

## Chosen: A Guided steps, plus C's "Save, next"

| Area | Pick | In one line |
|---|---|---|
| Entry point | A | A third "Paper" capture action on Home, next to Record and Write (Home only) |
| Camera | A | In-app camera, always dark; a tray of shots with retake, remove and drag to reorder |
| Read aloud | A | The normal B Tape record screen, unchanged (waveform, Mark, Stop) |
| Written on | A + **C "Save, next"** | "When was it written?": precision chips (day / month / season / year) over wheels and a guess switch, pre-filled from the previous entry. When the date is unchanged from the previous entry, a single **"Save, next"** tap saves and goes straight to the next entry's camera; otherwise Save leads to the Saved screen |
| Saved | A | "Saved" header with **Next entry** or **Done**; no mood step |
| Entry screen | A | Photo strip above the transcript; full-screen viewer with pinch-zoom; "Add photo" (camera or gallery); paper header "Written ~Spring 2019" with a quiet "read in 1 Dec 2026"; "Change written-on" for paper entries |
| Home | A | Period groups as plain headers ("~Spring 2019 · 3 entries"); "Needs a date" group at the top; today's compact "N paper entries read in" row |
| Guesses | shared rule | Always "~" plus a dashed underline; a known date is plain text. This applies to day-precision guesses too: a guessed day must not look like a known day header |

## Taken from other variants

- C's one-tap "Save, next" on the written-on step, used when the date matches the previous entry's.

## Rejected

- B One page sheet: everything on one sheet gets crowded, and the scrollable timeline is slower than wheels for a known date.
- C Camera session as a whole: the most code (about 5 days), and reading over a frozen viewfinder hides the record screen Grove already has.

## Open questions

- None blocking. How many years back the year wheel goes is left to the builder.
