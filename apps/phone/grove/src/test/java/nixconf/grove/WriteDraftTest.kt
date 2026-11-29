package nixconf.grove

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WriteDraftTest {
    private val typed = WriteDraft().edit("Picked up bread on the way back.")

    @Test
    fun save_needs_text() {
        assertFalse(WriteDraft().canSave)
        assertFalse(WriteDraft().edit("   \n ").canSave)
        assertEquals(WriteStage.Editing, WriteDraft().save().stage)
        assertTrue(typed.canSave)
        assertEquals(WriteStage.Saving, typed.save().stage)
    }

    @Test
    fun closing_empty_leaves_at_once() {
        assertEquals(WriteStage.Left, WriteDraft().close().stage)
        assertEquals(WriteStage.Left, WriteDraft().edit(" ").close().stage)
    }

    @Test
    fun closing_with_text_asks_first() {
        val asking = typed.close()
        assertEquals(WriteStage.ConfirmDiscard, asking.stage)
        assertFalse(asking.canSave)
        // Keep writing, or Back again, returns to the text as it was.
        assertEquals(typed, asking.keepWriting())
        assertEquals(typed, asking.close())
        assertEquals(WriteStage.Left, asking.discard().stage)
    }

    @Test
    fun discard_only_from_the_question() {
        assertEquals(typed, typed.discard())
        assertEquals(typed, typed.keepWriting())
    }

    @Test
    fun saving_ignores_close_and_typing() {
        val saving = typed.save()
        assertEquals(saving, saving.close())
        assertEquals(saving, saving.edit("more"))
        assertEquals(saving, saving.save())
    }

    @Test
    fun saved_goes_to_the_wrap_up_and_done_leaves() {
        val saved = typed.save().saved()
        assertEquals(WriteStage.Saved, saved.stage)
        assertEquals(saved, saved.edit("more")) // the editor is gone
        assertEquals(WriteStage.Left, saved.done().stage)
        assertEquals(WriteStage.Left, saved.close().stage) // Back on the wrap-up is Done
    }

    @Test
    fun a_failed_save_keeps_the_text() {
        val failed = typed.save().failed()
        assertEquals(WriteStage.Editing, failed.stage)
        assertEquals(typed.text, failed.text)
        assertTrue(failed.saveFailed)
        assertFalse(failed.save().saveFailed) // a retry clears it
    }

    @Test
    fun saved_and_failed_only_while_saving() {
        assertEquals(typed, typed.saved())
        assertEquals(typed, typed.failed())
        assertEquals(typed, typed.done())
    }

    @Test
    fun word_count() {
        assertEquals(0, wordCount(""))
        assertEquals(0, wordCount("  \n "))
        assertEquals(7, wordCount("Picked up bread on the way back."))
        assertEquals(5, wordCount("  مشيت لحد الكوبري\nand back  "))
    }
}
