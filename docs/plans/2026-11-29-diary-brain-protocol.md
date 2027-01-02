# diary-brain sync protocol, v1

Status: **spec for the Grove upload client**, 2026-11-29. Server:
`modules/packages/diary-brain/` (implemented); client: Grove's
`apps/phone/grove/src/main/java/nixconf/grove/sync/` (implemented, pairing UI
pending its design pick, `design/grove-sync/`). Design: voice-diary design
§11. Words in capitals (MUST, SHOULD, MAY) mean what RFC 2119 says.

The phone (Grove) pushes its already-sealed entry files straight to
diary-brain over the tailnet, reads back what the brain knows (upload and
transcript state) and fetches transcripts. The brain never pushes. Every
request but three (`GET /v1/brain`, `POST /v1/enrol`,
`GET /v1/enrol/status`) needs an **enrolled device**; the last two are
signed by a pending key. Nothing answers on Tailscale identity alone.

## 1. Transport

- Base URL: `https://peacelily.<tailnet>.ts.net:8443` (`tailscale serve`
  terminates TLS with the MagicDNS certificate; the app listens on
  127.0.0.1 behind it). Grove SHOULD let the user edit it (butternut could
  run the brain) and MUST use HTTPS.
- Every path starts with `/v1/`. JSON bodies are UTF-8,
  `Content-Type: application/json`. Sealed files go as
  `application/octet-stream`.
- Errors: a non-2xx status with
  `{"error": "<code>", "detail": "<text for logs, never shown verbatim>"}`.
  The codes are listed in §9; Grove branches on `error`, never on `detail`.
- Times are Unix epoch **milliseconds** (integers). Sizes are bytes.

## 2. Keys and ids

| What | Key | Id |
|---|---|---|
| Device signing key (per Grove install) | P-256 in AndroidKeyStore, purpose SIGN, `SHA256withECDSA`; StrongBox when available. **Not** user-auth-bound: uploads run in the background | `device_id` = first 16 hex chars (lowercase) of SHA-256(SPKI DER of the public key) |
| Brain recipient | RSA-3072 (sops on the brain host); entries' file keys are wrapped to it with RSA-OAEP, **SHA-256, MGF1-SHA-256** (same spec as the recovery key) | recipient id `brain:<fp>`, fp = first 16 hex chars of SHA-256(SPKI DER), no spaces |

The fingerprint convention is the recovery key's (`RecoveryKey.fingerprint`
without the spaces). Grove shows fingerprints grouped by 4 (`ab12 cd34 …`).

## 3. Request signing: `DIARY-SIG-1`

Every signed request carries five headers:

| Header | Value |
|---|---|
| `X-Diary-Device` | `device_id` (16 lowercase hex) |
| `X-Diary-Timestamp` | the phone's clock, epoch ms |
| `X-Diary-Nonce` | 16 random bytes, base64url without padding (22 chars); any 16–64 chars of `[A-Za-z0-9_-]` are accepted |
| `X-Diary-Content-SHA256` | lowercase hex SHA-256 of the exact body bytes (`e3b0c442…b855` for an empty body) |
| `X-Diary-Signature` | base64url (no padding) of the **DER** ECDSA-P256-SHA256 signature over the canonical string |

Canonical string: these seven lines joined with `\n` (0x0A), no trailing
newline, UTF-8:

```
DIARY-SIG-1
<METHOD, uppercase>
<request target exactly as sent: path, plus "?" and the query if there is one>
<X-Diary-Timestamp>
<X-Diary-Nonce>
<X-Diary-Device>
<X-Diary-Content-SHA256>
```

The request target is the raw string on the HTTP request line (no decoding,
no re-ordering of query parameters). Grove MUST send ids unencoded (they are
`[0-9A-Z]`), so there is nothing to encode there. The one free-text
parameter, `q` of §6.4, is percent-encoded UTF-8 and signed as sent.

Server checks, in order: headers present and well-formed → device known
(enrolled, or for the enrol endpoints the pending key) and not revoked →
`|server time − timestamp| ≤ 300 s` → signature → nonce not seen from this
device in the last 600 s → body hash (after reading the body). A body whose
hash doesn't match is discarded.

On `clock_skew` the response carries `server_time`; Grove SHOULD retry once
with its timestamps offset by the difference (and remember the offset for the
session), and show "phone clock is off" if it persists.

Cross-language vectors (a throwaway P-256 key, five requests with their
canonical strings, body hashes and one signature from each side) are in
`apps/phone/grove/src/test/resources/diary/sig-vectors.json`, checked by
Grove's `SigningTest` and by the server's `tests/test_auth.py` (a symlink
there). Example (from `tests/test_auth.py::test_vector`):

```
DIARY-SIG-1
PUT
/v1/entries/01M7Q5CQG00VKP61JMHXG1PGJ8/meta?rev=1795000000000
1795000000000
AAAAAAAAAAAAAAAAAAAAAA
0123456789abcdef
9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08
```

## 4. Enrolment (pairing)

Phone-initiated, confirmed on the brain host with a short code. Why this
ritual: no camera or QR dependency in Grove, no secret ever shown on a
screen, and the only human step is "type the code the phone shows", with
approval needing root on the brain host (`doas`). A tailnet member that
submits its own request only ever gets its own code, which the owner never
sees on their phone.

1. **Fetch the brain.** `GET /v1/brain` (no auth) →
   ```json
   {"api": 1, "recipient_id": "brain:ab12cd34ef567890",
    "fingerprint": "ab12 cd34 ef56 7890",
    "public_key_pem": "-----BEGIN PUBLIC KEY-----\n…",
    "max_meta_bytes": 1048576, "max_audio_bytes": 268435456,
    "max_photo_bytes": 8388608}
   ```
   Grove MUST check that `recipient_id` is `brain:` + the fingerprint of
   `public_key_pem` (and that the key is RSA ≥ 3072), and shows the
   fingerprint. `max_photo_bytes` is newer (§5.5): a brain without it doesn't
   take photos yet.
2. **Ask to enrol.** Grove generates its P-256 key and sends
   `POST /v1/enrol`, signed with that (not yet enrolled) key, body
   ```json
   {"public_key": "<base64 SPKI DER>", "name": "Pixel 8", "app": "nixconf.grove", "app_version": "0.3.0"}
   ```
   `X-Diary-Device` MUST be the fingerprint of `public_key`. Response
   `202`:
   ```json
   {"request_id": "…", "device_id": "0123456789abcdef", "code": "K7QF-2M9X", "expires_at": 1795000600000}
   ```
   Re-sending the same key while the request is pending returns the same
   request. At most 4 requests are pending at once (`429 rate_limited`);
   each expires after 10 minutes. `name` is at most 64 characters. A key
   that is already enrolled gets `409 already_enrolled`: Grove treats that as
   approved (an approval whose answer it lost).
3. **Show the code.** Grove shows: "On peacelily run
   `doas diary-brain enrol approve K7QF-2M9X`", the brain fingerprint and
   its own `device_id`.
4. **Approve on the host.** The owner runs the command; it prints the
   request's name, `device_id` and the brain fingerprint and asks
   `approve? [y/N]`. `doas diary-brain enrol list` shows pending requests,
   `doas diary-brain enrol reject <code>` drops one. Codes: 8 Crockford
   base32 characters shown as `XXXX-XXXX`; case, `-` and spaces are
   ignored, `O`→`0`, `I`/`L`→`1`.
5. **Wait.** Grove polls `GET /v1/enrol/status` (signed with the pending
   key, empty body) every 3 s until it reads
   `{"status": "approved"}` (or `pending`, `expired`, `rejected`, `unknown`).
   From then on every request is signed normally.
6. **Check.** `GET /v1/device` → `{"device_id", "name", "enrolled_at"}`.
   Grove SHOULD call it at start-up; `401 revoked` / `401 unknown_device`
   means "pair again".

Then Grove adds the brain as a recipient (§5.1). Losing or replacing the
phone: pair the new install (new key, new `device_id`), then
`doas diary-brain devices revoke <old device_id>`.

## 5. Uploading entries

Entries are **entry-id-addressed**: `/v1/entries/{entry_id}/{meta|audio}`
and `/v1/entries/{entry_id}/photos/{photo_id}`,
`entry_id` the 26-character ULID of the entry directory
(`^[0-9A-HJKMNP-TV-Z]{26}$`). The bodies are the entry files byte for byte
as `EntryStore` writes them (PDY1, `EntryCipher.kt`). The brain stores them
as uploaded and reads them with its own key; it never stores plaintext.

Any enrolled device may write any entry (they are all the owner's); the
brain records which device last wrote each file.

### 5.1 Adding the brain recipient

The brain only accepts files that carry a `brain:<fp>` recipient
(`422 wrong_recipient` otherwise). Once paired:

- **New files**: `DeviceKeys.publicRecipients()` includes
  `Recipient("brain:<fp>", brainKey, OAEP_SHA256)`; capture still needs only
  public keys.
- **Existing files (backfill)**: a **re-wrap**, not a re-seal. Unwrap the
  file key with the device key (needs the unlock, so do it while the Diary
  is open), wrap it to the brain key too, and write a new header with the
  added recipient, keeping the 4-byte nonce prefix and every frame byte
  identical. No frame is re-encrypted, so no nonce is reused. Replace the
  local file atomically (`.tmp`, fsync, rename) and upload that. A file whose
  device key is gone stays local (only the recovery key opens it).
  `sealed.rewrap()` in the server package is the reference implementation;
  its test re-wraps the golden fixture.
- Meta is re-sealed with a fresh key on every edit anyway; the next edit
  picks up the brain. For backfill, re-wrapping meta the same way is fine.

### 5.2 `PUT /v1/entries/{id}/meta?rev={rev}`

Body: the whole `meta.pdy` (≤ `max_meta_bytes`). `rev` is a positive
integer, **strictly increasing per entry** across meta versions: Grove
SHOULD use the epoch ms of the local meta write, bumped to last-sent + 1 if
it isn't larger. It is in the query so it's signed.

The brain checks: PDY1 header, a `brain:` recipient it can unwrap, exactly
one meta frame that authenticates and ends at EOF, JSON whose `id` equals
the path id (`422 entry_mismatch`), a known `format` (1).

| Stored | Result |
|---|---|
| nothing, or a lower rev | `200 {"result": "stored"}`; the old meta is replaced (atomic rename) |
| same rev, same SHA-256 | `200 {"result": "unchanged"}` |
| same rev, different bytes | `409 rev_conflict` |
| higher rev | `409 stale_rev` (`stored_rev` in the body). Grove treats it as done: a newer meta is already there |

Response body:
`{"entry_id", "file": "meta", "result", "sha256", "rev", "size"}`.

### 5.3 `PUT /v1/entries/{id}/audio`

Body: `audio.pdy` (≤ `max_audio_bytes`), **whole frames only**: if the local
file ends in a partial frame (a crash mid-write), send only up to the end
of the last whole frame (frame lengths are readable without decrypting).
Every frame must authenticate, in order, to EOF; Opus packets
(`u16 BE len | packet`) must parse when meta says `codec: opus`.

Audio only ever grows. Against what is stored:

| Stored | Result |
|---|---|
| nothing | `200 stored` |
| same SHA-256 | `200 unchanged` |
| same file key and nonce prefix, and the stored frames are a byte prefix of the new frames | `200 stored` (it grew; the header may differ, e.g. a re-wrap) |
| anything else | `409 not_prefix` (audio is immutable once uploaded) |

Grove SHOULD upload audio once the entry is no longer `Recording`
(`Done` or `Interrupted`), then meta; it MAY upload a partial recording
earlier, since growth is allowed. Transcription waits for a meta whose
`state` is neither `Recording` nor `Paused` (a paused recording will be resumed).

A typed entry has no audio: upload meta only.

### 5.4 Queue rules for Grove

- One upload at a time, oldest entry first; for the same entry audio, then
  photos (in photo id order: ULIDs, so capture order), then meta.
- **Photos never hold meta back**: a photo that fails or is refused is
  retried on its own by these rules, and meta goes up regardless (it carries
  hide and edits): after a 5xx or network error on a photo, the pass skips
  that entry's other photos, still sends its meta, then backs off. The brain
  accepts a meta listing photos it doesn't hold. Grove doesn't send a photo
  larger than `max_photo_bytes`; it stays counted as waiting.
- Retry 5xx and network errors with backoff (30 s doubling to 1 h); never
  retry a 4xx except `401 clock_skew` (once, §3) and `429`.
- `410 purged`: stop uploading that entry for good (§7).
- `422` codes are bugs or a missing re-wrap: keep the entry queued, show a
  count in Settings, don't loop. Grove applies the same to `409 not_prefix`,
  `409 immutable`, `413` and `400 bad_request`: a 4xx is remembered for
  those exact bytes
  (SHA-256) and the file is tried again only once it changes (a re-wrap, a
  new meta).
- A lost answer is harmless: Grove re-sends the same bytes with the same
  `rev` and gets `unchanged`.
- `404` on the photo route (a brain older than §5.5, no `max_photo_bytes`
  in `GET /v1/brain`): keep the photos queued, still upload meta, never drop
  them.

### 5.5 `PUT /v1/entries/{id}/photos/{photo_id}`

Body: `photo-<photo_id>.pdy` byte for byte (≤ `max_photo_bytes`, default
8 MiB). `photo_id` is the photo's ULID (the same alphabet as entry ids,
`400 bad_request` otherwise), as listed in meta's `photos[*].id`. The brain
checks: PDY1 header, a `brain:` recipient it can unwrap, role 4 (`photo`),
**exactly one** frame that authenticates and ends at EOF, and a plaintext
that starts with the JPEG SOI marker `FF D8 FF` (`422 bad_file` otherwise).

Photos are immutable once uploaded. Against what is stored:

| Stored | Result |
|---|---|
| nothing | `200 stored` |
| same SHA-256 | `200 unchanged` |
| same file key, nonce prefix and frame bytes, different header (a re-wrap, §5.1) | `200 stored` (replaces it), the same rule as audio |
| anything else | `409 immutable` |

Response body:
`{"entry_id", "file": "photo", "photo_id", "result", "sha256", "size"}`.

A photo may arrive before the entry's meta (photos go up first, §5.4);
it is kept as a file only and doesn't show in §6.1. When a meta upload
answered `stored` or `unchanged` doesn't list a photo id in `photos` (a
missing or non-list `photos` lists none), the brain deletes that photo's
file; a `409` deletes nothing. Hide keeps photos, as it keeps
audio; purge deletes them (§7). The brain doesn't look inside photos yet.

## 6. Reading back

### 6.1 `GET /v1/entries?since={seq}&limit={n}`

Changes since a cursor. Every change to an entry (an upload, a transcript
finishing, hide, purge) gives it a new, larger `seq`. Start with `since=0`;
`limit` 1–500 (default 200). Response:

```json
{"entries": [
  {"entry_id": "01M7…", "seq": 42,
   "meta": {"sha256": "…", "rev": 1795000000000, "size": 1131} ,
   "audio": {"sha256": "…", "size": 32865},
   "hidden": false, "purge_requested": false, "purged": false,
   "transcript": {"status": "done", "run_id": "…", "model_id": "faster-whisper/large-v3-turbo/int8_float16",
                  "etag": "\"…\"", "updated_at": 1795000123000},
   "analysis": {"status": "done", "run_id": "…", "model_id": "diary:9b@….gguf:…",
                "etag": "\"…\"", "updated_at": 1795000456000}}
 ],
 "next": 42, "more": false}
```

`meta`/`audio` are null when not uploaded. A purged entry has
`purged: true` and nulls. `transcript.status`:
`waiting` (no meta yet, or still `Recording` or `Paused`), `queued`, `running`, `done`,
`failed` (gave up after retries; the owner can retry), `none` (no audio:
typed), `hidden`. `analysis` is described in §6.3. Grove compares the sha256s with its local files to know
what's left to upload, and `etag` with its cached transcript.

`GET /v1/entries/{id}` returns one such object (`404 not_found` if the brain
has never seen it).

### 6.2 `GET /v1/entries/{id}/transcript[?run={run_id}]`

The transcript of the **active run** (§8), or, if that run hasn't
transcribed this entry, the newest transcript of any run; `?run=` asks for a
specific one. Supports `If-None-Match` with the `ETag` → `304`.
`404 not_found` (none yet), `404 hidden`, `410 purged`.

```json
{"entry_id": "01M7…", "run_id": "01KB…", "model_id": "faster-whisper/large-v3-turbo/int8_float16",
 "audio_sha256": "…", "created_at": 1795000123000, "duration_ms": 61000, "language": "ar",
 "sentences": [
   {"index": 0, "start_ms": 0, "end_ms": 2310, "text": "…", "language": "ar",
    "language_prob": 0.93, "confidence": 0.81,
    "words": [{"start_ms": 0, "end_ms": 400, "text": "…", "prob": 0.9}]}
 ]}
```

`confidence` is the mean word probability; `language` per sentence is
detected on that sentence's audio (`language_prob` its probability);
the top-level `language` is the one covering most of the speech.

**Grove caches transcripts sealed**, like everything else: it writes the
JSON as `transcript.pdy` in the entry directory, a new role
`ROLE_TRANSCRIPT = 3` (one frame), sealed with a fresh key to its own
recipients (device + recovery; public keys only, so it can be done in the
background). The plaintext JSON never touches disk.

### 6.3 Analysis: the feed field and `GET /v1/entries/{id}/analysis[?run={run_id}]`

The brain derives a mood guess and mentions from the served transcript
(design 2027-01-01). Every feed item carries
`analysis: {status, run_id, model_id, etag, updated_at}` (`null` once
purged). `status`, for the transcript §6.2 serves now:

| `status` | Meaning |
|---|---|
| `none` | no transcript yet |
| `waiting` | transcribed, no analysis job yet (also: analysis is off on the brain) |
| `queued` | a job is waiting to run |
| `deferred` | queued, and has had to wait its turn for the GPU |
| `running` | being analysed |
| `failed` | gave up after retries; the owner can retry |
| `done` | the analysis is of this transcript |
| `hidden` | the entry is hidden (the other fields are null) |

`run_id`, `model_id`, `etag` and `updated_at` describe the analysis the
route below serves, and are null while there is none. After a
re-transcription they stay those of the older analysis until the new one
is done, so Grove can go on showing it. The `etag` is
`"<run_id>.<rev>"`, quotes included, like a transcript's. A job starting
or being put off gives the entry no new `seq`: the feed may still say
`queued` while `GET /v1/entries/{id}` says `running` or `deferred`.

The route returns the analysis of the served transcript (the active
analysis run's first), or, while there is none of it, the older one;
`?run=` asks for a specific run's. `If-None-Match` with the `ETag` →
`304`. `404 not_found` (none yet), `404 hidden`, `410 purged`.

```json
{"run_id": "01KC…", "model_id": "diary:9b@….gguf:…",
 "source_etag": "\"01KB….42\"",
 "mood_guess": {"scale": 4, "words": ["calm"]},
 "mentions": [{"kind": "place", "name": "النهر", "sentence_idx": 1, "want_to_return": null}]}
```

- `source_etag` is the §6.2 `ETag` of the transcript that was analysed;
  `sentence_idx` counts in that transcript.
- `mood_guess` is null when the model guessed nothing; otherwise `scale` is
  1–5 or null and `words` has at most 3. It is a guess: it never replaces
  a mood the user set.
- `kind` is `person`, `place`, `event` or `theme`. `want_to_return` is
  reserved and null for now.

**Grove will cache this JSON sealed**, as `analysis.pdy` in the entry
directory, with a role reserved for it: `ROLE_ANALYSIS = 5` (one frame,
sealed like the transcript cache, §6.2). The brain never writes it. Role 6
(`ROLE_NAMES`) is Grove's own keep/drop file for suggested names (`names.pdy`);
it never leaves the phone.

### 6.4 `GET /v1/search?q={text}&limit={n}&mode={mode}[&filters]`

Searches the transcripts on the brain. `q`: at most 512 characters,
percent-encoded UTF-8. `limit`: 1–50 (default 20). `mode`:

- `fts`: sentences holding every word of `q` (Arabic folded: diacritics,
  alef forms, teh marbuta, the article). Query syntax has no meaning.
- `semantic`: the passages nearest to `q` in meaning. A hit names the
  first sentence of its passage (short sentences are embedded together).
- `both` (default): the two lists merged by reciprocal-rank fusion.

Filters, all optional, one value each, combined with AND. An empty value is
no filter. They narrow the entries before `limit` applies, so a filtered
search is not cut short by better hits outside the filter.

- `from`, `to`: UTC days, `YYYY-MM-DD`, both inclusive, on when the entry
  was recorded. Anything else answers `400 bad_request`.
- `kind`: the meta's `kind`, exactly.
- `person`, `place`: entries whose analysis (the one §6.3 serves) mentions a
  person, or a place, of that name, folded as `q` is (no article rule). The
  whole name must match.

There is no mood filter: the user's own mood taps are not in the brain, so
the phone filters by mood itself.

```json
{"hits": [
  {"entry_id": "01M7…", "sentence_idx": 0, "start_ms": 0, "end_ms": 2310,
   "text": "…", "score": 0.0328, "via": "both"}
], "semantic": true}
```

Best first. `text`, `start_ms` and `end_ms` are the sentence as §6.2 serves
it. `score` only orders one answer's hits. `via` is `fts`, `semantic` or
`both`. Hidden and purged entries never appear. An empty or
punctuation-only `q` gives no hits. Semantic search returns the nearest
passages however far they are. If the embedder isn't answering, `both`
answers with the `fts` hits alone and `semantic` with `503 unavailable`.
The answer's `semantic` says whether meaning search was available: `false`
in `fts` mode, and in `both` or `semantic` when the embedder failed or timed
out, or nothing is indexed yet (the phone shows "Words only").
When there is nothing to rank (no entry passes the filters, or `q` has no
words), the embedder isn't asked, so `semantic` stays `true` outside `fts`
mode.
Results are not in the feed.

## 7. Hide and purge

- **Hide / unhide**: edit meta (`hidden: true/false`) and upload it as
  usual. On hide the brain drops the entry's transcripts and pending jobs
  (derived, rebuildable) and keeps the sealed files (photos included); on
  unhide it transcribes again.
- **Purge** (rare, §5.16): Grove can only *ask*:
  `POST /v1/entries/{id}/purge-request` (empty body) → `202`;
  `DELETE /v1/entries/{id}/purge-request` withdraws it. The owner confirms
  on the host: `doas diary-brain purge list`, then
  `doas diary-brain purge confirm <entry_id>`. That deletes the sealed
  files (meta, audio and every photo), transcripts and jobs, keeps only a
  tombstone (id and time), and any later upload of that id gets
  `410 purged`. Grove sees `purged: true` in §6.1 and then deletes its
  local copy if the user asked for the purge on the phone.

## 8. Runs (server side, for context)

Every transcript belongs to a **run** (`run_id`, a model and its settings,
`model_id`). New uploads are transcribed in the run of the configured model.
`doas diary-brain rerun --model <name>` starts a new run over all entries
(or a date range); `doas diary-brain runs activate <run_id>` switches which
run §6.2 serves. Old runs stay until dropped. Corrections (D6) will be
stored per sentence and attached by time overlap, never overwritten by a
re-run.

## 9. Error codes

| HTTP | `error` | Meaning |
|---|---|---|
| 400 | `bad_request` | malformed request, id, query or JSON |
| 400 | `hash_mismatch` | body doesn't match `X-Diary-Content-SHA256` |
| 401 | `bad_signature` | missing/malformed signing headers or a bad signature |
| 401 | `unknown_device` | not enrolled (or not pending, on the enrol endpoints) |
| 401 | `revoked` | the device was revoked |
| 401 | `clock_skew` | timestamp off by more than 300 s; body has `server_time` |
| 401 | `replay` | nonce already used |
| 404 | `not_found` / `hidden` | nothing there / entry hidden |
| 409 | `already_enrolled` | §4.2: this key is enrolled already |
| 409 | `rev_conflict`, `stale_rev`, `not_prefix` | §5.2, §5.3 |
| 409 | `immutable` | §5.5: a different photo is stored under that id |
| 410 | `purged` | §7 |
| 413 | `too_large` | over `max_meta_bytes` / `max_audio_bytes` / `max_photo_bytes` |
| 422 | `bad_file` | not a valid PDY1 file of that role |
| 422 | `wrong_recipient` | no `brain:<fp>` recipient that unwraps |
| 422 | `entry_mismatch` | meta `id` ≠ path id |
| 429 | `rate_limited` | too many pending enrolments |
| 503 | `unavailable` | §6.4: semantic search has no embedder; retry later |
| 5xx | `internal` | retry later |

## 10. Format version

Uploads stay **PDY1**, unchanged (design §11.4). If PDY2 comes (entry id in
the AAD, for the S3 path), the brain will accept both, dispatching on the
magic; Grove keeps uploading whatever its files are.
