package nixconf.grove.ui

// DiaryActivity's pages as a small back stack (Home at the bottom, always): opening a
// page pushes it, system Back and every back/close icon pop one level. Each page encodes
// to one string, so the stack survives rotation and process death as a plain string list.

import java.time.LocalDate
import java.time.format.DateTimeParseException
import nixconf.grove.About
import nixconf.grove.ReviewWeek

sealed interface Page {
    data object Home : Page

    /** One entry; [atMs] is where to play from (a search hit's sentence), when it came from one. */
    data class Entry(val id: String, val atMs: Long? = null) : Page

    /** Write; with [about], a typed telling about that review week. */
    data class Write(val about: About.Range? = null) : Page
    data object Settings : Page
    data object Hidden : Page
    data object RecoveryKey : Page
    data object MoodWords : Page
    data object Sync : Page

    /** From paper: the paper loop (PaperFlow.kt). */
    data object Paper : Page

    /** The weekly Review of the week starting [week] ([ReviewWeek.range]'s first day); null: the current one. */
    data class Review(val week: LocalDate? = null) : Page

    /** Search (its own screen, 4A). */
    data object Search : Page

    /**
     * One string: "home", "entry:<id>" or "entry:<id>@<ms>", "write" or "write:<from>:<to>",
     * "settings", "hidden", "recovery-key", "mood-words", "sync", "paper", "review" or
     * "review:<yyyy-mm-dd>", "search".
     */
    fun encode(): String = when (this) {
        Home -> "home"
        is Entry -> if (atMs == null) "entry:$id" else "entry:$id@$atMs"
        is Write -> if (about == null) "write" else "write:${about.from}:${about.to}"
        Settings -> "settings"
        Hidden -> "hidden"
        RecoveryKey -> "recovery-key"
        MoodWords -> "mood-words"
        Sync -> "sync"
        Paper -> "paper"
        is Review -> if (week == null) "review" else "review:$week"
        Search -> "search"
    }

    companion object {
        /** [encode]'s inverse; null for anything else (a stack saved by another version). */
        fun decode(s: String): Page? = when {
            s == "home" -> Home
            s.startsWith("entry:") -> entryOf(s.removePrefix("entry:"))
            s == "write" -> Write()
            s.startsWith("write:") -> s.removePrefix("write:").split(':').takeIf { it.size == 2 }
                ?.let { (from, to) -> ReviewWeek.rangeOf(from, to) }?.let { Write(it) }
            s == "settings" -> Settings
            s == "hidden" -> Hidden
            s == "recovery-key" -> RecoveryKey
            s == "mood-words" -> MoodWords
            s == "sync" -> Sync
            s == "paper" -> Paper
            s == "review" -> Review()
            s.startsWith("review:") -> try {
                Review(LocalDate.parse(s.removePrefix("review:")))
            } catch (e: DateTimeParseException) {
                null
            }
            s == "search" -> Search
            else -> null
        }

        private fun entryOf(rest: String): Entry? {
            val id = rest.substringBefore('@')
            if (id.isEmpty()) return null
            if ('@' !in rest) return Entry(id)
            val atMs = rest.substringAfter('@').toLongOrNull() ?: return null
            return Entry(id, atMs)
        }
    }
}

object PageStack {
    val initial: List<Page> = listOf(Page.Home)

    /** [page] on top; opening the page already on top again does nothing. */
    fun push(stack: List<Page>, page: Page): List<Page> = if (stack.lastOrNull() == page) stack else stack + page

    /** One level down; Home stays. */
    fun pop(stack: List<Page>): List<Page> = if (stack.size > 1) stack.dropLast(1) else stack

    fun encode(stack: List<Page>): List<String> = stack.map { it.encode() }

    /** A saved stack, with what no longer decodes dropped, always on Home. */
    fun decode(saved: List<String>): List<Page> {
        val pages = saved.mapNotNull(Page::decode).filter { it != Page.Home }
        return listOf(Page.Home) + pages
    }
}
