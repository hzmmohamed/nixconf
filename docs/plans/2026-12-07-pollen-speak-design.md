# Pollen Speak: the phone half of speak-selection

Addendum to `2026-12-06-speak-selection-design.md`, 2026-12-07. The laptop
half is merged (PR #89). This page records what changed for the phone and
the one choice left to the builder: how the model gets to it.

## Decisions (by the user, not reopened)

- **Voice**: Kokoro v1.0 `af_river`, speaker 8, the exact file pinned in
  `self.ttsModels pkgs` (`modules/tts-models.nix`). No other voice and no
  silent fallback: if the phone is too slow, that is reported, not worked
  around.
- **Synthesis is local on the phone**, in Pollen (`apps/phone/app/`,
  `nixconf.phone`), on the sherpa-onnx 1.12.38 AAR it already bundles
  (`OfflineTts`, `OfflineTtsKokoroModelConfig`). No new library.
- **Trigger, most private first**: no Google Select to Speak, no
  accessibility service. This replaces the parent design's "Android: system
  TTS engine" spike (k2-fsa engine APK, VoxSherpa): Pollen itself adds
  1. **"Speak" in the text-selection menu** (`ACTION_PROCESS_TEXT`,
     `text/plain`): reads `EXTRA_PROCESS_TEXT`, never returns text;
  2. **"Speak" as a share target** (`ACTION_SEND`, `text/plain`);
  3. **a system TTS engine** (`TextToSpeechService`), so T3's read-aloud
     "System voices" and any other TTS user get `af_river`.

  Each receives only the text the user chose.
- **Own process**: the engine, the Speak player and the trampoline activity
  run in `android:process=":tts"`. A crash or an out-of-memory kill there
  can't take the keyboard (IME, main process) down, and the two entry
  points share one loaded model.

## Model delivery: serve the pinned tarball

The Parakeet path (one profile entry per file, fetched from butternut and
checked one by one, upstream archive as fallback) doesn't fit Kokoro: the
model is 370 files in subdirectories (`espeak-ng-data/`, `dict/`), and the
profile's file names are flat by design (`ModelDownloader.unsafeName`).

Chosen: **butternut serves the upstream tarball itself**, byte for byte.
`modelsDir` links `pkgs.fetchurl kokoroArchive` as
`models/kokoro-int8-multi-lang-v1_0.tar.bz2`, so one sha256 (converted from
the Nix pin) covers both URLs:

```json
"tts": {
  "name": "kokoro-int8-multi-lang-v1_0",
  "voice": "af_river", "speaker": 8,
  "size": 132353410, "sha256": "<hex of kokoroArchive.hash>",
  "urls": ["http://butternut.<tailnet>:<port>/models/kokoro-int8-multi-lang-v1_0.tar.bz2",
           "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-int8-multi-lang-v1_0.tar.bz2"]
}
```

`voice` and `speaker` come from `self.ttsModels.voice`; the app never names
a speaker itself. The phone fetches the archive (resumable `Range`, the
same Wi-Fi-only gate and "Download on mobile data" override as Parakeet),
checks the hash, then extracts only the entries the Nix derivation copies
(`model.int8.onnx`, `voices.bin`, `tokens.txt`, `espeak-ng-data/`,
`lexicon-us-en.txt`, `dict/`; 174 MB) into a staging directory and renames
it into place with a record of the archive hash. Ready means "that record
matches the profile's hash", so a half-extracted tree is never loaded and a
new pin replaces the old tree.

Rejected: a per-file list (370 entries, subdirectories, a new profile shape
for nothing), and an uncompressed tarball built on butternut (faster to
unpack, but a second hash that no longer equals the upstream pin, and a
derivation to maintain). Unpacking 132 MB of bzip2 happens once.

`checks.phone-profile` checks the new `tts` object against `Profile.kt` like
the rest of the profile, plus: hex sha256, size > 0, speaker ≥ 0, and a
fully qualified host for butternut's URL.

## Text cleanup

`speak/TextPrep.kt` ports `speak-selection/textprep.py` rule for rule
(markdown markers dropped, a URL read as its domain, fenced code as "Code
block.", a short first chunk, chunks ≤ 400 chars). Its JVM tests are the
Python test cases, one for one, so the two sides stay in step: a rule change
on one side should land with the same test on the other.

## Playback

- **Speak** (selection menu, share): a no-UI activity in `:tts` hands the
  text to `SpeakService`, a `mediaPlayback` foreground service whose
  notification has **Stop**. Chunks are synthesized one ahead of playback
  into an `AudioTrack` (float PCM, the model's 24 kHz), so later chunks land
  while earlier ones play. A new Speak replaces the current one. Audio focus
  is transient-may-duck; losing it stops speech.
- **System engine**: `onSynthesizeText` runs the same cleanup and chunks,
  and streams 16-bit PCM through the callback; `speechRate` maps to speed.
  It advertises one voice, `af_river`, `en-US`, offline. Before the model is
  on the phone it answers "missing data" (`ERROR_NOT_INSTALLED_YET`), never
  another voice.
- The model loads on first use and is released after 5 idle minutes
  (Kokoro int8 holds a few hundred MB).

## Measuring on the phone

Each Speak records model load, first-audio latency (intent to first sample
written) and the real-time factor of the whole text; Pollen's screen shows
the last run ("Speak voice" card). That is the acceptance check:
`af_river`, first audio ≤ 2 s, no gaps (RTF < 1). If it misses, the answer
goes to the user (threads, a warm process, or a decision about the voice),
not a quiet change.

## Hosts touched

butternut (its phone profile gains `tts` and serves the archive). The app
itself ships through the phone-app/alpha APK path, not a host.

## Revision (2026-12-07, after the first phone run): fp32 and a chunk ramp

Measured on wildflower (Xiaomi 11T, Dimensity 1200) with sherpa-onnx 1.12.38,
same text, speaker 8:

| model | threads | RTF |
|---|---|---|
| int8 (`kokoro-int8-multi-lang-v1_0`) | 2 / 4 / 6 | 1.25 / 1.11 / 1.14 |
| fp32 (`kokoro-multi-lang-v1_0`) | 4 / 8 | **0.78** / 0.93 |

int8 is slower than real time there (gaps between chunks), so the phone
takes the fp32 export of the same release: the same `voices.bin`, so the
same af_river. The pin is `self.ttsModels.phone` (laptops stay on int8). The
profile's `tts.model` names the ONNX file, and Pollen deletes the voice of
an earlier pin once the new one is in place. The archive is ~350 MB, ~390 MB
unpacked.

Synthesis there costs ~0.3 s + 0.66 × the audio's length a chunk, so
`TextPrep.ramp` (phone only, not in textprep.py) re-cuts the chunks:
first 6 words (~1.5 s to the first sound once the model is loaded), then at
most 1.6 × the previous chunk's words, so each chunk is ready before the
one playing ends. A cold start adds the ~2 s model load.
