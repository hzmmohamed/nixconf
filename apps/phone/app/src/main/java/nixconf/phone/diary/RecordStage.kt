package nixconf.phone.diary

// RecordActivity's UI stage machine, kept as plain (Android-free) code so it is a JVM unit
// test rather than an instrumented/Robolectric one - this is exactly the part that silently
// regressed once already (R27): a *stale* Saved/Failed, replayed to a fresh collector from
// whatever the *previous* recording in this process left behind, used to be read as if it
// belonged to the launch currently on screen, jumping straight to the old entry's mood picker
// (or its error) and never getting back to showing the new recording in progress.

/** What the record screen shows, after the (fixed) permission check. */
sealed interface Stage {
    data object Recording : Stage
    data class Mood(val entryId: String) : Stage
    data class About(val entryId: String) : Stage
    data class Error(val message: String) : Stage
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
 * - [RecState.Saved]: moves to [Stage.Mood] when its id matches [Seen.entryId] - i.e. the entry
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
 *   [current] is kept unchanged: the stage must not jump to a mood picker for an entry this
 *   launch never made. If [current] is already [Stage.Mood] or [Stage.About] for that same
 *   entry (a rotation re-deriving from the unchanged Saved), [current] is kept.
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
        // Saved): keep the step the user reached instead of snapping About back to Mood.
        val alreadyWrappingUp = (current is Stage.Mood && current.entryId == state.entryId) ||
            (current is Stage.About && current.entryId == state.entryId)
        when {
            !belongsToThisLaunch -> current to seenThisLaunch
            alreadyWrappingUp -> current to seenThisLaunch.copy(entryId = state.entryId)
            else -> Stage.Mood(state.entryId) to seenThisLaunch.copy(entryId = state.entryId)
        }
    }
    is RecState.Failed -> when {
        !seenThisLaunch.started -> current to seenThisLaunch
        current is Stage.Error -> current to seenThisLaunch // same attempt, re-delivered
        else -> Stage.Error(state.message) to seenThisLaunch
    }
}
