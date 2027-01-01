# Grove weekly Review and Search Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Grove gets the weekly Review (tell first, then one page that shows the week) and a Search screen, both built on diary-brain's analysis and search routes, with mood guesses drawn dashed wherever Grove shows a mood.

**Architecture:** The sync worker fetches each entry's analysis when its feed etag changes and caches it sealed as `analysis.pdy` (role 5), the same way it caches `transcript.pdy`. Both screens get their content from pure Kotlin models (`ReviewModel.kt`, `SearchModel.kt`) that are tested on the JVM. The Compose screens only draw what those models return. Keep/drop decisions on suggested names go in a sealed file on the phone (`names.pdy`, role 6). They never leave the phone and never change the analysis cache.

**Tech Stack:** Kotlin, Jetpack Compose (Material 3), kotlinx.serialization, JUnit 4 JVM tests, Gradle through `nix run .#phone-app`.

**Spec:**
- `design/grove-review/decision.md` and `design/grove-review/grove-review.html` (picks 1A, 2A, 3A, 4A, 5B; layout, copy and states come from those frames: `look`, `tell`, `reading`, `offline`, `chipSheet`, `dropped`, `search:grouped`, `searchWords`, `searchOffline`, `filterSheet`, `entryAt`, `home:1`)
- `docs/plans/2026-11-28-voice-diary-design.md` §2 (anti-goals), §5.6–§5.8, §5.11
- `docs/plans/2026-11-29-diary-brain-protocol.md` §6.1, §6.3, §6.4 (from PR #150, on main)

## Decisions from the user (2027-01-01)

- A dropped name stays dropped in every week, and can be undone.
- The Review opens at any time, for any week. The nudge window only decides when Home shows the banner.
- Keep the "Want to go back" switch. It stores the flag; the "Places to go back to" list comes later.
- The build runs subagent-driven.

## Global Constraints

- **Base:** this branch (`grove/review-search`) sits on `design/grove-review` (PR #151), whose base is older than PR #150. Task 1 starts by rebasing onto `main`, which has #150 (protocol §6.3/§6.4 and the server).
- **Local-first:** the Review opens and works from what the phone holds: entries, the sealed transcript and analysis caches, `names.pdy`. Only three things need the brain: search, the per-entry status refresh, and the telling's upload and transcription.
- **Sealed at rest:** `analysis.pdy` is role `ROLE_ANALYSIS = 5` and `names.pdy` is role `ROLE_NAMES = 6`. Each is one frame, sealed under a fresh key to the phone's own recipients (device and recovery, public keys only). Plaintext JSON never touches disk. Decrypted data lives in memory and is dropped on `ON_STOP`, as `EntryScreen` drops its transcript.
- **No model text:** headings are fixed words. An item is a name as spoken, a count, a day, or one of the user's own sentences. Model words appear only as a dashed mood guess labelled "Guess". Nothing is summarised.
- **A guess is told apart by shape:** a dashed outline plus the word "guess" or "Guess", never colour alone. A guess shows only on an entry with no user mood at all (`Mood.source == "user"` with a scale or any words).
- **Colours:** only `GroveTheme.colors.*` and `MaterialTheme.colorScheme.*`. No hex, no new palette roles. The kit's NEW classes map as follows: `.g-chip.sugg` is a dashed `fgFaint` border with `onSurfaceVariant` text; `.g-via` is `labelSmall` in `onSurfaceVariant`; `mark.g-hit` is `accent` at `FontWeight.SemiBold` with no background.
- **Direction:** every name and sentence is laid out in its own direction (`TextDirection.Content`). A name inside a composed string is wrapped in FSI…PDI (`\u2068`…`\u2069`). Layouts mirror in RTL. New core components get a preview under `Directions` (LTR and RTL), as in `ComponentPreviews.kt`. The UI copy is English only, because `res/` has no `values-ar`.
- **Kinds:** no new `Kind`. A telling is a `spoken` or `typed` entry whose `about` is `About.Range(from, to)` for the review week. An unknown enum value would break an older Grove reading the meta.
- **Brain label:** every "peacelily" in the copy is `%s`, filled from `SyncView.pairing?.label`.
- **Test data:** synthetic only. Use the page's made-up names and sentences (تيتا, Omar, نور, الشقة, وادي دجلة, the Corniche, الكوربة, خطوبة كريم).
- **Logs:** `DiaryLog` gets class names and counts, never names, sentences or queries.
- **Tests:** JVM only, because the repo has no Compose UI tests. Iterate with `nix run .#phone-app -- test -- --tests '<class>'`: with `--continue`, the other modules report no matching tests, and the `:grove:testDebugUnitTest` result is the one that counts. Run the full `nix run .#phone-app -- test` (JVM tests and lint, all modules) at the end of each task. This only runs on butternut; anywhere else it exits 2.
- **Installs:** alphas come from CI (`.github/workflows/phone.yml`, "Grove α" `nixconf.grove.alpha`, release `grove-alpha-<branch>`). Never install by adb.

### Copy (exact, from the page; NEW marks copy this plan adds)

| Where | Text |
|---|---|
| Review bar | `Weekly review`; sub `21–27 Dec` (`d–d MMM`, or `28 Dec – 3 Jan` across months) |
| Tell | `How was your week?` · `Tell it first. Your entries, moods and places show up after you’ve spoken.` · `Record` · `Write instead` |
| Telling card | `Your telling · 2:41` (typed: `Your telling · 64 words`); sub `Today 19:20`, `Today 19:20 · transcribing on %s…`, `Today 19:20 · uploads when %s is back`; button `Add` |
| Headers | `Mood · %d entries`, `Came up more than once`, `Places and events`, `Not in your telling` |
| Legend | `your tap` · `a guess from your words` · `no mood` |
| Came-up meta | `%d entries · Tue, Thu, Sat`; more: `Show all` |
| Places hint | `Dashed names are suggestions from your entries. Tap a name to hear where it came up.` |
| Not told | `Your entries said these; your telling didn’t.` · waiting: `Shows once your telling is transcribed, usually within a few minutes. You can close this and come back.` · offline: `Needs your telling transcribed on %s.` |
| Banners | `%1$s is waiting for the GPU on %2$s. Its suggestions and mood guess show here when it’s done.` · `%2$s couldn’t read %1$s. It’s listed without suggestions.` · NEW `%1$s is being read on %2$s.` · `%s isn’t reachable. This is what the phone already has; nothing is lost.` (`%1$s` = `Sat 22:10`) |
| Review bottom | `Add to it` · `Done` |
| Name sheet | `Place · suggested from %d entries` (kept: NEW `Place · kept`) · `Want to go back` · `Adds it to Places to go back to` · `Drop` · `Keep`; snackbar `Dropped %s` · `Undo` |
| Home | banner `Weekly review · tell first, then see your week`, action `Start` (NEW `Open` once told); caption `This week · %d entries · dashed marks are guesses` (only when a guess shows) |
| Entry meta | `Guess: 2 · tired` (dashed chip) |
| Search | placeholder `Search your diary`; chips `Any time` `Place` `Person` `Kind` `Mood`; count `%1$d sentences in %2$d entries`; `≈ close in meaning` |
| Words only | `Matching your exact words only: meaning search is off on %s right now.` |
| Offline | `Search runs on %s` · `%s isn’t reachable from here. Your entries still open from Home, and searches work again once it’s back.` · `Try again` |
| Filter sheet | `Person` / `Place` · `Names you kept in a review. Dashed ones are still suggestions.` · `Clear` · `Show %d entries` |
| NEW empty | `Nothing found` · `Try other words or fewer filters.` |
| NEW not paired | `Search runs on your diary-brain` · `Pair Grove with it in Sync first.` · `Open Sync` |
| NEW date chip values | `Last 7 days` · `Last 30 days` · `Last 12 months` |

## Review Focus

1. **Re-transcription moves sentences.** An analysis whose `source_etag` is not the cached transcript's ETag still shows its names, but it links no sentence and never links the wrong one. Covered by Task 5, `a_mention_from_another_transcript_links_no_sentence`.
2. **One name, several written forms.** `تيتا`, `تيتَا` and `تيتآ` group as one name. `Teta` stays separate, and so does the same name under another kind. Covered by Task 3, `fold_matches_the_brain`.
3. **`names.pdy` that won't open.** A corrupt or foreign file must never be replaced by an empty book on the next keep. Covered by Task 3, `an_unreadable_book_is_never_overwritten`.
4. **Local days against the brain's UTC days.** An entry at 00:30 Cairo time on the first day of "Last 7 days" is found, and one from the day before is not. Covered by Task 8, `date_filter_is_local_days`.
5. **Hits the phone can't open.** A hit for an entry that is hidden, purged or missing here is not shown, and a typed entry's hit has no ▶. Covered by Task 8, `hits_for_hidden_or_missing_entries_are_dropped`.

---

### Task 1: Analysis cache and client routes

**Files:**
- Create: `apps/phone/grove/src/main/java/nixconf/grove/sync/Analysis.kt`
- Create: `apps/phone/grove/src/main/java/nixconf/grove/sync/SealedJsonFile.kt`
- Modify: `apps/phone/grove/src/main/java/nixconf/grove/sync/Transcripts.kt` (TranscriptCache delegates to SealedJsonFile; public API unchanged)
- Modify: `apps/phone/grove/src/main/java/nixconf/grove/sync/BrainClient.kt`
- Modify: `apps/phone/grove/src/main/java/nixconf/grove/EntryCipher.kt:40-43` (add `ROLE_ANALYSIS`)
- Test: `apps/phone/grove/src/test/java/nixconf/grove/sync/AnalysisCacheTest.kt`

**Interfaces:**
- Produces:
  - `const val ROLE_ANALYSIS: Byte = 5`
  - `@Serializable data class MoodGuess(val scale: Int? = null, val words: List<String> = emptyList())`
  - `@Serializable data class Mention(val kind: String, val name: String, @SerialName("sentence_idx") val sentenceIdx: Int, @SerialName("want_to_return") val wantToReturn: Boolean? = null)`
  - `@Serializable data class Analysis(@SerialName("run_id") val runId: String, @SerialName("model_id") val modelId: String, @SerialName("source_etag") val sourceEtag: String, @SerialName("mood_guess") val moodGuess: MoodGuess? = null, val mentions: List<Mention> = emptyList())`
  - `fun parseAnalysis(json: ByteArray): Analysis`
  - `class AnalysisCache(root: File, recipients: () -> List<Recipient>, openOaep: OAEPParameterSpec)` with `write(id: String, json: ByteArray)`, `has(id: String): Boolean`, `read(id: String, privateKey: PrivateKey): Analysis?`, `delete(id: String)`; file `<root>/<id>/analysis.pdy`
  - `internal class SealedJsonFile(fileName: String, role: Byte, recipients: () -> List<Recipient>, openOaep: OAEPParameterSpec)` with `write(dir: File, json: ByteArray)` (tmp, fsync, rename, directory fsync: the code moved out of `TranscriptCache.write`), `read(dir: File, privateKey: PrivateKey): ByteArray?`, `has(dir: File)`, `delete(dir: File)`
  - `TranscriptFetch` renamed to `EtagFetch` (same two cases; update its 8 references)
  - `BrainClient.analysis(entryId: String, etag: String?): EtagFetch` (`GET /v1/entries/{id}/analysis`, `If-None-Match`)
  - `BrainClient.entry(entryId: String): FeedEntry` (`GET /v1/entries/{id}`)
  - `@Serializable data class AnalysisRef(val status: String, @SerialName("run_id") val runId: String? = null, @SerialName("model_id") val modelId: String? = null, val etag: String? = null, @SerialName("updated_at") val updatedAt: Long? = null)`; `FeedEntry.analysis: AnalysisRef? = null`

- [ ] **Step 1: Rebase onto main**

Run: `git fetch origin && git rebase origin/main` in `/home/hfahmi/.t3/worktrees/nixconf/grove-review-search`.
Expected: the three design commits from #151 now sit on top of `Merge pull request #150`, and `grep -c ROLE_ANALYSIS docs/plans/2026-11-29-diary-brain-protocol.md` prints `1`.

- [ ] **Step 2: Write the failing test**

```kotlin
class AnalysisCacheTest {
    // Same keys and setup as TranscriptCacheTest; id "01M7Q5CQG00VKP61JMHXG1PGJ8".
    private val json = """{"run_id":"01KC","model_id":"diary:9b@x.gguf:1","source_etag":"\"01KB.42\"",
        "mood_guess":{"scale":2,"words":["tired"]},
        "mentions":[{"kind":"place","name":"وادي دجلة","sentence_idx":0,"want_to_return":null},
                    {"kind":"person","name":"Omar","sentence_idx":1}]}""".toByteArray()

    @Test fun round_trip_sealed_role_5() {
        cache().write(id, json)
        val a = cache().read(id, device.private)!!
        assertEquals("\"01KB.42\"", a.sourceEtag)
        assertEquals(MoodGuess(2, listOf("tired")), a.moodGuess)
        assertEquals(listOf("وادي دجلة", "Omar"), a.mentions.map { it.name })
        val raw = File(root, "$id/analysis.pdy").readBytes()
        assertFalse(String(raw, Charsets.UTF_8).contains("Omar"))
        // Opens with ROLE_ANALYSIS only: as ROLE_TRANSCRIPT the frame does not authenticate.
    }
    @Test fun null_mood_guess_and_no_mentions() // {"run_id":"R","model_id":"m","source_etag":"\"R.1\"","mood_guess":null,"mentions":[]} -> moodGuess null, mentions empty
    @Test(expected = IOException::class) fun no_entry_dir_throws()
    @Test fun malformed_json_is_not_written() // write("{") throws; has(id) stays false
}
```

- [ ] **Step 3: Run test to verify it fails**

Run: `nix run .#phone-app -- test -- --tests 'nixconf.grove.sync.AnalysisCacheTest'`
Expected: FAIL, because `AnalysisCache` is unresolved.

- [ ] **Step 4: Implement** `SealedJsonFile` and `AnalysisCache` (which parses before it seals, and has no entry-id check because the analysis JSON carries none), move `TranscriptCache` onto `SealedJsonFile`, then add `ROLE_ANALYSIS`, `AnalysisRef`, `FeedEntry.analysis`, `EtagFetch`, `BrainClient.analysis` and `BrainClient.entry`.

- [ ] **Step 5: Run tests to verify they pass**

Run: `nix run .#phone-app -- test -- --tests 'nixconf.grove.sync.*'`
Expected: PASS, including the `TranscriptCacheTest`, `SyncEngineTest` and `BrainE2ETest` that already exist.

- [ ] **Step 6: Commit**

```bash
git add apps/phone/grove/src
git commit -m "grove: sealed analysis cache (role 5) and the analysis/entry routes"
```

### Task 2: Sync fetches analyses when their etag changes

**Files:**
- Modify: `apps/phone/grove/src/main/java/nixconf/grove/sync/UploadQueue.kt:40-66, 271-297`
- Modify: `apps/phone/grove/src/main/java/nixconf/grove/sync/SyncEngine.kt` (constructor, `pass()`, new `fetchAnalyses()`, new `refreshEntries`)
- Modify: `apps/phone/grove/src/main/java/nixconf/grove/sync/BrainSync.kt`
- Modify: `apps/phone/grove/src/test/java/nixconf/grove/sync/FakeBrain.kt` (analysis map, `GET …/analysis`, `GET /v1/entries/{id}`, `analysis` in the feed)
- Test: `apps/phone/grove/src/test/java/nixconf/grove/sync/SyncEngineTest.kt`, `UploadQueueTest.kt`

**Interfaces:**
- Consumes: `AnalysisCache`, `AnalysisRef`, `BrainClient.analysis`, `BrainClient.entry` (Task 1)
- Produces:
  - `EntrySync.analysis: AnalysisRef? = null`, `EntrySync.cachedAnalysisEtag: String? = null`
  - `UploadQueue.withFeed` copies `f.analysis`; a purged item sets `analysis = null`
  - `UploadQueue.analysesToFetch(state: SyncState, localIds: Set<String>): List<String>`: returns ids that are local, not purged and not hidden, with `analysis?.etag != null && analysis.etag != cachedAnalysisEtag`. It does not look at `status`, because the route serves the older analysis while a newer one runs (§6.3).
  - `SyncEngine(..., onState = ..., analyses: AnalysisCache? = null)`: the new parameter goes **last**, so the positional constructor calls in the existing tests still compile. `pass()` calls `fetchAnalyses()` after `fetchTranscripts()`, with the same 404/410 handling.
  - `SyncEngine.refreshEntries(ids: List<String>)`: one `client.entry(id)` per id, folded in with `UploadQueue.withFeed(state, Changes(listOf(f), state.cursor, false))`. It returns quietly on `IOException`.
  - `BrainSync.analyses: AnalysisCache`; `BrainSync.analysis(id: String, privateKey: PrivateKey): Analysis?` (shaped like `transcript()`); `BrainSync.entrySync(id: String): EntrySync?`; `BrainSync.refreshEntries(ids: List<String>)`, which is `synchronized(lock)`, runs off the main thread, and does nothing unless paired

- [ ] **Step 1: Write the failing tests**

```kotlin
// SyncEngineTest
@Test fun analyses_are_fetched_once_and_cached_sealed() {
    val id = spoken(); engine.pass(); brain.finishTranscript(id); brain.finishAnalysis(id); engine.pass()
    val a = AnalysisCache(root, { listOf(device) }, OAEP_SHA256).read(id, deviceKeys.private)!!
    assertEquals(listOf("وادي دجلة"), a.mentions.map { it.name })
    brain.calls.clear(); engine.pass()
    assertFalse(brain.calls.any { it.endsWith("/analysis") })          // same etag: not asked
    brain.finishAnalysis(id, place = "the Corniche"); engine.pass()    // new etag: fetched again
    assertEquals("the Corniche", AnalysisCache(root, { listOf(device) }, OAEP_SHA256).read(id, deviceKeys.private)!!.mentions[0].name)
}
@Test fun refresh_reads_deferred_without_a_new_seq() // brain.analysisStatus[id] = "deferred"; refreshEntries(listOf(id)); state().entry(id).analysis!!.status == "deferred"; cursor unchanged
// UploadQueueTest
@Test fun analyses_to_fetch_skip_hidden_purged_and_cached()
@Test fun an_older_analysis_is_fetched_while_a_new_one_runs() // status "running", etag "\"R.1\"", cachedAnalysisEtag null -> listed
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `nix run .#phone-app -- test -- --tests 'nixconf.grove.sync.*'`
Expected: FAIL, because `finishAnalysis`, `analysis` and `refreshEntries` are unresolved.

- [ ] **Step 3: Implement** the state fields, `analysesToFetch`, `fetchAnalyses`, `refreshEntries` and the `BrainSync` wiring, plus the FakeBrain routes. The ETag format is `"RUN1.<rev>"`. `finishAnalysis(id, place = "وادي دجلة", scale = 2)` bumps the entry's seq.

- [ ] **Step 4: Run tests to verify they pass**

Run: `nix run .#phone-app -- test -- --tests 'nixconf.grove.sync.*'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add apps/phone/grove/src
git commit -m "grove: fetch analyses on a new feed etag; per-entry status refresh"
```

### Task 3: Names: folding and the sealed keep/drop book

**Files:**
- Create: `apps/phone/grove/src/main/java/nixconf/grove/Names.kt`
- Modify: `apps/phone/grove/src/main/java/nixconf/grove/EntryCipher.kt` (add `ROLE_NAMES`)
- Modify: `apps/phone/grove/src/main/java/nixconf/grove/GroveServices.kt` (add `val names = NameStore(File(diaryRoot, "names.pdy"), { keys.publicRecipients() }, OAEP_DEVICE)`)
- Modify: `docs/plans/2026-11-29-diary-brain-protocol.md` §6.3 (reserve role 6, one sentence)
- Test: `apps/phone/grove/src/test/java/nixconf/grove/NamesTest.kt`

**Interfaces:**
- Produces:
  - `const val ROLE_NAMES: Byte = 6`
  - `object NameFold { fun fold(name: String): String }`: maps `أإآٱ` to `ا`, `ى` to `ي`, `ة` to `ه`; drops U+064B–U+0652, U+0670 and U+0640; lowercases with `Locale.ROOT`; trims and collapses whitespace. This is the brain's `textfold.fold` without the article rule.
  - `enum class NameChoice { keep, drop }`
  - `@Serializable data class NameDecision(val kind: String, val folded: String, val shown: String, val choice: NameChoice? = null, val wantToReturn: Boolean? = null, val decidedAt: Long)`
  - `@Serializable data class NameBook(val decisions: List<NameDecision> = emptyList(), val format: Int = 1)` with `get(kind: String, name: String): NameDecision?`, `set(kind: String, name: String, decision: NameDecision?): NameBook` (null removes it, which is how Undo restores the previous value), `keep(kind, name, at: Long)`, `drop(kind, name, at: Long)`, `wantToReturn(kind, name, on: Boolean, at: Long)`. One decision per `(kind, fold(name))`.
  - `class NameStore(file: File, recipients: () -> List<Recipient>, openOaep: OAEPParameterSpec)`, with `load(privateKey: PrivateKey): NameBook` (`NameBook()` when the file is absent; throws `IOException` when the file exists but won't open) and `save(book: NameBook)` (fresh key, tmp, fsync, rename)
  - The file sits at `files/diary/names.pdy`, a plain file in the entry root. The root is already excluded from backup and transfer, and every root scan (`EntryStore.list`, `LocalScan`, `exportSealed`, `DiaryStateProvider`) filters on `isDirectory`, so none of them sees it.

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun fold_matches_the_brain() {
    assertEquals(NameFold.fold("تيتا"), NameFold.fold("تيتَا"))
    assertEquals(NameFold.fold("تيتا"), NameFold.fold("تيتآ"))
    assertEquals("مدرسه", NameFold.fold("مدرسة"))
    assertEquals("the corniche", NameFold.fold("  The   Corniche "))
    assertNotEquals(NameFold.fold("Teta"), NameFold.fold("تيتا"))
}
@Test fun keep_then_drop_then_undo() {
    val b = NameBook().keep("person", "تيتا", 1).drop("place", "وادي دجلة", 2)
    assertEquals(NameChoice.keep, b.get("person", "تيتَا")!!.choice)
    val before = b.get("place", "وادي دجلة")
    assertNull(b.set("place", "وادي دجلة", null).get("place", "وادي دجلة"))
    assertEquals(before, b.set("place", "وادي دجلة", before).get("place", "وادي دجلة"))
    assertNull(b.get("place", "تيتا"))  // kind is part of the key
}
@Test fun round_trip_sealed_role_6_no_plaintext() // save, load == book; bytes don't contain "Omar"
@Test fun an_unreadable_book_is_never_overwritten() {
    file.writeBytes(byteArrayOf(1, 2, 3))
    assertThrows(IOException::class.java) { store.load(device.private) }
    assertArrayEquals(byteArrayOf(1, 2, 3), file.readBytes())
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `nix run .#phone-app -- test -- --tests 'nixconf.grove.NamesTest'`
Expected: FAIL, because `NameFold` is unresolved.

- [ ] **Step 3: Implement** `Names.kt`, `ROLE_NAMES` and the services field. In the protocol doc, add after the `ROLE_ANALYSIS` sentence: "Role 6 (`ROLE_NAMES`) is Grove's own keep/drop file for suggested names (`names.pdy`); it never leaves the phone."

- [ ] **Step 4: Run tests to verify they pass**

Run: `nix run .#phone-app -- test -- --tests 'nixconf.grove.NamesTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add apps/phone/grove/src docs/plans/2026-11-29-diary-brain-protocol.md
git commit -m "grove: fold names like the brain; sealed keep/drop book (role 6)"
```

### Task 4: Mood guesses everywhere (2A)

**Files:**
- Create: `apps/phone/grove/src/main/java/nixconf/grove/ShownMood.kt`
- Create: `apps/phone/grove/src/main/java/nixconf/grove/ui/Guesses.kt`
- Modify: `apps/phone/grove/src/main/java/nixconf/grove/ui/WeekStrip.kt`
- Modify: `apps/phone/grove/src/main/java/nixconf/grove/ui/HomeScreen.kt` (strip, caption, `JournalRow`)
- Modify: `apps/phone/grove/src/main/java/nixconf/grove/ui/EntryScreen.kt` (`MetaChips` guess chip)
- Modify: `apps/phone/core/src/main/java/nixconf/core/ui/Chips.kt` (add `GuessChip`)
- Modify: `apps/phone/grove/src/main/res/values/strings.xml`
- Create (test helper): `apps/phone/grove/src/test/java/nixconf/grove/ReviewFixtures.kt`
- Test: `apps/phone/grove/src/test/java/nixconf/grove/WeekStripTest.kt`, `ShownMoodTest.kt`

**Interfaces:**
- Consumes: `MoodGuess`, `BrainSync.analysis`, `BrainSync.analyses.has` (Tasks 1–2)
- Produces:
  - `data class ShownMood(val scale: Int?, val words: List<String>, val guess: Boolean)`
  - `fun shownMood(entry: Entry, guess: MoodGuess?): ShownMood?`: uses the user's mood when it has a scale or any words. Otherwise it uses the guess when that has a scale or words (`guess = true`). Otherwise it returns null.
  - `StripDay(date, scale, entries, guess: Boolean = false)`
  - `fun moodDays(entries: List<Entry>, from: LocalDate, to: LocalDate, guesses: Map<String, MoodGuess> = emptyMap()): List<StripDay>`. For a day with any user scale, it takes the mean of those scales, solid. For a day with only guess scales, it takes their mean with `guess = true`. Otherwise `scale` is null. It keeps `journalDay()` and the hidden-entry rules. Rounding is half up, as today.
  - `weekStrip(entries, today, zone, guesses = emptyMap())` is `moodDays(entries, today.minusDays(6), today, guesses)`
  - `suspend fun loadGuesses(app: GroveServices, ids: Collection<String>): Map<String, MoodGuess>` runs on `Dispatchers.IO`. It reads only ids with no user mood and a cached `analysis.pdy`, and returns an empty map when locked.
  - `@Composable fun GuessChip(text: String, modifier: Modifier = Modifier, leading: (@Composable () -> Unit)? = null, onClick: (() -> Unit)? = null)` in core: 36 dp tall, dashed `fgFaint` outline, `onSurfaceVariant` label

- [ ] **Step 1: Write the failing tests**

```kotlin
// ReviewFixtures.kt (used by Tasks 4, 5, 8)
val cairo: ZoneId = ZoneId.of("Africa/Cairo")
fun entryOn(date: LocalDate, hour: Int = 10, minute: Int = 0, kind: Kind = Kind.spoken, scale: Int? = null,
            words: List<String> = emptyList(), about: About? = null, text: String? = null, hidden: Boolean = false): Entry
    // id = Ulid.next(recordedAt) so ids sort by time; mood null when scale == null && words.isEmpty()
fun transcriptOf(id: String, vararg texts: String): Transcript   // sentence i starts at i * 10_000 ms, lasts 8_000
fun analysisOf(sourceEtag: String = "\"R.1\"", guess: MoodGuess? = null, vararg mentions: Mention): Analysis

// ShownMoodTest
@Test fun the_users_mood_wins() = assertEquals(ShownMood(4, emptyList(), false), shownMood(entryOn(d, scale = 4), MoodGuess(2)))
@Test fun words_only_is_still_the_users() = assertEquals(false, shownMood(entryOn(d, words = listOf("calm")), MoodGuess(2))!!.guess)
@Test fun a_guess_fills_an_untapped_entry() = assertEquals(ShownMood(2, listOf("tired"), true), shownMood(entryOn(d), MoodGuess(2, listOf("tired"))))
@Test fun nothing_is_null() = assertNull(shownMood(entryOn(d), null))
// WeekStripTest
@Test fun a_tap_beats_guesses_on_the_same_day() // taps 3; guesses 5,5 -> scale 3, guess false
@Test fun a_day_of_guesses_is_dashed()            // guesses 2,3 -> scale 3 (2.5 rounds up), guess true
@Test fun an_entry_with_user_words_adds_no_guess() // words-only entry + guess 1 -> scale null, guess false
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `nix run .#phone-app -- test -- --tests 'nixconf.grove.ShownMoodTest' --tests 'nixconf.grove.WeekStripTest'`
Expected: FAIL, because `shownMood` and `moodDays` are unresolved.

- [ ] **Step 3: Implement** `ShownMood.kt`, `moodDays` and `weekStrip(…, guesses)`, then the UI:
  - `HomeWeekStrip` passes `WeekDay(guess = day.guess)`. The day description says "mood guessed N of 5" when it is a guess. This is a new string, `diary_week_mood_guess`, the wording `ComponentPreviews` already uses.
  - Home loads guesses with `LaunchedEffect(visible)`, calling `loadGuesses(app, visible.map { it.id })`, and clears them when the activity stops.
  - The caption switches to the `…· dashed marks are guesses` plural when any `StripDay.guess` is set.
  - `JournalRow` takes `shownMood`, with `moodGuess = it.guess`. Its meta words stay the user's only.
  - `MetaChips` draws `GuessChip("Guess: 2 · tired")` with a dashed `MoodMark(guess = true)` when `shownMood(entry, guess)?.guess == true`. `EntryScreen` reads that guess next to its transcript (`app.sync.analysis`).
  - Add a `GuessChip` preview in LTR and RTL.

- [ ] **Step 4: Run tests to verify they pass**

Run: `nix run .#phone-app -- test`
Expected: PASS: all modules' JVM tests and lint.

- [ ] **Step 5: Commit**

```bash
git add apps/phone/grove/src apps/phone/core/src
git commit -m "grove: mood guesses drawn dashed on Home, the journal and the entry (2A)"
```

### Task 5: The Review model

**Files:**
- Create: `apps/phone/grove/src/main/java/nixconf/grove/ReviewModel.kt`
- Test: `apps/phone/grove/src/test/java/nixconf/grove/ReviewModelTest.kt`

**Interfaces:**
- Consumes: `Entry`, `Analysis`, `Mention`, `Transcript`, `NameBook`, `NameFold`, `moodDays`, `shownMood` (Tasks 1, 3, 4)
- Produces:
  - `object ReviewWeek`:
    - `fun range(entries: List<Entry>, today: LocalDate): About.Range` returns the `about` of the newest non-hidden `spoken`/`typed` entry with an `About.Range` recorded within `today-6..today`. With none, it returns `About.Range(today-6, today)`.
    - `fun tellings(entries: List<Entry>, range: About.Range): List<Entry>` returns the non-hidden `spoken`/`typed` entries whose `about == range`, oldest first.
  - `data class ReviewInput(val entries: List<Entry>, val analyses: Map<String, Analysis>, val transcripts: Map<String, Transcript>, val transcriptEtags: Map<String, String?>, val statuses: Map<String, EntryStatus>, val book: NameBook, val today: LocalDate)`
  - `data class EntryStatus(val transcript: String?, val analysis: String?)` (the brain's status words)
  - `data class Source(val entryId: String, val recordedAt: Long, val zone: String, val startMs: Long?, val endMs: Long?, val text: String?)`
  - `enum class NameState { Kept, Suggested }`
  - `data class NameItem(val kind: String, val shown: String, val folded: String, val state: NameState, val entryIds: List<String>, val days: List<LocalDate>, val sources: List<Source>)`
  - `sealed interface NotTold { data object Waiting : NotTold; data class Items(val items: List<Pair<NameItem, Source>>) : NotTold }`
  - `enum class Note { Reading, WaitingForGpu, CouldNotRead }`; `data class EntryNote(val entry: Entry, val note: Note)`
  - `data class ReviewView(val range: About.Range, val tellings: List<Entry>, val moodDays: List<StripDay>, val entryCount: Int, val cameUp: List<NameItem>, val cameUpMore: List<NameItem>, val placesEvents: List<NameItem>, val notTold: NotTold, val notes: List<EntryNote>)`
  - `fun reviewView(input: ReviewInput): ReviewView`

Rules the tests pin:
- The week's entries are the non-hidden entries with `journalDay()` in the range, minus the tellings. Mentions come only from those entries' analyses, one per `(kind, folded)` per entry. A `drop` decision removes the name everywhere. A `keep` decision makes it `Kept` and `shown` becomes the decision's `shown`.
- `cameUp` covers kinds `person` and `theme` with at least 2 distinct entries, sorted by entry count (descending) and then by first mention time. It is capped at 6, and the rest go in `cameUpMore`. `placesEvents` covers kinds `place` and `event`, at any count, in order of first mention.
- A `Source` has `text` and `startMs` only when `transcriptEtags[id] == analysis.sourceEtag` and `sentenceIdx` is in range. Otherwise both are null.
- `notTold` is `Waiting` until some telling has text (a typed entry's `text`, or its cached transcript). After that it lists each item from `cameUp + cameUpMore + placesEvents` whose folded name is neither a substring of the folded telling text nor among the tellings' analysed mention names. Each item gets its first `Source` with text, and the list is capped at 6.
- `notes`, over week entries and tellings: analysis `queued` or `running` gives `Reading`, `deferred` gives `WaitingForGpu`, and `failed` (or transcript `failed`) gives `CouldNotRead`.
- `entryCount` counts the week's entries, not the tellings.

- [ ] **Step 1: Write the failing tests**

```kotlin
// Week Mon 21 – Sun 27 Dec 2026, today = Sun 27.
@Test fun range_is_the_last_seven_days_without_a_telling() = assertEquals(About.Range("2026-12-21", "2026-12-27"), ReviewWeek.range(emptyList(), sun))
@Test fun range_follows_a_telling_recorded_this_week()     // telling about 20..26 recorded Sat 26; today Mon 28 -> 20..26
@Test fun came_up_needs_two_entries_and_ignores_the_telling() {
    // tue, thu, sat mention person "تيتا"; thu, fri mention "Omar"; the telling mentions "نور" twice.
    val v = reviewView(input)
    assertEquals(listOf("تيتا", "Omar"), v.cameUp.map { it.shown })
    assertEquals(listOf(3, 2), v.cameUp.map { it.entryIds.size })
}
@Test fun a_kept_name_is_solid_and_a_dropped_one_is_gone()  // book.keep("person","تيتَا") -> Kept; book.drop("place","وادي دجلة") -> not in placesEvents
@Test fun came_up_caps_at_six()                             // 8 names -> 6 + cameUpMore.size == 2
@Test fun a_mention_from_another_transcript_links_no_sentence() {
    // analysis.sourceEtag "\"R.1\"", transcriptEtags[id] = "\"R.2\""
    val s = reviewView(input).placesEvents.single().sources.single()
    assertNull(s.text); assertNull(s.startMs)
}
@Test fun not_told_waits_for_the_tellings_text()           // spoken telling, no transcript -> NotTold.Waiting
@Test fun not_told_lists_what_the_telling_left_out() {
    // typed telling "كلمت تيتا أخيراً" ; week mentions تيتا, Omar -> Items == [Omar]
}
@Test fun statuses_become_notes()                           // queued->Reading, deferred->WaitingForGpu, failed->CouldNotRead, done->none
@Test fun mood_days_cover_the_range_with_guesses()          // delegates to moodDays(range.from, range.to, guesses from analyses)
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `nix run .#phone-app -- test -- --tests 'nixconf.grove.ReviewModelTest'`
Expected: FAIL, because `reviewView` is unresolved.

- [ ] **Step 3: Implement `reviewView(input: ReviewInput): ReviewView`** in `ReviewModel.kt`, as a set of plain functions with no Android imports.

- [ ] **Step 4: Run test to verify it passes**

Run: `nix run .#phone-app -- test -- --tests 'nixconf.grove.ReviewModelTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add apps/phone/grove/src
git commit -m "grove: review model: week, tellings, came up, places, not in your telling"
```

### Task 6: Ways in: the telling, the pages, the nudge and the Home banner

**Files:**
- Modify: `apps/phone/grove/src/main/java/nixconf/grove/EntryStore.kt:191` (`create(..., about: About? = null)`)
- Modify: `apps/phone/grove/src/main/java/nixconf/grove/DiaryRecording.kt:86-90, 356-361` (`RecTarget.Review`)
- Modify: `apps/phone/grove/src/main/java/nixconf/grove/RecordActivity.kt` (`SOURCE_REVIEW`, extras, `reviewIntent`, `claimNew`)
- Modify: `apps/phone/grove/src/main/java/nixconf/grove/ui/WriteScreen.kt:89, 123` (`about` parameter)
- Modify: `apps/phone/grove/src/main/java/nixconf/grove/ui/PageStack.kt`
- Modify: `apps/phone/grove/src/main/java/nixconf/grove/Nudges.kt` (weekly content intent)
- Modify: `apps/phone/grove/src/main/java/nixconf/grove/ui/DiaryActivity.kt` (open-review intent, new pages, routing)
- Modify: `apps/phone/grove/src/main/java/nixconf/grove/ui/HomeScreen.kt` (banner above the strip, search action in the top bar)
- Test: `PageStackTest.kt`, `DiaryRecordingTest.kt`, `NudgesTest.kt`, `EntryStoreTest.kt`

**Interfaces:**
- Consumes: `ReviewWeek` (Task 5)
- Produces:
  - `RecTarget.Review(val about: About.Range)` records a new `Kind.spoken` entry with that `about`
  - `RecordActivity.SOURCE_REVIEW = "review"`, `EXTRA_ABOUT_FROM`, `EXTRA_ABOUT_TO`, `fun reviewIntent(context: Context, range: About.Range): Intent`
  - `WriteScreen(app, lifecycle, about: About.Range? = null, onLeave)`
  - Pages:
    - `data class Review(val week: LocalDate? = null)`. It encodes as `"review"` (the current week) or `"review:<yyyy-mm-dd>"`, where the date is that week's first day per `ReviewWeek.range`. The user decided on 2027-01-01 that the Review opens at any time, for any week.
    - `Page.Search` encodes as `"search"`
    - `Page.Write` becomes `data class Write(val about: About.Range? = null)`, encoded `"write"` or `"write:<from>:<to>"`
    - `Page.Entry(id, atMs: Long? = null)` is encoded `"entry:<id>"` or `"entry:<id>@<ms>"`
  - `DiaryActivity.EXTRA_OPEN = "open"`, `OPEN_REVIEW = "review"`. The weekly notification's content intent is `Intent(context, DiaryActivity::class.java)` with data `grove://review` and `EXTRA_OPEN = OPEN_REVIEW`. It opens `Page.Review` over Home and cancels the weekly notification.
  - `fun reviewWindow(today: LocalDate, weeklyDay: DayOfWeek): Boolean` is `(today.dayOfWeek.value - weeklyDay.value).mod(7) in 0..2`.
    - It decides only whether Home shows the prominent banner, whether or not weekly nudges are on. The banner's action reads `Start` when the week has no telling, and `Open` when it has one.
    - It never gates the Review: the user decided on 2027-01-01 that it opens at any time, for any week.
    - Outside the window, Home's top-bar overflow has a `Weekly review` item that opens `Page.Review()`.
    - Inside the Review, previous and next-week arrows move `week`. Next stops at the current week.
  - `HomeScreen(..., reviewBanner: ReviewBanner? = null, onReview: () -> Unit = {}, onSearch: () -> Unit = {})` with `data class ReviewBanner(val told: Boolean)`. The top-bar actions are cloud (when it waits), then search (`ic_search`, always), then tune.

- [ ] **Step 1: Write the failing tests**

```kotlin
// PageStackTest
@Test fun new_pages_round_trip() {
    val pages = listOf(Page.Review(), Page.Review(LocalDate.of(2026, 12, 21)), Page.Search, Page.Write(About.Range("2026-12-21", "2026-12-27")), Page.Write(), Page.Entry("01M7", 14_000), Page.Entry("01M7"))
    pages.forEach { assertEquals(it, Page.decode(it.encode())) }
    assertEquals("entry:01M7", Page.Entry("01M7").encode())   // an older saved stack still decodes
}
// DiaryRecordingTest
@Test fun a_review_recording_is_spoken_and_about_the_week() // begin(RecTarget.Review(range)); start(); stop(); entry kind spoken, about == range
// EntryStoreTest
@Test fun create_keeps_about()
// NudgesTest
@Test fun review_window_is_the_weekly_day_and_two_after() {
    assertTrue(reviewWindow(LocalDate.of(2026, 12, 27), DayOfWeek.SUNDAY))
    assertTrue(reviewWindow(LocalDate.of(2026, 12, 29), DayOfWeek.SUNDAY))
    assertFalse(reviewWindow(LocalDate.of(2026, 12, 30), DayOfWeek.SUNDAY))
    assertFalse(reviewWindow(LocalDate.of(2026, 12, 26), DayOfWeek.SUNDAY))
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `nix run .#phone-app -- test -- --tests 'nixconf.grove.PageStackTest' --tests 'nixconf.grove.DiaryRecordingTest' --tests 'nixconf.grove.NudgesTest' --tests 'nixconf.grove.EntryStoreTest'`
Expected: FAIL to compile, because `Page.Review` and `RecTarget.Review` are unresolved.
Also add `@Test fun review_opens_outside_the_window()`: the overflow's `Weekly review` item is present when `reviewWindow` is false.

- [ ] **Step 3: Implement** the changes listed under Interfaces.
  - `DiaryActivity` routes `Page.Review(week)` to `ReviewScreen(week)` and `Page.Search` to `SearchScreen`. Until Tasks 7 and 9 land, each is a `Screen` holding its top bar only.
  - It handles `EXTRA_OPEN` in `onCreate` and `onNewIntent` through a `MutableStateFlow<String?>` that `Root` consumes once.
  - Home passes `ReviewBanner(told = ReviewWeek.tellings(visible, ReviewWeek.range(visible, today)).isNotEmpty())` when `reviewWindow(today, Nudges.settings(context).weeklyDay)`.
  - The banner is the page's `homeBanner`, a `Banner` with `Tone.Info` and the event icon (Task 7 adds `ic_event`, so use `ic_calendar_today` until then).
  - Update the comment in `Nudges.notify` that says the review is "a later plan".

- [ ] **Step 4: Run tests to verify they pass**

Run: `nix run .#phone-app -- test`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add apps/phone/grove/src
git commit -m "grove: review and search pages; telling recorded about the week; weekly nudge and Home banner open the review"
```

### Task 7: The Review screen (1A, 2A, 3A)

**Files:**
- Create: `apps/phone/grove/src/main/java/nixconf/grove/ui/ReviewScreen.kt`
- Create: `apps/phone/grove/src/main/java/nixconf/grove/ui/NameSheet.kt`
- Create: `apps/phone/grove/src/main/java/nixconf/grove/ui/SentencePlayback.kt`
- Create: `apps/phone/grove/src/main/java/nixconf/grove/ui/ReviewText.kt` (plain-Kotlin copy helpers)
- Create: `apps/phone/core/src/main/res/drawable/ic_person.xml`, `ic_place.xml`, `ic_event.xml`, `ic_label.xml`, `ic_flag.xml`, `ic_hourglass.xml` (Material Symbols paths, the page's `P` table)
- Modify: `apps/phone/core/src/main/java/nixconf/core/ui/Chips.kt` (add `NameChip`), `ComponentPreviews.kt`
- Modify: `apps/phone/grove/src/main/res/values/strings.xml`
- Test: `apps/phone/grove/src/test/java/nixconf/grove/ReviewTextTest.kt`

**Interfaces:**
- Consumes: `reviewView`, `ReviewWeek`, `NameStore`, `NameBook`, `BrainSync.refreshEntries`, `BrainSync.analysis`, `BrainSync.transcript`, `BrainSync.entrySync`, `RecordActivity.reviewIntent`, `Page.Write(about)`, `loadGuesses` (Tasks 1–6)
- Produces:
  - `@Composable internal fun ReviewScreen(app: GroveServices, lifecycle: Lifecycle, globalReload: Int, week: LocalDate?, onWeek: (LocalDate?) -> Unit, onClose: () -> Unit, onWrite: (About.Range) -> Unit, onOpenEntry: (id: String, atMs: Long?) -> Unit, onRequestUnlock: () -> Unit)`
    - The range is `ReviewWeek.range(entries, week?.plusDays(6) ?: today)`.
    - The top bar has previous and next-week arrows that call `onWeek`. Next is disabled on the current week; `null` means the current week.
    - Test: `review_of_an_earlier_week_uses_that_week` in ReviewWeekTest. With `week = 2026-12-14`, the range is 14..20.
  - `@Composable fun NameChip(text: String, kind: Int?, suggested: Boolean, onClick: () -> Unit, onKeep: (() -> Unit)?, onDrop: (() -> Unit)?, modifier: Modifier = Modifier)` in core. A suggestion has a dashed `fgFaint` border, `onSurfaceVariant` text, and two 32 dp ✓/✕ targets inside the chip. Each target keeps a 48 dp touch area and has a content description ("Keep %s" / "Drop %s"). A kept name is a plain hairline chip. The label truncates after 24 characters with an ellipsis.
  - `class SentencePlayback(app: GroveServices)` with `play(entryId: String, startMs: Long, endMs: Long?)` (it opens the entry with `store.openForRead`, seeks, plays, and pauses at `endMs`; one entry at a time), `val playing: StateFlow<Pair<String, Long>?>`, and `release()` (on dispose and on `ON_STOP`)
  - `object ReviewText` with:
    - `rangeLabel(range: About.Range, locale: Locale): String` (`21–27 Dec`, `28 Dec – 3 Jan`)
    - `daysLabel(days: List<LocalDate>, locale: Locale): String` (`Tue, Thu, Sat`)
    - `isolate(name: String): String` (FSI + name + PDI)
    - `chipLabel(name: String): String` (at most 24 characters, then `…`)

Behaviour, frame by frame:
- `tell`: shown while `tellings` is empty. It shows nothing about the week. `Record` starts `reviewIntent(range)`, and `Write instead` calls `onWrite(range)`.
- `look`:
  - The bar shows ✕ `Weekly review` with the range.
  - Then the telling cards, one per telling: ▶ plays it in place and `Add` records another, the same as `Add to it`.
  - Then the notes as banners: `WaitingForGpu` and `Reading` are Info, `CouldNotRead` is Warning, offline is Info with `ic_cloud_off`.
  - Then `Mood · N entries`, the day marks (the `mk` frame is 52 dp tall, with `MoodMark(height = 52.dp, width = 10.dp, guess = …)`), and the legend. The legend's `no mood` item shows only when a day has entries but no mark. Tapping a day shows its `EntryRow`s under the legend.
  - Then `Came up more than once`: rows of kind icon, `NameChip`, `N entries · days` and a chevron, followed by `Show all` when `cameUpMore` isn't empty.
  - Then `Places and events`: a `FlowRow` of `NameChip`s and the hint.
  - Then `Not in your telling`: the intro and quote rows (the day · `m:ss` in the entry, the sentence, ▶), or the waiting line (offline: the offline line).
  - The bottom bar holds `Add to it` and `Done`.
- `reading` and `offline` are the same page with the notes above. The offline banner shows when `SyncText.status(syncView) == Offline`.
- ✓ keeps: `names.save(book.keep(…))`. ✕ drops, hides the chip at once and shows the snackbar `Dropped %s` with `Undo`, which restores the previous decision with `set`. Tapping a name opens `NameSheet`.
- `chipSheet`: kind icon, the name, and `Place · suggested from N entries`. Then one card per `Source` showing the day · time and that sentence as a `TranscriptLine` that plays in place, or the name alone when `text` is null. For places only, the `Want to go back` switch, which calls `wantToReturn`. Then `Drop` and `Keep`.
- Tapping a quote row opens `onOpenEntry(id, startMs)`.
- On open, when paired, it calls `refreshEntries(ids of week entries + tellings)` once on IO and then recomputes.
- Locked shows the same `StatusBlock` as Home. When `names.load` throws, the chips show read-only as suggestions without ✓/✕, with `DiaryLog.w`.

- [ ] **Step 1: Write the failing test**

```kotlin
@Test fun range_label() {
    assertEquals("21–27 Dec", ReviewText.rangeLabel(About.Range("2026-12-21", "2026-12-27"), Locale.UK))
    assertEquals("28 Dec – 3 Jan", ReviewText.rangeLabel(About.Range("2026-12-28", "2027-01-03"), Locale.UK))
}
@Test fun days_label() = assertEquals("Tue, Thu, Sat", ReviewText.daysLabel(listOf(tue, thu, sat), Locale.UK))
@Test fun names_are_isolated() = assertEquals("\u2068وادي دجلة\u2069", ReviewText.isolate("وادي دجلة"))
@Test fun chip_label_truncates_after_24() = assertEquals(24 + 1, ReviewText.chipLabel("a".repeat(30)).length)
```

- [ ] **Step 2: Run test to verify it fails**

Run: `nix run .#phone-app -- test -- --tests 'nixconf.grove.ReviewTextTest'`
Expected: FAIL, because `ReviewText` is unresolved.

- [ ] **Step 3: Implement** `ReviewText`, `NameChip` (with an LTR and RTL preview of the suggested and kept chips using the page's names), the drawables, `SentencePlayback`, `NameSheet` (Material 3 `ModalBottomSheet` with `containerColor = MaterialTheme.colorScheme.surface`, the scrim from `colorScheme.scrim`) and `ReviewScreen`, following the frames above. Add all Review strings from the Copy table.

- [ ] **Step 4: Run tests to verify they pass**

Run: `nix run .#phone-app -- test`
Expected: PASS: JVM tests and lint, with no `HardcodedText` or missing-translation errors.

- [ ] **Step 5: Commit**

```bash
git add apps/phone/grove/src apps/phone/core/src
git commit -m "grove: the weekly review, one page (1A), day marks (2A), inline keep/drop chips (3A)"
```

### Task 8: Search client and model (5B)

**Files:**
- Modify: `apps/phone/grove/src/main/java/nixconf/grove/sync/BrainClient.kt` (`search`)
- Modify: `apps/phone/grove/src/main/java/nixconf/grove/sync/BrainSync.kt` (`search`)
- Modify: `apps/phone/grove/src/test/java/nixconf/grove/sync/FakeBrain.kt` (`GET /v1/search`)
- Create: `apps/phone/grove/src/main/java/nixconf/grove/SearchModel.kt`
- Test: `apps/phone/grove/src/test/java/nixconf/grove/SearchModelTest.kt`, `apps/phone/grove/src/test/java/nixconf/grove/sync/SearchClientTest.kt`

**Interfaces:**
- Consumes: `Entry`, `Analysis`, `Transcript`, `NameFold`, `shownMood`, `MoodGuess` (Tasks 1, 3, 4)
- Produces:
  - `@Serializable data class SearchHit(@SerialName("entry_id") val entryId: String, @SerialName("sentence_idx") val sentenceIdx: Int, @SerialName("start_ms") val startMs: Long, @SerialName("end_ms") val endMs: Long, val text: String, val score: Double, val via: String)`
  - `@Serializable data class SearchResponse(val hits: List<SearchHit>, val semantic: Boolean = true)`
  - `data class ServerFilters(val from: String? = null, val to: String? = null, val kind: String? = null, val person: String? = null, val place: String? = null)`
  - `BrainClient.search(q: String, filters: ServerFilters, mode: String = "both", limit: Int = 50): SearchResponse`. Each value is UTF-8 percent-encoded (`URLEncoder` with `+` replaced by `%20`), and empty filters are left out.
  - `sealed interface SearchOutcome { data class Answered(val response: SearchResponse) : SearchOutcome; data object Unreachable : SearchOutcome; data object NotPaired : SearchOutcome }`; `BrainSync.search(q: String, filters: ServerFilters): SearchOutcome`. `IOException` and 5xx give `Unreachable`. 401 `revoked`/`unknown_device`, or not paired, gives `NotPaired`.
  - `enum class DateFilter(val days: Long?) { Any(null), Week(7), Month(30), Year(365) }`
  - `data class SearchFilters(val date: DateFilter = DateFilter.Any, val person: String? = null, val place: String? = null, val kind: Kind? = null, val mood: Int? = null)`
  - `data class GroupHit(val sentenceIdx: Int, val startMs: Long?, val endMs: Long?, val text: String, val meaningOnly: Boolean)`
  - `data class HitGroup(val entry: Entry, val hits: List<GroupHit>)`
  - `object SearchModel` with:
    - `serverFilters(f: SearchFilters, today: LocalDate): ServerFilters`: `from = today - (days-1) - 1 day` and `to = today + 1 day`, as ISO dates, so the brain's UTC days cover the local days; `kind = f.kind?.name`; `person`, `place` as given; no mood
    - `localDays(f: SearchFilters, today: LocalDate): ClosedRange<LocalDate>?`
    - `group(hits: List<SearchHit>, entries: Map<String, Entry>, f: SearchFilters, today: LocalDate, guesses: Map<String, MoodGuess>): List<HitGroup>`: drops hits for entries that are missing or hidden; keeps entries whose `journalDay()` is in `localDays`; keeps the mood when `shownMood(entry, guess)?.scale == f.mood`; groups by entry in order of first (best) hit; sorts sentences by `sentenceIdx`; sets `meaningOnly = via == "semantic"`
    - `typedHits(q: String, entries: List<Entry>): List<SearchHit>`: for non-hidden `typed` entries, a line matches when it holds every folded word of `q` (`NameFold.fold`, split on whitespace); `via = "fts"`, `startMs = endMs = -1`
    - `filterOnly(f: SearchFilters, entries: List<Entry>, analyses: Map<String, Analysis>, transcripts: Map<String, Transcript>, etags: Map<String, String?>, today: LocalDate, guesses: Map<String, MoodGuess>): List<HitGroup>`: for an empty query with a person or place set, the offline path. It takes entries whose analysis mentions that `(kind, folded name)`, and each such mention's sentence (which needs a matching etag) becomes a hit. It then applies the same date, kind and mood rules, newest first.
    - `sentenceCount(groups: List<HitGroup>): Int`
  - In `group`, a hit with `startMs < 0` becomes `GroupHit(startMs = null, endMs = null)`, so there is no ▶ and a tap opens the entry at the top.

- [ ] **Step 1: Write the failing tests**

```kotlin
// SearchModelTest (Cairo, today Sun 27 Dec 2026)
@Test fun groups_by_entry_best_first_sentences_in_order() {
    // server hits, best first: (e2,0,both) (e1,0,both) (e2,1,semantic) (o1,0,fts) (e2,2,semantic)
    val g = SearchModel.group(hits, entries, SearchFilters(), sun, emptyMap())
    assertEquals(listOf(e2.id, e1.id, o1.id), g.map { it.entry.id })
    assertEquals(listOf(0, 1, 2), g[0].hits.map { it.sentenceIdx })
    assertEquals(listOf(false, true, true), g[0].hits.map { it.meaningOnly })
    assertEquals(5, SearchModel.sentenceCount(g))
}
@Test fun date_filter_is_local_days() {
    val f = SearchFilters(date = DateFilter.Week)
    assertEquals(ServerFilters(from = "2026-12-20", to = "2026-12-28"), SearchModel.serverFilters(f, sun))
    // entry Mon 21 00:30 Cairo (Sun 20 22:30 UTC) kept; entry Sun 20 23:00 Cairo dropped
}
@Test fun mood_filter_uses_the_shown_mood()       // tap 2 kept; untapped with guess 2 kept; tap 3 with guess 2 dropped
@Test fun hits_for_hidden_or_missing_entries_are_dropped()
@Test fun typed_text_is_searched_on_the_phone() {
    val h = SearchModel.typedHits("الشقه", listOf(entryOn(sat, kind = Kind.typed, text = "Signed nothing yet. لسه بفكر في الشقة.")))
    assertEquals(1, h.size); assertEquals(-1L, h[0].startMs)
}
@Test fun a_person_filter_without_text_runs_offline() // analyses mention "تيتا" in e2, e4 -> 2 groups, the mention sentences as hits
// SearchClientTest (FakeBrain)
@Test fun sends_filters_and_reads_semantic_false() {
    brain.searchAnswer = """{"hits":[],"semantic":false}"""
    val r = client.search("الشقة ", ServerFilters(person = "تيتا"))
    assertFalse(r.semantic)
    assertTrue(brain.calls.last().startsWith("GET /v1/search?q=%D8%A7%D9%84%D8%B4%D9%82%D8%A9%20&limit=50&mode=both&person=%D8%AA"))
}
@Test fun unreachable_is_an_outcome_not_a_crash()   // transport throws IOException -> Unreachable
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `nix run .#phone-app -- test -- --tests 'nixconf.grove.SearchModelTest' --tests 'nixconf.grove.sync.SearchClientTest'`
Expected: FAIL, because `SearchModel` is unresolved.

- [ ] **Step 3: Implement** `SearchModel.kt`, `BrainClient.search`, `BrainSync.search` and the FakeBrain route. The route records `"GET <target>"` in `calls` and answers `searchAnswer`.

- [ ] **Step 4: Run tests to verify they pass**

Run: `nix run .#phone-app -- test -- --tests 'nixconf.grove.SearchModelTest' --tests 'nixconf.grove.sync.SearchClientTest'`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add apps/phone/grove/src
git commit -m "grove: search client and model: filters, local days, hits grouped by entry (5B)"
```

### Task 9: The Search screen (4A) and opening an entry at a sentence

**Files:**
- Create: `apps/phone/grove/src/main/java/nixconf/grove/ui/SearchScreen.kt`
- Create: `apps/phone/grove/src/main/java/nixconf/grove/ui/SearchSession.kt`
- Modify: `apps/phone/grove/src/main/java/nixconf/grove/ui/EntryScreen.kt` (`atMs`)
- Modify: `apps/phone/grove/src/main/java/nixconf/grove/ui/DiaryActivity.kt` (route `Page.Search`, pass `atMs`, hold `SearchSession`)
- Modify: `apps/phone/grove/src/main/res/values/strings.xml`
- Test: `apps/phone/grove/src/test/java/nixconf/grove/SearchSessionTest.kt`

**Interfaces:**
- Consumes: `SearchModel`, `BrainSync.search`, `SearchOutcome`, `SentencePlayback`, `NameChip`, `Page.Entry(id, atMs)`, `loadGuesses` (Tasks 6–8)
- Produces:
  - `sealed interface SearchState { data object Idle; data object Searching; data class Results(val groups: List<HitGroup>, val wordsOnly: Boolean); data class Empty(val wordsOnly: Boolean); data object Offline; data object NotPaired }`
  - `fun searchState(q: String, f: SearchFilters, outcome: SearchOutcome?, local: List<HitGroup>): SearchState`:
    - blank `q` with no person or place: `Idle`
    - blank `q` with a person or place: `Results(local)`, or `Empty` when `local` is empty
    - `Unreachable`: `Offline`
    - `NotPaired`: `NotPaired`
    - `Answered`: groups from the answer plus the typed hits, with `wordsOnly = !semantic`
  - `class SearchSession { var query: String; var filters: SearchFilters; var state: SearchState; fun clear() }` is held in `Root`'s `remember` and cleared on `ON_STOP`, so Back from an entry returns to the same results without another call
  - `@Composable internal fun SearchScreen(app: GroveServices, session: SearchSession, onBack: () -> Unit, onOpenEntry: (id: String, atMs: Long?) -> Unit, onSync: () -> Unit)`
  - `EntryScreen(..., atMs: Long? = null)`: after the entry and player load, it calls `seekTo(atMs)` then `play()` once (`rememberSaveable` flag `cued`). `TranscriptBody` then highlights the sentence through `playingSentence` and `bringIntoView` keeps it on screen. A typed entry ignores `atMs`.

Behaviour, frame by frame:
- The head is ←, then a field with 🔍 and ✕ clear (`Search your diary`, `TextDirection.Content`), then a row of filter chips that scrolls sideways.
- A chip with a value shows that value (isolated) and ✕.
- `Person` and `Place` open the filter sheet. It lists kept names solid and current suggestions dashed (`NameChip(onKeep = null, onDrop = null)`), gathered from cached analyses, then `Clear` and `Show N entries`, where N counts entries locally.
- `Any time`, `Kind` and `Mood` each open a small menu: the four `DateFilter` values, the three kinds (`kindLabel`), and the scales 1–5 drawn as `MoodMark`.
- A search runs on IME Search and on every filter change, with no search per keystroke.
- `Results` shows the count line, then per group a header (weekday date · time · `duration` or `N words`), a `MoodMark` (dashed for a guess) and a chevron that opens the entry at the top. Then the hit sentences: time, sentence text (the query's folded words in `accent` SemiBold), `≈ close in meaning` when `meaningOnly`, and a ▶ that plays in place through `SentencePlayback` (none without `startMs`). Tapping a sentence calls `onOpenEntry(id, startMs)`.
- `wordsOnly` adds the warning hint line above the results.
- `Offline` shows the `StatusBlock` with `ic_cloud_off` and `Try again`. `NotPaired` shows a `StatusBlock` with `Open Sync`. `Empty` shows a `StatusBlock` with `ic_search`.

- [ ] **Step 1: Write the failing test**

```kotlin
@Test fun blank_query_without_names_is_idle() = assertEquals(SearchState.Idle, searchState("  ", SearchFilters(), null, emptyList()))
@Test fun a_name_filter_alone_uses_the_local_groups() = assertEquals(SearchState.Results(local, false), searchState("", SearchFilters(person = "تيتا"), null, local))
@Test fun unreachable_is_offline() = assertEquals(SearchState.Offline, searchState("الشقة", SearchFilters(), SearchOutcome.Unreachable, emptyList()))
@Test fun semantic_false_is_words_only() // Answered(hits of e1, semantic=false) -> Results(wordsOnly = true)
@Test fun no_hits_is_empty_and_keeps_words_only() // Answered([], false) -> Empty(true)
```

- [ ] **Step 2: Run test to verify it fails**

Run: `nix run .#phone-app -- test -- --tests 'nixconf.grove.SearchSessionTest'`
Expected: FAIL, because `searchState` is unresolved.

- [ ] **Step 3: Implement** `searchState`, `SearchSession`, `SearchScreen`, the `EntryScreen` `atMs` cue, and the `DiaryActivity` routing (Home's search icon opens `Page.Search`; hits call `open(Page.Entry(id, atMs))`). Add all Search strings from the Copy table.

- [ ] **Step 4: Run tests to verify they pass**

Run: `nix run .#phone-app -- test`
Expected: PASS: all modules' JVM tests and lint.

- [ ] **Step 5: Commit**

```bash
git add apps/phone/grove/src
git commit -m "grove: search on its own screen (4A); a hit opens the entry at its sentence, playing"
```

### Task 10: Whole-branch check and the CI alpha

**Files:**
- None new.

**Interfaces:**
- Consumes: everything above.

- [ ] **Step 1: Run the repo checks**

Run: `nix run .#phone-app -- test` and `just check` (or the raw commands in `justfile`), both at once.
Expected: both PASS. `nix run .#fleet -- affects` prints `Affects: (none)`, because only the phone app and docs changed.

- [ ] **Step 2: Rebase, push, open the PR**

Run: `git rebase origin/main` (once #151 merges, its commits drop out), then `agent-push`, then `gh pr create --base main --title "Grove: weekly review and search" --body "<summary, the Affects line, links to design/grove-review/decision.md and this plan>"`. If #151 is still open, say in the body that the PR carries its three design commits.
Expected: the PR URL.

- [ ] **Step 3: CI alpha build check**

Wait with T3's `watch_pull_request`, not a `gh` loop. The `phone` workflow must pass "JVM tests and lint" and "Build Pollen α, Grove α, …". Its release `grove-alpha-grove-review-search` must hold a new `grove-alpha-<yyyymmdd-HHMM>-<sha7>.apk` built from the branch head.
Expected: green workflow and a download link for the Grove α APK. Hand the user that link and this checklist for the phone, with synthetic entries only:
  - The weekly nudge opens the review. So does the Home banner on the weekly day.
  - Tell first shows nothing about the week.
  - Recording the telling returns to the look page.
  - Dashed day marks show where there are no taps.
  - Keep, drop and undo work on a chip.
  - Search shows grouped hits, `≈ close in meaning`, Words only, and offline in airplane mode.
  - A hit opens the entry at its sentence, highlighted and playing.
  - Arabic names lay out right to left in chips and sentences.
