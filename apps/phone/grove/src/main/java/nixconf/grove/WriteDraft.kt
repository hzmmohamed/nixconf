package nixconf.grove

// The Write screen's flow (design system §7 Write): edit, Save (only with text), then the
// typed wrap-up; closing with text asks "Discard this entry?" inline first. Plain code, so the
// rules are JVM tests; the screen keeps one of these and draws its [WriteDraft.stage].

enum class WriteStage {
    Editing,

    /** "Discard this entry?" under the editor: Discard leaves, Keep writing goes back. */
    ConfirmDiscard,

    /** Save tapped, the entry being sealed. */
    Saving,

    /** Sealed: the typed wrap-up. */
    Saved,

    /** Off the screen: closed empty, discarded, or Done after the wrap-up. */
    Left,
}

/** [text] as typed, the [stage], and whether the last Save failed ([saveFailed]). */
data class WriteDraft(
    val text: String = "",
    val stage: WriteStage = WriteStage.Editing,
    val saveFailed: Boolean = false,
) {
    /** Save is on (ink) only while editing something that isn't blank. */
    val canSave: Boolean get() = stage == WriteStage.Editing && text.isNotBlank()

    /** Typing, while the editor is shown (it stays shown under the confirmation). */
    fun edit(text: String): WriteDraft =
        if (stage == WriteStage.Editing || stage == WriteStage.ConfirmDiscard) copy(text = text) else this

    /**
     * Close or system Back: nothing written leaves at once; text asks first; Back again on the
     * question keeps writing; while saving nothing happens; after Save it is Done.
     */
    fun close(): WriteDraft = when (stage) {
        WriteStage.Editing -> copy(stage = if (text.isBlank()) WriteStage.Left else WriteStage.ConfirmDiscard)
        WriteStage.ConfirmDiscard -> copy(stage = WriteStage.Editing)
        WriteStage.Saving -> this
        WriteStage.Saved, WriteStage.Left -> copy(stage = WriteStage.Left)
    }

    fun keepWriting(): WriteDraft = if (stage == WriteStage.ConfirmDiscard) copy(stage = WriteStage.Editing) else this

    fun discard(): WriteDraft = if (stage == WriteStage.ConfirmDiscard) copy(stage = WriteStage.Left) else this

    fun save(): WriteDraft = if (canSave) copy(stage = WriteStage.Saving, saveFailed = false) else this

    /** The entry is sealed: on to the wrap-up. */
    fun saved(): WriteDraft = if (stage == WriteStage.Saving) copy(stage = WriteStage.Saved) else this

    /** Sealing failed: back to the editor, text kept, with the failure shown. */
    fun failed(): WriteDraft = if (stage == WriteStage.Saving) copy(stage = WriteStage.Editing, saveFailed = true) else this

    /** The wrap-up's Done. */
    fun done(): WriteDraft = if (stage == WriteStage.Saved) copy(stage = WriteStage.Left) else this
}

/** Words in [text] as the wrap-up's caption counts them ("38 words"): runs between spaces. */
fun wordCount(text: String): Int = text.split(Regex("\\s+")).count { it.isNotEmpty() }
