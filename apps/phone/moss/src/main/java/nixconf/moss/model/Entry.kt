package nixconf.moss.model

/** What search can open. Ids are stable across launches: frecency, favourites and gestures key on them. */
sealed interface Entry {
    val id: String
    val label: String
    val alias: String?
    val kind: Kind
}

enum class Kind { APP, COMMAND, HOST, SHORTCUT, FILE }

/** A launchable activity; id `app:<pkg>/<activity>`; [alias] is the user's own (long-press → Alias…). */
data class AppEntry(override val id: String, override val label: String, val pkg: String, override val alias: String? = null) : Entry {
    override val kind get() = Kind.APP
}

/** A built-in command (spec §5.4); id `cmd:<alias>`. */
data class CommandEntry(override val alias: String, override val label: String, val spec: CommandSpec) : Entry {
    override val id get() = "cmd:$alias"
    override val kind get() = Kind.COMMAND
}

/** A fleet host: opens its row of the device sheet; id `host:<name>`. */
data class HostEntry(val name: String, val role: String) : Entry {
    override val id get() = "host:$name"
    override val label get() = name
    override val alias: String? get() = null
    override val kind get() = Kind.HOST
}

/** An app's shortcut (LauncherApps); id `sc:<pkg>/<shortcutId>`; [appLabel] says whose it is. */
data class ShortcutEntry(val pkg: String, val shortcutId: String, override val label: String, val appLabel: String = "") : Entry {
    override val id get() = "sc:$pkg/$shortcutId"
    override val alias: String? get() = null
    override val kind get() = Kind.SHORTCUT
}

/** A file in a folder the user picked (decision 14B); id `file:<document uri>`; [folder] is where it sits. */
data class FileEntry(val uri: String, override val label: String, val folder: String, val mime: String?) : Entry {
    override val id get() = "file:$uri"
    override val alias: String? get() = null
    override val kind get() = Kind.FILE
}

/** A search hit; [matched] are ranges of [Entry.label] to draw in ink. */
data class Hit(val entry: Entry, val matched: List<IntRange>)
