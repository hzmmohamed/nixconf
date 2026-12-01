package nixconf.grove.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import nixconf.grove.CaptureKind
import nixconf.grove.QuietMode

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
