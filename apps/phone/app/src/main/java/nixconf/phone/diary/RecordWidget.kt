package nixconf.phone.diary

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.widget.RemoteViews
import nixconf.phone.R

/** One-button home screen widget: tap opens [RecordActivity] (source "widget"). */
class RecordWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        for (id in ids) manager.updateAppWidget(id, remoteViews(context))
    }

    private fun remoteViews(context: Context): RemoteViews {
        val views = RemoteViews(context.packageName, R.layout.record_widget)
        val intent = RecordActivity.intentFor(context, RecordActivity.SOURCE_WIDGET)
        val pending = PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        views.setOnClickPendingIntent(R.id.diary_widget_button, pending)
        return views
    }
}
