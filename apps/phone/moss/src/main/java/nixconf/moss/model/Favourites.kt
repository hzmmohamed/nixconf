package nixconf.moss.model

/** The stored favourites still present (uninstalled apps drop out), at most [max]. */
fun favourites(stored: List<String>, installed: Set<String>, max: Int = 6): List<String> =
    stored.filter { it in installed }.distinct().take(max)
