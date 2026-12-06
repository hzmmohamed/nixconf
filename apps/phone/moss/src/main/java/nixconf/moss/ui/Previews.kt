package nixconf.moss.ui

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import nixconf.moss.model.AppEntry
import nixconf.moss.model.Hint
import nixconf.moss.model.HintKey
import nixconf.moss.model.Tone

// Fixtures only: made-up figures (usage data never enters previews or screenshots).
private val favs = listOf("Termux", "Grove", "WhatsApp", "YouTube", "Maps", "KeePassDX").map { AppEntry("app:$it/.Main", it, it) }
private val busy = listOf(
    Hint(HintKey.DATA, null, "2.4G today", Tone.MUTED),
    Hint(HintKey.ROUTE, "butternut", " relay", Tone.WARNING),
    Hint(HintKey.BATTERY, "butternut", " on battery 64%", Tone.ERROR),
    Hint(HintKey.AGENTS, "T3", " 3 working · 2 waiting", Tone.WARNING),
)

@Preview(widthDp = 390, heightDp = 844, name = "1D during set hours")
@Preview(widthDp = 390, heightDp = 844, uiMode = Configuration.UI_MODE_NIGHT_YES, name = "1D dark")
@Composable
private fun HomeDay() = MossTheme {
    HomeScreen(HomeUi("09:41" to "Sun 6 Dec", busy, favs, "", false, emptyList(), null), HomeActions())
}

@Preview(widthDp = 390, heightDp = 844, name = "1D outside set hours, all fine")
@Composable
private fun HomeQuiet() = MossTheme {
    HomeScreen(HomeUi(null, busy.take(1), favs, "", false, emptyList(), null), HomeActions())
}
