package nixconf.moss.model

/** The stored favourites still present (uninstalled apps drop out), at most [max]. */
fun favourites(stored: List<String>, installed: Set<String>, max: Int = 6): List<String> =
    stored.filter { it in installed }.distinct().take(max)

/**
 * The stored favourites after a toggle of [id]: removed if present, else added. Only present
 * ids count against [max]; missing ones stay stored (a shortcut is missing while Moss isn't
 * the home app, an app while it updates) and show again when they're back. Null when full.
 */
fun toggleFavourite(stored: List<String>, id: String, installed: Set<String>, max: Int = 6): List<String>? {
    if (id in stored) return stored - id
    return if (stored.count { it in installed } >= max) null else stored + id
}

/** Favourites stay on home while nothing is typed, searching or not (spec §5.1). */
fun showFavourites(searching: Boolean, query: String): Boolean = !searching || query.isBlank()
