package nixconf.grove.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import java.time.LocalDate
import nixconf.core.ui.NavIcon
import nixconf.core.ui.Screen
import nixconf.core.ui.TopBar
import nixconf.grove.R

/**
 * The weekly Review of the week starting [week] (null: the current one); [onWeek] shows
 * another week in its place. For now its top bar only: the telling, the week, its arrows and
 * the names come with the Review's own task.
 */
@Suppress("UNUSED_PARAMETER")
@Composable
internal fun ReviewScreen(week: LocalDate?, onWeek: (LocalDate?) -> Unit, onClose: () -> Unit) {
    Screen(
        topBar = { TopBar(stringResource(R.string.diary_review_title), nav = NavIcon.Close, navLabel = stringResource(R.string.diary_close), onNav = onClose) },
        scroll = false,
    ) {}
}
