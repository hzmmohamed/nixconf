package nixconf.moss.model

/** How a command launches (spec §5.4); Launch.kt turns it into an intent. */
sealed interface CommandSpec {
    /** A Termux session running [args] (args[0] is the program under $PREFIX/bin). */
    data class Termux(val args: List<String>, val label: String) : CommandSpec

    data class Url(val url: String) : CommandSpec

    /** The clipboard's text shared to [pkg] (KDE Connect's device picker). */
    data class ShareText(val pkg: String) : CommandSpec

    data class Shortcut(val pkg: String, val id: String) : CommandSpec

    data class App(val pkg: String) : CommandSpec
}
