package nixconf.grove.ui

import java.util.Locale
import nixconf.grove.sync.SyncView

/**
 * What the sync rows say, as pure decisions (JVM-tested): which state a Settings row, the Sync
 * card and an entry's "No transcript yet" caption are in, and how sizes read. Offline is normal
 * for a phone, so only "offline with entries waiting" is a warning; nothing here is an error.
 */
object SyncText {
    enum class Status {
        /** Never paired: entries stay on this phone. */
        NotSetUp,

        /** The brain revoked (or forgot) this phone. */
        Ended,

        /** A pass is running. */
        Sending,

        /** Entries wait and the last tries didn't reach the brain. The one warning. */
        Offline,

        /** Entries wait (the next pass is coming, or they wait for the next unlock). */
        Waiting,

        UpToDate,
    }

    fun status(view: SyncView): Status = when {
        view.pairing == null || (!view.paired && !view.unpaired) -> Status.NotSetUp
        view.unpaired -> Status.Ended
        view.running && view.summary.waiting > 0 -> Status.Sending
        view.summary.waiting > 0 && view.offlineSince != null -> Status.Offline
        view.summary.waiting > 0 -> Status.Waiting
        else -> Status.UpToDate
    }

    /** What the owner runs on the brain host to approve [code] (protocol §4.3). */
    fun approveCommand(code: String): String = "doas diary-brain enrol approve $code"

    /** A device id grouped by four, as `diary-brain devices` prints it. */
    fun deviceShown(deviceId: String): String = deviceId.chunked(4).joinToString(" ")

    /** Home's cloud glyph (with its warning dot): only while entries wait and the brain is out of reach. */
    fun homeGlyph(view: SyncView): Boolean = status(view) == Status.Offline

    /** "9.4 MB", "820 kB", "3 B": decimal units, one decimal under 10. */
    fun size(bytes: Long, locale: Locale = Locale.ROOT): String {
        if (bytes < 1000) return "$bytes B"
        val units = listOf("kB", "MB", "GB")
        var v = bytes / 1000.0
        var i = 0
        while (v >= 1000 && i < units.size - 1) {
            v /= 1000
            i++
        }
        val number = if (v < 10) String.format(locale, "%.1f", v) else String.format(locale, "%.0f", v)
        return "$number ${units[i]}"
    }

    /** Why an entry has no transcript yet, for the caption under its waveform. */
    enum class NoTranscript {
        /** Sync isn't set up: transcripts would come once it is. */
        NotSetUp,

        /** Paired, but this entry hasn't reached the brain yet. */
        NotSent,

        /** On the brain, queued or being transcribed. */
        Transcribing,

        /** The brain gave up on it (the owner can retry it there). */
        Failed,
    }

    /** [onBrain]: the brain has the entry; [status]: its transcript status from the change feed (protocol §6.1). */
    fun noTranscript(view: SyncView, onBrain: Boolean, status: String?): NoTranscript = when {
        !view.paired -> NoTranscript.NotSetUp
        !onBrain -> NoTranscript.NotSent
        status == "failed" -> NoTranscript.Failed
        else -> NoTranscript.Transcribing
    }
}
