package nixconf.grove

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeParseException
import java.time.temporal.TemporalAdjusters
import nixconf.grove.ui.DiaryActivity

/**
 * The user's nudge choices (Settings screen). Defaults are the implementer's call - the user
 * changes them. Persisted by [Nudges.settings]/[Nudges.save] in the "diary" SharedPreferences
 * file (shared with [DeviceKeys]), via [NudgeSettingsCodec].
 */
data class NudgeSettings(
    val dailyOn: Boolean = true,
    val dailyAt: LocalTime = LocalTime.of(21, 30),
    val weeklyOn: Boolean = true,
    val weeklyDay: DayOfWeek = DayOfWeek.SUNDAY,
    val weeklyAt: LocalTime = LocalTime.of(20, 0),
)

/**
 * [NudgeSettings] <-> the raw SharedPreferences values. Kept separate from [Nudges.settings]/
 * [Nudges.save] so [decode] is pure and JVM-testable (`settings_roundtrip`,
 * `bad_values_fall_back_to_defaults`) without a [Context]. Never throws: a missing or
 * unparsable time/day falls back to [NudgeSettings]'s own default for *that* field only - one
 * bad value doesn't wipe out the others.
 */
object NudgeSettingsCodec {
    const val KEY_DAILY_ON = "nudgeDailyOn"
    const val KEY_DAILY_AT = "nudgeDailyAt"
    const val KEY_WEEKLY_ON = "nudgeWeeklyOn"
    const val KEY_WEEKLY_DAY = "nudgeWeeklyDay"
    const val KEY_WEEKLY_AT = "nudgeWeeklyAt"

    fun decode(dailyOn: Boolean, dailyAt: String?, weeklyOn: Boolean, weeklyDay: String?, weeklyAt: String?): NudgeSettings {
        val d = NudgeSettings()
        return NudgeSettings(
            dailyOn = dailyOn,
            dailyAt = dailyAt?.let(::parseTime) ?: d.dailyAt,
            weeklyOn = weeklyOn,
            weeklyDay = weeklyDay?.let(::parseDay) ?: d.weeklyDay,
            weeklyAt = weeklyAt?.let(::parseTime) ?: d.weeklyAt,
        )
    }

    private fun parseTime(raw: String): LocalTime? = try {
        LocalTime.parse(raw)
    } catch (e: DateTimeParseException) {
        null
    }

    private fun parseDay(raw: String): DayOfWeek? = try {
        DayOfWeek.valueOf(raw)
    } catch (e: IllegalArgumentException) {
        null
    }
}

/**
 * The next [at] on or after [now]'s date, strictly after [now]. `ZonedDateTime.of` already
 * gives exactly the DST behaviour the brief asks for: in a gap, the local time is shifted
 * forward by the gap's length; in an overlap, the earlier offset is used - nothing extra to
 * do here for either case, which is also why this stays date-based (never `plusHours(24)`,
 * which would misfire across a DST transition).
 */
fun nextDaily(now: ZonedDateTime, at: LocalTime): ZonedDateTime {
    val today = ZonedDateTime.of(now.toLocalDate(), at, now.zone)
    return if (today.isAfter(now)) today else ZonedDateTime.of(now.toLocalDate().plusDays(1), at, now.zone)
}

/** Same as [nextDaily], for the next occurrence of [day] at [at]. */
fun nextWeekly(now: ZonedDateTime, day: DayOfWeek, at: LocalTime): ZonedDateTime {
    val onOrAfterToday = ZonedDateTime.of(now.toLocalDate().with(TemporalAdjusters.nextOrSame(day)), at, now.zone)
    return if (onOrAfterToday.isAfter(now)) onOrAfterToday else ZonedDateTime.of(now.toLocalDate().with(TemporalAdjusters.next(day)), at, now.zone)
}

/**
 * Whether [today] is the weekly nudge's [weeklyDay] or one of the two days after: when Home
 * shows the weekly review's banner, whether weekly nudges are on or not. It never gates the
 * Review itself, which opens at any time, for any week.
 */
fun reviewWindow(today: LocalDate, weeklyDay: DayOfWeek): Boolean = (today.dayOfWeek.value - weeklyDay.value).mod(7) in 0..2

/**
 * What [Nudges.rearm] decides to do for one kind, given its persisted state. [armAt]/
 * [armSnoozeAt] say what to (re)arm (at most one is non-null; both null means cancel
 * everything for this kind); [nextAt]/[snoozeUntil] are what the caller should then persist.
 */
data class RearmPlan(val armAt: Long?, val armSnoozeAt: Long?, val nextAt: Long?, val snoozeUntil: Long?)

/** `now + this` never fires: see [rearmPlan]'s catch-up branch. */
private const val MISSED_CATCH_UP_DELAY_MS = 60_000L

/** Beyond this, a missed [RearmPlan.nextAt] is treated as stale rather than caught up - a
 * phone off for a week shouldn't fire a nudge the instant it comes back. */
private const val MISSED_GRACE_MS = 12 * 3_600_000L

/** Default/maximum length of a "Later" snooze. Also the ceiling [rearmPlan] clamps a stored
 * `snoozeUntil` to - a clock set backwards must never let an old snooze stretch out past this. */
const val NUDGE_SNOOZE_MINUTES = 60

private const val NUDGE_SNOOZE_MS = NUDGE_SNOOZE_MINUTES * 60_000L

/**
 * Pure (no [Context], no [AlarmManager]): decides what [Nudges.rearm] should (re)arm for one
 * kind from [now] (epoch ms) and that kind's persisted [nextAt]/[snoozeUntil] (both epoch ms,
 * or null if never set) - called on every process start, boot, and time/zone change, so it
 * must never blindly recompute (that would drop an outstanding "Later" snooze, or skip
 * today's nudge if it runs between the originally-armed time and the alarm actually firing).
 *
 * - [on] false: cancel everything, forget the persisted state.
 * - A future [snoozeUntil] wins outright, but is clamped to at most `now + `[NUDGE_SNOOZE_MINUTES]
 *   - a clock set backwards must never let a stale snooze run longer than a snooze actually
 *   can. [nextAt] is still resolved alongside it (below) and kept, untouched by the snooze,
 *   for when the snooze itself fires and the regular cycle resumes.
 * - Otherwise: a future [nextAt] is clamped to at most [computeNext]'s own answer
 *   (`minOf(nextAt, computeNext())`) - a clock set backwards makes an old, already-armed
 *   `nextAt` look further out than it should be; this is what pulls it back in rather than
 *   leaving the nudge silent until that stale instant. [recompute] (true for a timezone/clock
 *   *change*, not a plain app-start/boot) skips the clamp and the stale/missed logic below it
 *   entirely, always taking [computeNext] fresh - a zone change can make an *absolute* instant
 *   fire at the wrong *local* wall-clock time, which no amount of clamping an epoch value can
 *   fix.
 * - A [nextAt] in the past: fires soon (`now + 1 min`) if the miss is within [MISSED_GRACE_MS],
 *   otherwise treated as stale and recomputed via [computeNext] like a missing [nextAt].
 */
fun rearmPlan(now: Long, nextAt: Long?, snoozeUntil: Long?, on: Boolean, recompute: Boolean = false, computeNext: () -> Long): RearmPlan {
    if (!on) return RearmPlan(armAt = null, armSnoozeAt = null, nextAt = null, snoozeUntil = null)

    val boundedSnoozeUntil = snoozeUntil?.takeIf { it > now }?.let { minOf(it, now + NUDGE_SNOOZE_MS) }

    val resolvedNextAt = when {
        recompute -> computeNext()
        nextAt != null && nextAt > now -> minOf(nextAt, computeNext())
        nextAt != null && now - nextAt < MISSED_GRACE_MS -> now + MISSED_CATCH_UP_DELAY_MS
        else -> computeNext()
    }

    return if (boundedSnoozeUntil != null) {
        RearmPlan(armAt = null, armSnoozeAt = boundedSnoozeUntil, nextAt = resolvedNextAt, snoozeUntil = boundedSnoozeUntil)
    } else {
        RearmPlan(armAt = resolvedNextAt, armSnoozeAt = null, nextAt = resolvedNextAt, snoozeUntil = null)
    }
}

/**
 * Schedules, fires and snoozes the daily/weekly nudges. [AlarmManager.setWindow] (never an
 * exact alarm - no SCHEDULE_EXACT_ALARM permission needed) with a 10-minute window; one
 * PendingIntent request code per kind (daily, weekly, daily-snooze, weekly-snooze) so
 * re-arming one never disturbs another, and FLAG_UPDATE_CURRENT means re-arming the *same*
 * kind replaces whatever was pending for it rather than stacking a second alarm. Notification
 * channel "Diary reminders" (IMPORTANCE_DEFAULT) - never the recording channel
 * ([DiaryService]'s own, IMPORTANCE_LOW).
 *
 * Each kind's armed `nextAt`/`snoozeUntil` (epoch ms) is persisted in the "diary"
 * SharedPreferences file via `commit()` (synchronous - this is written from inside a
 * [BroadcastReceiver], which may not outlive an `apply()`'s background write) so [rearm] can
 * tell "still pending" from "missed" without ever asking [AlarmManager] (which can't be
 * queried for what it holds). Every read-plan-arm-persist sequence (per kind, in [rearm],
 * [snooze], [fire] and [applySettings]) is serialized on [LOCK] - a process-start [rearm] and
 * an alarm firing at the same moment must not race and double-show or clobber each other's
 * write - and persists the *decision* before touching [AlarmManager], so a process death
 * between the two still leaves state the next [rearm] can recover from (re-arming is
 * idempotent; losing a write and never arming would not be).
 */
object Nudges {
    const val KIND_DAILY = "daily"
    const val KIND_WEEKLY = "weekly"

    const val ACTION_FIRE = "nixconf.grove.NUDGE_FIRE"
    const val ACTION_LATER = "nixconf.grove.NUDGE_LATER"
    const val EXTRA_KIND = "kind"

    private val LOCK = Any()

    private const val PREFS = "diary"
    private const val CHANNEL = "diary_nudges"
    private const val WINDOW_MS = 10 * 60_000L
    private const val NO_VALUE = -1L

    private const val KEY_DAILY_NEXT_AT = "nudgeDailyNextAt"
    private const val KEY_DAILY_SNOOZE_UNTIL = "nudgeDailySnoozeUntil"
    private const val KEY_WEEKLY_NEXT_AT = "nudgeWeeklyNextAt"
    private const val KEY_WEEKLY_SNOOZE_UNTIL = "nudgeWeeklySnoozeUntil"

    private const val REQUEST_DAILY = 20
    private const val REQUEST_WEEKLY = 21
    private const val REQUEST_DAILY_SNOOZE = 22
    private const val REQUEST_WEEKLY_SNOOZE = 23
    private const val REQUEST_LATER_DAILY = 24
    private const val REQUEST_LATER_WEEKLY = 25
    private const val REQUEST_OPEN_REVIEW = 26

    private const val NOTIFY_ID_DAILY = 3
    private const val NOTIFY_ID_WEEKLY = 4

    /** [NudgeSettings], read from the "diary" SharedPreferences file (shared with [DeviceKeys]). */
    fun settings(context: Context): NudgeSettings {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val d = NudgeSettings()
        return NudgeSettingsCodec.decode(
            dailyOn = prefs.getBoolean(NudgeSettingsCodec.KEY_DAILY_ON, d.dailyOn),
            dailyAt = prefs.getString(NudgeSettingsCodec.KEY_DAILY_AT, null),
            weeklyOn = prefs.getBoolean(NudgeSettingsCodec.KEY_WEEKLY_ON, d.weeklyOn),
            weeklyDay = prefs.getString(NudgeSettingsCodec.KEY_WEEKLY_DAY, null),
            weeklyAt = prefs.getString(NudgeSettingsCodec.KEY_WEEKLY_AT, null),
        )
    }

    /** Persists [settings], then re-applies it (see [applySettings]). */
    fun save(context: Context, settings: NudgeSettings) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(NudgeSettingsCodec.KEY_DAILY_ON, settings.dailyOn)
            .putString(NudgeSettingsCodec.KEY_DAILY_AT, settings.dailyAt.toString())
            .putBoolean(NudgeSettingsCodec.KEY_WEEKLY_ON, settings.weeklyOn)
            .putString(NudgeSettingsCodec.KEY_WEEKLY_DAY, settings.weeklyDay.name)
            .putString(NudgeSettingsCodec.KEY_WEEKLY_AT, settings.weeklyAt.toString())
            .apply()
        applySettings(context, settings)
    }

    /**
     * The user changed [settings] in the Settings screen: recompute each kind's next
     * occurrence fresh from now (never "keep" a stale persisted value - the time/day may have
     * just changed) and drop any outstanding snooze. A kind turned off cancels its alarms,
     * clears its persisted state, and cancels its shown notification (review #5).
     */
    fun applySettings(context: Context, settings: NudgeSettings) {
        ensureChannel(context)
        val now = ZonedDateTime.now()
        applyKind(context, KIND_DAILY, settings.dailyOn) { nextDaily(now, settings.dailyAt).toInstant().toEpochMilli() }
        applyKind(context, KIND_WEEKLY, settings.weeklyOn) { nextWeekly(now, settings.weeklyDay, settings.weeklyAt).toInstant().toEpochMilli() }
    }

    private fun applyKind(context: Context, kind: String, on: Boolean, computeNextMs: () -> Long) = synchronized(LOCK) {
        if (!on) {
            persistState(context, kind, nextAt = null, snoozeUntil = null)
            cancelAlarm(context, kind, regularCode(kind))
            cancelAlarm(context, kind, snoozeCode(kind))
            cancelNotification(context, kind)
            return@synchronized
        }
        val nextAt = computeNextMs()
        // Persisted before touching AlarmManager (review round 2, #3): a death in between
        // still leaves a nextAt the next rearm() can re-arm from.
        persistState(context, kind, nextAt = nextAt, snoozeUntil = null)
        cancelAlarm(context, kind, snoozeCode(kind))
        armAlarm(context, kind, regularCode(kind), nextAt)
    }

    /**
     * App start (every process that creates [GroveServices] - the widget, a
     * tile, …, not just [DiaryActivity]), boot, and a timezone/clock change: re-arms each kind
     * from its *persisted* `nextAt`/`snoozeUntil` via [rearmPlan], rather than recomputing
     * blindly - that would cancel an outstanding "Later" snooze, or skip today's nudge if this
     * runs between the originally-armed time and the alarm actually firing (review round 1,
     * #2). [recompute] is for [BootReceiver]'s timezone/clock-change case: a zone change can
     * make an already-armed *absolute* instant fire at the wrong *local* time, which only a
     * fresh recompute (not a clamp on the stored epoch value) can fix (review round 2, #1).
     */
    fun rearm(context: Context, recompute: Boolean = false) {
        ensureChannel(context)
        val settings = settings(context)
        val now = System.currentTimeMillis()
        rearmKind(context, KIND_DAILY, settings.dailyOn, now, recompute) {
            nextDaily(ZonedDateTime.now(), settings.dailyAt).toInstant().toEpochMilli()
        }
        rearmKind(context, KIND_WEEKLY, settings.weeklyOn, now, recompute) {
            nextWeekly(ZonedDateTime.now(), settings.weeklyDay, settings.weeklyAt).toInstant().toEpochMilli()
        }
    }

    private fun rearmKind(context: Context, kind: String, on: Boolean, now: Long, recompute: Boolean, computeNext: () -> Long) =
        synchronized(LOCK) {
            val (nextAt, snoozeUntil) = readState(context, kind)
            val plan = rearmPlan(now, nextAt, snoozeUntil, on, recompute, computeNext)
            // Persisted before arming (review round 2, #3) - see the class doc.
            persistState(context, kind, plan.nextAt, plan.snoozeUntil)
            when {
                plan.armSnoozeAt != null -> {
                    cancelAlarm(context, kind, regularCode(kind))
                    armAlarm(context, kind, snoozeCode(kind), plan.armSnoozeAt)
                }
                plan.armAt != null -> {
                    cancelAlarm(context, kind, snoozeCode(kind))
                    armAlarm(context, kind, regularCode(kind), plan.armAt)
                }
                else -> {
                    cancelAlarm(context, kind, regularCode(kind))
                    cancelAlarm(context, kind, snoozeCode(kind))
                    if (!on) cancelNotification(context, kind)
                }
            }
        }

    /**
     * "Later": snoozes [kind] [minutes] from now, replacing its regular alarm - unless the
     * kind has been turned off (between the nudge firing and the tap, or just stale), in which
     * case there's nothing to snooze (review round 1, #5). Either way the shown notification is
     * cancelled (review round 1, #3) - [minutes] defaults to [NUDGE_SNOOZE_MINUTES].
     */
    fun snooze(context: Context, kind: String, minutes: Int = NUDGE_SNOOZE_MINUTES) {
        cancelNotification(context, kind)
        val armed = synchronized(LOCK) {
            val settings = settings(context)
            val on = if (kind == KIND_DAILY) settings.dailyOn else settings.weeklyOn
            if (!on) {
                persistState(context, kind, nextAt = null, snoozeUntil = null)
                cancelAlarm(context, kind, regularCode(kind))
                cancelAlarm(context, kind, snoozeCode(kind))
                return@synchronized false
            }
            val (nextAt, _) = readState(context, kind)
            val snoozeUntil = System.currentTimeMillis() + minutes * 60_000L
            // Persisted before arming (review round 2, #3) - see the class doc.
            persistState(context, kind, nextAt, snoozeUntil)
            cancelAlarm(context, kind, regularCode(kind))
            armAlarm(context, kind, snoozeCode(kind), snoozeUntil)
            true
        }
        if (armed) DiaryLog.i("nudge snoozed: $kind +${minutes}m")
    }

    /**
     * [NudgeReceiver] calls this once an alarm (regular or snoozed) actually fires: shows the
     * fixed-copy notification, then arms the next *regular* occurrence from the current
     * settings - a snoozed nudge never reschedules itself again on its own. If the kind was
     * turned off between arming and firing, there's nothing to re-arm.
     */
    internal fun fire(context: Context, kind: String) {
        DiaryLog.i("nudge fired: $kind")
        notify(context, kind)
        synchronized(LOCK) {
            val settings = settings(context)
            val on = if (kind == KIND_DAILY) settings.dailyOn else settings.weeklyOn
            if (!on) {
                persistState(context, kind, nextAt = null, snoozeUntil = null)
                return@synchronized
            }
            val now = ZonedDateTime.now()
            val nextAt = when (kind) {
                KIND_DAILY -> nextDaily(now, settings.dailyAt)
                else -> nextWeekly(now, settings.weeklyDay, settings.weeklyAt)
            }.toInstant().toEpochMilli()
            // Persisted before arming (review round 2, #3) - see the class doc.
            persistState(context, kind, nextAt = nextAt, snoozeUntil = null)
            armAlarm(context, kind, regularCode(kind), nextAt)
        }
    }

    private fun regularCode(kind: String) = if (kind == KIND_DAILY) REQUEST_DAILY else REQUEST_WEEKLY

    private fun snoozeCode(kind: String) = if (kind == KIND_DAILY) REQUEST_DAILY_SNOOZE else REQUEST_WEEKLY_SNOOZE

    private fun nextAtKey(kind: String) = if (kind == KIND_DAILY) KEY_DAILY_NEXT_AT else KEY_WEEKLY_NEXT_AT

    private fun snoozeUntilKey(kind: String) = if (kind == KIND_DAILY) KEY_DAILY_SNOOZE_UNTIL else KEY_WEEKLY_SNOOZE_UNTIL

    private fun notifyId(kind: String) = if (kind == KIND_DAILY) NOTIFY_ID_DAILY else NOTIFY_ID_WEEKLY

    private fun readState(context: Context, kind: String): Pair<Long?, Long?> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val nextAt = prefs.getLong(nextAtKey(kind), NO_VALUE).takeIf { it != NO_VALUE }
        val snoozeUntil = prefs.getLong(snoozeUntilKey(kind), NO_VALUE).takeIf { it != NO_VALUE }
        return nextAt to snoozeUntil
    }

    // commit(), not apply(): this runs from inside a BroadcastReceiver (fire/snooze), whose
    // process may not survive long enough for apply()'s deferred background write.
    private fun persistState(context: Context, kind: String, nextAt: Long?, snoozeUntil: Long?) {
        val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        if (nextAt != null) editor.putLong(nextAtKey(kind), nextAt) else editor.remove(nextAtKey(kind))
        if (snoozeUntil != null) editor.putLong(snoozeUntilKey(kind), snoozeUntil) else editor.remove(snoozeUntilKey(kind))
        editor.commit()
    }

    private fun armAlarm(context: Context, kind: String, requestCode: Int, atMs: Long) {
        val pending = firePendingIntent(context, kind, requestCode)
        context.getSystemService(AlarmManager::class.java).setWindow(AlarmManager.RTC_WAKEUP, atMs, WINDOW_MS, pending)
        DiaryLog.i("nudge armed: $kind at $atMs")
    }

    private fun cancelAlarm(context: Context, kind: String, requestCode: Int) {
        val pending = firePendingIntent(context, kind, requestCode)
        context.getSystemService(AlarmManager::class.java).cancel(pending)
        pending.cancel()
    }

    fun cancelNotification(context: Context, kind: String) {
        context.getSystemService(NotificationManager::class.java).cancel(notifyId(kind))
    }

    // The source in the Intent's data URI too, not just the extra (same reasoning as
    // RecordActivity.intentFor) - distinct request codes already keep these apart, but a
    // matching data URI is also what lets cancelAlarm's freshly-built Intent find the exact
    // PendingIntent armAlarm registered.
    private fun firePendingIntent(context: Context, kind: String, requestCode: Int): PendingIntent {
        val intent = Intent(ACTION_FIRE, Uri.parse("grove://nudge/fire?kind=$kind"), context, NudgeReceiver::class.java)
            .putExtra(EXTRA_KIND, kind)
        return PendingIntent.getBroadcast(context, requestCode, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun laterPendingIntent(context: Context, kind: String): PendingIntent {
        val requestCode = if (kind == KIND_DAILY) REQUEST_LATER_DAILY else REQUEST_LATER_WEEKLY
        val intent = Intent(ACTION_LATER, Uri.parse("grove://nudge/later?kind=$kind"), context, NudgeReceiver::class.java)
            .putExtra(EXTRA_KIND, kind)
        return PendingIntent.getBroadcast(context, requestCode, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    // The Review over Home (DiaryActivity.EXTRA_OPEN); the data URI keeps it apart from any
    // other PendingIntent to DiaryActivity.
    private fun openReviewPendingIntent(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context,
            REQUEST_OPEN_REVIEW,
            Intent(context, DiaryActivity::class.java)
                .setData(Uri.parse("grove://review"))
                .putExtra(DiaryActivity.EXTRA_OPEN, DiaryActivity.OPEN_REVIEW),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun ensureChannel(context: Context) {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.diary_nudge_channel_name), NotificationManager.IMPORTANCE_DEFAULT),
        )
    }

    // Fixed copy only (constraints.md): never entry content. Daily - tap and "Record" both
    // open RecordActivity (source "nudge"), which clears this notification on launch
    // (review round 1, #3); weekly - tap opens the weekly Review in DiaryActivity, which
    // clears this notification. Both get "Later" (NudgeReceiver.ACTION_LATER).
    private fun notify(context: Context, kind: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val later = Notification.Action.Builder(null, context.getString(R.string.diary_nudge_later), laterPendingIntent(context, kind)).build()
        val builder = when (kind) {
            KIND_DAILY -> {
                val record = RecordActivity.recordIntent(context, RecordActivity.SOURCE_NUDGE)
                Notification.Builder(context, CHANNEL)
                    .setContentTitle(context.getString(R.string.diary_nudge_daily))
                    .setContentIntent(record)
                    .addAction(Notification.Action.Builder(null, context.getString(R.string.diary_nudge_record), record).build())
                    .addAction(later)
            }
            else -> Notification.Builder(context, CHANNEL)
                .setContentTitle(context.getString(R.string.diary_nudge_weekly))
                .setContentIntent(openReviewPendingIntent(context))
                .addAction(later)
        }
        val notification = builder
            .setSmallIcon(R.drawable.ic_stat_grove)
            .setColor(context.getColor(nixconf.core.R.color.paper_accent))
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_REMINDER)
            .build()
        context.getSystemService(NotificationManager::class.java).notify(notifyId(kind), notification)
    }
}

/** The alarm firing ([Nudges.ACTION_FIRE]) or the notification's own Later button ([Nudges.ACTION_LATER]). */
class NudgeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // Any Grove start is a chance to lift a quiet rule a kill left on (spec §5).
        QuietMode.failsafe(context)
        val kind = intent.getStringExtra(Nudges.EXTRA_KIND) ?: return
        when (intent.action) {
            Nudges.ACTION_FIRE -> Nudges.fire(context, kind)
            Nudges.ACTION_LATER -> Nudges.snooze(context, kind)
        }
    }
}

/**
 * BOOT_COMPLETED (alarms don't survive a reboot) just re-arms from the persisted state
 * ([Nudges.rearm]). TIMEZONE_CHANGED and TIME_SET (`Intent.ACTION_TIME_CHANGED`'s actual
 * value - not a `TIME_CHANGED` broadcast, which doesn't exist) re-arm with `recompute = true`:
 * either can make an already-armed *absolute* instant fire at the wrong *local* wall-clock
 * time, which only a fresh recompute (not rearm()'s usual "keep what's pending" clamp) fixes
 * (review round 2, #1). Ignores anything else: the manifest's intent-filter already limits
 * what this receives, but checking the action here too means a stray/unknown broadcast is a
 * no-op rather than a surprise re-arm (review round 1, #4).
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> {
                Nudges.rearm(context)
                // Quiet mode's failsafe (spec §5): nothing captures right after a boot.
                // QuietBootReceiver already ran it before the unlock; again is harmless.
                QuietMode.failsafe(context)
            }
            Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_TIME_CHANGED -> {
                Nudges.rearm(context, recompute = true)
                QuietMode.failsafe(context)
            }
        }
    }
}
