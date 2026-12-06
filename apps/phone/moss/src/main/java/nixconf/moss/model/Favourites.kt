package nixconf.moss.model

/** The stored favourites still present (uninstalled apps drop out), at most [max]. */
fun favourites(stored: List<String>, installed: Set<String>, max: Int = 6): List<String> =
    stored.filter { it in installed }.distinct().take(max)

/**
 * The stored favourites after a toggle of [id]: removed if present, else added after pruning
 * uninstalled ids (so a ghost never holds a slot). Null when six are already on home.
 */
fun toggleFavourite(stored: List<String>, id: String, installed: Set<String>, max: Int = 6): List<String>? {
    if (id in stored) return stored - id
    val live = stored.filter { it in installed }
    return if (live.size >= max) null else live + id
}

/** Favourites stay on home while nothing is typed, searching or not (spec §5.1). */
fun showFavourites(searching: Boolean, query: String): Boolean = !searching || query.isBlank()
