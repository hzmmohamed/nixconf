package nixconf.grove.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import nixconf.core.ui.Banner
import nixconf.core.ui.Border
import nixconf.core.ui.DangerButton
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.InkButton
import nixconf.core.ui.InlineConfirm
import nixconf.core.ui.NavIcon
import nixconf.core.ui.PaperButton
import nixconf.core.ui.PaperSnackbarHost
import nixconf.core.ui.PlexMono
import nixconf.core.ui.QuietButton
import nixconf.core.ui.Radius
import nixconf.core.ui.Screen
import nixconf.core.ui.Space
import nixconf.core.ui.Tone
import nixconf.core.ui.TopBar
import nixconf.core.ui.showPaper
import nixconf.grove.DiaryLog
import nixconf.grove.GroveServices
import nixconf.grove.R
import nixconf.grove.RecoveryKeyRejected
import nixconf.core.R as CoreR

/** Why a paste didn't set the key; each has its own fixed sentence, never the exception's text. */
private enum class PasteProblem(val message: Int) {
    Empty(R.string.diary_recovery_key_error_empty),
    PrivateKey(R.string.diary_recovery_key_error_private),
    NotPublicKey(R.string.diary_recovery_key_error_not_public),
    TooSmall(R.string.diary_recovery_key_error_too_small),
}

/** The script on the user's computer that makes the key and prints its fingerprint. */
private const val RECOVERY_SCRIPT = "diary-recovery-key.sh"

/**
 * Recovery key (§7, mockup "Recovery key" / "No recovery key" / "Remove key?"): what it is in
 * one sentence, the fingerprint card when one is set, Paste (or Replace) from clipboard, and
 * Remove behind an inline confirmation. The PEM never shows in a field: it's read straight
 * off the clipboard, which is cleared once the key is taken (or when it held a private key).
 */
@Composable
internal fun RecoveryKeyScreen(app: GroveServices, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var fingerprint by remember { mutableStateOf(currentRecoveryFingerprint(app)) }
    var confirming by rememberSaveable { mutableStateOf(false) }
    var problem by rememberSaveable { mutableStateOf<PasteProblem?>(null) }
    val savedMessage = stringResource(R.string.diary_recovery_key_saved)

    // An open confirmation takes Back first (Keep it).
    BackHandler(enabled = confirming) { confirming = false }

    fun paste() {
        problem = null
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        val result = pasteRecoveryKey(context, clipboard, app)
        if (result != null) {
            problem = result
            return
        }
        fingerprint = currentRecoveryFingerprint(app)
        scope.launch { snackbar.showPaper(savedMessage) }
    }

    Screen(
        topBar = { TopBar(stringResource(R.string.diary_recovery_key_title), nav = NavIcon.Back, navLabel = stringResource(R.string.diary_back), onNav = onBack) },
        snackbarHost = { PaperSnackbarHost(snackbar) },
    ) {
        Column(Modifier.fillMaxWidth().padding(start = Space.gutter, end = Space.gutter, top = Space.xs, bottom = Space.l)) {
            val fp = fingerprint
            if (fp == null) {
                Banner(stringResource(R.string.diary_recovery_key_none), Tone.Warning, Modifier.padding(bottom = Space.l))
            }
            Text(stringResource(R.string.diary_recovery_key_body), style = MaterialTheme.typography.bodyLarge)
            if (fp != null) FingerprintCard(fp, Modifier.padding(top = Space.xl - Space.xs))
            if (fp != null && confirming) {
                InlineConfirm(
                    stringResource(R.string.diary_recovery_key_remove_title),
                    Modifier.padding(top = Space.l),
                    body = stringResource(R.string.diary_recovery_key_remove_body),
                    tone = Tone.Error,
                ) {
                    PaperButton(stringResource(R.string.diary_keep_it), onClick = { confirming = false })
                    DangerButton(stringResource(R.string.diary_remove), onClick = {
                        app.keys.recoveryPem = null
                        fingerprint = null
                        confirming = false
                    })
                }
            }
            Column(
                Modifier.padding(top = Space.xl - Space.xs),
                verticalArrangement = Arrangement.spacedBy(Space.s),
                horizontalAlignment = Alignment.Start,
            ) {
                if (fp == null) {
                    InkButton(stringResource(R.string.diary_recovery_key_paste), onClick = ::paste, icon = CoreR.drawable.ic_key)
                } else {
                    PaperButton(stringResource(R.string.diary_recovery_key_replace), onClick = ::paste, icon = CoreR.drawable.ic_key)
                    if (!confirming) {
                        QuietButton(
                            stringResource(R.string.diary_recovery_key_remove),
                            onClick = { problem = null; confirming = true },
                            icon = CoreR.drawable.ic_delete,
                            destructive = true,
                        )
                    }
                }
            }
            problem?.let { Banner(stringResource(it.message), Tone.Error, Modifier.padding(top = Space.m)) }
            Text(
                stringResource(R.string.diary_recovery_key_how),
                Modifier.padding(top = Space.l),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Reads the clipboard's text and stores it as the recovery key ([nixconf.grove.DeviceKeys.recoveryPem]
 * validates it). Null when the key was taken; the clipboard is then cleared, and also when
 * it held a private key (it shouldn't sit on the clipboard either). Anything else leaves the
 * clipboard as it was.
 */
private fun pasteRecoveryKey(context: Context, clipboard: ClipboardManager, app: GroveServices): PasteProblem? {
    val text = clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
    if (text.isNullOrBlank()) return PasteProblem.Empty
    try {
        app.keys.recoveryPem = text
    } catch (e: RecoveryKeyRejected) {
        DiaryLog.w("recovery key rejected: ${e.reason}")
        return when (e.reason) {
            RecoveryKeyRejected.Reason.PrivateKey -> {
                clipboard.clearPrimaryClip()
                PasteProblem.PrivateKey
            }
            RecoveryKeyRejected.Reason.NotPublicKey -> PasteProblem.NotPublicKey
            RecoveryKeyRejected.Reason.TooSmall -> PasteProblem.TooSmall
        }
    } catch (e: IllegalArgumentException) {
        return PasteProblem.NotPublicKey
    }
    clipboard.clearPrimaryClip()
    return null
}

/**
 * The fingerprint (§7): a caption, the hex in Plex Mono 17/28 in groups of four, and where to
 * compare it ("Compare with diary-recovery-key.sh on your computer.", the script name in mono).
 */
@Composable
private fun FingerprintCard(fingerprint: String, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(Radius.panel)
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(
        modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLow, shape)
            .border(Border.hairline, GroveTheme.colors.hairline, shape)
            .padding(Space.l),
    ) {
        Text(stringResource(R.string.diary_fingerprint), style = MaterialTheme.typography.labelMedium, color = muted)
        for (line in SettingsText.fingerprintLines(fingerprint)) {
            Text(line, Modifier.padding(top = Space.xs), style = GroveTheme.monoLarge.copy(letterSpacing = 0.5.sp))
        }
        val compare = stringResource(R.string.diary_fingerprint_compare, RECOVERY_SCRIPT)
        val at = compare.indexOf(RECOVERY_SCRIPT)
        Text(
            buildAnnotatedString {
                if (at < 0) {
                    append(compare)
                } else {
                    append(compare.substring(0, at))
                    withStyle(SpanStyle(fontFamily = PlexMono, fontSize = 12.sp)) { append(RECOVERY_SCRIPT) }
                    append(compare.substring(at + RECOVERY_SCRIPT.length))
                }
            },
            Modifier.padding(top = Space.s),
            style = MaterialTheme.typography.labelMedium,
            color = muted,
        )
    }
}
