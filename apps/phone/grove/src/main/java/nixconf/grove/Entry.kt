package nixconf.grove

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// One diary entry: metadata only, never the audio or the key. See
// constraints.md — this file (and its JSON) never carries the sealed
// audio or key material, only ids, times and (for typed/review entries)
// plain text that is itself written sealed by the entry store (Task 2).

/** How an entry was captured. Later plans add read_from_paper, imported_audio, imported_text, review. */
enum class Kind { spoken, typed, paper }

/** Audio codec of the sealed recording; null for a typed entry (no audio). */
enum class Codec { opus, pcm_s16le }

/**
 * Lifecycle of the recording itself (not the sealing or sync state). [Paused]: stopped for now,
 * its audio still resumable (a resume key is kept, see [ResumeKeys]); not transcribed until
 * stopped. [Interrupted] is how [EntryStore.list] reports a Recording/Paused entry nobody is
 * writing to and that can't be resumed (no resume key).
 */
enum class State { Recording, Paused, Done, Interrupted }

/**
 * What the entry is about, when it isn't just "today": a single day (an entry written
 * about a past day) or a date range (e.g. a weekly review). Absent, it's about the day
 * it was recorded.
 */
@Serializable
sealed interface About {
    /** [date]: YYYY-MM-DD. */
    @Serializable
    @SerialName("day")
    data class Day(val date: String) : About

    /** [from]/[to]: YYYY-MM-DD, inclusive. */
    @Serializable
    @SerialName("range")
    data class Range(val from: String, val to: String) : About
}

/** A mood tap or words; [scale] 1..5, [source] "user" unless set elsewhere (e.g. a derived mood). */
@Serializable
data class Mood(
    val scale: Int? = null,
    val words: List<String> = emptyList(),
    val source: String = "user",
)

enum class PhotoRole { page, photo }

enum class PhotoSource { camera, gallery }

/** A picture attached to an entry: a scanned [PhotoRole.page] of a paper entry, or a plain photo. */
@Serializable
data class Photo(
    val id: String,
    val role: PhotoRole,
    /** UTC epoch ms the picture was taken, when known. */
    val takenAt: Long? = null,
    val width: Int,
    val height: Int,
    val source: PhotoSource,
)

@Serializable
data class Entry(
    val id: String,
    /** UTC epoch ms. */
    val recordedAt: Long,
    /** IANA zone the entry was recorded in, kept so "today" stays correct across travel/DST. */
    val zone: String,
    val about: About? = null,
    val kind: Kind,
    /** null for a typed entry (no audio). */
    val codec: Codec?,
    /** Base64 Opus codec-specific data (CSD), set only when [codec] is opus. */
    val codecConfig: String? = null,
    val durationMs: Long = 0,
    val mood: Mood? = null,
    /** Typed/transcribed text; stored sealed like everything else, never read by this module alone. */
    val text: String? = null,
    val state: State = State.Recording,
    /** Removed from the normal list without deleting it. */
    val hidden: Boolean = false,
    /**
     * Bookmarks the user dropped while recording (the record screen's Mark), as offsets into
     * the audio in ms, in the order they were made. Absent in entries written before marks
     * existed (decodes as empty); a reader that predates them skips the field
     * ([DiaryJson] ignores unknown keys).
     */
    val marks: List<Long> = emptyList(),
    /**
     * Where the recording was paused, as offsets into the audio in ms, in order (playback can
     * mark them). Absent in entries written before pausing existed (decodes as empty).
     */
    val pauses: List<Long> = emptyList(),
    /**
     * The recording's loudness for the Entry screen's waveform: up to [LevelSummary.ENTRY_BARS]
     * values 0..100 spread evenly over the whole recording, written when it stops. Empty for a
     * typed entry and for recordings made before levels existed or never stopped (killed).
     */
    val levels: List<Int> = emptyList(),
    /** When a paper entry was written (a span with a precision); null for everything else. */
    val writtenOn: WrittenOn? = null,
    val photos: List<Photo> = emptyList(),
    val format: Int = 1,
)

/** JSON for entry metadata: forward-compatible (older readers ignore new fields the writer adds). */
val DiaryJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    classDiscriminator = "type"
}

/**
 * Sort key for the diary list: by what the entry is *about* (its [About.Day]/[About.Range]
 * start date, or the local date of [Entry.recordedAt] in [Entry.zone] when [About] is absent),
 * then by [Entry.recordedAt]. Sorting entries by this key descending puts the most recent
 * "about" date first, newest-recorded first within a date.
 */
fun Entry.sortKey(): String {
    val paperDay = if (kind == Kind.paper) (writtenOn?.from ?: recordedOn().toString()) else null
    val date = paperDay ?: when (val about = about) {
        is About.Day -> about.date
        is About.Range -> about.from
        null -> recordedOn().toString()
    }
    // recordedAt zero-padded to 19 digits (max digits in a positive Long) so string
    // comparison matches numeric comparison.
    return "$date|${recordedAt.toString().padStart(19, '0')}"
}

/**
 * The day this entry belongs to in the journal and the week strip: the day it was recorded,
 * except a paper entry, which belongs to the day it was written. Null for a paper entry with
 * no written-on date or only a period (month, season, year).
 */
fun Entry.journalDay(): LocalDate? =
    if (kind != Kind.paper) recordedOn() else writtenOn?.takeIf { it.precision == Precision.day }?.fromDate

/** The local day [Entry.recordedAt] fell on, in the zone it was recorded in. */
fun Entry.recordedOn(): LocalDate = Instant.ofEpochMilli(recordedAt).atZone(ZoneId.of(zone)).toLocalDate()

/**
 * The recording's total length for display, or null when there is none to show: a typed
 * entry, or one that was never finished (killed mid-recording, so [Entry.durationMs] was
 * never written - showing "0:00" would read as an empty recording, not an interrupted one).
 */
fun Entry.totalDurationMs(): Long? = durationMs.takeIf { it > 0 }

/**
 * The [pauses] worth drawing on a recording [durationMs] long: inside it, once each, in order.
 * Pause then Stop leaves an offset equal to the length (nothing after it), and 0 would be a
 * gap before anything was said.
 */
fun pauseMarks(pauses: List<Long>, durationMs: Long): List<Long> = pauses.filter { it in 1 until durationMs }.distinct().sorted()
