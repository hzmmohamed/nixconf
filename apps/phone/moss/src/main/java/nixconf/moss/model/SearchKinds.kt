package nixconf.moss.model

import java.util.Locale

/**
 * What search can show (decision 13A), each a switch in Settings. Moss's own words (help, apps,
 * dev, n, sun, w, day, moss) belong to none of them: they always work.
 */
enum class SearchKind(val label: String, val explain: String) {
    APPS("Apps", "Installed apps. Always on."),
    SHORTCUTS("App shortcuts", "Actions apps offer, like “New chat” in Signal."),
    DEVICES("Devices", "Your hosts by name: status, ssh and their pages."),
    COMMANDS("Commands", "Typed aliases: ssh b, t3 (the T3 link in the browser), d, kp, ph, photos…"),
    REMOTE("Remote actions", "Run on butternut over ssh: caffeine b, server b, play b. Exact alias only."),
    KEEPASS("KeePass search", "kp <words> opens KeePassDX searching for them. Moss never sees the vault."),
    FILES("Files", "Names in folders you pick. Opens in the default app."),
    ;

    companion object {
        val DEFAULT = setOf(APPS)

        fun parse(stored: Set<String>?): Set<SearchKind> =
            stored?.mapNotNull { s -> entries.firstOrNull { it.name == s } }?.toSet()?.plus(APPS) ?: DEFAULT
    }
}

/** Moss's own words: pages and actions inside Moss, never switched off. */
val MOSS_WORDS = setOf("moss", "apps", "help", "dev", "n", "sun", "w", "day")

/** The kind an entry is switched by, or null for Moss's own words. */
fun kindOf(e: Entry): SearchKind? = when (e) {
    is AppEntry -> SearchKind.APPS
    is ShortcutEntry -> SearchKind.SHORTCUTS
    is HostEntry -> SearchKind.DEVICES
    is FileEntry -> SearchKind.FILES
    is CommandEntry -> when {
        e.alias in MOSS_WORDS -> null
        e.alias == "?kp" -> SearchKind.KEEPASS
        e.isRemote -> SearchKind.REMOTE
        else -> SearchKind.COMMANDS
    }
}

/** Entries search may show with [on] switched on. */
fun searchable(entries: List<Entry>, on: Set<SearchKind>): List<Entry> = entries.filter { e -> kindOf(e)?.let { it in on } ?: true }

/** The drawer's A–Z list: apps not hidden, by label as a reader sorts it. */
fun drawerList(entries: List<Entry>, hidden: Set<String>): List<AppEntry> {
    val collator = java.text.Collator.getInstance(Locale.getDefault()).apply { strength = java.text.Collator.PRIMARY }
    return entries.filterIsInstance<AppEntry>().filter { it.id !in hidden && it.label.isNotBlank() }
        .sortedWith(compareBy(collator) { it: AppEntry -> it.label }.thenBy { it.id })
}

/** The letter heading an app sits under: its first letter, upper case; digits and symbols under "#". */
fun sectionOf(label: String): String {
    val c = label.trimStart().firstOrNull() ?: return "#"
    return if (c.isLetter()) c.uppercase(Locale.getDefault()) else "#"
}
