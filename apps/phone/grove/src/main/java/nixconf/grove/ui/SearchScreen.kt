package nixconf.grove.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import nixconf.core.ui.NavIcon
import nixconf.core.ui.Screen
import nixconf.core.ui.TopBar
import nixconf.grove.R

/** Search (4A, its own page). For now its top bar only: the field, filters and hits come with Search's own task. */
@Composable
internal fun SearchScreen(onBack: () -> Unit) {
    Screen(
        topBar = { TopBar(stringResource(R.string.diary_search), nav = NavIcon.Back, navLabel = stringResource(R.string.diary_back), onNav = onBack) },
        scroll = false,
    ) {}
}
