package nixconf.grove

/**
 * The camera's tray of shots (CameraScreen): [shots] in the order they will be kept, and the
 * one being retaken, if any. A new shot replaces [retaking] in place, otherwise it goes at the
 * end. Remove and drag-to-reorder keep [retaking] pointing at the same shot. Pure, so the
 * screen's rules are tested on the JVM; [T] is whatever the screen keeps per shot.
 */
data class ShotTray<T>(val shots: List<T> = emptyList(), val retaking: Int? = null) {
    fun add(shot: T): ShotTray<T> {
        val i = retaking
        if (i == null || i !in shots.indices) return ShotTray(shots + shot)
        return ShotTray(shots.toMutableList().also { it[i] = shot })
    }

    /** The next shot replaces the one at [index]; an index that isn't there changes nothing. */
    fun retake(index: Int): ShotTray<T> = if (index in shots.indices) copy(retaking = index) else this

    fun cancelRetake(): ShotTray<T> = copy(retaking = null)

    fun remove(index: Int): ShotTray<T> {
        if (index !in shots.indices) return this
        val r = retaking
        val next = when {
            r == null || r == index -> null
            r > index -> r - 1
            else -> r
        }
        return ShotTray(shots.filterIndexed { i, _ -> i != index }, next)
    }

    /** The shot at [from] moved to [to] (clamped). */
    fun move(from: Int, to: Int): ShotTray<T> {
        if (from !in shots.indices) return this
        val order = shots.indices.toMutableList()
        order.add(to.coerceIn(0, shots.lastIndex), order.removeAt(from))
        return ShotTray(order.map { shots[it] }, retaking?.let { order.indexOf(it) })
    }
}
