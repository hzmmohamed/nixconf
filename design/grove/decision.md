# Grove UI: decision (round 1, 2026-11-29)

Reference page: `design/grove/grove.html` (layout, spacing, copy). The user
agreed with every recommendation on the page.

## Chosen

| Area | Pick | In one line |
|---|---|---|
| Record screen | **B Tape** | Centred timer, rolling waveform (newest bars in ink), 96 dp Stop in the bottom third, mic-route chip; "Mark" button included |
| Wrap-up | **A One sheet** | "Saved · 3:24", mood scale, words, "About when?" chips, one Done; Discard only for very short recordings |
| Home | **A Journal** | Week strip, day-grouped list, Record + Write bar at the bottom, Search and Settings in the top bar, no bottom navigation |
| Entry | **B Docked player** | Transcript (or the waveform before transcripts) fills the screen; player docked at the bottom; Hide in the overflow |
| Write | Editor (only direction) | Full screen, Save in the top bar, inline "Discard this entry?", the same wrap-up after Save |
| Settings | Grouped list (only direction) | Reminders · Capture · Privacy · Sync · Data; recovery key, mood words, sync and hidden entries one level down |
| Tile / widget / notifications | As drawn | Tile subtitle + tap-to-stop, chronometer notification with content intent, 1×1 and 2×1 widget |
| D1 colour source | **a** repo palette | `palettes.catppuccin` roles; "Follow wallpaper" later as an opt-in onto the same roles |
| D2 mood scale | **a** ink bars, no numbers | Five cells, bar height 1–5, end labels "low" … "good"; stored as 1–5 |
| D3 mood words | **a** defaults + your own | calm, heavy, restless, light, tired, grateful; add/remove/reorder, Arabic welcome |
| D4 discard | **a** under ~5 s, before first sync | Otherwise Hide only |
| D5 widget | **a** both | One resizable widget: 1×1 Record, 2×1 Record + Diary |
| D6 icon | **A** Three trees | Two outlined `fg` trees, one taller ink canopy, ground line |
| D7 excerpts | **a** one line | Typed text now, transcripts later; after unlock, under FLAG_SECURE |
| D8 ink | **a** green | Grove draws "Saved" in ink and uses no separate success colour |

## Taken from other variants

- Entry A's meta chips (mood, mic route, Edit) sit above the transcript in B.
- Home's "Later" pieces (weekly review banner, "a year ago today" card,
  cloud glyph only when something waits, Ask with sources) are the agreed
  places for D1–D3 milestone features.

## Rejected

- Record A Still: a level line is too quiet to prove the mic is hearing you.
- Wrap-up B Compact: hides words and day behind rows; one more tap.
- Home B Today: two screens and a bottom nav before there are destinations.
- Home C Calendar: good for "when did I…", poor for reading a run of days.
- Entry A Player on top: the player scrolls away from the thumb once the
  transcript is long.
- Icon B Sprout: says "plant app" more than "diary"; icon C Rings: reads
  as a target.
- Ink teal / lavender: green matches the name and the icon; lavender would
  make Grove and Pollen look alike.

## Open (for the builder, not the user)

- Mark (Record B) needs a place in the entry data: a list of offsets in the
  entry's metadata record. Shown on the Entry waveform/transcript as ticks.
- Exact waveform history length and decay on the record screen.
- Whether the wrap-up's Discard threshold is 5 s or 3 s (tune on device).

Spec: `docs/plans/2026-11-29-grove-design-system.md`.
Plan: `docs/plans/2026-11-29-grove-ui-plan.md`.
