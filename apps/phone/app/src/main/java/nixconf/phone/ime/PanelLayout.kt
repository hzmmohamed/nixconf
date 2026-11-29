package nixconf.phone.ime

import nixconf.phone.drafts.Draft
import nixconf.phone.session.DictationSession
import nixconf.phone.session.SessionState

// The per-state decisions the panel renders: which two actions flank the
// mic, what the headline says, whether the third row is chips, a summary,
// or empty, and which drafts are worth offering. Kept out of Compose so
// they are testable on the JVM.

/** The two actions beside the mic; NONE: nothing there. */
enum class Flank { NONE, CANCEL, KEEP_ON, STOP_WAITING, SWITCH_AFTER, UNDO, COPY, INSERT, RETRY }

/** The two actions beside the mic, left then right. */
fun flanks(state: SessionState, retrying: Boolean): Pair<Flank, Flank> = when (state) {
    SessionState.Idle -> Flank.NONE to Flank.NONE
    is SessionState.Recording -> Flank.CANCEL to Flank.KEEP_ON
    is SessionState.Finishing -> Flank.STOP_WAITING to Flank.SWITCH_AFTER
    is SessionState.Done -> Flank.UNDO to Flank.COPY
    is SessionState.Kept -> when (state.reason) {
        // No speech: nothing to retry.
        DictationSession.NO_SPEECH -> Flank.NONE to Flank.NONE
        // Out of the field and discarded: copy is all that is left.
        DictationSession.UNDONE -> Flank.NONE to (if (state.draft.text != null) Flank.COPY else Flank.NONE)
        else -> if (state.draft.text != null) {
            Flank.INSERT to Flank.COPY
        } else if (retrying) {
            Flank.NONE to Flank.NONE
        } else {
            Flank.RETRY to Flank.NONE
        }
    }
}

/** The headline above the mic: a status line, the typed text, a kept draft, or a peek at a pending one. */
sealed interface Headline {
    /** Idle, recording, finishing (the meter is drawn by the caller). */
    data class Status(val line: String) : Headline

    /** Done: the text just typed. */
    data class Typed(val text: String) : Headline

    /** Kept: the reason, and the draft's text if it has one. */
    data class Kept(val line: String, val text: String?) : Headline

    /** Idle in a text field with a pending, not dismissed draft. */
    data class Peek(val draft: Draft) : Headline

    /** A field that gets no dictation at all (password, Grove's diary; not while recording or finishing). */
    data object NoDictation : Headline
}

/**
 * The headline for [state]; [elapsedMs] is the recording clock (0 outside
 * tests, since this function has no clock of its own). [offered] is the
 * panel's pending drafts, newest first; a no-dictation field shows [Headline.NoDictation]
 * unless a background recording or a finishing transcription is still live,
 * and a number field keeps its hint rather than peek at a draft.
 */
fun headline(
    state: SessionState,
    field: FieldKind,
    incognito: Boolean,
    offered: List<Draft>,
    dismissed: Set<String>,
    elapsedMs: Long = 0,
): Headline = when {
    state is SessionState.Recording -> Headline.Status(recordingText(elapsedMs, state))
    state is SessionState.Finishing -> Headline.Status(finishingText(state))
    field.noDictation -> Headline.NoDictation
    state is SessionState.Done -> Headline.Typed(state.text)
    state is SessionState.Kept -> Headline.Kept(keptText(state.reason), state.draft.text)
    // The hint (dictated words may not fit) matters more here than a draft.
    field == FieldKind.NUMERIC -> Headline.Status(idleText(field, incognito))
    else -> peeked(offered, dismissed)?.let { Headline.Peek(it) } ?: Headline.Status(idleText(field, incognito))
}

/**
 * The draft the idle panel offers: the newest of [offered] not hidden with
 * Not now, whatever order they arrive in; null when all are dismissed.
 */
fun peeked(offered: List<Draft>, dismissed: Set<String>): Draft? =
    offered.filter { it.id !in dismissed }.maxByOrNull { it.createdMs }

/** Below the flanks: drafts to tap through, the sessionSummary line, or nothing. */
enum class ThirdRow { CHIPS, SUMMARY, EMPTY }

/** The third row for [state]; [noDictation] (a password or diary field, idle) leaves it empty. */
fun thirdRow(state: SessionState, noDictation: Boolean): ThirdRow = when {
    noDictation -> ThirdRow.EMPTY
    state is SessionState.Recording || state is SessionState.Finishing -> ThirdRow.SUMMARY
    else -> ThirdRow.CHIPS
}

/**
 * Pending drafts worth offering, newest first. Drafts a server heard
 * nothing in stay listed in the app, not here.
 */
fun offered(pending: List<Draft>): List<Draft> =
    pending.filter { it.error != DictationSession.NOTHING_HEARD }.sortedByDescending { it.createdMs }
