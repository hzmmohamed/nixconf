package nixconf.grove

import android.app.AutomaticZenRule
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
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
 * persisted, so it survives a kill).
 */
data class QuietState(val granted: Boolean, val enabled: Boolean, val userFilterActive: Boolean, val owned: Boolean)

enum class QuietAction { None, Activate, Deactivate }

/**
 * The rules, pure (QuietTest). Grove only ever turns off what it turned on ([QuietState.owned]),
 * so a DND the user had on at the start survives the end; and whatever Grove owns is turned off
 * once nothing captures, whatever else changed meanwhile (access revoked, the setting switched
 * off): the phone is never left silent.
 */
object QuietPolicy {
    fun onCaptureStart(s: QuietState): QuietAction =
        if (s.granted && s.enabled && !s.userFilterActive && !s.owned) QuietAction.Activate else QuietAction.None

    fun onCaptureEnd(s: QuietState): QuietAction = if (s.owned) QuietAction.Deactivate else QuietAction.None

    /** The failsafe: any Grove start (app, service, boot) with nothing capturing ends an owned rule. */
    fun onAppStart(s: QuietState, capturing: Boolean): QuietAction =
        if (s.owned && !capturing) QuietAction.Deactivate else QuietAction.None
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

/** What is capturing: a recording, the Write screen, the paper loop. They can overlap. */
enum class CaptureKind { Spoken, Typed, Paper }

/**
 * The capture sessions live now and the mid-session switch ([paused], the record screen's
 * chip), pure (QuietTest). Quiet starts with the first capture and ends with the last; a
 * [begin] or [end] of a kind already in (or not in) the set is a repeat and does nothing.
 * [paused] lasts until the last capture ends.
 */
class QuietSessions {
    private val live = mutableSetOf<CaptureKind>()

    var paused = false
        private set

    val capturing: Boolean get() = live.isNotEmpty()

    fun begin(kind: CaptureKind, s: QuietState): QuietAction {
        if (!live.add(kind) || paused) return QuietAction.None
        return QuietPolicy.onCaptureStart(s)
    }

    fun end(kind: CaptureKind, s: QuietState): QuietAction {
        if (!live.remove(kind) || live.isNotEmpty()) return QuietAction.None
        paused = false
        return QuietPolicy.onCaptureEnd(s)
    }

    /** The chip: [off] true switches quiet off for the rest of this session, false back on. Only mid-session. */
    fun setPaused(off: Boolean, s: QuietState): QuietAction {
        if (!capturing) return QuietAction.None
        paused = off
        return if (off) QuietPolicy.onCaptureEnd(s) else QuietPolicy.onCaptureStart(s)
    }

    fun appStart(s: QuietState): QuietAction = QuietPolicy.onAppStart(s, capturing)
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
 * and the next Grove start's [failsafe] turns it off. Never owned=false with the rule on.
 *
 * One instance per process ([GroveServices.quiet]); everything is synchronized on it. Calls
 * are binder calls and tiny prefs commits, cheap enough for the main thread.
 */
class QuietMode(context: Context) {
    private val context = context.applicationContext
    private val nm = this.context.getSystemService(NotificationManager::class.java)
    private val prefs = this.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val sessions = QuietSessions()

    private val mutableActive = MutableStateFlow(owned())
    private val mutablePaused = MutableStateFlow(false)
    private val mutableCapturing = MutableStateFlow(false)

    /** Grove's rule is on (Grove turned it on): the record screen's chip shows quiet. */
    val active: StateFlow<Boolean> = mutableActive.asStateFlow()

    /** Quiet switched off for this session by the chip ([setPaused]). */
    val paused: StateFlow<Boolean> = mutablePaused.asStateFlow()

    /** Anything capturing now (a recording, Write, the paper loop). */
    val capturing: StateFlow<Boolean> = mutableCapturing.asStateFlow()

    fun granted(): Boolean = nm.isNotificationPolicyAccessGranted

    /** Android's "Do Not Disturb access" screen, for the first-run prompt. */
    fun requestAccessIntent(): Intent = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)

    /** Settings: quiet mode while capturing (default on). Off stops new sessions going quiet; an owned rule still ends. */
    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, true)
        set(value) {
            prefs.edit().putBoolean(KEY_ENABLED, value).apply()
        }

    /** A DND that isn't Grove's is on (the user's own, or another app's). */
    fun userFilterActive(): Boolean = !owned() && nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL

    fun state(): QuietState = QuietState(granted(), enabled, userFilterActive(), owned())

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
        perform(sessions.appStart(state()))
    }

    /** The crash handler's call: Grove's rule off if Grove owns it (a crash ends every capture). */
    fun liftOnCrash() = synchronized(this) {
        if (owned()) deactivate()
    }

    /** Switches Grove's rule on (owned first, see the class doc). False if Android refused. */
    fun activate(): Boolean = synchronized(this) {
        try {
            val id = ruleId()
            setOwned(true)
            nm.setAutomaticZenRuleState(id, Condition(CONDITION, RULE_NAME, Condition.STATE_TRUE))
            true
        } catch (e: Exception) {
            DiaryLog.w("quiet: not activated: ${e.javaClass.simpleName}")
            deactivate()
            false
        }
    }

    /** Switches Grove's rule off, then clears owned. */
    fun deactivate(): Unit = synchronized(this) {
        val id = prefs.getString(KEY_RULE_ID, null)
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
            QuietAction.None -> Unit
        }
        mutablePaused.value = sessions.paused
        mutableCapturing.value = sessions.capturing
    }

    private fun owned(): Boolean = prefs.getBoolean(KEY_OWNED, false)

    // commit(), not apply(): on disk before the rule is switched on, and only cleared after it is off.
    private fun setOwned(value: Boolean) {
        prefs.edit().putBoolean(KEY_OWNED, value).commit()
        mutableActive.value = value
    }

    private fun ruleGone(id: String): Boolean = try {
        nm.getAutomaticZenRule(id) == null
    } catch (e: Exception) {
        false
    }

    // The rule's id, creating the rule when there is none yet or the user deleted it.
    private fun ruleId(): String {
        prefs.getString(KEY_RULE_ID, null)?.let { if (nm.getAutomaticZenRule(it) != null) return it }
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
        prefs.edit().putString(KEY_RULE_ID, id).commit()
        return id
    }

    companion object {
        private const val PREFS = "diary"
        private const val RULE_NAME = "Diary"

        /** Settings key for [enabled]. */
        const val KEY_ENABLED = "quietWhileCapturing"
        private const val KEY_RULE_ID = "quietRuleId"
        private const val KEY_OWNED = "quietOwned"
        private val CONDITION: Uri = Uri.parse("condition://nixconf.grove/quiet")

        /** The boot receiver's failsafe: this process's instance if there is one, else a fresh one (nothing captures). */
        fun failsafe(context: Context) {
            (GroveServices.ifRunning()?.quiet ?: QuietMode(context)).failsafe()
        }
    }
}
