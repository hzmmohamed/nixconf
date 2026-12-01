package nixconf.grove.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import nixconf.core.R as CoreR
import nixconf.core.ui.Border
import nixconf.core.ui.GroveTheme
import nixconf.core.ui.Radius
import nixconf.grove.DiaryLog
import nixconf.grove.GroveServices
import nixconf.grove.R

/** The quiet chip (decision.md "Chips", A): Grove's rule on, off, no DND access, or the user's own DND. */
enum class QuietChip { On, Off, NotSilenced, YourDnd }

/** What a tap on the quiet chip does. */
enum class QuietTap { SwitchOff, SwitchOn, AskAccess, None }

/** The chips' state and taps, pure (CaptureChipsTest). */
object CaptureChipsLogic {
    /**
     * The quiet chip; null (no chip) when quiet mode is off in Settings. The user's own DND
     * first (the phone is silenced either way, Grove leaves it alone), then no access, then the
     * user's "off" ([paused]: the chip, or the rule ended from the DND tile), then whether the
     * rule is on as Android reports it ([ruleOn], L1).
     */
    fun quiet(enabled: Boolean, granted: Boolean, userDnd: Boolean, paused: Boolean, ruleOn: Boolean): QuietChip? = when {
        !enabled -> null
        userDnd -> QuietChip.YourDnd
        !granted -> QuietChip.NotSilenced
        paused -> QuietChip.Off
        ruleOn -> QuietChip.On
        else -> QuietChip.Off
    }

    /**
     * [capturing] false (the paused record screen, a recording still starting): the chip only
     * reads, as switching quiet needs a live session ([nixconf.grove.QuietSessions.setPaused]).
     */
    fun tap(chip: QuietChip, capturing: Boolean = true): QuietTap = when (chip) {
        QuietChip.On -> if (capturing) QuietTap.SwitchOff else QuietTap.None
        QuietChip.Off -> if (capturing) QuietTap.SwitchOn else QuietTap.None
        QuietChip.NotSilenced -> QuietTap.AskAccess
        QuietChip.YourDnd -> QuietTap.None
    }

    /** Whether the quiet chip is a button (else it only reads, with non-action copy). */
    fun actionable(chip: QuietChip, capturing: Boolean): Boolean = tap(chip, capturing) != QuietTap.None

    /**
     * Wi-Fi on, without ACCESS_WIFI_STATE (WifiManager.isWifiEnabled needs it, and Grove asks
     * for no new permission): [globalWifiOn] is `Settings.Global.WIFI_ON` (1 on, 2 on with
     * airplane mode; 0 and 3 off), [wifiConnected] a Wi-Fi network in use (ACCESS_NETWORK_STATE).
     */
    fun wifiOn(globalWifiOn: Int?, wifiConnected: Boolean): Boolean = wifiConnected || globalWifiOn == 1 || globalWifiOn == 2

    /** `Settings.Global.AIRPLANE_MODE_ON`. */
    fun airplaneOn(global: Int?): Boolean = global == 1

    /**
     * The once-only "Silence the phone while you capture?" before the first capture
     * (decision.md, the user's answer): quiet on in Settings, no access yet, never asked. Not
     * over the lock screen, where Android's access page can't open (asked next time instead).
     */
    fun askAccess(enabled: Boolean, granted: Boolean, asked: Boolean, locked: Boolean): Boolean = enabled && !granted && !asked && !locked
}

/**
 * The labelled chips row (A): Quiet ([quiet], none when null), Airplane and Wi-Fi. 32 dp
 * high, hairline, radius 8; Quiet on is the inversion plate, "Not silenced" is warning-ruled,
 * the rest read muted. Airplane and Wi-Fi only read the state: a tap opens Android's switch.
 */
@Composable
fun CaptureChips(
    quiet: QuietChip?,
    airplaneOn: Boolean,
    wifiOn: Boolean,
    onQuiet: () -> Unit,
    onAirplane: () -> Unit,
    onWifi: () -> Unit,
    modifier: Modifier = Modifier,
    /** False while nothing captures (paused): the quiet chip then only reads. */
    quietCapturing: Boolean = true,
) {
    Row(
        modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (quiet != null) {
            val actionable = CaptureChipsLogic.actionable(quiet, quietCapturing)
            val (icon, label, description) = when (quiet) {
                QuietChip.On -> Triple(
                    CoreR.drawable.ic_notifications_off,
                    R.string.diary_chip_quiet_on,
                    if (actionable) R.string.diary_chip_quiet_on_description else R.string.diary_chip_quiet_on_read,
                )
                QuietChip.Off -> Triple(
                    CoreR.drawable.ic_notifications,
                    R.string.diary_chip_quiet_off,
                    if (actionable) R.string.diary_chip_quiet_off_description else R.string.diary_chip_quiet_off_read,
                )
                QuietChip.NotSilenced -> Triple(CoreR.drawable.ic_notifications, R.string.diary_chip_not_silenced, R.string.diary_chip_not_silenced_description)
                QuietChip.YourDnd -> Triple(CoreR.drawable.ic_bedtime, R.string.diary_chip_your_dnd, R.string.diary_chip_your_dnd_description)
            }
            StatusChip(
                icon = icon,
                label = stringResource(label),
                description = stringResource(description),
                style = when (quiet) {
                    QuietChip.On -> ChipStyle.Plate
                    QuietChip.NotSilenced -> ChipStyle.Warning
                    QuietChip.YourDnd -> ChipStyle.Muted
                    QuietChip.Off -> ChipStyle.Plain
                },
                onClick = if (actionable) onQuiet else null,
            )
        }
        val airplane = stringResource(if (airplaneOn) R.string.diary_chip_airplane_on else R.string.diary_chip_airplane_off)
        StatusChip(
            icon = CoreR.drawable.ic_airplanemode_active,
            label = airplane,
            description = stringResource(R.string.diary_chip_opens_switch, airplane),
            style = if (airplaneOn) ChipStyle.Plain else ChipStyle.Muted,
            onClick = onAirplane,
        )
        val wifi = stringResource(if (wifiOn) R.string.diary_chip_wifi_on else R.string.diary_chip_wifi_off)
        StatusChip(
            icon = if (wifiOn) CoreR.drawable.ic_wifi else CoreR.drawable.ic_wifi_off,
            label = wifi,
            description = stringResource(R.string.diary_chip_opens_switch, wifi),
            style = ChipStyle.Muted,
            onClick = onWifi,
        )
    }
}

private enum class ChipStyle { Plain, Plate, Warning, Muted }

private val ChipHeight: Dp = 32.dp

@Composable
private fun StatusChip(icon: Int, label: String, description: String, style: ChipStyle, onClick: (() -> Unit)?) {
    val shape = RoundedCornerShape(Radius.control)
    val content = when (style) {
        ChipStyle.Plate -> MaterialTheme.colorScheme.onSecondaryContainer
        ChipStyle.Warning -> GroveTheme.colors.warning
        ChipStyle.Muted -> MaterialTheme.colorScheme.onSurfaceVariant
        ChipStyle.Plain -> MaterialTheme.colorScheme.onSurface
    }
    val frame = when (style) {
        ChipStyle.Plate -> Modifier.background(MaterialTheme.colorScheme.secondaryContainer, shape)
        ChipStyle.Warning -> Modifier.border(1.5.dp, GroveTheme.colors.warning, shape)
        else -> Modifier.border(Border.hairline, GroveTheme.colors.hairline, shape)
    }
    val tap = if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier
    Row(
        Modifier
            .height(ChipHeight)
            .clip(shape)
            .then(frame)
            .then(tap)
            .clearAndSetSemantics {
                contentDescription = description
                if (onClick != null) role = Role.Button
            }
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(painterResource(icon), contentDescription = null, tint = content, modifier = Modifier.size(16.dp))
        Text(label, style = MaterialTheme.typography.labelLarge, color = content, maxLines = 1)
    }
}

/**
 * [CaptureChips] for a capture screen: reads quiet ([nixconf.grove.QuietMode.view]),
 * airplane and Wi-Fi again whenever the screen is resumed and every [REFRESH_MS] while it is
 * (the quick settings shade doesn't pause the activity), and acts on the taps. Airplane
 * opens `ACTION_AIRPLANE_MODE_SETTINGS`, Wi-Fi the `Settings.Panel.ACTION_WIFI` panel, a "Not
 * silenced" chip Android's Do Not Disturb access page.
 */
@Composable
internal fun CaptureChipsBar(app: GroveServices, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val view by app.quiet.view.collectAsState()
    val capturing by app.quiet.capturing.collectAsState()
    var airplane by remember { mutableStateOf(readAirplane(context)) }
    var wifi by remember { mutableStateOf(readWifi(context)) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.currentStateFlow.collectLatest { state ->
            while (state.isAtLeast(Lifecycle.State.RESUMED)) {
                app.quiet.refresh()
                airplane = readAirplane(context)
                wifi = readWifi(context)
                delay(REFRESH_MS)
            }
        }
    }
    val chip = CaptureChipsLogic.quiet(view.enabled, view.granted, view.userDnd, view.paused, view.ruleOn)
    CaptureChips(
        quiet = chip,
        airplaneOn = airplane,
        wifiOn = wifi,
        onQuiet = {
            when (chip?.let { CaptureChipsLogic.tap(it, capturing) }) {
                QuietTap.SwitchOff -> app.quiet.setPaused(true)
                QuietTap.SwitchOn -> app.quiet.setPaused(false)
                QuietTap.AskAccess -> open(context, app.quiet.requestAccessIntent())
                QuietTap.None, null -> Unit
            }
        },
        onAirplane = { open(context, Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS)) },
        onWifi = { open(context, Intent(Settings.Panel.ACTION_WIFI)) },
        modifier = modifier,
        quietCapturing = capturing,
    )
}

private const val REFRESH_MS = 2_000L

private fun open(context: Context, intent: Intent) {
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        DiaryLog.w("chip: no activity for ${intent.action}")
    }
}

private fun readAirplane(context: Context): Boolean =
    CaptureChipsLogic.airplaneOn(globalInt(context, Settings.Global.AIRPLANE_MODE_ON))

private fun readWifi(context: Context): Boolean {
    val connected = try {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    } catch (e: Exception) {
        false
    }
    return CaptureChipsLogic.wifiOn(globalInt(context, Settings.Global.WIFI_ON), connected)
}

private fun globalInt(context: Context, name: String): Int? = try {
    Settings.Global.getInt(context.contentResolver, name)
} catch (e: Settings.SettingNotFoundException) {
    null
}
