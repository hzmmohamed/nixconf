package nixconf.grove

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import nixconf.grove.ui.DiaryActivity

/**
 * The home-screen widget (D5), one resizable provider: 1×1 is Record alone, 2×1 and wider is
 * Record + Diary (the launcher picks the layout by size, [RemoteViews] size mapping). Record
 * opens [RecordActivity] (source "widget"); while a recording runs, [update] (pushed by
 * [DiaryService]) turns it into Stop on `error` with the time running, and a tap stops.
 */
class RecordWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        // No GroveServices means no process, so nothing can be recording.
        val state = GroveServices.ifRunning()?.recording?.state?.value ?: RecState.Idle
        manager.updateAppWidget(ids, views(context, state))
    }

    companion object {
        /** Width (dp) from which the launcher gets the Record + Diary layout. */
        private const val WIDE_FROM_DP = 110f
        private const val REQUEST_OPEN_DIARY = 30

        /** Redraws every placed widget for [state]; a no-op when none is placed. */
        fun update(context: Context, state: RecState) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, RecordWidget::class.java))
            if (ids.isNotEmpty()) manager.updateAppWidget(ids, views(context, state))
        }

        private fun views(context: Context, state: RecState): RemoteViews = RemoteViews(
            mapOf(
                SizeF(40f, 40f) to fill(context, RemoteViews(context.packageName, R.layout.record_widget), state, wide = false),
                SizeF(WIDE_FROM_DP, 40f) to fill(context, RemoteViews(context.packageName, R.layout.record_widget_wide), state, wide = true),
            ),
        )

        private fun fill(context: Context, views: RemoteViews, state: RecState, wide: Boolean): RemoteViews {
            val live = state.isLive()
            views.setInt(
                if (wide) R.id.record_widget_record else R.id.record_widget_circle,
                "setBackgroundResource",
                when {
                    wide && live -> R.drawable.widget_plate_error
                    wide -> R.drawable.widget_plate_ink
                    live -> R.drawable.widget_circle_error
                    else -> R.drawable.widget_circle_ink
                },
            )
            views.setViewVisibility(R.id.record_widget_mic, if (live) View.GONE else View.VISIBLE)
            views.setViewVisibility(R.id.record_widget_stop, if (live) View.VISIBLE else View.GONE)
            views.setViewVisibility(R.id.record_widget_label, if (live) View.GONE else View.VISIBLE)
            views.setViewVisibility(R.id.record_widget_time, if (live) View.VISIBLE else View.GONE)
            if (live) {
                // The chronometer counts on the elapsed-realtime clock: shift the wall-clock
                // start onto it. Still starting: 0:00, not yet running.
                val startedAt = (state as? RecState.Recording)?.startedAt
                val base = SystemClock.elapsedRealtime() - (startedAt?.let { System.currentTimeMillis() - it } ?: 0L)
                views.setChronometer(R.id.record_widget_time, base, null, startedAt != null)
            } else {
                views.setChronometer(R.id.record_widget_time, SystemClock.elapsedRealtime(), null, false)
            }
            views.setContentDescription(
                R.id.record_widget_record,
                context.getString(if (live) R.string.diary_stop else R.string.diary_record_widget_label),
            )
            views.setOnClickPendingIntent(
                R.id.record_widget_record,
                if (live) DiaryService.stopIntent(context) else RecordActivity.recordIntent(context, RecordActivity.SOURCE_WIDGET),
            )
            if (wide) {
                val open = Intent(context, DiaryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                views.setOnClickPendingIntent(
                    R.id.record_widget_diary,
                    PendingIntent.getActivity(context, REQUEST_OPEN_DIARY, open, PendingIntent.FLAG_IMMUTABLE),
                )
            }
            return views
        }
    }
}
