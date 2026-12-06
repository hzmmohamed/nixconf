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

// 15C with made-up tracks: an English one playing, an Arabic one paused (direction per string).
private val playing = nixconf.moss.model.Track("s1", "com.example.player", "Player", "Blinding Lights", "The Weeknd", nixconf.moss.model.Playback.PLAYING, 0, 76_000, 1f, 200_000)
private val pausedAr = playing.copy(id = "s2", title = "تملي معاك", artist = "عمرو دياب", playback = nixconf.moss.model.Playback.PAUSED, position = 142_000)

@Preview(widthDp = 390, heightDp = 844, name = "15C playing")
@Preview(widthDp = 390, heightDp = 844, uiMode = Configuration.UI_MODE_NIGHT_YES, name = "15C dark")
@Composable
private fun HomePlaying() = MossTheme {
    HomeScreen(HomeUi("09:41" to "Sun 6 Dec", busy.take(1), favs, "", false, emptyList(), null, nowPlaying = playing), HomeActions())
}

@Preview(widthDp = 390, heightDp = 844, name = "15C paused, Arabic title")
@Composable
private fun HomePausedArabic() = MossTheme {
    HomeScreen(HomeUi(null, emptyList(), favs, "", false, emptyList(), null, nowPlaying = pausedAr), HomeActions())
}
