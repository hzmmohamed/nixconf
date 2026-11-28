package nixconf.phone.diary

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
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeParseException
import java.time.temporal.TemporalAdjusters
import nixconf.phone.R
import nixconf.phone.diary.ui.DiaryActivity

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
 * Schedules, fires and snoozes the daily/weekly nudges. [AlarmManager.setWindow] (never an
 * exact alarm - no SCHEDULE_EXACT_ALARM permission needed) with a 10-minute window; one
 * PendingIntent request code per kind (daily, weekly, daily-snooze, weekly-snooze) so
 * re-arming one never disturbs another, and FLAG_UPDATE_CURRENT means re-arming the *same*
 * kind replaces whatever was pending for it rather than stacking a second alarm. Notification
 * channel "Diary reminders" (IMPORTANCE_DEFAULT) - never the recording channel
 * ([DiaryService]'s own, IMPORTANCE_LOW).
 */
object Nudges {
    const val KIND_DAILY = "daily"
    const val KIND_WEEKLY = "weekly"

    const val ACTION_FIRE = "nixconf.phone.diary.NUDGE_FIRE"
    const val ACTION_LATER = "nixconf.phone.diary.NUDGE_LATER"
    const val EXTRA_KIND = "kind"

    private const val PREFS = "diary"
    private const val CHANNEL = "diary_nudges"
    private const val WINDOW_MS = 10 * 60_000L
    private const val DEFAULT_SNOOZE_MINUTES = 60

    private const val REQUEST_DAILY = 20
    private const val REQUEST_WEEKLY = 21
    private const val REQUEST_DAILY_SNOOZE = 22
    private const val REQUEST_WEEKLY_SNOOZE = 23
    private const val REQUEST_LATER_DAILY = 24
    private const val REQUEST_LATER_WEEKLY = 25
    private const val REQUEST_OPEN_DIARY = 26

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

    /** Persists [settings] and immediately re-arms both alarms from it. */
    fun save(context: Context, settings: NudgeSettings) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(NudgeSettingsCodec.KEY_DAILY_ON, settings.dailyOn)
            .putString(NudgeSettingsCodec.KEY_DAILY_AT, settings.dailyAt.toString())
            .putBoolean(NudgeSettingsCodec.KEY_WEEKLY_ON, settings.weeklyOn)
            .putString(NudgeSettingsCodec.KEY_WEEKLY_DAY, settings.weeklyDay.name)
            .putString(NudgeSettingsCodec.KEY_WEEKLY_AT, settings.weeklyAt.toString())
            .apply()
        schedule(context, settings)
    }

    /**
     * (Re)arms both alarms from [settings] - called on a settings change, app start, boot and
     * a time/zone change (see [BootReceiver]). Any outstanding snooze is dropped first: a
     * fresh schedule always wins over a stale "remind me later".
     */
    fun schedule(context: Context, settings: NudgeSettings) {
        ensureChannel(context)
        val now = ZonedDateTime.now()
        cancelAlarm(context, KIND_DAILY, REQUEST_DAILY_SNOOZE)
        cancelAlarm(context, KIND_WEEKLY, REQUEST_WEEKLY_SNOOZE)
        if (settings.dailyOn) {
            armAlarm(context, KIND_DAILY, REQUEST_DAILY, nextDaily(now, settings.dailyAt))
        } else {
            cancelAlarm(context, KIND_DAILY, REQUEST_DAILY)
        }
        if (settings.weeklyOn) {
            armAlarm(context, KIND_WEEKLY, REQUEST_WEEKLY, nextWeekly(now, settings.weeklyDay, settings.weeklyAt))
        } else {
            cancelAlarm(context, KIND_WEEKLY, REQUEST_WEEKLY)
        }
    }

    /** "Later": replaces the regular alarm for [kind] with a one-off [minutes] from now. */
    fun snooze(context: Context, kind: String, minutes: Int = DEFAULT_SNOOZE_MINUTES) {
        val (regularCode, snoozeCode) = requestCodesFor(kind)
        cancelAlarm(context, kind, regularCode)
        armAlarm(context, kind, snoozeCode, ZonedDateTime.now().plusMinutes(minutes.toLong()))
        DiaryLog.i("nudge snoozed: $kind +${minutes}m")
    }

    /**
     * [NudgeReceiver] calls this once an alarm (regular or snoozed) actually fires: shows the
     * fixed-copy notification, then arms the next *regular* occurrence from the current
     * settings - a snoozed nudge never reschedules itself again on its own.
     */
    internal fun fire(context: Context, kind: String) {
        DiaryLog.i("nudge fired: $kind")
        notify(context, kind)
        val settings = settings(context)
        val now = ZonedDateTime.now()
        when (kind) {
            KIND_DAILY -> if (settings.dailyOn) armAlarm(context, KIND_DAILY, REQUEST_DAILY, nextDaily(now, settings.dailyAt))
            KIND_WEEKLY -> if (settings.weeklyOn) armAlarm(context, KIND_WEEKLY, REQUEST_WEEKLY, nextWeekly(now, settings.weeklyDay, settings.weeklyAt))
        }
    }

    private fun requestCodesFor(kind: String): Pair<Int, Int> =
        if (kind == KIND_DAILY) REQUEST_DAILY to REQUEST_DAILY_SNOOZE else REQUEST_WEEKLY to REQUEST_WEEKLY_SNOOZE

    private fun armAlarm(context: Context, kind: String, requestCode: Int, at: ZonedDateTime) {
        val pending = firePendingIntent(context, kind, requestCode)
        context.getSystemService(AlarmManager::class.java)
            .setWindow(AlarmManager.RTC_WAKEUP, at.toInstant().toEpochMilli(), WINDOW_MS, pending)
        DiaryLog.i("nudge armed: $kind at $at")
    }

    private fun cancelAlarm(context: Context, kind: String, requestCode: Int) {
        val pending = firePendingIntent(context, kind, requestCode)
        context.getSystemService(AlarmManager::class.java).cancel(pending)
        pending.cancel()
    }

    // The source in the Intent's data URI too, not just the extra (same reasoning as
    // RecordActivity.intentFor) - distinct request codes already keep these apart, but a
    // matching data URI is also what lets cancelAlarm's freshly-built Intent find the exact
    // PendingIntent armAlarm registered.
    private fun firePendingIntent(context: Context, kind: String, requestCode: Int): PendingIntent {
        val intent = Intent(ACTION_FIRE, Uri.parse("pollen://diary/nudge/fire?kind=$kind"), context, NudgeReceiver::class.java)
            .putExtra(EXTRA_KIND, kind)
        return PendingIntent.getBroadcast(context, requestCode, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun laterPendingIntent(context: Context, kind: String): PendingIntent {
        val requestCode = if (kind == KIND_DAILY) REQUEST_LATER_DAILY else REQUEST_LATER_WEEKLY
        val intent = Intent(ACTION_LATER, Uri.parse("pollen://diary/nudge/later?kind=$kind"), context, NudgeReceiver::class.java)
            .putExtra(EXTRA_KIND, kind)
        return PendingIntent.getBroadcast(context, requestCode, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun openDiaryPendingIntent(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context,
            REQUEST_OPEN_DIARY,
            Intent(context, DiaryActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )

    private fun ensureChannel(context: Context) {
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.diary_nudge_channel_name), NotificationManager.IMPORTANCE_DEFAULT),
        )
    }

    // Fixed copy only (constraints.md): never entry content. Daily - tap and "Record" both
    // open RecordActivity (source "nudge"); weekly - tap opens DiaryActivity (the review
    // screen itself is a later plan). Both get "Later" (NudgeReceiver.ACTION_LATER).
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
                .setContentIntent(openDiaryPendingIntent(context))
                .addAction(later)
        }
        val notification = builder
            .setSmallIcon(R.drawable.ic_stat_mic)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_REMINDER)
            .build()
        val id = if (kind == KIND_DAILY) NOTIFY_ID_DAILY else NOTIFY_ID_WEEKLY
        context.getSystemService(NotificationManager::class.java).notify(id, notification)
    }
}

/** The alarm firing ([Nudges.ACTION_FIRE]) or the notification's own Later button ([Nudges.ACTION_LATER]). */
class NudgeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val kind = intent.getStringExtra(Nudges.EXTRA_KIND) ?: return
        when (intent.action) {
            Nudges.ACTION_FIRE -> Nudges.fire(context, kind)
            Nudges.ACTION_LATER -> Nudges.snooze(context, kind)
        }
    }
}

/**
 * BOOT_COMPLETED (alarms don't survive a reboot) and a timezone/clock change (which can
 * silently invalidate an already-armed alarm's local time) - both just re-arm from the
 * persisted settings.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        Nudges.schedule(context, Nudges.settings(context))
    }
}
