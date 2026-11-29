package nixconf.grove.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import nixconf.core.R as CoreR
import nixconf.core.ui.Border
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.NavIcon
import nixconf.core.ui.PaperButton
import nixconf.core.ui.QuietButton
import nixconf.core.ui.Radius
import nixconf.core.ui.Screen
import nixconf.core.ui.Space
import nixconf.core.ui.TopBar
import nixconf.grove.GroveServices
import nixconf.grove.R
import nixconf.grove.sync.SyncView

/**
 * Settings → Sync (mockup "Sync (later)"): a card with the brain's name and how things stand,
 * then the facts (waiting to send, last synced, transcribed, route), what happens by itself,
 * and Try now. Details adds the address and both fingerprints, to compare with what
 * `diary-brain status` prints on the host. Quiet: offline is the normal state of a phone, and
 * only "entries wait and the brain is out of reach" is drawn in `warning`.
 */
@Composable
internal fun SyncScreen(app: GroveServices, onBack: () -> Unit) {
    val view by app.sync.view.collectAsState()
    var details by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { app.sync.refresh() } }
    val pairing = view.pairing
    val label = pairing?.label.orEmpty()
    val status = SyncText.status(view)

    Screen(topBar = { TopBar(stringResource(R.string.diary_settings_sync), nav = NavIcon.Back, navLabel = stringResource(R.string.diary_back), onNav = onBack) }) {
        Column(Modifier.padding(horizontal = Space.gutter)) {
            val shape = RoundedCornerShape(Radius.panel)
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerLow, shape)
                    .border(Border.hairline, GroveTheme.colors.hairline, shape)
                    .padding(Space.l),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                    Icon(painterResource(if (status == SyncText.Status.Ended) CoreR.drawable.ic_cloud_off else CoreR.drawable.ic_cloud), contentDescription = null, modifier = Modifier.size(28.dp))
                    Column {
                        Text(label, style = MaterialTheme.typography.titleLarge)
                        Text(
                            statusLine(view, status),
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (status == SyncText.Status.Offline || status == SyncText.Status.Ended) GroveTheme.colors.warning else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Box(Modifier.padding(vertical = Space.l).fillMaxWidth().height(Border.hairline).background(GroveTheme.colors.hairline))
                val s = view.summary
                Fact(
                    stringResource(R.string.diary_sync_waiting_to_send),
                    if (s.waiting == 0) {
                        stringResource(R.string.diary_sync_nothing)
                    } else {
                        pluralStringResource(R.plurals.diary_sync_entries_size, s.waiting, s.waiting, SyncText.size(s.waitingBytes, LocalConfiguration.current.locales[0]))
                    },
                )
                Fact(stringResource(R.string.diary_sync_last_synced), view.lastSyncedAt?.let { whenText(it) } ?: stringResource(R.string.diary_sync_never))
                Fact(stringResource(R.string.diary_sync_transcribed), stringResource(R.string.diary_sync_of, s.transcribed, s.transcribable))
                Fact(stringResource(R.string.diary_sync_route), stringResource(R.string.diary_sync_route_tailscale))
                if (details && pairing != null) {
                    if (s.needsUnlock > 0) Fact(stringResource(R.string.diary_sync_for_unlock), s.needsUnlock.toString())
                    if (s.rejected > 0) Fact(stringResource(R.string.diary_sync_not_accepted), s.rejected.toString())
                    Fact(stringResource(R.string.diary_sync_address), pairing.url.removePrefix("https://"), mono = true)
                    Fact(stringResource(R.string.diary_sync_brain_fingerprint), pairing.fingerprint, mono = true)
                    Fact(stringResource(R.string.diary_sync_this_phone), pairing.deviceId.chunked(4).joinToString(" "), mono = true)
                }
            }
            Text(
                when {
                    status == SyncText.Status.Ended -> stringResource(R.string.diary_sync_body_ended, label)
                    view.summary.needsUnlock > 0 -> stringResource(R.string.diary_sync_body_unlock)
                    view.summary.waiting > 0 -> stringResource(R.string.diary_sync_body_waiting, label)
                    else -> stringResource(R.string.diary_sync_body_up_to_date)
                },
                Modifier.padding(top = Space.l),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(Modifier.padding(top = Space.l), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                if (status != SyncText.Status.Ended) {
                    PaperButton(stringResource(R.string.diary_sync_try_now), onClick = app.sync::kickNow, enabled = status != SyncText.Status.Sending)
                }
                QuietButton(stringResource(if (details) R.string.diary_sync_hide_details else R.string.diary_sync_details), onClick = { details = !details })
            }
        }
    }
}

/** The card's one line under the brain's name. */
@Composable
internal fun statusLine(view: SyncView, status: SyncText.Status): String = when (status) {
    SyncText.Status.NotSetUp -> stringResource(R.string.diary_sync_local)
    SyncText.Status.Ended -> stringResource(R.string.diary_sync_ended)
    SyncText.Status.Sending -> stringResource(R.string.diary_sync_sending)
    SyncText.Status.Offline -> stringResource(R.string.diary_sync_offline_since, timeText(view.offlineSince!!))
    SyncText.Status.Waiting -> pluralStringResource(R.plurals.diary_sync_waiting, view.summary.waiting, view.summary.waiting)
    SyncText.Status.UpToDate -> stringResource(R.string.diary_sync_up_to_date)
}

/** "18:20" today, else "Thu 26 Nov 18:20". */
@Composable
private fun timeText(ms: Long): String {
    val at = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
    val locale = LocalConfiguration.current.locales[0]
    val time = GroveFormat.time(at.toLocalTime(), GroveFormat.is24Hour(LocalContext.current), locale)
    val today = LocalDate.now()
    return if (at.toLocalDate() == today) time else stringResource(R.string.diary_sync_when, GroveFormat.shortDate(at.toLocalDate(), today, locale), time)
}

/** "Today 18:12", "Yesterday 09:30", "Thu 26 Nov 18:12". */
@Composable
private fun whenText(ms: Long): String {
    val at = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault())
    val locale = LocalConfiguration.current.locales[0]
    val time = GroveFormat.time(at.toLocalTime(), GroveFormat.is24Hour(LocalContext.current), locale)
    val day = GroveFormat.dayHeader(at.toLocalDate(), LocalDate.now(), locale, stringResource(R.string.diary_today), stringResource(R.string.diary_yesterday))
    return stringResource(R.string.diary_sync_when, day, time)
}

/** One row of the card's facts: the name muted at the start, the value at the end (Plex Mono for ids). */
@Composable
private fun Fact(name: String, value: String, mono: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(vertical = Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        Text(name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val style: TextStyle = if (mono) GroveTheme.mono else MaterialTheme.typography.bodyMedium
        Text(value, style = style.copy(textAlign = TextAlign.End), color = MaterialTheme.colorScheme.onSurface)
    }
}
