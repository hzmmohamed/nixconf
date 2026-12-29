# Dictation on hazel: UX audit

2026-12-29 · audit only, nothing changed · code at `4bcba8ff`, hazel at `cadd2923`

Recording is quick and nothing you say is lost once a draft exists. Stopping, waiting and delivery are weak: a slow server locks you out, and text goes to whichever window has focus at the end.

Method: hazel's live session, logs and settings over SSH (read-only); real binaries in a headless Sway at hazel's resolution, with a fake mic and server.

## Fix order (high)

1. Leave a slow server for the local engine.
2. Cancel and press work while transcribing.
3. Hold off the idle lock during a session.
4. Paste only into the starting window; else copy and say so.
5. "Copy text" tells the truth on a running draft.
6. A way back to the last text when a paste misses.
7. Transcribe never overwrites a file.

## Waiting

The worst part today: one slow server blocks everything, with no way out.

- **high** · A slow server never triggers the fast local engine: 14+ minutes instead of about 20 s

  Seen live. Whisper large runs on butternut's CPU ("no GPU found"), about 20-40 s per segment. Fallback happens only on an error or a 120 s timeout. Hazel's own logs: 22.7 s of audio in 1.7 s.

  Where: dictate-stream.py Backends.transcribe / reachable.

  Fix: time each segment; when the server is slower than speech, move to the local engine. Make the server report itself down when it has no GPU.

- **high** · While transcribing, Mod4+d and cancel do nothing and say nothing

  Reproduced. dictate.sh ignores press in this state, and cancel exits 0 unless recording. The bar click is the same cancel.

  Fix: cancel works here too and keeps the draft; press starts a new session, or says why it cannot.

- **medium** · The panel says "butternut GPU" although no GPU is in use

  The label is fixed text: host name + " GPU" (Backends.label).

  Fix: show the host, and the measured speed when it is slow.

- **medium** · The waiting panel looks frozen: no time left, no key to leave

  It updates only when a segment finishes, and the grey timer then jumps by the waiting time, mixing recording and waiting.

  Fix: keep the recording length, add "about 2 min left" and the cancel key.

- **ok** · Segments are transcribed while you speak, so a healthy server leaves little to wait for

## Delivery

The text can miss its target, and the feature cannot tell.

- **high** · Text is pasted into the window focused at the end, not where you started

  Reproduced: started in window A, moved to B, the paste key went to B. The start window is known (its app is stored in the draft) but never compared. Pollen on the phone already types only into the starting field.

  Fix: remember the window; if focus moved, copy instead and say so.

- **high** · "Delivered" is recorded without knowing the paste worked

  In the sandbox a terminal in raw mode got only a control byte, no text, yet the draft said "pasted" and the old clipboard was put back. The text is then only in Dictation drafts.

  Fix: offer "Paste last dictation", or leave the text on the clipboard for a while.

- **high** · "Copy text" on a running draft reports success but copies nothing

  Reproduced: recover skips the running draft and exits 0, so the menu says "Copied the draft's text". Retranscribe takes the same path.

  Fix: exit non-zero when nothing was delivered; copy what is ready so far.

- **medium** · VSCodium's built-in terminal gets Ctrl+V, not the terminal paste key

  From the code, not tested: the paste key is picked by app name, and codium counts as an editor.

- **low** · The clipboard is restored in one format only; rich text comes back plain

  save_clipboard keeps plain text, else the first type.

## Start & stop

Capture starts fast; the key and its limits hide surprises.

- **high** · The screen locks after 5 min without keys, even mid-dictation

  From the config, not triggered: swayidle locks at 300 s and dictation does not hold it off. The panel only suggests stopping at 6 min. Mod4+d is not bound with --locked, so the session cannot be stopped from the lock screen.

  Fix: hold off the idle lock (caffeine pid) during a session.

- **medium** · Pressing the mic key while holding Mod4+d leaves it recording

  Reproduced in Sway 1.12: another key pressed during the hold drops the release binding, so letting go no longer stops it.

- **medium** · A very short hold vanishes without a trace

  Reproduced at 0.35 s: the stop signal arrives before the session listens for it. No draft, no message; 0.5 s and longer survived. The window depends on start-up time.

  Fix: block the signals from the first line, handle them once ready.

- **medium** · Thinking for 10 s before speaking ends the session and blames the mic

  Reproduced with a working mic. The error stays until dismissed. The phone allows 20 s and counts down the last 5.

- **medium** · A forgotten session keeps recording for up to 30 min, then pastes it all

  After the first word, room noise never stops it; only exact digital silence does.

  Fix: ask after about 60 s without speech.

- **medium** · Clicking the bar icon cancels, though its tooltip talks about stopping

  on-click runs dictate cancel. The recording is kept 7 days.

- **ok** · Capture began 0.22 s after the key in the live session

## Panel & notices

Calm and legible, but it leaves out what you need to act.

- **medium** · The panel never shows how to stop or cancel, or whether it is latched

  The "press again to stop" notice appears only when the panel is off. The one key shown is the mic key.

- **medium** · Warnings look like ordinary status text

  "sends silence" has the same small grey style as "Draft saved". "2 failed" pushes the start of the line out of view.

- **medium** · Keys read "Mod4+Mod1+M"; your keyboard says Super+Alt+M

  The Keyboard Shortcuts entry already translates them.

- **medium** · Notifications and the panel share the top-right corner

  From the config of both, not observed together. Errors stay until dismissed, so they can cover the panel.

- **low** · "DeepFilter Noise Cancelling Source ← ..." is cut off and pushes the mic key out
- **low** · No sound on start, stop or done, so you must look at the panel
- **low** · The panel knows when speech is heard but does not show it

  `speech` is sent and never drawn; the meter moves for noise as well.

- **ok** · Text contrast is fine: grey 6.6:1, amber 10.5:1; light mode renders cleanly

## Mic & language

Mic choice works, but hazel is not in the state you set up.

- **medium** · Noise cancelling is missing on hazel today; recordings use the raw mic

  No DeepFilter source exists since this boot, though it is the configured default. Its mute-sync service has restarted over 6,500 times. Nothing tells you. Cause not investigated.

- **medium** · Every session warns that your chosen headset is not connected

  The headset was saved as the mic on 13 Dec and is not connected.

  Fix: say it once per disconnect.

- **medium** · Automatic picks the newest headset, whose mic is known to be silent on hazel

  Known Bluetooth fault (mic-switch design). You chose no automatic fallback, so: a host option to leave headsets out of Automatic.

- **medium** · Language is fixed at the start by the keyboard layout

  No way to choose Arabic otherwise, or to mix Arabic and English, and no hint that the layout decides.

- **ok** · Mic switching during a latched session has its own key and tests

## Drafts & files

A strong safety net, buried in a flat menu.

- **high** · "Transcribe" overwrites an existing .txt with the same name

  Reproduced: meeting.opus next to my own meeting.txt; the notes were replaced, exit 0.

  Fix: write "meeting (transcript).txt" when the name is taken.

- **medium** · Dictated text is kept forever in plain daily files

  Audio goes after 7 days; 14 journal files since 17 Nov remain on hazel, readable only by you.

- **medium** · Getting back a missed text takes launcher, list, draft, action

  Mic, mode and tier sit below every draft. No "Paste last dictation" entry.

- **low** · "Next dictation: work / personal" does not say what it changes
- **low** · Undelivered drafts are announced again at every session start
- **low** · The hourly lab matching on hazel found 0 matches in every run I saw

  No agent sessions on hazel in the last 3 days, so there is nothing to match.

- **ok** · Audio reaches disk every 2 s; failed and cancelled drafts can be recovered
