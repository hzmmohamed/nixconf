package nixconf.grove.ui

import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import nixconf.core.ui.InkButton
import nixconf.core.ui.InlineConfirm
import nixconf.core.ui.PaperButton
import nixconf.core.ui.Screen
import nixconf.core.ui.Space
import nixconf.core.ui.Tone
import nixconf.grove.CaptureKind
import nixconf.grove.DiaryLog
import nixconf.grove.QuietMode
import nixconf.grove.R

/**
 * A capture session of [kind] for quiet mode (spec §3 goal 6), non-visual: live while
 * [capturing] and the screen is at least started. Leaving Grove (Home, another app) ends it,
 * so a typed or paper session never keeps the phone silent behind the user's back, nor after
 * Android kills a backgrounded Grove (no service holds those up); coming back begins it again.
 */
@Composable
internal fun QuietWhileCapturing(quiet: QuietMode, kind: CaptureKind, capturing: Boolean = true) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(quiet, kind, lifecycle, capturing) {
        if (!capturing) return@DisposableEffect onDispose {}
        // addObserver replays the events up to the current state, so this also begins at once.
        val observer = LifecycleEventObserver { _, _ ->
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) quiet.begin(kind) else quiet.end(kind)
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            quiet.end(kind)
        }
    }
}

/** Whether the once-only Do Not Disturb ask is due now ([CaptureChipsLogic.askAccess]). */
internal fun quietAskDue(quiet: QuietMode, locked: Boolean): Boolean =
    CaptureChipsLogic.askAccess(enabled = quiet.enabled, granted = quiet.granted(), asked = quiet.accessAsked, locked = locked)

/**
 * The once-only ask before the first capture (decision.md: "the first time you start
 * capturing, just before recording begins"): an inline confirm, Not now or Give access
 * (Android's Do Not Disturb access page). Either answer uses it up; [onDone] runs on Not now,
 * or once Grove is back in front after the access page (granted or not: capture goes on, with
 * the "Not silenced" chip if it wasn't).
 */
@Composable
internal fun QuietAccessAsk(quiet: QuietMode, title: String, onDone: () -> Unit, top: @Composable () -> Unit = {}) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var away by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(lifecycle, away) {
        if (!away) return@LaunchedEffect
        var left = false
        lifecycle.currentStateFlow.collect { state ->
            if (!state.isAtLeast(Lifecycle.State.RESUMED)) {
                left = true
            } else if (left) {
                quiet.refresh()
                onDone()
            }
        }
    }
    Screen(scroll = false) {
        top()
        Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = Space.gutter), contentAlignment = Alignment.Center) {
            InlineConfirm(title, Modifier.fillMaxWidth().widthIn(max = 420.dp), body = stringResource(R.string.diary_quiet_ask_body), tone = Tone.Info) {
                PaperButton(stringResource(R.string.diary_quiet_ask_not_now), onClick = {
                    quiet.accessAsked = true
                    onDone()
                })
                InkButton(stringResource(R.string.diary_quiet_ask_give), onClick = {
                    quiet.accessAsked = true
                    try {
                        context.startActivity(quiet.requestAccessIntent())
                        away = true
                    } catch (e: ActivityNotFoundException) {
                        DiaryLog.w("quiet: no DND access page")
                        onDone()
                    }
                })
            }
        }
    }
}

/** [content] once the Do Not Disturb ask (if due, once ever) is answered: Write and the paper loop. */
@Composable
internal fun QuietAccessGate(quiet: QuietMode, content: @Composable () -> Unit) {
    val context = LocalContext.current
    var asking by rememberSaveable {
        mutableStateOf(quietAskDue(quiet, context.getSystemService(KeyguardManager::class.java).isKeyguardLocked))
    }
    if (asking) {
        QuietAccessAsk(quiet, stringResource(R.string.diary_quiet_ask_title_capture), onDone = { asking = false })
    } else {
        content()
    }
}
