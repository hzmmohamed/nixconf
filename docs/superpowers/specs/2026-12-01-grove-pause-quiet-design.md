# Grove: pause, resume and quiet recording (design, DRAFT 2026-12-01)

Status: **draft**. The approach (§4) and the open questions (§7) are still
the user's to settle. Builds on the Grove app (`apps/phone/grove/`) after
the paper-entries work (`2026-12-01-grove-paper-entries-design.md`).

## 1. Intent

Recording a diary entry is time for the user alone. Two things break it
today:

- **Interruptions leave a broken entry.** Someone at the door, something
  urgent: today the only options are to stop (an entry cut mid-thought,
  kept forever) or cancel. The user wants to **pause, then come back and
  finish the same entry**, minutes or hours later. They can still choose
  to stop or cancel at any point.
- **The phone can interrupt.** The user wants no calls and no
  notifications while recording, with **nobody** able to get through. Being
  fully offline (airplane mode, Wi-Fi off) should be possible, but it's
  optional: sometimes they need to look something up.

## 2. What Android allows

| Want | Possible? | How |
|---|---|---|
| Silence calls and notifications | **Yes** | Grove's own Do Not Disturb mode (`AutomaticZenRule` + `setAutomaticZenRuleState`, API 29+; Grove's minSdk is 31). The user grants "Do Not Disturb access" once. On Android 15+ it shows up as a "Diary" mode in the phone's Modes settings. |
| Airplane mode on/off | **No** | Regular apps lost this in Android 4.2. Grove can read the state and open the switch. |
| Wi-Fi on/off | **No** | Read-only since Android 10. Grove can open the Wi-Fi panel (`Settings.Panel.ACTION_WIFI`). |

Already there: the record screen has **Cancel** (it asks first, then deletes
the recording), added 2026-11-29. Builds older than that don't have it.

## 3. Goals, non-goals, anti-goals

Goals
1. **Pause** on the record screen and in the recording notification. It
   releases the microphone and ends quiet mode.
2. **Resume** continues the same entry. This works after minutes or hours,
   and after Android closes Grove in between. Home and the notification
   show "1 entry paused · 4:12", tap to resume.
3. From paused: **Stop** (save, go to the wrap-up) or **Cancel** (asks
   first, deletes).
4. **Quiet mode** while recording: no calls (no exceptions, including
   repeat callers and starred contacts) and no notification sound,
   vibration or pop-up from any app. Alarms still sound *(proposal, §7)*.
5. When recording pauses, stops, is cancelled or crashes, the phone goes
   back exactly to how it was.
6. **Offline chips** on the record screen: airplane and Wi-Fi state, each a
   tap away from its switch.

Non-goals
- Switching airplane mode or Wi-Fi programmatically (not possible, §2).
- Blocking apps or the browser. Quiet mode silences them, it doesn't lock
  them.

Anti-goals
- **The phone stuck in silence** after a crash or a killed app. The worst
  possible bug, so it gets its own failsafe and tests.
- Quiet mode overriding a Do Not Disturb the user had already turned on
  themselves.
- Pausing costs data: what was said before the pause is on disk, sealed,
  as it is today.

## 4. Approaches to pause and resume (to pick)

While Grove's process stays alive, both approaches keep recording into the
same open audio file, with the file key in memory. They differ in what
happens when Android closes Grove while the entry is paused: the
recording's file key is gone, and normally only the fingerprint-locked
device key can recover it.

**A. Keep a resume key while paused** *(recommendation)*
When pausing, Grove wraps the entry's audio file key with an extra Android
Keystore key that needs no fingerprint, is device-bound and can't be
exported. On resume, it unwraps it and keeps appending frames to the same
`audio.pdy`. The resume key is deleted on stop or cancel.
- For: one audio file, so playback, transcription, export, recovery and
  the brain protocol all stay unchanged. The brain already accepts audio
  that grows.
- Against: while an entry is paused, Grove can decrypt that entry's audio
  without a fingerprint. Today capture deliberately needs only public keys.
  The exposure is limited to paused entries and to code running as Grove
  on this phone.

**B. A new audio segment per resume**
A resume after Grove was closed starts `audio-2.pdy` with a fresh key,
needing only public keys.
- For: keeps the rule that recording never needs anything secret.
- Against: everything that reads audio has to learn about segments: the
  player, the waveform, transcription, `diary_recover.py`, export and a new
  upload route in the brain protocol. Roughly three times the work.

Either way, the entry stores where each pause happened, so playback can
show a small marker there.

## 5. Behaviour (common to both)

- **Entry state:** `State` gains `Paused`. Paused entries are listed, never
  shown as Interrupted, and not transcribed until stopped. The brain
  already waits for a non-`Recording` state, so it needs to treat `Paused`
  the same way.
- **One paused entry at a time** *(proposal, §7)*: starting a new recording
  while one is paused asks "Resume the paused entry, or save it and start
  new?".
- **The quiet mode failsafe:** quiet mode ends in `DiaryService`'s teardown
  paths. In addition, any Grove start (app, service, boot receiver)
  deactivates the rule if no recording is live. The rule's own
  configuration lets the user end it from the system DND tile too.
- **Respect the user's own DND:** if the phone is already in DND when
  recording starts, Grove doesn't touch it, so ending the recording can't
  turn the user's own DND off.
- **Permission:** first use opens Android's "Do Not Disturb access" screen.
  If the user declines, recording works as today and the record screen
  shows a quiet "not silenced" chip. A Settings switch turns quiet mode off
  entirely.

## 6. Constraints

- Grove's rules apply: no plaintext at rest, sealed files, and pure logic
  under JVM tests (`nix run .#phone-app -- test`).
- Recording keeps its foreground service. While paused, the service drops
  the microphone; whether it stays in the foreground or stops is the
  builder's call, given that a paused entry must survive the process dying.
- Approach A adds a Keystore key alias per paused entry. B adds a protocol
  change in `modules/packages/diary-brain` and its doc.

## 7. Open questions (the user's)

1. **Approach A or B** (§4).
2. **Alarms during quiet mode:** let them ring (proposal: you set them
   yourself, nobody reaches you through them), or mute them too?
3. **How long can an entry stay paused?** Forever until you act, or saved
   automatically after some time (for example the next morning)?
4. **What pauses it?** Only your tap, or also automatically when another
   app takes the microphone (you start a call yourself, a voice note in
   another app)? Today that cuts the recording off as Interrupted.
5. **Crashes:** an entry cut off by a crash or a killed app is
   "Interrupted" today. Should it become a paused entry you can resume?
6. **More than one paused entry:** is one at a time right?
7. **Offline reminder:** chips on the record screen (no extra tap), or a
   short "go offline?" step before recording starts? The step costs a tap
   every time, while the chips cost nothing but are easy to ignore.
8. **Typed and paper entries:** quiet mode while writing or reading in a
   paper entry too, or only for spoken recordings?

## 8. Left to the builder

The exact strings and chip visuals (mockups first, `ui-mockups`), the
`AutomaticZenRule` details (owner component, configuration activity), and
how the pause markers are drawn on the waveform.
