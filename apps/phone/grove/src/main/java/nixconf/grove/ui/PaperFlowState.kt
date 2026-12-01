package nixconf.grove.ui

import java.time.LocalDate
import nixconf.grove.DiaryJson
import nixconf.grove.WrittenOn
import nixconf.grove.WrittenOns

// The paper loop's steps as plain code (JVM tests), mockup A "Guided steps" plus C's
// "Save, next": Photograph → Read aloud → When was it written? → Saved → Next entry. The
// screens (PaperFlow.kt) do the writes; this only says where the loop is and what a tap
// commits to the entry.

/** One entry's steps; [Saved] is the screen after Save, with Next entry and Done. */
enum class PaperStep { Photos, Read, WrittenOn, Saved }

/**
 * Where the loop is: [step], the entry being read in ([entryId], null until the first photo or
 * the recording made it), the written-on on screen ([writtenOn]: a draft until Save, then what
 * was saved) and the one saved for the entry before ([previous]), which the next one starts at.
 */
data class PaperFlowState(val step: PaperStep, val entryId: String?, val writtenOn: WrittenOn?, val previous: WrittenOn?) {
    /** Four strings for rememberSaveable: the step, the id and both written-ons as JSON ("" for none). */
    fun encode(): List<String> = listOf(
        step.name,
        entryId.orEmpty(),
        writtenOn?.let { DiaryJson.encodeToString(WrittenOn.serializer(), it) }.orEmpty(),
        previous?.let { DiaryJson.encodeToString(WrittenOn.serializer(), it) }.orEmpty(),
    )

    companion object {
        /** A session's first entry: the camera, nothing captured, nothing to start from. */
        val start = PaperFlowState(PaperStep.Photos, null, null, null)

        /** [encode]'s inverse; anything it can't read is [start]. */
        fun decode(saved: List<String>): PaperFlowState = try {
            val step = PaperStep.valueOf(saved[0])
            fun w(s: String) = s.takeIf { it.isNotEmpty() }?.let { DiaryJson.decodeFromString(WrittenOn.serializer(), it) }
            PaperFlowState(step, saved[1].ifEmpty { null }, w(saved[2]), w(saved[3]))
        } catch (e: Exception) {
            start
        }
    }
}

/** What happens in the loop. */
sealed interface PaperEvent {
    /** The camera's "Read aloud" with shots: they made (or went into) entry [entryId]. */
    data class Shots(val entryId: String) : PaperEvent

    /** The camera's Skip: read aloud with no photo (the recording makes the entry). */
    data object SkipPhotos : PaperEvent

    /**
     * The reading ended: saved, or cancelled. [entryId] is the entry left afterwards (with
     * photos, it stays even when the recording was cancelled), null when nothing was kept.
     */
    data class ReadDone(val entryId: String?, val today: LocalDate) : PaperEvent

    /** A chip, wheel or the guess switch changed the written-on on screen. */
    data class Pick(val writtenOn: WrittenOn) : PaperEvent

    /**
     * Save: [writtenOn] (what was on screen at the tap, and what was written) is saved, then
     * the Saved screen. Carried in the event, so a pick landing while it is written can't
     * change what the loop says was saved.
     */
    data class Save(val writtenOn: WrittenOn) : PaperEvent

    /**
     * C's one tap, only while [writtenOn] is the one saved for the entry before
     * ([PaperFlowState.previous]): saves it and goes straight to the next entry's camera.
     */
    data class SaveNext(val writtenOn: WrittenOn) : PaperEvent

    /** The Saved screen's Next entry. */
    data object NextEntry : PaperEvent

    /** Leaving the loop (close, back, Done): nothing more is written. */
    data object Abandon : PaperEvent
}

object PaperFlow {
    /** The next state. An event that doesn't belong to the current step changes nothing. */
    fun next(state: PaperFlowState, event: PaperEvent): PaperFlowState = when (event) {
        is PaperEvent.Shots -> if (state.step == PaperStep.Photos) state.copy(step = PaperStep.Read, entryId = event.entryId) else state
        PaperEvent.SkipPhotos -> if (state.step == PaperStep.Photos) state.copy(step = PaperStep.Read, entryId = null) else state
        is PaperEvent.ReadDone -> when {
            state.step != PaperStep.Read -> state
            event.entryId == null -> nextEntry(state.previous)
            // Pre-filled, not saved: from the entry before, or today (a page written today).
            else -> state.copy(step = PaperStep.WrittenOn, entryId = event.entryId, writtenOn = state.previous ?: WrittenOns.day(event.today))
        }
        is PaperEvent.Pick -> if (state.step == PaperStep.WrittenOn) state.copy(writtenOn = event.writtenOn) else state
        is PaperEvent.Save -> if (state.step == PaperStep.WrittenOn) state.copy(step = PaperStep.Saved, writtenOn = event.writtenOn) else state
        is PaperEvent.SaveNext -> if (allowsSaveNext(state, event.writtenOn)) nextEntry(event.writtenOn) else state
        PaperEvent.NextEntry -> if (state.step == PaperStep.Saved) nextEntry(state.writtenOn) else state
        PaperEvent.Abandon -> nextEntry(state.previous)
    }

    /** Whether the written-on step offers "Save, next": there is a previous entry and the date on screen is exactly its. */
    fun canSaveNext(state: PaperFlowState): Boolean = allowsSaveNext(state, state.writtenOn)

    /** What [event] writes to the entry's written-on, if anything: only Save and an allowed Save, next. */
    fun saves(state: PaperFlowState, event: PaperEvent): WrittenOn? = when (event) {
        is PaperEvent.Save -> event.writtenOn.takeIf { state.step == PaperStep.WrittenOn }
        is PaperEvent.SaveNext -> event.writtenOn.takeIf { allowsSaveNext(state, it) }
        else -> null
    }

    private fun allowsSaveNext(state: PaperFlowState, w: WrittenOn?): Boolean =
        state.step == PaperStep.WrittenOn && state.previous != null && w == state.previous

    private fun nextEntry(previous: WrittenOn?) = PaperFlowState(PaperStep.Photos, null, null, previous)
}
