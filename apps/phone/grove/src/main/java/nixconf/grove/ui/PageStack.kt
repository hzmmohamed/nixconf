package nixconf.grove.ui

// DiaryActivity's pages as a small back stack (Home at the bottom, always): opening a
// page pushes it, system Back and every back/close icon pop one level. Each page encodes
// to one string, so the stack survives rotation and process death as a plain string list.

sealed interface Page {
    data object Home : Page
    data class Entry(val id: String) : Page
    data object Write : Page
    data object Settings : Page
    data object Hidden : Page
    data object RecoveryKey : Page
    data object MoodWords : Page
    data object Sync : Page

    /** From paper: the paper loop (PaperFlow.kt). */
    data object Paper : Page

    /** One string: "home", "entry:<id>", "write", "settings", "hidden", "recovery-key", "mood-words", "sync", "paper". */
    fun encode(): String = when (this) {
        Home -> "home"
        is Entry -> "entry:$id"
        Write -> "write"
        Settings -> "settings"
        Hidden -> "hidden"
        RecoveryKey -> "recovery-key"
        MoodWords -> "mood-words"
        Sync -> "sync"
        Paper -> "paper"
    }

    companion object {
        /** [encode]'s inverse; null for anything else (a stack saved by another version). */
        fun decode(s: String): Page? = when {
            s == "home" -> Home
            s.startsWith("entry:") && s.length > "entry:".length -> Entry(s.removePrefix("entry:"))
            s == "write" -> Write
            s == "settings" -> Settings
            s == "hidden" -> Hidden
            s == "recovery-key" -> RecoveryKey
            s == "mood-words" -> MoodWords
            s == "sync" -> Sync
            s == "paper" -> Paper
            else -> null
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
