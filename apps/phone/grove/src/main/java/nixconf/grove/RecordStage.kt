package nixconf.grove

// RecordActivity's UI stage machine, kept as plain (Android-free) code so it is a JVM unit
// test rather than an instrumented/Robolectric one - this is exactly the part that silently
// regressed once already (R27): a *stale* Saved/Failed, replayed to a fresh collector from
// whatever the *previous* recording in this process left behind, used to be read as if it
// belonged to the launch currently on screen, jumping straight to the old entry's wrap-up
// (or its error) and never getting back to showing the new recording in progress.

/** What the record screen shows, after the (fixed) permission check. */
sealed interface Stage {
    data object Recording : Stage

    /** After Stop: "Saved · m:ss", mood, words and day on one sheet (Wrap-up A). */
    data class WrapUp(val entryId: String, val durationMs: Long) : Stage

    /** The paused entry, [durationMs] of audio so far (0: not known yet); Resume, Stop or Cancel. */
    data class Paused(val entryId: String, val durationMs: Long) : Stage
    data class Error(val reason: FailReason) : Stage
}

/**
 * What *this launch* (one claimed attempt - reset on a fresh [DiaryRecording.begin], which is
 * also what a genuinely new intent to an already-open RecordActivity triggers) has itself
 * observed from [DiaryRecording.state] so far. [started] once [RecState.Starting] or
 * [RecState.Recording] has arrived for this launch; [entryId] once [RecState.Recording] has
 * named one - used to check a later [RecState.Saved] actually belongs to this launch before
 * treating it as "done" (not a stale value left over from whatever the previous launch did).
 */
data class Seen(val started: Boolean = false, val entryId: String? = null)

/**
 * Pure transition: what the next [state] [DiaryRecording.state] emitted does to [current]'s
 * stage and to [seenThisLaunch], given what this launch has observed so far.
 *
 * - [RecState.Idle]: nothing has even been claimed yet - no change.
 * - [RecState.Starting]/[RecState.Recording]: always (re)shows [Stage.Recording] and marks
 *   this launch as [Seen.started]; [RecState.Recording] also records its entry id. A fresh
 *   [RecState.Starting] clears any previously-seen id (a new attempt, even one that follows a
 *   previous attempt - from the same launch, re-claimed after a [RecState.Failed] - that got
 *   as far as naming an entry).
 * - [RecState.Saved]: moves to [Stage.WrapUp] when its id matches [Seen.entryId] - i.e. the entry
 *   *this launch* itself saw reach [RecState.Recording] - or, when this launch saw
 *   [RecState.Starting] but never actually recorded an entry id ([Seen.started] true,
 *   [Seen.entryId] still null): `StateFlow` conflation can skip straight from a fresh
 *   collector's first delivery past [RecState.Recording] to [RecState.Saved] if
 *   [DiaryRecording.start] reaches [RecState.Saved] quickly (e.g. a Stop queued while still
 *   Starting, honoured the instant Recording is reached) - [DiaryRecording.begin]'s
 *   exclusivity means there is only ever one attempt in flight per launch, so a
 *   [RecState.Saved] arriving once this launch is known to have started something is
 *   unambiguously that attempt's, id or no id ever actually observed. Otherwise (nothing seen
 *   at all - a stale value from before this launch did anything, or a different id entirely)
 *   [current] is kept unchanged: the stage must not jump to a wrap-up for an entry this
 *   launch never made. If [current] is already [Stage.WrapUp] for that same entry (a rotation
 *   re-deriving from the unchanged Saved), [current] is kept.
 * - [RecState.Paused]: always [Stage.Paused], and this launch now owns that entry ([Seen]
 *   started, with its id): a paused entry is live, never a stale leftover - a launch whose
 *   [DiaryRecording.begin] it refused shows it - so its later Saved (Stop) goes to the
 *   wrap-up and its Discarded (Cancel) closes the screen.
 * - [RecState.Failed]: moves to [Stage.Error] as long as this launch saw at least
 *   [RecState.Starting] (a failure can happen before an entry even gets an id) - never for a
 *   stale [RecState.Failed] left over from before this launch did anything. An existing
 *   [Stage.Error] is kept as is.
 */
fun nextStage(current: Stage, seenThisLaunch: Seen, state: RecState): Pair<Stage, Seen> = when (state) {
    RecState.Idle -> current to seenThisLaunch
    RecState.Starting -> Stage.Recording to Seen(started = true, entryId = null)
    is RecState.Recording -> Stage.Recording to Seen(started = true, entryId = state.entryId)
    is RecState.Saved -> {
        val belongsToThisLaunch = seenThisLaunch.entryId == state.entryId ||
            (seenThisLaunch.started && seenThisLaunch.entryId == null)
        // Already past Recording for this very entry (a rotation re-derives from the same
        // Saved): keep the wrap-up as it is.
        val alreadyWrappingUp = current is Stage.WrapUp && current.entryId == state.entryId
        when {
            !belongsToThisLaunch -> current to seenThisLaunch
            alreadyWrappingUp -> current to seenThisLaunch.copy(entryId = state.entryId)
            else -> Stage.WrapUp(state.entryId, state.durationMs) to seenThisLaunch.copy(entryId = state.entryId)
        }
    }
    is RecState.Paused -> Stage.Paused(state.entryId, state.durationMs) to Seen(started = true, entryId = state.entryId)
    // The screen closes instead ([cancelledThisLaunch]); the stage itself stays.
    is RecState.Discarded -> current to seenThisLaunch
    is RecState.Failed -> when {
        !seenThisLaunch.started -> current to seenThisLaunch
        current is Stage.Error -> current to seenThisLaunch // same attempt, re-delivered
        else -> Stage.Error(state.reason) to seenThisLaunch
    }
}

/**
 * Whether [state] is this launch's own recording, cancelled: the record screen then closes.
 * Same ownership rule as [RecState.Saved] in [nextStage], so a stale Discarded left by an
 * earlier launch never closes a new one.
 */
fun cancelledThisLaunch(seenThisLaunch: Seen, state: RecState): Boolean =
    state is RecState.Discarded &&
        (seenThisLaunch.entryId == state.entryId || (seenThisLaunch.started && seenThisLaunch.entryId == null))

// rememberSaveable keeps the stage as two plain strings (no Parcelable): a kind tag and the
// one payload each variant needs. Kept here, next to [Stage], so a round trip is a JVM test.
private const val KIND_RECORDING = "recording"
private const val KIND_WRAP_UP = "wrapUp"
private const val KIND_ERROR = "error"
private const val KIND_PAUSED = "paused"

fun Stage.encode(): Pair<String, String?> = when (this) {
    Stage.Recording -> KIND_RECORDING to null
    is Stage.WrapUp -> KIND_WRAP_UP to "$entryId/$durationMs" // a ULID never holds '/'
    is Stage.Error -> KIND_ERROR to reason.name
    is Stage.Paused -> KIND_PAUSED to "$entryId/$durationMs"
}

/** The inverse of [encode]; anything it can't read is [Stage.Recording] (the safe start). */
fun decodeStage(kind: String, payload: String?): Stage = when (kind) {
    KIND_WRAP_UP -> payload?.split('/')?.takeIf { it.size == 2 }?.let { (id, ms) ->
        ms.toLongOrNull()?.let { Stage.WrapUp(id, it) }
    } ?: Stage.Recording
    KIND_PAUSED -> payload?.split('/')?.takeIf { it.size == 2 }?.let { (id, ms) ->
        ms.toLongOrNull()?.let { Stage.Paused(id, it) }
    } ?: Stage.Recording
    KIND_ERROR -> Stage.Error(FailReason.entries.firstOrNull { it.name == payload } ?: FailReason.Start)
    else -> Stage.Recording
}

/** What a paused entry's notification Resume / Stop (when they need the unlock) or Home's Resume asks the record screen to do. */
enum class PausedAction { Resume, Stop }

/**
 * What the record screen does at launch about a paused entry. [New]: nothing paused, record.
 * [Ask]: "Resume the paused entry, or save it and start new?". [Show]: the paused screen.
 * [Resume] / [Stop]: that, at once (with the unlock first if it needs one).
 */
enum class PausedLaunch { New, Ask, Show, Resume, Stop }

/**
 * Pure (RecordStageTest): Record from anywhere (tile, widget, Home, a nudge, paper) while an
 * entry is paused asks; the paused notification's body shows it; its actions and Home's
 * Resume ([action]) do theirs.
 */
fun pausedLaunch(paused: Boolean, fromNotification: Boolean, action: PausedAction?): PausedLaunch = when {
    !paused -> PausedLaunch.New
    action == PausedAction.Resume -> PausedLaunch.Resume
    action == PausedAction.Stop -> PausedLaunch.Stop
    fromNotification -> PausedLaunch.Show
    else -> PausedLaunch.Ask
}

/**
 * Which line the paused screen and notification carry (decision.md: reason-specific copy).
 * [You]: "Paused at 21:44". [MicTaken]: another app (or a call) took the microphone. [Closed]:
 * Grove was closed (or paused in an earlier process): no length, unlock to resume or stop.
 * [Refused]: a Resume or Stop didn't go through (L3).
 */
enum class PausedBody { You, MicTaken, Closed, Refused }

fun pausedBody(reason: PauseReason?, needsKey: Boolean, refused: Boolean): PausedBody = when {
    refused -> PausedBody.Refused
    needsKey || reason == PauseReason.Crash -> PausedBody.Closed
    reason == PauseReason.MicTaken -> PausedBody.MicTaken
    else -> PausedBody.You
}

/** Who took the microphone, as far as Android says. */
sealed interface MicTaker {
    data class App(val name: String) : MicTaker
    data object Call : MicTaker
    data object Unknown : MicTaker
}

/**
 * [appLabel] when Android names the app (it doesn't to ordinary apps today: a recording's
 * client package is system-only, so this is null unless that changes); else a phone call when
 * the audio mode says one is on ([inCall]); else "another app".
 */
fun micTaker(appLabel: String?, inCall: Boolean): MicTaker = when {
    !appLabel.isNullOrBlank() -> MicTaker.App(appLabel.trim())
    inCall -> MicTaker.Call
    else -> MicTaker.Unknown
}

