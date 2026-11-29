package nixconf.grove.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.launch
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.InkButton
import nixconf.core.ui.NavIcon
import nixconf.core.ui.PaperSnackbarHost
import nixconf.core.ui.QuietButton
import nixconf.core.ui.Screen
import nixconf.core.ui.Sizes
import nixconf.core.ui.Space
import nixconf.core.ui.StatusBlock
import nixconf.core.ui.TopBar
import nixconf.core.ui.showPaper
import nixconf.grove.Entry
import nixconf.grove.GroveServices
import nixconf.grove.Kind
import nixconf.grove.R
import nixconf.grove.State
import nixconf.grove.sortKey
import nixconf.grove.totalDurationMs
import nixconf.core.R as CoreR

/**
 * Hidden entries (§7, mockup "Hidden entries"): what Hide took off Home, newest first, each
 * with Unhide; a line saying they're kept. Reads Home's list ([homeState]), so a locked
 * diary shows the locked block with Unlock here too, rather than an empty list.
 */
@Composable
internal fun HiddenScreen(
    app: GroveServices,
    homeState: HomeLoadState,
    onBack: () -> Unit,
    onReload: () -> Unit,
    onRequestUnlock: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val listed = (homeState as? HomeLoadState.Loaded)?.listed
    val hidden = remember(listed) { listed.orEmpty().mapNotNull { it.entry }.filter { it.hidden }.sortedByDescending { it.sortKey() } }
    val deleting = remember(listed) { hidden.filter { app.sync.deletePending(it.id) }.map { it.id }.toSet() }
    val unhideFailed = stringResource(R.string.diary_unhide_failed)
    val deleteCalledOff = stringResource(R.string.diary_delete_called_off)

    Screen(
        topBar = { TopBar(stringResource(R.string.diary_hidden_entries), nav = NavIcon.Back, navLabel = stringResource(R.string.diary_back), onNav = onBack) },
        snackbarHost = { PaperSnackbarHost(snackbar) },
        scroll = false,
    ) {
        when (homeState) {
            HomeLoadState.Loading -> Centered { CircularProgressIndicator(color = GroveTheme.colors.accent) }
            is HomeLoadState.Locked -> Centered {
                StatusBlock(icon = CoreR.drawable.ic_lock, title = stringResource(R.string.diary_locked_message)) {
                    InkButton(stringResource(R.string.diary_unlock_button), onClick = onRequestUnlock)
                }
            }
            is HomeLoadState.Failed -> Centered {
                StatusBlock(icon = CoreR.drawable.ic_warning, title = stringResource(R.string.diary_load_failed))
            }
            is HomeLoadState.Loaded -> if (hidden.isEmpty()) {
                Centered {
                    StatusBlock(
                        icon = CoreR.drawable.ic_visibility_off,
                        title = stringResource(R.string.diary_no_hidden_entries),
                        body = stringResource(R.string.diary_no_hidden_body),
                    )
                }
            } else {
                LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
                    item(key = "hint") {
                        Text(
                            stringResource(R.string.diary_hidden_hint),
                            Modifier.fillMaxWidth().padding(start = Space.gutter, end = Space.gutter, bottom = Space.xs),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    items(hidden, key = { it.id }) { entry ->
                        val pending = entry.id in deleting
                        HiddenRow(entry, deleting = pending, onUnhide = {
                            scope.launch {
                                val ok = diaryIo(onRequestUnlock, { scope.launch { snackbar.showPaper(unhideFailed) } }) {
                                    app.store.setHidden(entry.id, false, app.keys.privateKey())
                                }
                                if (ok != null) {
                                    if (pending) {
                                        app.keepEntry(entry.id)
                                        scope.launch { snackbar.showPaper(deleteCalledOff) }
                                    }
                                    onReload()
                                }
                            }
                        })
                    }
                }
            }
        }
    }
}

/**
 * One hidden entry: kind icon, "Tue 17 Nov · 22:31", the duration (or "written", or Interrupted),
 * Unhide. [deleting] (Delete everywhere asked, not yet confirmed on the brain) adds an `error`
 * line saying so; Unhide then also calls the delete off.
 */
@Composable
private fun HiddenRow(entry: Entry, deleting: Boolean, onUnhide: () -> Unit) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val at = Instant.ofEpochMilli(entry.recordedAt).atZone(ZoneId.of(entry.zone))
    val title = GroveFormat.shortDate(at.toLocalDate(), LocalDate.now(), locale) + " · " +
        GroveFormat.time(at.toLocalTime(), GroveFormat.is24Hour(context), locale)
    val total = entry.totalDurationMs()
    val interrupted = entry.kind == Kind.spoken && entry.state == State.Interrupted
    val meta = when {
        entry.kind == Kind.typed -> stringResource(R.string.diary_written)
        interrupted -> stringResource(R.string.diary_entry_interrupted)
        total != null -> GroveFormat.duration(total)
        else -> null
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = Sizes.rowMin).padding(start = Space.gutter, end = Space.xs, top = Space.xs, bottom = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.l),
    ) {
        Icon(
            painterResource(if (entry.kind == Kind.typed) CoreR.drawable.ic_edit else CoreR.drawable.ic_mic),
            contentDescription = stringResource(if (entry.kind == Kind.typed) R.string.diary_kind_typed else R.string.diary_kind_spoken),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(Sizes.iconSmall),
        )
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (meta != null) {
                Text(
                    meta,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (interrupted) GroveTheme.colors.warning else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (deleting) {
                Text(
                    stringResource(R.string.diary_delete_pending),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        QuietButton(stringResource(R.string.diary_unhide), onClick = onUnhide)
    }
}
