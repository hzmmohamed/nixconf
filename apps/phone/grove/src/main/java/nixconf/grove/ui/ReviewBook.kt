package nixconf.grove.ui

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import nixconf.grove.NameBook

/** The keep/drop book as opened: [readOnly] when names.pdy is there but wouldn't open ([book] is then empty). */
internal data class OpenBook(val book: NameBook, val readOnly: Boolean)

/**
 * The Review's keep/drop book, loaded, edited and saved one at a time under one lock. An edit
 * looks at the book under that lock, so one queued before a stop (an Undo still on screen)
 * never saves over a names.pdy that wouldn't open after it: cleared, or [OpenBook.readOnly],
 * it changes nothing. [save] says whether it went; a failed save is put back.
 */
internal class ReviewBook(private val save: suspend (NameBook) -> Boolean) {
    private val lock = Mutex()
    private val mutable = MutableStateFlow<OpenBook?>(null)

    /** What is open: null before the load and after [clear]. */
    val open: StateFlow<OpenBook?> = mutable.asStateFlow()

    /** What the load found, the book and whether it is read-only together. */
    suspend fun opened(book: OpenBook) = lock.withLock { mutable.value = book }

    /** Drops the decrypted book (the screen stopped). */
    fun clear() {
        mutable.value = null
    }

    /** [edit] shows at once (a dropped chip goes straight away) and is saved; false when nothing changed. */
    suspend fun edit(edit: (NameBook) -> NameBook): Boolean = lock.withLock {
        val before = mutable.value ?: return@withLock false
        if (before.readOnly) return@withLock false
        val after = before.copy(book = edit(before.book))
        mutable.value = after
        val saved = save(after.book)
        if (!saved && mutable.value === after) mutable.value = before
        saved
    }
}
