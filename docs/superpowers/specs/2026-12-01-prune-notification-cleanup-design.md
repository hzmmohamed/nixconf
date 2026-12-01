# Prune: bulk notification-category cleanup (design, 2026-12-01)

A new Android app in `apps/phone/` (`:prune`, `nixconf.prune`) for the first of
the user's notification pain points: promo spam from rarely used apps, fixed
today by crawling each app's notification categories (Android "channels") one
at a time, with the fear of switching off the useful ones.

Status: the user chose option A ("cleanup tool, built so a gatekeeper can be added")
and then asked for every other decision to be made without them, through to an
installable build. Calls the agent made are marked **(agent's call)**.

## Intent

- See every app's notification categories in one place, sorted into likely
  promos / not sure / useful, and silence or block many at once.
- Never fear breaking something: nothing is pre-selected, every change is
  recorded with its previous state, and can be undone one at a time or all at once.
- Attention management as the wider goal; this is the first, smallest piece.

### Goals (v1)

1. Read all apps' channels without root.
2. Sort them: on-phone keywords always; optionally peacelily's Qwen, sent only
   channel **metadata** (app label, package, channel id/name/description, group name).
3. Bulk actions: **Block** (importance NONE), **Silent** (importance LOW: still in
   the shade, no sound or vibration), **No buzz** (vibration off, sound kept: the
   per-category answer to pain point 2).
4. Undo / restore from a local change log.
5. Setup that a non-rooted Xiaomi (HyperOS 1, Android 14) can complete, with
   paste-ready ADB commands.

### Non-goals (v1)

- Reading or judging notification **contents** (the gatekeeper, option B).
- Mirroring to the computer (pain point 3), the global vibration switch, attn
  integration. Each is a later, separate piece.
- Watching for newly created channels in the background.

### Anti-goals

- Any notification content leaving the phone, or reaching a commercial model.
  Prune never reads notification contents at all in v1: its listener ignores posted
  notifications.
- Changes that silently revert or can't be undone.

## Feasibility (verified 2026-12-01)

Android 14 source (`NotificationManagerService.verifyPrivilegedListener`): a
listener may call `getNotificationChannels/Groups(pkg, user)` and
`updateNotificationChannel(pkg, user, channel)` for **other apps** if it has
notification access **and** (a companion-device association **or** it is the
notification assistant). The update is applied as `fromUser = true`, so the
channel is user-locked: the app can't raise it back.

On the user's phone (Xiaomi 11T, HyperOS OS1.0.17, SDK 34), read-only checks:
`cmd companiondevice associate USER PKG MAC` exists (an association from the
shell, no Bluetooth pairing needed); `cmd notification allow_listener` exists;
no notification assistant is set.

## Approaches considered

| | How Prune gets channel access | Trade-off |
|---|---|---|
| **1. Companion association (chosen)** | Notification access + a CDM association: either one `adb shell cmd companiondevice associate …` or the in-app system picker for a Bluetooth device (the laptop, earbuds) | Works with plain notification access; the association persists across reboots; no service has to stay alive |
| 2. Notification assistant | `cmd notification allow_assistant` | Also unlocks pre-alert adjustments (needed for the later gatekeeper), but the access check is tied to the listener token and the assistant role replaces any system assistant; kept for option B |
| 3. Shizuku + `INotificationManager` | Shell-level binder via wireless debugging | Has to be restarted after every reboot; unnecessary given 1 |

## Design

### Pieces (`apps/phone/prune/src/main/java/nixconf/prune/`)

- `PruneListener` — the `NotificationListenerService`. Holds itself in a
  process-wide `StateFlow` while connected; does nothing with posted notifications.
  Exposes `channels(pkg)`, `groups(pkg)`, `update(pkg, channel)`.
- `Access` — checks notification access (`NotificationManager.isNotificationListenerAccessGranted`)
  and associations (`CompanionDeviceManager.getMyAssociations`, `associations` < 33);
  starts the in-app association (Bluetooth device filter, system chooser); builds
  the ADB commands for the setup screen.
- `Scanner` — lists installed apps (`QUERY_ALL_PACKAGES`), asks the listener for each
  one's channels and groups, returns `ChannelInfo`s. Skips Prune itself.
  Scanning runs on `Dispatchers.IO`.
- `model/` (pure Kotlin, JVM tests):
  - `ChannelInfo(pkg, app, id, name, description, group, importance, vibrates, blockable)`,
    `ChannelState(importance, vibrates)`.
  - `Verdict { Promo, Unsure, Useful }`; `KeywordSorter` — English and Arabic keyword
    lists over the id, name, description and group; useful words (order, delivery,
    trip, security, OTP, payment, message, call…) win over promo words when both match;
    generic names (General, Default, Other) → Unsure.
  - `Action { Block, Silent, NoBuzz }` and `Action.applyTo(ChannelState)`.
  - `ChangeLog` — entries `(pkg, app, channelId, channelName, action, before, after, at)`;
    keeps the **first** `before` when a channel is changed twice, so Restore always returns
    to the original; JSON via kotlinx.serialization in the app's files dir.
  - `AiPrompt` — builds the OpenAI-compatible chat request (system prompt + a JSON list of
    `{key, app, id, name, description, group}`, asking for `{"key":"promo|unsure|useful"}`),
    parses the reply leniently (code fences, `<think>` blocks, missing keys → keyword verdict).
- `AiSorter` — `HttpURLConnection` POST to `<base>/chat/completions`, batches of 60,
  `temperature 0`, 60 s timeout per batch (llama-swap may cold-start). Default base
  `http://peacelily.tail1a9f7c.ts.net:9292/v1` and model `qwen3.5:4b`, the resident model
  **(agent's call)**; both editable in Settings. Cleartext allowed only for
  `*.ts.net` and 100.64.0.0/10 is not expressible in XML, so the network security config
  allows the tailnet domain **(agent's call; the tailnet is WireGuard-encrypted)**.
- `Applier` — for each picked channel: read the live channel, record `before`, set
  importance and/or `enableVibration(false)` (+ `vibrationPattern = null`), call
  `update`, re-read and compare; a mismatch is reported as "didn't stick" and not logged
  as done.
- UI (Compose, Grove paper system from `:core`): `PruneActivity` with screens
  Setup, Scanning, Review (direction A of `design/prune/prune.html`), Changes, Settings.

### Behaviour details (agent's calls)

- Review: sections Promos, Not sure, Useful (Useful collapsed); inside each, apps
  alphabetically; channels already blocked show a pill. Tapping a row toggles it;
  tapping an app header opens Android's notification page for that app
  (`ACTION_APP_NOTIFICATION_SETTINGS`).
- Block on a channel that is already blocked is a no-op; Restore of a channel that
  was deleted since is dropped from the log with a note.
- Verdicts from peacelily are cached per `pkg/channelId` with a hash of name+description,
  so a rescan doesn't resend unchanged channels.
- Name: **Prune** (plant line with Pollen and Grove). Icon: shears glyph in the ink.
- Alpha build `nixconf.prune.alpha` like the other apps; CI builds it and
  publishes a `prune-alpha-<branch>` pre-release. A release build waits for its own key
  (not created here; that's a user step).

### Xiaomi notes

- No background work in v1, so autostart/battery killing doesn't matter: the listener
  only has to be bound while the app is open. If HyperOS hasn't bound it, Review
  shows "Waiting for notification access to connect" and offers to rebind
  (`requestRebind`).
- HyperOS's own notification screens still work; changes made there show up on the
  next scan.

## Testing

- JVM: `KeywordSorter` (synthetic fixtures, English and Arabic), `Action.applyTo`,
  `ChangeLog` (first `before` kept, restore, JSON round-trip), `AiPrompt` (request
  shape, lenient parsing).
- On the phone: the agent installs the alpha over ADB, sets up access with the ADB
  commands, and checks block/restore only on the channels of this repo's own apps
  (Grove α / Pollen α, whose channel names are public in this repo), restoring them
  afterwards. The agent never reads or lists the user's other apps' channels.

## Verified on the phone (2026-12-01, Prune α, HyperOS OS1.0.17, SDK 34)

- `cmd notification allow_listener` and `cmd companiondevice associate 0 <pkg>
  02:00:00:00:00:01` both work from `adb shell`; the association shows in
  `cmd companiondevice list 0`.
- **Autostart is required on Xiaomi**: without it `AutoStartManagerServiceStubImpl`
  rejects the listener bind ("AutStart Unable to bind notification listener service").
  `cmd appops set <pkg> 10008 allow` (MIUI op 10008) fixes it and survives a reinstall.
  The setup screen has this as step 3 on Xiaomi.
- Debug self-test (`DebugHooks`, Prune α only) on Grove α's and Pollen α's channels:
  Block, vibration on/off and restore are each read back as set: **PASS**.
- `adb shell input` is refused without Xiaomi's "USB debugging (Security settings)", so
  screenshots use the fixture mode (`--ez fixtures true --ez selectPromos true`).
- peacelily was offline that day: the live AI sort is untested; the prompt and the
  lenient parsing are covered by JVM tests, and an unreachable server falls back to the
  keyword sort with a warning banner.

## Left to the builder

Exact keyword lists, copy, and the fixture used for the on-device check.

## Later (not v1)

- Gatekeeper (option B) via the notification-assistant role: content rules before alerting.
- Watch `onNotificationChannelModified` for new promo channels and offer to block them.
- Global "vibration off" switch (`notification_vibration_intensity` with
  `WRITE_SECURE_SETTINGS`), mirroring to butternut, attn link.
