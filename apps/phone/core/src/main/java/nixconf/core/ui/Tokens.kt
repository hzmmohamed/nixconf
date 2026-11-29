package nixconf.core.ui

import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.dp

// Design tokens of Grove's paper system (docs/plans/2026-11-29-grove-design-system.md §4).
// Colours and type live in GroveTheme.kt; these are the plain dp and ms values.

/** Spacing scale: 2 · 4 · 8 · 12 · 16 · 24 · 32 · 48 dp. */
object Space {
    val xxs = 2.dp
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
    val xxxl = 48.dp

    /** Screen edge to content. */
    val gutter = 16.dp

    /** Around a section header: 20 above, 6 below. */
    val sectionAbove = 20.dp
    val sectionBelow = 6.dp
}

/** Touch targets and fixed component sizes. */
object Sizes {
    /** Minimum touch target; icon buttons. */
    val touch = 48.dp

    /** Primary actions: Record/Write bar, Done, play. */
    val primary = 56.dp

    /** Stop on the record and review screens. */
    val stop = 96.dp
    val topBar = 64.dp
    val rowMin = 56.dp
    val icon = 24.dp

    /** Leading icons in entry rows. */
    val iconSmall = 20.dp
}

/** Corner radii: controls (buttons, chips, mood cells, inputs, snackbar) and panels (cards,
 * banners, menus). Record/play circles and switches are pills (CircleShape). */
object Radius {
    val control = 8.dp
    val panel = 12.dp
}

/** Line widths: hairline borders, the focused input's ink ring, a status rule on a banner's
 * start edge. No elevation anywhere: a card is surfaceContainerLow plus a hairline. */
object Border {
    val hairline = 1.dp
    val focus = 2.dp
    val statusRule = 3.dp
}

/**
 * Durations in ms: [fast] for press and select, [base] for screen fade-through and expand,
 * [slow] for the wrap-up reveal. All 0 when the system animator duration scale is 0
 * (Remove animations); read through [GroveTheme.motion].
 */
@Immutable
data class Motion(val fast: Int, val base: Int, val slow: Int) {
    companion object {
        val Default = Motion(fast = 90, base = 170, slow = 210)
        val None = Motion(fast = 0, base = 0, slow = 0)
    }
}
