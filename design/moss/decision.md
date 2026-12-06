# Moss launcher: decision (2026-12-06)

Reference page: `design/moss/moss.html` (round 2). Picked by the user:
`1D 2B 3A 4A 5A` (5A by default: the round-2 question said teal unless named).
Scope, from the conversation: every hint and command on the idea list, drawn
gestures, one search box for apps, hosts and commands. Phone: Xiaomi on HyperOS.

## Decisions

1. **1D Quiet page + day clock.** Home shows the hint stack (end edge), six
   favourite names, and the type box at the bottom; a tap on the box or a swipe up
   from the middle opens the keyboard. A small clock (time + short date) sits at
   the top start only during set hours (setting; default 9 to 17 on workdays, the
   user picks the days). Function first: the clock never takes gesture room.
   - *Rejected:* 1A (same, no clock: the user wanted the time during the day),
     1B Prompt (keyboard covers the gesture area), 1C Clock page (big clock all
     day pushes hints down and repeats the status bar).
2. **2B Edge stack.** One hint per line against the end edge, like the desktop's
   right-edge bar; hue-fixed text (warning, error), muted when merely informative.
   - *Rejected:* 2A (same edge as the app names), 2C (one line reflows).
3. **3A Pull-down sheet.** A pull down from mid-screen opens a sheet with every
   host (wildflower, butternut, peacelily, maple, hazel, fern), fine ones too,
   with "checked HH:MM"; tapping a host gives ssh and its pages. Typing a host
   name may later show the same card (3B's idea, cheap to add).
4. **4A Drawn shapes.** Draw a letter or shape mid-screen; each shape is
   recorded in settings (drawn twice) and bound to an app or any search command.
   The recognised name shows as a short inverse plate.
   - *Rejected:* 4B Hold and slide (eight fixed slots, positions to learn).
5. **5A Teal ink.** Caret, focused ring, matched letters, gesture trail.
   - *Rejected:* 5B Grove's green (blurs which app is open), 5C none (caret and
     matches lose their cue).

## Tokens to add to the app

From `design/_kit/paper.css` (NEW): `--ink-teal` (Catppuccin teal, light
`#097277` stepped for contrast, dark `#94e2d5`) as Moss's ink, generated into
Moss's own palette by `phone-design`; components hint, favourite, prompt,
gesture trail.

## Open

- HyperOS turns off full-screen gesture navigation while a third-party launcher
  is the default home app (see the design doc); how to live with that is being
  decided with the user.
- Agents-waiting hint and the quota verdict need small additions on the hosts.
