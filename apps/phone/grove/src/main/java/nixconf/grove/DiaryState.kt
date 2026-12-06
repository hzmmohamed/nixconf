package nixconf.grove

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import java.io.File
import java.time.Instant
import java.time.LocalTime
import java.time.ZonedDateTime

// What Grove tells Moss, and nothing more (design/moss-ambient decision 22): whether today has an
// entry and when the daily nudge is set, so Moss's home can say "nothing written today" after the
// nudge time without reading Grove's notification. Read through DiaryStateProvider, which only
// apps signed with Grove's own key may query (the DIARY_STATE permission, protectionLevel
// signature). No titles, moods, counts or content: entries stay sealed, and "today" is read from
// the entry ids alone (a ULID's first 48 bits are its creation time).

/** The diary day starts at 04:00: a late entry at 01:00 still counts for the evening before. */
const val DAY_START_HOUR = 4

/** Whether any entry id was created in [now]'s diary day (04:00 to 04:00, local). */
fun writtenToday(ids: Collection<String>, now: ZonedDateTime): Boolean {
    val dayStart = now.minusHours(DAY_START_HOUR.toLong()).toLocalDate().atTime(DAY_START_HOUR, 0).atZone(now.zone)
    val from = dayStart.toInstant().toEpochMilli()
    val to = dayStart.plusDays(1).toInstant().toEpochMilli()
    return ids.any { id -> Ulid.timeOf(id)?.let { it in from until to } == true }
}

/** The one row Moss reads: written_today (0/1) and nudge_at ("21:30", null when the daily nudge is off). */
fun diaryStateRow(written: Boolean, dailyOn: Boolean, dailyAt: LocalTime): Array<Any?> =
    arrayOf(if (written) 1 else 0, if (dailyOn) "%02d:%02d".format(dailyAt.hour, dailyAt.minute) else null)

val DIARY_STATE_COLUMNS = arrayOf("written_today", "nudge_at")

/** content://<applicationId>.state/today, readable with <applicationId>.permission.DIARY_STATE only. */
class DiaryStateProvider : ContentProvider() {
    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val context = requireNotNull(context)
        // The entry dirs (EntryStore: <filesDir>/diary/<ulid>/); only names are read, nothing is opened.
        val ids = File(context.filesDir, "diary").listFiles { f -> f.isDirectory }?.map { it.name }.orEmpty()
        val nudges = Nudges.settings(context)
        val now = ZonedDateTime.ofInstant(Instant.now(), java.time.ZoneId.systemDefault())
        return MatrixCursor(DIARY_STATE_COLUMNS, 1).apply { addRow(diaryStateRow(writtenToday(ids, now), nudges.dailyOn, nudges.dailyAt)) }
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException("read-only")
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException("read-only")
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException("read-only")
}
