# Dictation panel, ending and picker: decisions

Round 1, 2027-01-01. Page: `design/dictation-panel/dictation-panel.html`.
Audit: `docs/plans/2027-01-01-dictation-ui-audit.md`.

| # | Question | Pick | By |
|---|---|---|---|
| 1 | Where it shows itself while you talk | **1A Beside the bar** | owner |
| 2 | How you learn where the text went | **2A In place** | owner |
| 3 | Finding a text, changing a setting | **3A Dictation page** | owner |
| 4 | Recognised words while you talk, in batch mode too | **Yes, the last sentence** | owner |
| 5 | Sound | **5A Only when it stops by itself** | agent, not yet confirmed |

## What gets built

- **Panel**: 300 px, right edge, next to the bar's dictation icon. Timer,
  waveform (accent only where speech was recognised), the last words (two
  lines, newest kept), language and tier, the key that works now. Fixed size: a
  warning replaces the words. Mic and computer only when something is wrong
  with them; otherwise in the icon's tooltip.
- **Ending**: "Pasted into <app>" with the word count for 3 s. Trouble stays,
  with buttons: Paste here / Close; Try again / Paste the rest / Close. These
  replace the matching notices, and no notice names a terminal command.
- **Dictation page**: a vicinae extension like SharePoint's. Not pasted yet,
  last 7 days, then the settings; full text and facts beside the list. Enter
  pastes, Shift+Enter copies; more actions: play, transcribe again (also as another
  language), discard. No draft ids or internal words.
- **Sound**: one soft sound when a session stops without being asked to.

## Rejected

- 1B Strip: covers the top of the window; no room for words and a warning.
- 1C Icon only: too narrow to say what is wrong.
- 2B Notice with buttons: a paste that worked stays silent.
- 3B Plain commands: drafts stay unreadable before choosing.
- 5B Start, stop and pasted: three sounds each time, the first may be recorded.
- 5C Never: a dead mic goes unnoticed until you look up.

## Settled while building

- A click on the panel leaves the keyboard in the window (tried in Sway with a
  layer surface that never takes it), so Paste here pastes where you are.
- Copy is Shift+Enter, vicinae's own key for the second action: the search
  field keeps Ctrl+C.
- The page keeps two settings the frame did not show: when the text appears,
  and work or personal for the next dictation.
- A dead mic ends with Next mic as its button. Transcribing again never
  replaces a text with nothing.
- The words are visible in a shared screen: accepted with decision 4.

## NEW components

Waveform and buttons inside the panel (`design/_kit/kit.css`: `.wave`,
`.dict-actions`). No new colours, sizes or fonts.
