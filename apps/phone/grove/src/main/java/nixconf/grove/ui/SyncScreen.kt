package nixconf.grove.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import nixconf.core.R as CoreR
import nixconf.core.ui.Banner
import nixconf.core.ui.Border
import nixconf.core.ui.DangerButton
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.InkButton
import nixconf.core.ui.InlineConfirm
import nixconf.core.ui.NavIcon
import nixconf.core.ui.PaperButton
import nixconf.core.ui.QuietButton
import nixconf.core.ui.Radius
import nixconf.core.ui.Screen
import nixconf.core.ui.Sizes
import nixconf.core.ui.Space
import nixconf.core.ui.Tone
import nixconf.core.ui.TopBar
import nixconf.grove.GroveServices
import nixconf.grove.R
import nixconf.grove.sync.PairStep
import nixconf.grove.sync.PairUi
import nixconf.grove.sync.Pairing
import nixconf.grove.sync.PairingController
import nixconf.grove.sync.PairingError
import nixconf.grove.sync.SyncView

/**
 * Settings → Sync. Before pairing, the card walks through the steps (design/grove-sync,
 * direction A): the address (prefilled with peacelily's), then the code with the host command
 * and both fingerprints to compare, polled every 3 s; then it becomes the status card (mockup
 * "Sync (later)"): the brain's name and how things stand, the facts (waiting to send, last
 * synced, transcribed, route), Try now. Details adds the address, both fingerprints and Forget.
 * Quiet: offline is the normal state of a phone, and only "entries wait and the brain is out of
 * reach" is drawn in `warning`.
 */
@Composable
internal fun SyncScreen(app: GroveServices, onBack: () -> Unit) {
    val view by app.sync.view.collectAsState()
    val controller = remember { PairingController(app.sync.pairingBackend, app.sync.view.value.pairing?.url) }
    val ui by controller.ui.collectAsState()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val step = controller.step(view, ui, now)
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { app.sync.refresh() } }
    // The code shows: ask every 3 s until approved, run out or turned down (protocol §4.5).
    val polling = (step as? PairStep.Code)?.pairing
    LaunchedEffect(polling?.deviceId, polling?.code) {
        if (polling == null) return@LaunchedEffect
        while (true) {
            delay(POLL_MS)
            now = System.currentTimeMillis()
            if (!controller.poll()) break
        }
    }

    Screen(topBar = { TopBar(stringResource(R.string.diary_settings_sync), nav = NavIcon.Back, navLabel = stringResource(R.string.diary_back), onNav = onBack) }) {
        Column(Modifier.padding(horizontal = Space.gutter, vertical = Space.s)) {
            when (step) {
                is PairStep.Address -> AddressStep(ui, step.error, controller::edit, onConnect = { scope.launch { controller.connect() } })
                is PairStep.Code -> CodeStep(step.pairing, expired = null, onNewCode = {}, onCancel = { scope.launch { controller.forget() } })
                is PairStep.Expired -> CodeStep(
                    step.pairing,
                    expired = step.reason,
                    busy = ui.busy,
                    onNewCode = { scope.launch { controller.newCode() } },
                    onCancel = { scope.launch { controller.forget() } },
                )
                PairStep.Paired -> StatusStep(app, view, onForget = { scope.launch { controller.forget() } })
                is PairStep.Ended -> EndedStep(
                    view,
                    step.error,
                    busy = ui.busy,
                    onPairAgain = { scope.launch { controller.connect() } },
                    onForget = { scope.launch { controller.forget() } },
                )
            }
        }
    }
}

private const val POLL_MS = 3_000L

/** The card: low paper, hairline, radius 12. */
@Composable
private fun SyncCard(content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(Radius.panel)
    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLow, shape)
            .border(Border.hairline, GroveTheme.colors.hairline, shape)
            .padding(Space.l),
        content = content,
    )
}

/** The card's head: the cloud glyph, a title and one line under it. */
@Composable
private fun CardHead(icon: Int, title: String, line: String, lineColor: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.m)) {
        Icon(painterResource(icon), contentDescription = null, modifier = Modifier.size(28.dp))
        Column {
            Text(title, style = MaterialTheme.typography.titleLarge)
            Text(line, style = MaterialTheme.typography.bodyMedium, color = lineColor)
        }
    }
}

@Composable
private fun CardRule() = Box(Modifier.padding(vertical = Space.l).fillMaxWidth().height(Border.hairline).background(GroveTheme.colors.hairline))

@Composable
private fun BodyText(text: String) = Text(
    text,
    Modifier.padding(top = Space.l),
    style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
)

@Composable
private fun Buttons(content: @Composable RowScope.() -> Unit) =
    Row(Modifier.padding(top = Space.l), horizontalArrangement = Arrangement.spacedBy(Space.s), content = content)

/** What a failed Connect (or Pair again) says, once, above the card. Unreachable is a warning, not an error. */
@Composable
private fun PairingBanner(reason: PairingError.Reason) {
    val (text, tone) = when (reason) {
        PairingError.Reason.Unreachable -> stringResource(R.string.diary_sync_error_unreachable) to Tone.Warning
        PairingError.Reason.Busy -> stringResource(R.string.diary_sync_error_busy) to Tone.Warning
        PairingError.Reason.NotABrain -> stringResource(R.string.diary_sync_error_not_a_brain) to Tone.Error
        PairingError.Reason.BadAddress -> stringResource(R.string.diary_sync_error_bad_address) to Tone.Error
        else -> stringResource(R.string.diary_sync_error_failed) to Tone.Error
    }
    Banner(text, tone, Modifier.padding(bottom = Space.m))
}

/** Not set up: the address field (a faint `https://` before it), Connect. */
@Composable
private fun AddressStep(ui: PairUi, error: PairingError.Reason?, onEdit: (String) -> Unit, onConnect: () -> Unit) {
    error?.let { PairingBanner(it) }
    SyncCard {
        CardHead(CoreR.drawable.ic_cloud_off, stringResource(R.string.diary_sync_not_set_up), stringResource(R.string.diary_sync_local))
        CardRule()
        val label = stringResource(R.string.diary_sync_address)
        Text(label, Modifier.padding(bottom = Space.xs + Space.xxs), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        var focused by remember { mutableStateOf(false) }
        val ring = when {
            error == PairingError.Reason.Unreachable || error == PairingError.Reason.Busy -> GroveTheme.colors.warning
            error != null -> MaterialTheme.colorScheme.error
            focused -> GroveTheme.colors.accent
            else -> GroveTheme.colors.hairlineStrong
        }
        val shape = RoundedCornerShape(Radius.control)
        Row(
            Modifier
                .fillMaxWidth()
                .height(Sizes.primary)
                .border(if (focused || error != null) Border.focus else Border.hairline, ring, shape)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("https://", style = GroveTheme.mono, color = GroveTheme.colors.fgFaint)
            BasicTextField(
                value = ui.address,
                onValueChange = onEdit,
                singleLine = true,
                enabled = !ui.busy,
                textStyle = GroveTheme.mono.copy(color = MaterialTheme.colorScheme.onSurface),
                cursorBrush = SolidColor(GroveTheme.colors.accent),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { onConnect() }),
                modifier = Modifier
                    .weight(1f)
                    .onFocusChanged { focused = it.isFocused }
                    .semantics { contentDescription = label },
            )
        }
        Text(
            stringResource(R.string.diary_sync_address_help),
            Modifier.padding(top = Space.xs + Space.xxs),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    BodyText(stringResource(R.string.diary_sync_pair_body))
    Buttons {
        InkButton(
            stringResource(if (ui.busy) R.string.diary_sync_connecting else R.string.diary_sync_connect),
            onClick = onConnect,
            enabled = !ui.busy && ui.address.isNotBlank(),
        )
    }
}

/** The code, the command to run on the brain host, both fingerprints; [expired] once it can't be approved. */
@Composable
private fun CodeStep(
    p: Pairing,
    expired: PairingError.Reason?,
    busy: Boolean = false,
    onNewCode: () -> Unit,
    onCancel: () -> Unit,
) {
    when (expired) {
        null -> Unit
        PairingError.Reason.Rejected -> Banner(stringResource(R.string.diary_sync_rejected, p.label), Tone.Warning, Modifier.padding(bottom = Space.m))
        else -> Banner(stringResource(R.string.diary_sync_expired), Tone.Warning, Modifier.padding(bottom = Space.m))
    }
    val code = p.code.orEmpty()
    SyncCard {
        CardHead(
            CoreR.drawable.ic_cloud,
            p.label,
            stringResource(if (expired == null) R.string.diary_sync_waiting_approval else R.string.diary_sync_not_approved),
            if (expired == null) MaterialTheme.colorScheme.onSurfaceVariant else GroveTheme.colors.warning,
        )
        CardRule()
        Text(stringResource(R.string.diary_sync_code), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            code,
            style = GroveTheme.mono.copy(fontSize = 28.sp, lineHeight = 36.sp, letterSpacing = 1.sp),
            color = if (expired == null) MaterialTheme.colorScheme.onSurface else GroveTheme.colors.fgFaint,
        )
        Text(
            stringResource(R.string.diary_sync_run_on, p.label),
            Modifier.padding(top = Space.m, bottom = Space.s),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        HostCommand(SyncText.approveCommand(code))
        Text(
            stringResource(R.string.diary_sync_check_match),
            Modifier.padding(top = Space.m, bottom = Space.s),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Fact(stringResource(R.string.diary_sync_brain_fingerprint), p.fingerprint, mono = true)
        Fact(stringResource(R.string.diary_sync_this_phone), SyncText.deviceShown(p.deviceId), mono = true)
        if (expired == null) {
            Row(Modifier.padding(top = Space.m), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                CircularProgressIndicator(Modifier.size(18.dp), color = GroveTheme.colors.accent, strokeWidth = 2.dp)
                Text(stringResource(R.string.diary_sync_checking), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    Buttons {
        if (expired != null) InkButton(stringResource(R.string.diary_sync_new_code), onClick = onNewCode, enabled = !busy)
        QuietButton(stringResource(R.string.diary_cancel), onClick = onCancel, enabled = !busy)
    }
}

/** `doas diary-brain enrol approve <code>` on the surface, with a copy button (one tap). */
@Composable
private fun HostCommand(command: String) {
    val context = LocalContext.current
    val shape = RoundedCornerShape(Radius.control)
    Row(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface, shape)
            .border(Border.hairline, GroveTheme.colors.hairline, shape)
            .padding(start = Space.m, top = Space.xs, bottom = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(command, Modifier.weight(1f), style = GroveTheme.mono.copy(fontSize = 13.sp))
        IconButton(onClick = {
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("diary-brain", command))
        }) {
            Icon(painterResource(CoreR.drawable.ic_ios_share), contentDescription = stringResource(R.string.diary_sync_copy_command), modifier = Modifier.size(20.dp))
        }
    }
}

/** Paired: the status card. */
@Composable
private fun StatusStep(app: GroveServices, view: SyncView, onForget: () -> Unit) {
    var details by rememberSaveable { mutableStateOf(false) }
    var forgetting by rememberSaveable { mutableStateOf(false) }
    val pairing = view.pairing ?: return
    val label = pairing.label
    val status = SyncText.status(view)
    SyncCard {
        CardHead(
            CoreR.drawable.ic_cloud,
            label,
            statusLine(view, status),
            if (status == SyncText.Status.Offline) GroveTheme.colors.warning else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        CardRule()
        val s = view.summary
        Fact(
            stringResource(R.string.diary_sync_waiting_to_send),
            if (s.waiting == 0) {
                stringResource(R.string.diary_sync_nothing)
            } else {
                pluralStringResource(R.plurals.diary_sync_entries_size, s.waiting, s.waiting, SyncText.size(s.waitingBytes, LocalConfiguration.current.locales[0]))
            },
        )
        if (s.photosWaiting > 0) {
            Fact(
                stringResource(R.string.diary_sync_photos),
                if (s.brainNeedsUpdate) stringResource(R.string.diary_sync_photos_brain_update) else pluralStringResource(R.plurals.diary_sync_waiting, s.photosWaiting, s.photosWaiting),
            )
        }
        Fact(stringResource(R.string.diary_sync_last_synced), view.lastSyncedAt?.let { whenText(it) } ?: stringResource(R.string.diary_sync_never))
        Fact(stringResource(R.string.diary_sync_transcribed), stringResource(R.string.diary_sync_of, s.transcribed, s.transcribable))
        Fact(stringResource(R.string.diary_sync_route), stringResource(R.string.diary_sync_route_tailscale))
        if (details) {
            if (s.needsUnlock > 0) Fact(stringResource(R.string.diary_sync_for_unlock), s.needsUnlock.toString())
            if (s.rejected > 0) Fact(stringResource(R.string.diary_sync_not_accepted), s.rejected.toString())
            Fact(stringResource(R.string.diary_sync_address), pairing.url.removePrefix("https://"), mono = true)
            Fact(stringResource(R.string.diary_sync_brain_fingerprint), pairing.fingerprint, mono = true)
            Fact(stringResource(R.string.diary_sync_this_phone), SyncText.deviceShown(pairing.deviceId), mono = true)
        }
    }
    BodyText(
        when {
            view.summary.needsUnlock > 0 -> stringResource(R.string.diary_sync_body_unlock)
            view.summary.waiting > 0 -> stringResource(R.string.diary_sync_body_waiting, label)
            else -> stringResource(R.string.diary_sync_body_up_to_date)
        },
    )
    Buttons {
        PaperButton(stringResource(R.string.diary_sync_try_now), onClick = app.sync::kickNow, enabled = status != SyncText.Status.Sending)
        QuietButton(stringResource(if (details) R.string.diary_sync_hide_details else R.string.diary_sync_details), onClick = { details = !details })
    }
    if (details && !forgetting) {
        Buttons { QuietButton(stringResource(R.string.diary_sync_forget, label), onClick = { forgetting = true }, destructive = true) }
    }
    if (forgetting) {
        InlineConfirm(
            stringResource(R.string.diary_sync_forget_title, label),
            Modifier.padding(top = Space.l),
            body = stringResource(R.string.diary_sync_forget_body, label),
            tone = Tone.Error,
        ) {
            PaperButton(stringResource(R.string.diary_keep_it), onClick = { forgetting = false })
            DangerButton(stringResource(R.string.diary_sync_forget_confirm), onClick = {
                forgetting = false
                onForget()
            })
        }
    }
}

/** Revoked on the brain: Pair again (a new key and code), or Forget. */
@Composable
private fun EndedStep(view: SyncView, error: PairingError.Reason?, busy: Boolean, onPairAgain: () -> Unit, onForget: () -> Unit) {
    val label = view.pairing?.label.orEmpty()
    error?.let { PairingBanner(it) }
    SyncCard {
        CardHead(CoreR.drawable.ic_cloud_off, label, stringResource(R.string.diary_sync_ended), GroveTheme.colors.warning)
        CardRule()
        Fact(stringResource(R.string.diary_sync_last_synced), view.lastSyncedAt?.let { whenText(it) } ?: stringResource(R.string.diary_sync_never))
        Fact(stringResource(R.string.diary_sync_route), stringResource(R.string.diary_sync_route_tailscale))
    }
    BodyText(stringResource(R.string.diary_sync_body_ended, label))
    Buttons {
        InkButton(stringResource(if (busy) R.string.diary_sync_connecting else R.string.diary_sync_pair_again), onClick = onPairAgain, enabled = !busy)
        QuietButton(stringResource(R.string.diary_sync_forget, label), onClick = onForget, enabled = !busy)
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
