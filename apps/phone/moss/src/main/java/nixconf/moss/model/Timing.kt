package nixconf.moss.model

/** Milliseconds until the next minute starts (the clock and staleness tick on it). */
fun msToNextMinute(nowMs: Long): Long = 60_000L - nowMs % 60_000L

/** Time left before a still press counts as a long press, measured from the first touch. */
fun longPressLeft(downAt: Long, now: Long, timeout: Long): Long = (downAt + timeout - now).coerceAtLeast(0L)
