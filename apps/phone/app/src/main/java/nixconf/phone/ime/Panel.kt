package nixconf.phone.ime

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import nixconf.core.audio.MicInput
import nixconf.core.audio.MicMode
import nixconf.phone.drafts.Draft
import nixconf.phone.drafts.TIER_WORK
import nixconf.phone.engine.Where
import nixconf.phone.session.SessionState

/** What the panel shows; the keyboard service feeds it from AppServices. */
data class PanelModel(
    val state: SessionState,
    val level: Float,
    val noProfile: Boolean,
    val language: String,
    val languages: List<String>,
    val pending: List<Draft>,
    val notice: Notice?,
    val field: FieldKind = FieldKind.TEXT,
    val incognito: Boolean = false,
    val enterLabel: String = NEWLINE,
    // The keyboard switch waits for the text (tapped while finishing).
    val switchQueued: Boolean = false,
    // Drafts a tap is transcribing (to insert them).
    val retrying: Set<String> = emptySet(),
    // The Auto / On phone toggle; shown when the profile has an on-phone model.
    val where: Where = Where.AUTO,
    val phoneModel: Boolean = false,
    // The draft's privacy tier (training lab); null: no chip (incognito, password).
    val tier: String? = null,
    // The mic chip: Auto or pinned to the phone, and the mic recorded from
    // (while recording: the one Android routed to; else the one Auto would use).
    val micMode: MicMode = MicMode.AUTO,
    val micInput: MicInput? = null,
    // Drafts hidden from the status row's offer with Not now (until a new one arrives).
    val dismissed: Set<String> = emptySet(),
)

/** A one-line message under the status: info ("Copied") or an error. */
data class Notice(val text: String, val error: Boolean = false)

class PanelActions(
    val mic: () -> Unit,
    val cancel: () -> Unit,
    // Finishing: the text so far becomes a draft instead of waiting for the rest.
    val stopWaiting: () -> Unit,
    // Recording goes on with the keyboard closed (toggles).
    val keepOn: () -> Unit,
    val language: () -> Unit,
    val where: () -> Unit,
    val switchKeyboard: () -> Unit,
    val insert: (Draft) -> Unit,
    val copy: (Draft) -> Unit,
    val copyText: (String) -> Unit,
    // Takes the text just typed back out of the field.
    val undo: () -> Unit,
    val retry: (Draft) -> Unit,
    val delete: () -> Unit,
    val enter: () -> Unit,
    val flipTier: () -> Unit = {},
    val micInput: () -> Unit = {},
    // Hides the drafts offered now from the status row, without discarding
    // them, until a draft with a new id arrives.
    val notNow: (List<Draft>) -> Unit = {},
)

// Close to a system keyboard's height, so neither the host app nor the mic
// moves between states (or when switching keyboards); at most about half a
// landscape screen.
private val PANEL_HEIGHT = 260.dp

// Landscape's left column (status and mic): fixed, so the mic sits at the
// same x in every state; the flanks keep their 110 dp slots inside it.
private val LANDSCAPE_LEFT = 440.dp

// Line 2 of the status row while idle without a profile (no other notice set).
private const val NO_PROFILE = "No profile: connect to the tailnet; retries when the keyboard opens"

// Draft and typed text in its own direction (Arabic reads from the right),
// from the start of its line.
private val CONTENT_DIRECTION = TextStyle(textDirection = TextDirection.Content)

// Four rows, each with one job: what is happening (or the newest draft),
// the mic centred between the two actions that matter now, the session's
// settings (a read-only summary while it runs), and the keys for after the
// text. Only the drafts list replaces rows 1–3, together: the mic never
// moves otherwise.
@Composable
fun Panel(model: PanelModel, actions: PanelActions) {
    var showDrafts by remember { mutableStateOf(false) }
    val state = model.state
    val active = state is SessionState.Recording || state is SessionState.Finishing
    // Password and diary fields get no dictation (FieldKind.noDictation); a background
    // recording stays stoppable there.
    val noDictation = model.field.noDictation && !active
    val offered = offered(model.pending)
    // The list closes when a recording starts (N13), and once it is empty.
    LaunchedEffect(state, offered.isEmpty()) {
        if (state is SessionState.Recording || offered.isEmpty()) showDrafts = false
    }
    val draftsShown = showDrafts && !active && !noDictation && offered.isNotEmpty()
    val head = headline(state, model.field, model.incognito, offered, model.dismissed, elapsedMs(state))
    val keptBusy = state is SessionState.Kept && state.draft.id in model.retrying
    // The status row's inputs, shared by both orientations.
    val announced = announcement(state, model.field, model.incognito)
    val statusBusy = keptBusy || (head is Headline.Peek && head.draft.id in model.retrying)
    // The list cannot open while a session runs.
    val draftCount = if (active) 0 else offered.size
    // A no-dictation field shows only that it gets none: no notice, no hint.
    val notice = when {
        head is Headline.NoDictation -> null
        // Only idle: after a session, line 2 belongs to its result (the kept text, "Transcribing…").
        else -> model.notice ?: if (model.noProfile && state is SessionState.Idle) Notice(NO_PROFILE) else null
    }
    Haptics(state)

    val height = min(PANEL_HEIGHT, (LocalConfiguration.current.screenHeightDp * 0.55f).dp)
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().height(height).padding(horizontal = 12.dp, vertical = 4.dp)) {
            if (draftsShown) {
                DraftsView(offered, model.retrying, model.dismissed, actions, close = { showDrafts = false }, Modifier.weight(1f))
            } else if (landscape) {
                // Two columns in about 226 dp (40 + weight + 48): status and mic
                // at the left; the settings and, while idle, the newest draft in
                // the right half a phone-width layout would leave empty.
                Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
                    StatusRow(
                        headline = head,
                        announced = announced,
                        level = if (state is SessionState.Recording) model.level else null,
                        notice = notice,
                        busy = statusBusy,
                        drafts = draftCount,
                        field = model.field,
                        incognito = model.incognito,
                        actions = actions,
                        openDrafts = { showDrafts = true },
                        modifier = Modifier.width(LANDSCAPE_LEFT),
                        height = 40.dp,
                    )
                    Spacer(Modifier.width(12.dp))
                    when (thirdRow(state, noDictation)) {
                        ThirdRow.CHIPS -> SettingsStrip(model, actions, Modifier.weight(1f))
                        ThirdRow.SUMMARY -> SessionSummary(model, state, actions, Modifier.weight(1f))
                        ThirdRow.EMPTY -> Unit
                    }
                }
                Row(Modifier.fillMaxWidth().weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    MicRow(
                        state,
                        noDictation,
                        flanks(state, keptBusy),
                        model.switchQueued,
                        actions,
                        Modifier.width(LANDSCAPE_LEFT).fillMaxHeight(),
                    )
                    Spacer(Modifier.width(12.dp))
                    // The same draft the status row peeks at, with room to read it.
                    val newest = if (state is SessionState.Idle && !noDictation) peeked(offered, model.dismissed) else null
                    Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.CenterStart) {
                        newest?.let { NewestDraft(it, it.id in model.retrying, actions) }
                    }
                }
            } else {
                StatusRow(
                    headline = head,
                    announced = announced,
                    level = if (state is SessionState.Recording) model.level else null,
                    notice = notice,
                    busy = statusBusy,
                    drafts = draftCount,
                    field = model.field,
                    incognito = model.incognito,
                    actions = actions,
                    openDrafts = { showDrafts = true },
                )
                MicRow(state, noDictation, flanks(state, keptBusy), model.switchQueued, actions, Modifier.weight(1f))
                when (thirdRow(state, noDictation)) {
                    ThirdRow.CHIPS -> SettingsStrip(model, actions)
                    ThirdRow.SUMMARY -> SessionSummary(model, state, actions)
                    // Still 40 dp: the mic stays where it is.
                    ThirdRow.EMPTY -> Spacer(Modifier.height(40.dp))
                }
            }
            KeyRow(
                // Not while recording: the mic would keep going behind another keyboard
                // (unless kept on: that is what it is for). While finishing: queued until
                // the text is typed (switching now would end the input).
                switchEnabled = state !is SessionState.Recording || state.background,
                switchQueued = model.switchQueued,
                // Off while a session runs: its text is still on the way.
                keysEnabled = !active,
                enterLabel = model.enterLabel,
                actions = actions,
            )
        }
    }
}

// Row 1, a fixed 44 dp: line 1 says what is happening (the typed text, the
// newest draft; two lines when line 2 is empty), line 2 a notice, else the
// level meter, the draft's age or the kept text. It never grows, so a notice
// cannot push the mic. Right: the peek's action and the drafts link.
@Composable
private fun StatusRow(
    headline: Headline,
    announced: String,
    level: Float?,
    notice: Notice?,
    busy: Boolean,
    drafts: Int,
    field: FieldKind,
    incognito: Boolean,
    actions: PanelActions,
    openDrafts: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 44.dp,
) {
    val colors = MaterialTheme.colorScheme
    val peek = (headline as? Headline.Peek)?.draft
    val now = remember(peek?.id) { System.currentTimeMillis() }
    val line1 = when (headline) {
        is Headline.Status -> headline.line
        is Headline.Typed -> headline.text
        is Headline.Kept -> headline.line
        is Headline.Peek -> headline.draft.text ?: "Not transcribed"
        Headline.NoDictation -> idleText(field, false)
    }
    // The live region says the state, never the ticking timer.
    val described = when (headline) {
        is Headline.Typed -> "Typed: ${headline.text}"
        is Headline.Peek ->
            "Draft from ${ageText(now - headline.draft.createdMs)}: ${headline.draft.text ?: "not transcribed"}" +
                if (incognito) ", incognito, no draft kept" else ""
        Headline.NoDictation -> idleText(field, false)
        else -> announced
    }
    // While recording the meter outranks an info notice ("Copied"); an error still shows.
    val meter = level != null && notice?.error != true
    val line2 = when {
        meter -> null
        notice != null -> notice.text
        // The incognito hint stays in view under the peek.
        headline is Headline.Peek -> "Draft · ${peekAge(now - headline.draft.createdMs)}" + if (incognito) " · incognito" else ""
        headline is Headline.Kept -> headline.text ?: if (busy) "Transcribing…" else null
        else -> null
    }
    Row(modifier.fillMaxWidth().height(height), verticalAlignment = Alignment.CenterVertically) {
        // Clipped: two 20 sp lines at a large font scale must not draw into the mic row.
        Column(Modifier.weight(1f).clipToBounds(), verticalArrangement = Arrangement.Center) {
            Text(
                line1,
                // 20 sp lines: two of them fit the row.
                style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 20.sp).merge(CONTENT_DIRECTION),
                textAlign = TextAlign.Start,
                color = if (peek != null && peek.text == null) colors.onSurfaceVariant else colors.onSurface,
                maxLines = if (meter || line2 != null) 1 else 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().clearAndSetSemantics {
                    liveRegion = LiveRegionMode.Polite
                    contentDescription = described
                },
            )
            if (meter) LevelMeter(level ?: 0f)
            line2?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall.merge(CONTENT_DIRECTION),
                    textAlign = TextAlign.Start,
                    color = if (notice?.error == true) colors.error else colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    // The peek's age is in line 1's description already.
                    modifier = Modifier.fillMaxWidth().then(if (peek != null && notice == null) Modifier.clearAndSetSemantics {} else Modifier),
                )
            }
        }
        if (peek != null) {
            TextButton(
                onClick = { if (peek.text != null) actions.insert(peek) else actions.retry(peek) },
                enabled = !busy,
                contentPadding = PaddingValues(horizontal = 8.dp),
            ) {
                Text(draftRowAction(peek, busy), maxLines = 1)
            }
        }
        if (drafts > 0 && headline != Headline.NoDictation) {
            TextButton(onClick = openDrafts, contentPadding = PaddingValues(horizontal = 8.dp)) {
                Text(draftsLink(drafts), maxLines = 1, softWrap = false)
            }
        }
    }
}

// Landscape's right half while idle: the newest draft, two lines of it,
// and its action (Insert, or Transcribe when it has no text yet).
@Composable
private fun NewestDraft(draft: Draft, busy: Boolean, actions: PanelActions) {
    val colors = MaterialTheme.colorScheme
    val now = remember(draft.id) { System.currentTimeMillis() }
    val text = draft.text
    Column(Modifier.fillMaxWidth()) {
        Text(
            "Newest draft · ${peekAge(now - draft.createdMs)}",
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
            maxLines = 1,
        )
        Text(
            text ?: "Not transcribed",
            style = MaterialTheme.typography.bodyMedium.merge(CONTENT_DIRECTION),
            textAlign = TextAlign.Start,
            color = if (text != null) colors.onSurface else colors.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
        TextButton(
            onClick = { if (text != null) actions.insert(draft) else actions.retry(draft) },
            enabled = !busy,
            contentPadding = PaddingValues(horizontal = 8.dp),
        ) {
            Text(draftRowAction(draft, busy), maxLines = 1)
        }
    }
}

// Row 2: the mic, centred, between the two actions that matter in this state
// (Cancel left and Keep on right while recording: the thumb never crosses
// the mic); in a password field one wide Switch keyboard instead.
@Composable
private fun MicRow(
    state: SessionState,
    noDictation: Boolean,
    flanks: Pair<Flank, Flank>,
    switchQueued: Boolean,
    actions: PanelActions,
    modifier: Modifier = Modifier,
) {
    if (noDictation) {
        Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            OutlinedButton(onClick = actions.switchKeyboard, modifier = Modifier.fillMaxWidth(0.7f)) {
                Text("Switch keyboard")
            }
        }
    } else {
        Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            FlankSlot(flanks.first, state, switchQueued, actions)
            Spacer(Modifier.weight(1f))
            MicButton(state, actions.mic)
            Spacer(Modifier.weight(1f))
            FlankSlot(flanks.second, state, switchQueued, actions)
        }
    }
}

// One action beside the mic: a text button with no box, so the whole 110 dp
// slot is its hit area. Empty (NONE) keeps the slot, so the mic stays centred.
@Composable
private fun FlankSlot(flank: Flank, state: SessionState, switchQueued: Boolean, actions: PanelActions) {
    Box(Modifier.width(110.dp).fillMaxHeight(), contentAlignment = Alignment.Center) {
        if (flank == Flank.NONE) return@Box
        val keptOn = state is SessionState.Recording && state.background
        val label = when (flank) {
            Flank.CANCEL -> "Cancel"
            Flank.KEEP_ON -> keepOnLabel(keptOn)
            Flank.STOP_WAITING -> "Stop waiting"
            // Ticked once queued, as Keep on is.
            Flank.SWITCH_AFTER -> if (switchQueued) "✓ After typing" else "⌨ After typing"
            Flank.UNDO -> "Undo"
            Flank.COPY -> "Copy"
            Flank.INSERT -> "Insert"
            Flank.RETRY -> "Retry"
            Flank.NONE -> ""
        }
        val onClick: () -> Unit = {
            when (flank) {
                Flank.CANCEL -> actions.cancel()
                // Recording goes on when the keyboard closes (another app, the
                // browser), with a notification to stop it.
                Flank.KEEP_ON -> actions.keepOn()
                // The text so far becomes a draft: segments already have text,
                // cancelling would throw it away.
                Flank.STOP_WAITING -> actions.stopWaiting()
                // Toggles the switch queued for when the text is typed.
                Flank.SWITCH_AFTER -> actions.switchKeyboard()
                Flank.UNDO -> actions.undo()
                Flank.COPY -> when (state) {
                    is SessionState.Done -> actions.copyText(state.text)
                    is SessionState.Kept -> actions.copy(state.draft)
                    else -> Unit
                }
                Flank.INSERT -> if (state is SessionState.Kept) actions.insert(state.draft)
                // Transcribes the draft and types it here.
                Flank.RETRY -> if (state is SessionState.Kept) actions.retry(state.draft)
                Flank.NONE -> Unit
            }
        }
        TextButton(
            onClick = onClick,
            shape = RoundedCornerShape(16.dp),
            contentPadding = PaddingValues(horizontal = 4.dp),
            modifier = Modifier.fillMaxSize().semantics {
                when (flank) {
                    // One word on screen: the state says what it means.
                    Flank.KEEP_ON -> stateDescription = if (keptOn) "On: recording goes on when the keyboard closes" else "Off"
                    Flank.SWITCH_AFTER -> {
                        contentDescription = "Switch keyboard after typing"
                        if (switchQueued) stateDescription = "Switches once the text is typed"
                    }
                    else -> Unit
                }
            },
        ) {
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun MicButton(state: SessionState, onClick: () -> Unit) {
    val recording = state is SessionState.Recording
    val colors = if (recording) {
        ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.error,
            contentColor = MaterialTheme.colorScheme.onError,
        )
    } else {
        ButtonDefaults.buttonColors()
    }
    Button(
        onClick = onClick,
        enabled = state !is SessionState.Finishing,
        shape = CircleShape,
        colors = colors,
        modifier = Modifier.size(80.dp).semantics {
            contentDescription = micDescription(state)
            // Not the timer: TalkBack would read every tick of a focused button.
            if (recording) stateDescription = "Recording"
        },
    ) {
        if (state is SessionState.Finishing) {
            val progress = if (state.total > 0) state.done.toFloat() / state.total else null
            val spinner = Modifier.size(32.dp).clearAndSetSemantics {}
            if (progress != null) {
                CircularProgressIndicator(progress = { progress }, modifier = spinner, strokeWidth = 3.dp)
            } else {
                CircularProgressIndicator(modifier = spinner, strokeWidth = 3.dp)
            }
        } else {
            // The glyph is not read: the button's description says it.
            Text(if (recording) "■" else "●", fontSize = 28.sp, modifier = Modifier.clearAndSetSemantics {})
        }
    }
}

// Row 3 while no session runs: the session's settings as one kind of chip,
// scrolling sideways rather than wrapping or clipping.
@Composable
private fun SettingsStrip(model: PanelModel, actions: PanelActions, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth().height(40.dp).horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (model.languages.size > 1) {
            SettingChip(model.language.uppercase(), actions.language)
        }
        if (model.phoneModel) {
            SettingChip(
                whereLabel(model.where),
                actions.where,
                Modifier.semantics { stateDescription = whereDescription(model.where) },
            )
        }
        // Which mic records: tap pins the phone's (a headset in another room) or goes back to Auto.
        SettingChip(
            micLabel(model.micMode, model.micInput),
            actions.micInput,
            Modifier.semantics { contentDescription = micInputDescription(model.micMode, model.micInput) },
        )
        model.tier?.let { TierChip(it, actions.flipTier) }
    }
}

// A setting in row 3: a 32 dp pill with a 1 dp outlineVariant border.
@Composable
private fun SettingChip(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    border: BorderStroke = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    leading: (@Composable () -> Unit)? = null,
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = border,
        modifier = modifier,
    ) {
        Row(Modifier.height(32.dp).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            leading?.let {
                it()
                Spacer(Modifier.width(4.dp))
            }
            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false)
        }
    }
}

// Who may read this draft: Work (outlined in the accent, as the one ink
// marks where input goes; Claude may analyse it) or Personal (plain, a lock;
// only the user's machines). Tap flips it for this draft.
@Composable
private fun TierChip(tier: String, onClick: () -> Unit) {
    val work = tier == TIER_WORK
    val colors = MaterialTheme.colorScheme
    SettingChip(
        tierLabel(tier),
        onClick,
        Modifier.semantics { contentDescription = tierAnnouncement(tier) },
        border = if (work) BorderStroke(2.dp, colors.primary) else BorderStroke(1.dp, colors.outlineVariant),
        leading = if (work) null else ({ LockGlyph(colors.onSurfaceVariant) }),
    )
}

@Composable
private fun LockGlyph(color: Color) {
    Canvas(Modifier.size(12.dp)) {
        val w = size.width
        val h = size.height
        drawArc(color, 180f, 180f, false, Offset(w * 0.28f, h * 0.08f), Size(w * 0.44f, h * 0.6f), style = Stroke(w * 0.12f))
        drawRoundRect(color, Offset(w * 0.15f, h * 0.42f), Size(w * 0.7f, h * 0.52f), CornerRadius(w * 0.1f))
    }
}

// Row 3 while a session runs: the settings as plain text (why it says "on
// phone"), read as one line, not four disabled buttons. The mic part stays a
// button while recording: it switches the mic then.
@Composable
private fun SessionSummary(model: PanelModel, state: SessionState, actions: PanelActions, modifier: Modifier = Modifier) {
    val engine = when (state) {
        is SessionState.Recording -> state.engine
        is SessionState.Finishing -> state.engine
        else -> null
    }
    // The same pieces sessionSummary joins, so the text is identical.
    val before = "${model.language.uppercase()} · ${engineLabel(engine)} · "
    val mic = micLabel(model.micMode, model.micInput)
    val after = model.tier?.let { " · ${tierLabel(it)}" }.orEmpty()
    val summary = sessionSummary(model.language, engine, model.micMode, model.micInput, model.tier)
    val style = MaterialTheme.typography.bodySmall
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Row(modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            before,
            style = style,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false).clearAndSetSemantics { contentDescription = "Session: $summary" },
        )
        if (state is SessionState.Recording) {
            TextButton(
                onClick = actions.micInput,
                contentPadding = PaddingValues(horizontal = 4.dp),
                modifier = Modifier.semantics { contentDescription = micInputDescription(model.micMode, model.micInput) },
            ) {
                Text(mic, style = style, maxLines = 1)
            }
        } else {
            Text(mic, style = style, color = color, maxLines = 1, modifier = Modifier.clearAndSetSemantics {})
        }
        Text(after, style = style, color = color, maxLines = 1, modifier = Modifier.clearAndSetSemantics {})
    }
}

// The recording's level as a plain meter: decorative, not read out.
@Composable
private fun LevelMeter(level: Float) {
    Box(
        Modifier.padding(top = 8.dp).fillMaxWidth().height(4.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(level.coerceIn(0f, 1f)).background(MaterialTheme.colorScheme.primary))
    }
}

// Row 4: ⌨ where other keyboards put their switch key, delete and the
// editor's enter key together at the right.
@Composable
private fun KeyRow(
    switchEnabled: Boolean,
    switchQueued: Boolean,
    keysEnabled: Boolean,
    enterLabel: String,
    actions: PanelActions,
) {
    Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(
            onClick = actions.switchKeyboard,
            enabled = switchEnabled,
            contentPadding = PaddingValues(horizontal = 8.dp),
            modifier = Modifier.semantics {
                contentDescription = "Switch keyboard"
                if (switchQueued) stateDescription = "Switches once the text is typed"
            },
        ) {
            Text("⌨", fontSize = 22.sp)
        }
        Spacer(Modifier.weight(1f))
        DeleteKey(keysEnabled, actions.delete)
        Spacer(Modifier.width(8.dp))
        EnterKey(keysEnabled, enterLabel, actions.enter)
    }
}

// The grey box of ⌫ and ↵.
@Composable
private fun KeyBox(pressed: Boolean, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier.size(width = 72.dp, height = 40.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(if (pressed) colors.surfaceContainerHighest else colors.surfaceContainerHigh)
            .then(modifier),
        contentAlignment = Alignment.Center,
        content = content,
    )
}

// Deletes on press, then repeats while held (after 400 ms, every 50 ms).
@Composable
private fun DeleteKey(enabled: Boolean, onDelete: () -> Unit) {
    val delete by rememberUpdatedState(onDelete)
    var pressed by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    KeyBox(
        pressed,
        Modifier
            .semantics {
                role = Role.Button
                contentDescription = "Delete"
                if (!enabled) disabled()
                onClick {
                    delete()
                    true
                }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown().consume()
                    pressed = true
                    try {
                        delete()
                        var wait = 400L
                        while (withTimeoutOrNull(wait) { waitForUpOrCancellation() ?: Unit } == null) {
                            delete()
                            wait = 50L
                        }
                    } finally {
                        pressed = false
                    }
                }
            },
    ) {
        Text(
            "⌫",
            fontSize = 20.sp,
            color = if (enabled) colors.onSurface else colors.onSurface.copy(alpha = 0.38f),
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}

// The editor's enter key: a newline, or its action (Send, Search, …) by name.
@Composable
private fun EnterKey(enabled: Boolean, label: String, onEnter: () -> Unit) {
    val newline = label == NEWLINE
    val colors = MaterialTheme.colorScheme
    KeyBox(
        pressed = false,
        Modifier
            .clickable(enabled = enabled, role = Role.Button, onClick = onEnter)
            .semantics { contentDescription = if (newline) "New line" else label },
    ) {
        Text(
            label,
            fontSize = if (newline) 20.sp else 14.sp,
            color = if (enabled) colors.onSurface else colors.onSurface.copy(alpha = 0.38f),
            maxLines = 1,
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}

// Rows 1–3 while the drafts are open: a header with Not now (quiets the
// whole offer, without discarding a draft, until a new one arrives) and
// Close, then the list. Inserting or transcribing a draft closes it (N13).
@Composable
private fun DraftsView(
    offered: List<Draft>,
    retrying: Set<String>,
    dismissed: Set<String>,
    actions: PanelActions,
    close: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Drafts · ${offered.size}", style = MaterialTheme.typography.bodyLarge, maxLines = 1)
            Spacer(Modifier.weight(1f))
            // Only while something is still offered.
            if (offered.any { it.id !in dismissed }) {
                TextButton(
                    onClick = { actions.notNow(offered) },
                    contentPadding = PaddingValues(horizontal = 8.dp),
                    modifier = Modifier.semantics {
                        contentDescription = "Not now: stop offering these drafts until a new one arrives"
                    },
                ) {
                    Text("Not now", maxLines = 1)
                }
            }
            TextButton(onClick = close, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Close", maxLines = 1) }
        }
        PendingList(
            offered,
            retrying,
            insert = {
                close()
                actions.insert(it)
            },
            retry = {
                close()
                actions.retry(it)
            },
            copy = actions.copy,
            modifier = Modifier.weight(1f),
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PendingList(
    drafts: List<Draft>,
    retrying: Set<String>,
    insert: (Draft) -> Unit,
    retry: (Draft) -> Unit,
    copy: (Draft) -> Unit,
    modifier: Modifier = Modifier,
) {
    val now = remember { System.currentTimeMillis() }
    LazyColumn(modifier.fillMaxWidth()) {
        items(drafts, key = { it.id }) { draft ->
            val text = draft.text
            val busy = draft.id in retrying
            val act = { if (text != null) insert(draft) else retry(draft) }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .combinedClickable(
                        enabled = !busy,
                        onClickLabel = if (text != null) "Insert here" else "Transcribe and insert",
                        onClick = act,
                        onLongClick = { if (text != null) copy(draft) },
                    )
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        text ?: "Not transcribed",
                        style = MaterialTheme.typography.bodyMedium.merge(CONTENT_DIRECTION),
                        textAlign = TextAlign.Start,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        color = if (text != null) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        ageText(now - draft.createdMs),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                // The action says itself: Insert, Transcribe, Transcribing… (off while busy).
                TextButton(onClick = act, enabled = !busy, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text(draftRowAction(draft, busy), maxLines = 1)
                }
                if (text != null) {
                    TextButton(onClick = { copy(draft) }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                        Text("Copy", maxLines = 1)
                    }
                }
            }
            HorizontalDivider()
        }
    }
}

// Milliseconds since the recording started, ticking while it records.
@Composable
private fun elapsedMs(state: SessionState): Long {
    if (state !is SessionState.Recording) return 0
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(state.startedMs) {
        while (true) {
            now = System.currentTimeMillis()
            delay(250)
        }
    }
    return now - state.startedMs
}

// One haptic per transition that matters (Haptics.kt).
@Composable
private fun Haptics(state: SessionState) {
    val view = LocalView.current
    val last = remember { arrayOf(state) }
    LaunchedEffect(state) {
        hapticFor(last[0], state)?.let { view.performHapticFeedback(it.constant) }
        last[0] = state
    }
}
