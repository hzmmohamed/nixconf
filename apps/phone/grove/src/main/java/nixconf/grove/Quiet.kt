package nixconf.grove

import android.app.AlarmManager
import android.app.AutomaticZenRule
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.UserManager
import android.provider.Settings
import android.service.notification.Condition
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import nixconf.grove.ui.DiaryActivity

/**
 * What quiet mode decides from (spec §3 goals 4-6, §5): DND access [granted], the user's
 * "quiet while capturing" setting [enabled], a DND that isn't Grove's already on
 * ([userFilterActive]), and whether Grove's own rule is on because Grove turned it on ([owned],
 * persisted, so it survives a kill). [ruleOn] is whether Android reports that rule on now
 * ([QuietRule.on]): owned but off means the user ended it from the DND tile.
 */
data class QuietState(val granted: Boolean, val enabled: Boolean, val userFilterActive: Boolean, val owned: Boolean, val ruleOn: Boolean = owned)

/** What the quiet chip reads ([QuietMode.view]); the chip itself is CaptureChipsLogic.quiet. */
data class QuietView(
    val enabled: Boolean = true,
    val granted: Boolean = false,
    val userDnd: Boolean = false,
    val paused: Boolean = false,
    val ruleOn: Boolean = false,
)

/**
 * What quiet mode does next. [Settle]: the last capture ended; quiet goes off once
 * [QuietSessions.END_GRACE_MS] pass with no capture begun ([QuietSessions.settle]).
 */
enum class QuietAction { None, Activate, Deactivate, Settle }

/**
 * The rules, pure (QuietTest). Grove only ever turns off what it turned on ([QuietState.owned]),
 * so a DND the user had on at the start survives the end; and whatever Grove owns is turned off
 * once nothing captures, whatever else changed meanwhile (access revoked, the setting switched
 * off): the phone is never left silent.
 */
object QuietPolicy {
    // Owned but reported off (ended from the DND tile): switched on again. Switching an
    // already-on rule on is harmless, so this errs that way; only the end is guarded by owned.
    fun onCaptureStart(s: QuietState): QuietAction =
        if (s.granted && s.enabled && !s.userFilterActive && !(s.owned && s.ruleOn)) QuietAction.Activate else QuietAction.None

    fun onCaptureEnd(s: QuietState): QuietAction = if (s.owned) QuietAction.Deactivate else QuietAction.None

    /** "Quiet while capturing" switched off: that means "don't silence me", now, not at the session's end. */
    fun onSettingOff(owned: Boolean): QuietAction = if (owned) QuietAction.Deactivate else QuietAction.None

    /** The failsafe: any Grove start (app, service, boot) with nothing capturing ends an owned rule. */
    fun onAppStart(s: QuietState, capturing: Boolean): QuietAction = onAppStart(s.owned, capturing)

    /** [onAppStart] from [owned] alone: all it needs, and all a locked boot can read (device-protected storage). */
    fun onAppStart(owned: Boolean, capturing: Boolean): QuietAction =
        if (owned && !capturing) QuietAction.Deactivate else QuietAction.None
}

/** What quiet's watchdog alarm does when it fires. */
enum class WatchdogStep { Lift, Rearm, Lapse }

/**
 * The watchdog (pure, QuietTest): a kill the crash handler never sees (low memory, an ANR kill, a
 * native crash) leaves the rule on with nothing to restart Grove. So while Grove owns the rule an
 * inexact alarm fires every [INTERVAL_MS]: in a dead process's place a fresh one starts, where
 * nothing captures, and the rule goes off; while a capture is live it just comes back later.
 */
object QuietWatchdog {
    /** Inexact (setAndAllowWhileIdle, no exact-alarm permission): Doze may stretch it a little. */
    const val INTERVAL_MS = 15 * 60_000L

    fun onFire(owned: Boolean, capturing: Boolean): WatchdogStep = when {
        !owned -> WatchdogStep.Lapse
        capturing -> WatchdogStep.Rearm
        else -> WatchdogStep.Lift
    }

    /** A lift that failed leaves the rule owned (see [QuietMode.deactivate]): try again at the next fire. */
    fun afterLift(stillOwned: Boolean): WatchdogStep = if (stillOwned) WatchdogStep.Rearm else WatchdogStep.Lapse
}

/**
 * The crash path (an uncaught exception kills the process, and nothing restarts Grove to run the
 * failsafe): [lift] (quiet off, never allowed to throw) first, then the [previous] handler with
 * the same thread and throwable, so Android's own crash handling still runs. Pure (QuietTest).
 */
fun liftingQuietOnCrash(previous: Thread.UncaughtExceptionHandler?, lift: () -> Unit): Thread.UncaughtExceptionHandler =
    Thread.UncaughtExceptionHandler { thread, error ->
        try {
            lift()
        } catch (_: Throwable) {
            // Crashing already: nothing better to do than go on to the previous handler.
        }
        previous?.uncaughtException(thread, error)
    }

/**
 * Whether Grove's rule is on as Android reports it (L1: [QuietMode.active] used to mean only
 * "owned"), pure (QuietTest). [ruleState] is the rule's own state on API 35+
 * (`getAutomaticZenRuleState`), null before; then the interruption filter stands in
 * ([filterAll]: back to "all", so the rule is off). Right after Grove switched it on
 * ([sinceActivateMs] under [SETTLE_MS]) Android may not report it yet: on.
 */
object QuietRule {
    const val SETTLE_MS = 2_000L

    fun on(owned: Boolean, ruleState: Boolean?, filterAll: Boolean, sinceActivateMs: Long?): Boolean = when {
        !owned -> false
        sinceActivateMs != null && sinceActivateMs < SETTLE_MS -> true
        else -> ruleState ?: !filterAll
    }

    /**
     * Whether switching the rule on must send STATE_FALSE first: Grove still owns it but it is
     * reported off (the user ended it from the DND tile). Android 15+ may ignore an app's
     * STATE_TRUE for a rule it hasn't had STATE_FALSE from since.
     */
    fun offFirst(owned: Boolean, ruleOn: Boolean): Boolean = owned && !ruleOn
}

/** What is capturing: a recording, the Write screen, the paper loop. They can overlap. */
enum class CaptureKind { Spoken, Typed, Paper }

/**
 * The capture sessions live now and the mid-session switch ([paused], the record screen's
 * chip), pure (QuietTest). Quiet starts with the first capture and ends with the last; a
 * [begin] or [end] of a kind already in (or not in) the set is a repeat and does nothing.
 *
 * The last [end] doesn't turn quiet off at once (L2): it returns [QuietAction.Settle], and
 * [settle], [END_GRACE_MS] later, does, unless a capture began meanwhile. A rotation (the
 * screen's session ends and begins again) or the paper loop handing over to the record
 * screen then neither blinks the rule off and on nor forgets [paused], which lasts until
 * quiet has really ended. Nothing captures during the grace, so the failsafes (app start,
 * watchdog, crash) still lift an owned rule.
 */
class QuietSessions {
    private val live = mutableSetOf<CaptureKind>()

    /** The last capture ended; [settle] hasn't run yet. */
    private var ending = false

    var paused = false
        private set

    val capturing: Boolean get() = live.isNotEmpty()

    fun begin(kind: CaptureKind, s: QuietState): QuietAction {
        val wasLive = live.isNotEmpty() || ending
        if (!live.add(kind)) return QuietAction.None
        // Within a session (or its grace), Grove's rule seen off while owned is the user's "off"
        // (ended from the DND tile), even before the next refresh noticed: a rotation must not
        // switch it back on. A first capture with a stale owned (a dead process's) still starts it.
        if (wasLive && s.owned && !s.ruleOn) paused = true
        ending = false
        if (paused) return QuietAction.None
        return QuietPolicy.onCaptureStart(s)
    }

    fun end(kind: CaptureKind, s: QuietState): QuietAction {
        if (!live.remove(kind) || live.isNotEmpty()) return QuietAction.None
        ending = true
        return QuietAction.Settle
    }

    /** The grace after the last [end] ran out: quiet off (what Grove owns), the switch forgotten. */
    fun settle(s: QuietState): QuietAction {
        if (!ending || capturing) return QuietAction.None
        ending = false
        paused = false
        return QuietPolicy.onCaptureEnd(s)
    }

    /**
     * Android's report of the rule: Grove's rule seen off while owned and capturing means the
     * user ended it from the DND tile, which counts as the chip's "off" (so a rotation doesn't
     * switch it back on). True if that changed [paused].
     */
    fun observe(owned: Boolean, ruleOn: Boolean): Boolean {
        if (!capturing || !owned || ruleOn || paused) return false
        paused = true
        return true
    }

    /** The chip: [off] true switches quiet off for the rest of this session, false back on. Only mid-session. */
    fun setPaused(off: Boolean, s: QuietState): QuietAction {
        if (!capturing) return QuietAction.None
        paused = off
        return if (off) QuietPolicy.onCaptureEnd(s) else QuietPolicy.onCaptureStart(s)
    }

    fun appStart(s: QuietState): QuietAction = QuietPolicy.onAppStart(s, capturing)

    fun appStart(owned: Boolean): QuietAction = QuietPolicy.onAppStart(owned, capturing)

    companion object {
        /** How long the last end waits for a capture to begin again (a rotation, a handoff). */
        const val END_GRACE_MS = 2_000L
    }
}

/**
 * Quiet mode on Android: one [AutomaticZenRule] named "Diary" (INTERRUPTION_FILTER_NONE: no
 * calls, no alarms, no notifications), created once (its id in the "diary" prefs, recreated if
 * the user deleted it), switched with [NotificationManager.setAutomaticZenRuleState]. The rule's
 * configuration activity is [DiaryActivity], so the system's Modes/DND settings lead back into
 * Grove; the user can also end the rule from the DND tile.
 *
 * Kill-safety: [KEY_OWNED] is committed (synchronously) *before* the rule is switched on and
 * cleared only *after* it is switched off, so a kill at any point leaves owned=true at worst,
 * and the next Grove start's [failsafe] turns it off. Never owned=false with the rule on. What
 * makes that next start happen: the [QuietWatchdog] alarm while owned, and [QuietBootReceiver]
 * after a reboot - before the first unlock, so owned and the rule id are kept in
 * device-protected storage ([QUIET_PREFS]); only the [enabled] setting stays in the
 * credential-encrypted "diary" prefs, read only when a capture starts.
 *
 * One instance per process ([GroveServices.quiet]); everything is synchronized on it. Calls
 * are binder calls and tiny prefs commits, cheap enough for the main thread.
 */
class QuietMode(context: Context) {
    private val context = context.applicationContext
    private val nm = this.context.getSystemService(NotificationManager::class.java)

    /** Credential-encrypted: [enabled] only. Never touched before the first unlock. */
    private val prefs by lazy { this.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    /** Device-protected: owned and the rule id, readable in direct boot ([QuietBootReceiver]). */
    private val devicePrefs: SharedPreferences =
        this.context.createDeviceProtectedStorageContext().getSharedPreferences(QUIET_PREFS, Context.MODE_PRIVATE)
    private val sessions = QuietSessions()

    init {
        migrateToDeviceStorage()
    }

    private val mutableActive = MutableStateFlow(false)
    private val mutablePaused = MutableStateFlow(false)
    private val mutableCapturing = MutableStateFlow(false)
    private val mutableView = MutableStateFlow(QuietView())

    /** When Grove last switched its rule on ([SystemClock.elapsedRealtime]); see [QuietRule.SETTLE_MS]. */
    private var activatedAt: Long? = null

    private val main = Handler(Looper.getMainLooper())
    private val settleLater = Runnable { synchronized(this) { perform(sessions.settle(state())) } }

    /**
     * Grove's rule is on as Android reports it ([QuietRule.on]), not just owned: ended from the
     * DND tile, it reads off. Brought up to date by [refresh].
     */
    val active: StateFlow<Boolean> = mutableActive.asStateFlow()

    /** What the capture chips show (CaptureChips.kt), brought up to date by [refresh] and every change here. */
    val view: StateFlow<QuietView> = mutableView.asStateFlow()

    /** Quiet switched off for this session by the chip ([setPaused]). */
    val paused: StateFlow<Boolean> = mutablePaused.asStateFlow()

    /** Anything capturing now (a recording, Write, the paper loop). */
    val capturing: StateFlow<Boolean> = mutableCapturing.asStateFlow()

    fun granted(): Boolean = nm.isNotificationPolicyAccessGranted

    /** Whether the first capture's "Silence the phone?" ask was answered (once, ever). */
    var accessAsked: Boolean
        get() = prefs.getBoolean(KEY_ACCESS_ASKED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_ACCESS_ASKED, value).apply()
        }

    /** Android's "Do Not Disturb access" screen, for the first-run prompt. */
    fun requestAccessIntent(): Intent = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)

    /** Settings: quiet mode while capturing (default on). Off stops new sessions going quiet; an owned rule still ends. */
    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, true)
        set(value) {
            prefs.edit().putBoolean(KEY_ENABLED, value).apply()
            if (!value) synchronized(this) { perform(QuietPolicy.onSettingOff(owned())) }
        }

    /** A DND that isn't Grove's is on (the user's own, or another app's). */
    fun userFilterActive(): Boolean = !owned() && nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL

    fun state(): QuietState {
        val owned = owned()
        return QuietState(granted(), enabled, userFilterActive(), owned, ruleOn(owned))
    }

    // [QuietRule.on] from Android's report: the rule's own state on API 35+, else the filter.
    private fun ruleOn(owned: Boolean): Boolean {
        if (!owned) return false
        val since = activatedAt?.let { SystemClock.elapsedRealtime() - it }
        val ruleState = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            try {
                devicePrefs.getString(KEY_RULE_ID, null)?.let { nm.getAutomaticZenRuleState(it) == Condition.STATE_TRUE }
            } catch (e: Exception) {
                null
            }
        } else {
            null
        }
        return QuietRule.on(owned, ruleState, nm.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL, since)
    }

    /**
     * Reads Android's state again (the capture screens call it on resume, on a DND change and
     * every few seconds): the rule seen off while capturing is the user's "off" ([QuietSessions.observe]).
     */
    fun refresh() = synchronized(this) {
        val owned = owned()
        sessions.observe(owned, ruleOn(owned))
        publish()
    }

    /** A capture of [kind] started (repeats do nothing). */
    fun begin(kind: CaptureKind) = synchronized(this) {
        perform(sessions.begin(kind, state()))
    }

    /** A capture of [kind] ended (ends of a kind not started do nothing). */
    fun end(kind: CaptureKind) = synchronized(this) {
        perform(sessions.end(kind, state()))
    }

    /** The mid-session chip: true switches quiet off until the session ends, false back on. */
    fun setPaused(off: Boolean) = synchronized(this) {
        perform(sessions.setPaused(off, state()))
    }

    /** Any Grove start: an owned rule with nothing capturing (Grove was killed while quiet) goes off. */
    fun failsafe() = synchronized(this) {
        perform(sessions.appStart(owned()))
    }

    /** The watchdog alarm fired ([QuietWatchdogReceiver]): see [QuietWatchdog]. */
    fun watchdog() = synchronized(this) {
        var step = QuietWatchdog.onFire(owned(), sessions.capturing)
        if (step == WatchdogStep.Lift) {
            deactivate()
            step = QuietWatchdog.afterLift(owned())
        }
        if (step == WatchdogStep.Rearm) armWatchdog() else cancelWatchdog()
        publish()
    }

    /** The crash handler's call: Grove's rule off if Grove owns it (a crash ends every capture). */
    fun liftOnCrash() = synchronized(this) {
        if (owned()) deactivate()
    }

    /** Switches Grove's rule on (owned first, see the class doc). False if Android refused. */
    fun activate(): Boolean = synchronized(this) {
        try {
            val id = ruleId()
            val wasOwned = owned()
            val offFirst = QuietRule.offFirst(wasOwned, ruleOn(wasOwned))
            setOwned(true)
            // Armed before the rule goes on: a kill right after still has something to lift it.
            armWatchdog()
            if (offFirst) {
                // Owned throughout (set above), so the kill-safety order holds.
                try {
                    nm.setAutomaticZenRuleState(id, Condition(CONDITION, RULE_NAME, Condition.STATE_FALSE))
                } catch (e: Exception) {
                    DiaryLog.w("quiet: off-before-on failed: ${e.javaClass.simpleName}")
                }
            }
            nm.setAutomaticZenRuleState(id, Condition(CONDITION, RULE_NAME, Condition.STATE_TRUE))
            activatedAt = SystemClock.elapsedRealtime()
            true
        } catch (e: Exception) {
            DiaryLog.w("quiet: not activated: ${e.javaClass.simpleName}")
            deactivate()
            false
        }
    }

    /** Switches Grove's rule off, then clears owned. */
    fun deactivate(): Unit = synchronized(this) {
        try {
            deactivateRule()
        } finally {
            // Still owned (the switch-off failed): the watchdog (re)armed, to try again.
            if (owned()) armWatchdog() else cancelWatchdog()
        }
    }

    private fun deactivateRule() {
        val id = devicePrefs.getString(KEY_RULE_ID, null)
        if (id == null) {
            setOwned(false)
            return
        }
        try {
            nm.setAutomaticZenRuleState(id, Condition(CONDITION, RULE_NAME, Condition.STATE_FALSE))
            setOwned(false)
        } catch (e: SecurityException) {
            // DND access revoked: Android removes the app's rules with it, nothing is left on.
            DiaryLog.w("quiet: no access at deactivate")
            setOwned(false)
        } catch (e: Exception) {
            // The rule gone (deleted in Settings) is off; anything else stays owned, so the
            // next start's failsafe tries again rather than forgetting a rule that may be on.
            DiaryLog.w("quiet: deactivate failed: ${e.javaClass.simpleName}")
            if (ruleGone(id)) setOwned(false)
        }
    }

    private fun perform(action: QuietAction) {
        when (action) {
            QuietAction.Activate -> activate()
            QuietAction.Deactivate -> deactivate()
            // The last capture ended: off once the grace passes with nothing begun again.
            QuietAction.Settle -> {
                main.removeCallbacks(settleLater)
                main.postDelayed(settleLater, QuietSessions.END_GRACE_MS)
            }
            QuietAction.None -> Unit
        }
        publish()
    }

    private fun publish() {
        val owned = owned()
        val ruleOn = ruleOn(owned)
        mutableActive.value = ruleOn
        mutablePaused.value = sessions.paused
        mutableCapturing.value = sessions.capturing
        mutableView.value = QuietView(
            // The setting is credential-encrypted: a locked boot's failsafe must not read it.
            enabled = !context.getSystemService(UserManager::class.java).isUserUnlocked || enabled,
            granted = granted(),
            userDnd = !owned && nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL,
            paused = sessions.paused,
            ruleOn = ruleOn,
        )
    }

    private fun owned(): Boolean = devicePrefs.getBoolean(KEY_OWNED, false)

    // commit(), not apply(): on disk before the rule is switched on, and only cleared after it is off.
    private fun setOwned(value: Boolean) {
        devicePrefs.edit().putBoolean(KEY_OWNED, value).commit()
        if (!value) activatedAt = null
    }

    private fun watchdogIntent(): PendingIntent = PendingIntent.getBroadcast(
        context,
        0,
        Intent(context, QuietWatchdogReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    // Inexact, and allowed in Doze: no exact-alarm permission. Best effort: quiet goes on
    // without it (the start-up and boot failsafes still stand).
    private fun armWatchdog() {
        try {
            context.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + QuietWatchdog.INTERVAL_MS,
                watchdogIntent(),
            )
        } catch (e: Exception) {
            DiaryLog.w("quiet: watchdog not armed: ${e.javaClass.simpleName}")
        }
    }

    private fun cancelWatchdog() {
        try {
            context.getSystemService(AlarmManager::class.java).cancel(watchdogIntent())
        } catch (e: Exception) {
            DiaryLog.w("quiet: watchdog not cancelled: ${e.javaClass.simpleName}")
        }
    }

    // Owned and the rule id lived in the credential-encrypted "diary" prefs before: moved once,
    // the first time this runs unlocked (a locked boot just waits for that).
    private fun migrateToDeviceStorage() {
        if (devicePrefs.getBoolean(KEY_MIGRATED, false)) return
        if (!context.getSystemService(UserManager::class.java).isUserUnlocked) return
        val old = prefs
        val edit = devicePrefs.edit()
        if (old.getBoolean(KEY_OWNED, false)) edit.putBoolean(KEY_OWNED, true)
        val oldId = old.getString(KEY_RULE_ID, null)
        if (oldId != null && !devicePrefs.contains(KEY_RULE_ID)) edit.putString(KEY_RULE_ID, oldId)
        edit.putBoolean(KEY_MIGRATED, true).commit()
        old.edit().remove(KEY_OWNED).remove(KEY_RULE_ID).apply()
    }

    private fun ruleGone(id: String): Boolean = try {
        nm.getAutomaticZenRule(id) == null
    } catch (e: Exception) {
        false
    }

    // The rule's id, creating the rule when there is none yet or the user deleted it.
    private fun ruleId(): String {
        devicePrefs.getString(KEY_RULE_ID, null)?.let { if (nm.getAutomaticZenRule(it) != null) return it }
        val rule = AutomaticZenRule(
            RULE_NAME,
            null,
            ComponentName(context, DiaryActivity::class.java),
            CONDITION,
            null,
            NotificationManager.INTERRUPTION_FILTER_NONE,
            true,
        )
        val id = nm.addAutomaticZenRule(rule)
        devicePrefs.edit().putString(KEY_RULE_ID, id).commit()
        return id
    }

    companion object {
        private const val PREFS = "diary"

        /** Device-protected prefs file: [KEY_OWNED], [KEY_RULE_ID]. */
        private const val QUIET_PREFS = "quiet"
        private const val KEY_MIGRATED = "migrated"
        private const val RULE_NAME = "Diary"

        /** Settings key for [enabled]. */
        const val KEY_ENABLED = "quietWhileCapturing"
        private const val KEY_ACCESS_ASKED = "quietAccessAsked"
        private const val KEY_RULE_ID = "quietRuleId"
        private const val KEY_OWNED = "quietOwned"
        private val CONDITION: Uri = Uri.parse("condition://nixconf.grove/quiet")

        /** The receivers' failsafe: this process's instance if there is one, else a fresh one (nothing captures). */
        fun failsafe(context: Context) {
            instance(context).failsafe()
        }

        /** [QuietWatchdogReceiver]'s call, on the same instance as [failsafe]. */
        fun watchdog(context: Context) {
            instance(context).watchdog()
        }

        // A fresh instance touches device-protected storage only (safe before the first unlock).
        private fun instance(context: Context): QuietMode = GroveServices.ifRunning()?.quiet ?: QuietMode(context)
    }
}

/** Quiet's watchdog alarm ([QuietWatchdog]): explicit-component only, never exported. */
class QuietWatchdogReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        QuietMode.watchdog(context)
    }
}

/**
 * Quiet's failsafe after a reboot (spec §5), at LOCKED_BOOT_COMPLETED - before the first
 * unlock, so a reboot mid-session can't leave the morning alarm muted until someone unlocks -
 * and at BOOT_COMPLETED. Direct-boot aware: it must touch nothing credential-encrypted (no
 * "diary" prefs, no [EntryStore], no [GroveServices]); [QuietMode.failsafe] on a fresh
 * instance reads device-protected storage only.
 */
class QuietBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_LOCKED_BOOT_COMPLETED, Intent.ACTION_BOOT_COMPLETED -> QuietMode.failsafe(context)
        }
    }
}
