package nixconf.grove.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDefaults
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File
import java.io.FileOutputStream
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import nixconf.core.ui.Banner
import nixconf.core.ui.Border
import nixconf.core.ui.ChoiceChip
import nixconf.core.ui.DayHeader
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.InkButton
import nixconf.core.ui.NavIcon
import nixconf.core.ui.QuietButton
import nixconf.core.ui.Radius
import nixconf.core.ui.Screen
import nixconf.core.ui.SettingsRow
import nixconf.core.ui.SettingsTrailing
import nixconf.core.ui.Space
import nixconf.core.ui.Tone
import nixconf.core.ui.TopBar
import nixconf.grove.BuildConfig
import nixconf.grove.GroveServices
import nixconf.grove.Listed
import nixconf.grove.NudgeSettings
import nixconf.grove.Nudges
import nixconf.grove.R
import nixconf.grove.RecoveryKey
import nixconf.grove.exportSealed
import nixconf.core.R as CoreR

/** Which reminder's time (and day) the picker dialog is editing. */
private enum class Reminder { Daily, Weekly }

/** The Export row's state: its supporting line says it in place. */
private enum class ExportState { Idle, Running, Failed }

/**
 * Settings (§7, mockup "Settings · Now"): grouped rows. Reminders (switch + time; the row
 * opens the time picker), Capture (Mood words), Privacy (Recovery key, Hidden entries), Sync
 * ("Not set up", or the brain and how things stand, opening Sync), Data (Export), then the version. [listed] is Home's list when it
 * is loaded (for the hidden count), null otherwise. [notificationsOn] false puts the
 * "Notifications are off" banner on top.
 *
 * No Microphone row: there is nothing to set yet (a recording always prefers earbuds when
 * they're connected, MicRoute), so the mockup's row waits for a real choice.
 */
@Composable
internal fun SettingsScreen(
    app: GroveServices,
    listed: List<Listed>?,
    notificationsOn: Boolean,
    onTurnOnNotifications: () -> Unit,
    onBack: () -> Unit,
    onOpen: (Page) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val locale = LocalConfiguration.current.locales[0]
    val is24Hour = GroveFormat.is24Hour(context)
    val words by app.moodWords.words.collectAsState()
    val fingerprint = remember { currentRecoveryFingerprint(app) }
    val hiddenCount = listed?.count { it.entry?.hidden == true }

    var nudges by remember { mutableStateOf(Nudges.settings(context)) }
    fun update(f: (NudgeSettings) -> NudgeSettings) {
        val next = f(nudges)
        nudges = next
        // Saved and re-armed at once (Nudges.save): there is no separate "Apply".
        scope.launch(Dispatchers.IO) { Nudges.save(context, next) }
    }
    var editing by rememberSaveable { mutableStateOf<Reminder?>(null) }
    var export by remember { mutableStateOf(ExportState.Idle) }

    Screen(topBar = { TopBar(stringResource(R.string.diary_settings), nav = NavIcon.Back, navLabel = stringResource(R.string.diary_back), onNav = onBack) }) {
        if (!notificationsOn) {
            Banner(
                stringResource(R.string.diary_notifications_off),
                Tone.Warning,
                Modifier.padding(start = Space.gutter, end = Space.gutter, bottom = Space.xs),
                action = stringResource(R.string.diary_notifications_enable),
                onAction = onTurnOnNotifications,
                icon = CoreR.drawable.ic_notifications_off,
            )
        }

        DayHeader(stringResource(R.string.diary_settings_reminders))
        SettingsRow(
            stringResource(R.string.diary_nudge_daily_title),
            icon = CoreR.drawable.ic_notifications,
            supporting = GroveFormat.time(nudges.dailyAt, is24Hour, locale),
            trailing = SettingsTrailing.Toggle(nudges.dailyOn) { on -> update { it.copy(dailyOn = on) } },
            onClick = { editing = Reminder.Daily },
        )
        SettingsRow(
            stringResource(R.string.diary_nudge_weekly_title),
            icon = CoreR.drawable.ic_calendar_view_week,
            supporting = SettingsText.weekly(nudges.weeklyDay, nudges.weeklyAt, is24Hour, locale),
            trailing = SettingsTrailing.Toggle(nudges.weeklyOn) { on -> update { it.copy(weeklyOn = on) } },
            onClick = { editing = Reminder.Weekly },
        )

        DayHeader(stringResource(R.string.diary_settings_capture))
        // Quiet while capturing (decision.md "Settings"): off stops new sessions going quiet
        // (an owned rule still ends with its session). Without DND access, a warning line
        // under it gives the way to Android's access page.
        val quietView by app.quiet.view.collectAsState()
        var quietOn by remember { mutableStateOf(app.quiet.enabled) }
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(lifecycle) {
            // Back from Android's access page: whether it was given.
            lifecycle.currentStateFlow.collect { if (it.isAtLeast(Lifecycle.State.RESUMED)) app.quiet.refresh() }
        }
        SettingsRow(
            stringResource(R.string.diary_settings_quiet),
            icon = CoreR.drawable.ic_notifications_off,
            supporting = stringResource(R.string.diary_settings_quiet_body),
            trailing = SettingsTrailing.Toggle(quietOn) { on ->
                quietOn = on
                app.quiet.enabled = on
                app.quiet.refresh()
            },
        )
        if (quietOn && !quietView.granted) {
            Banner(
                stringResource(R.string.diary_settings_quiet_no_access),
                Tone.Warning,
                Modifier.padding(start = Space.gutter, end = Space.gutter, bottom = Space.xs),
                action = stringResource(R.string.diary_quiet_ask_give),
                onAction = {
                    try {
                        context.startActivity(app.quiet.requestAccessIntent())
                    } catch (e: android.content.ActivityNotFoundException) {
                        nixconf.grove.DiaryLog.w("settings: no DND access page")
                    }
                },
            )
        }
        SettingsRow(
            stringResource(R.string.diary_mood_words),
            icon = CoreR.drawable.ic_list,
            supporting = SettingsText.moodWordsPreview(words) ?: stringResource(R.string.diary_mood_words_none),
            trailing = SettingsTrailing.Chevron,
            onClick = { onOpen(Page.MoodWords) },
        )

        DayHeader(stringResource(R.string.diary_settings_privacy))
        SettingsRow(
            stringResource(R.string.diary_recovery_key_title),
            icon = CoreR.drawable.ic_key,
            supporting = fingerprint?.let { stringResource(R.string.diary_recovery_key_set, SettingsText.fingerprintShort(it)) }
                ?: stringResource(R.string.diary_recovery_key_not_set),
            supportingColor = if (fingerprint == null) GroveTheme.colors.warning else Color.Unspecified,
            trailing = SettingsTrailing.Chevron,
            onClick = { onOpen(Page.RecoveryKey) },
        )
        SettingsRow(
            stringResource(R.string.diary_hidden_entries),
            icon = CoreR.drawable.ic_visibility_off,
            supporting = hiddenCount?.let {
                if (it == 0) stringResource(R.string.diary_hidden_none) else pluralStringResource(R.plurals.diary_hidden_count, it, it)
            },
            trailing = SettingsTrailing.Chevron,
            onClick = { onOpen(Page.Hidden) },
        )

        // Paired: the brain's name and how things stand. Not set up: where entries are. Both
        // open Sync, whose card walks through pairing (design/grove-sync, direction A).
        DayHeader(stringResource(R.string.diary_settings_sync))
        val sync by app.sync.view.collectAsState()
        val syncStatus = SyncText.status(sync)
        if (syncStatus == SyncText.Status.NotSetUp) {
            SettingsRow(
                stringResource(R.string.diary_sync_not_set_up),
                icon = CoreR.drawable.ic_cloud_off,
                supporting = stringResource(if (sync.pairing != null) R.string.diary_sync_waiting_approval else R.string.diary_sync_local),
                trailing = SettingsTrailing.Chevron,
                onClick = { onOpen(Page.Sync) },
            )
        } else {
            SettingsRow(
                sync.pairing!!.label,
                icon = if (syncStatus == SyncText.Status.Ended) CoreR.drawable.ic_cloud_off else CoreR.drawable.ic_cloud,
                supporting = statusLine(sync, syncStatus),
                supportingColor = if (syncStatus == SyncText.Status.Offline || syncStatus == SyncText.Status.Ended) GroveTheme.colors.warning else Color.Unspecified,
                trailing = SettingsTrailing.Chevron,
                onClick = { onOpen(Page.Sync) },
            )
        }

        DayHeader(stringResource(R.string.diary_settings_data))
        SettingsRow(
            stringResource(R.string.diary_export),
            icon = CoreR.drawable.ic_ios_share,
            supporting = stringResource(
                when (export) {
                    ExportState.Idle -> R.string.diary_export_hint
                    ExportState.Running -> R.string.diary_exporting
                    ExportState.Failed -> R.string.diary_export_failed
                },
            ),
            supportingColor = if (export == ExportState.Failed) MaterialTheme.colorScheme.error else Color.Unspecified,
            trailing = if (export == ExportState.Running) {
                SettingsTrailing.Custom { CircularProgressIndicator(Modifier.size(20.dp), color = GroveTheme.colors.accent, strokeWidth = 2.dp) }
            } else {
                SettingsTrailing.None
            },
            onClick = if (export == ExportState.Running) {
                null
            } else {
                {
                    export = ExportState.Running
                    scope.launch {
                        // Needs no private key: Export stays reachable with the diary locked.
                        val uri = diaryIo(onRequestUnlock = {}, onFailure = { export = ExportState.Failed }) { exportAndWriteZip(context) }
                        if (uri != null) {
                            export = ExportState.Idle
                            shareExport(context, uri)
                        }
                    }
                }
            },
        )

        Text(
            stringResource(R.string.diary_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
            Modifier.fillMaxWidth().padding(start = Space.gutter, end = Space.gutter, top = Space.xl, bottom = Space.l),
            style = MaterialTheme.typography.labelMedium,
            color = GroveTheme.colors.fgFaint,
        )
    }

    when (editing) {
        Reminder.Daily -> ReminderDialog(
            title = stringResource(R.string.diary_nudge_daily_title),
            time = nudges.dailyAt,
            day = null,
            onPick = { t, _ -> update { it.copy(dailyAt = t, dailyOn = true) }; editing = null },
            onDismiss = { editing = null },
        )
        Reminder.Weekly -> ReminderDialog(
            title = stringResource(R.string.diary_nudge_weekly_title),
            time = nudges.weeklyAt,
            day = nudges.weeklyDay,
            onPick = { t, d -> update { it.copy(weeklyAt = t, weeklyDay = d ?: it.weeklyDay, weeklyOn = true) }; editing = null },
            onDismiss = { editing = null },
        )
        null -> Unit
    }
}

/**
 * The M3 time picker in a paper dialog (radius 12, hairline, no tint), 12 or 24 hours as the
 * phone is set; with a [day], the weekday chips above it (the weekly review). OK picks
 * (and turns the reminder on: choosing a time means wanting it), Cancel or outside dismisses.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ReminderDialog(
    title: String,
    time: LocalTime,
    day: DayOfWeek?,
    onPick: (LocalTime, DayOfWeek?) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val state = rememberTimePickerState(time.hour, time.minute, GroveFormat.is24Hour(context))
    var picked by rememberSaveable { mutableStateOf(day) }
    val c = MaterialTheme.colorScheme
    val g = GroveTheme.colors
    BasicAlertDialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(Radius.panel),
            color = c.surfaceContainerLow,
            border = BorderStroke(Border.hairline, g.hairlineStrong),
        ) {
            Column(Modifier.padding(Space.xl), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(title, Modifier.fillMaxWidth().padding(bottom = Space.l), style = MaterialTheme.typography.titleLarge)
                if (day != null) {
                    FlowRow(
                        Modifier.fillMaxWidth().padding(bottom = Space.l).selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(Space.s),
                    ) {
                        for (d in SettingsText.weekOrder(locale)) {
                            ChoiceChip(
                                SettingsText.weekdayShort(d, locale),
                                selected = picked == d,
                                onClick = { picked = d },
                                role = Role.RadioButton,
                            )
                        }
                    }
                }
                TimePicker(
                    state = state,
                    colors = TimePickerDefaults.colors(
                        clockDialColor = c.surfaceContainerHigh,
                        clockDialSelectedContentColor = g.onAccent,
                        clockDialUnselectedContentColor = c.onSurface,
                        selectorColor = g.accent,
                        containerColor = c.surfaceContainerLow,
                        periodSelectorBorderColor = g.hairlineStrong,
                        periodSelectorSelectedContainerColor = c.secondaryContainer,
                        periodSelectorUnselectedContainerColor = Color.Transparent,
                        periodSelectorSelectedContentColor = c.onSecondaryContainer,
                        periodSelectorUnselectedContentColor = c.onSurfaceVariant,
                        timeSelectorSelectedContainerColor = c.secondaryContainer,
                        timeSelectorUnselectedContainerColor = c.surfaceContainerHigh,
                        timeSelectorSelectedContentColor = c.onSecondaryContainer,
                        timeSelectorUnselectedContentColor = c.onSurface,
                    ),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.s, Alignment.End)) {
                    QuietButton(stringResource(R.string.diary_cancel), onClick = onDismiss)
                    InkButton(stringResource(R.string.diary_ok), onClick = { onPick(LocalTime.of(state.hour, state.minute), picked) })
                }
            }
        }
    }
}

/** The stored recovery key's fingerprint, or null when there is none. */
internal fun currentRecoveryFingerprint(app: GroveServices): String? =
    app.keys.recoveryPem?.let { pem -> RecoveryKey.parsePem(pem).getOrNull()?.let(RecoveryKey::fingerprint) }

private val EXPORT_FILE_STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm")

// Writes a fresh export zip to cacheDir/export, deleting any older ones first (one export at
// a time is all the share sheet needs) - never anything but ciphertext, see exportSealed.
// Needs no private key (review C: Export must stay reachable with the diary locked).
private fun exportAndWriteZip(context: Context): Uri {
    val dir = File(context.cacheDir, "export")
    dir.mkdirs()
    dir.listFiles()?.forEach { it.delete() }
    val name = "diary-export-${EXPORT_FILE_STAMP.format(LocalDateTime.now())}.zip"
    val file = File(dir, name)
    val diaryRoot = File(context.filesDir, "diary")
    FileOutputStream(file).use { out -> exportSealed(diaryRoot, out) }
    return FileProvider.getUriForFile(context, "${context.packageName}.files", file)
}

private fun shareExport(context: Context, uri: Uri) {
    val send = Intent(Intent.ACTION_SEND)
        .setType("application/zip")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, context.getString(R.string.diary_export_share_title)))
}
