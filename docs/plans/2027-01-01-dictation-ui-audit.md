# Dictation: UI audit, second round

2027-01-01 · covers the interface as PR #141 leaves it (not deployed yet) ·
mockups: `design/dictation-panel/dictation-panel.html`

The first audit (2026-12-29) was about failures: lost text, lock-outs, wrong
windows. Those are fixed. What is left is how it reads and where it appears.

Method: the panel rendered from the real build in light and dark, the launcher
lists and notices read from the code. Hazel was unreachable, so nothing here
was observed on it.

## While you talk

- **high** · The panel covers the first lines of the window you work in.
  Top left was chosen to clear the notifications; it lands on the title and
  the first lines of the left-hand window, for the whole session, and clicks
  pass through it, so it cannot be moved or closed. → decision 1
- **high** · Nothing stands out. Up to five lines in the same 11 px grey:
  language, tier, computer, mic, a key, progress, two more keys. Only the
  timer and the warning differ.
- **medium** · "Draft saved · 3 of 4 parts transcribed" describes the
  machinery. It cannot tell you that the language or the mic is wrong. → 4
- **medium** · The level bar moves for noise as well as speech. The engine
  sends "speech heard" and the panel ignores it.
- **medium** · The panel changes height when a warning comes and pushes the
  keys down, so the line you were about to read moves.
- **low** · "EN · work · butternut" needs explaining: "work" means that Claude
  may analyse the text, "butternut" is the computer that transcribes.

## When it ends

- **high** · Success is silent. The panel vanishes, whether the paste landed
  or not. → 2
- **high** · Trouble appears in the opposite corner from the panel, without a
  button. Two notices tell you to run `dictate recover --latest --type`.
- **medium** · A session that stops by itself makes no sound; if you look
  elsewhere you go on talking to nobody. → 5

## Finding a text, changing a setting

- **high** · You cannot read a draft before choosing it: one line, cut off,
  after status, length and date. → 3
- **medium** · Settings, one-time choices and drafts share one flat list,
  under an entry called "Dictation drafts".
- **medium** · Drafts carry internals: "#a41c", "Interrupted", "batch".
- **medium** · No repair for a dictation made in the wrong language: "Retranscribe"
  keeps the language it was recorded with.
- **low** · "Next dictation: work" does not say what it changes.

## Good, keep

- Capture starts at once, and audio is on disk within 2 seconds.
- The keys that work now are always shown.
- Colours follow the desktop palette and its contrast contract in both modes.

## Fix whatever is picked

Fixed panel height, speech coloured in the level, no terminal commands in
notices, no draft ids or internal words in lists.

The dictation lab page is not covered: it had its own design round on
2026-12-06.
