package nixconf.grove

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Base64
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import nixconf.core.audio.PcmSink
import nixconf.core.audio.AudioSource

/** Recording state as the diary UI sees it. */
sealed interface RecState {
    data object Idle : RecState

    /** Claimed by [DiaryRecording.begin] - a recording is about to start, but [DiaryRecording.start] (the slow part: a key may still be generating, the microphone may still be opening) hasn't produced an entry id yet. */
    data object Starting : RecState
    data class Recording(val entryId: String, val startedAt: Long, val level: Float) : RecState
    data class Saved(val entryId: String, val durationMs: Long) : RecState

    /**
     * Stopped by [DiaryRecording.cancel]: the entry is deleted, nothing of it kept - except a
     * paper entry its photos made ([RecTarget.Into]), which is [kept] with its audio dropped.
     */
    data class Discarded(val entryId: String, val kept: Boolean = false) : RecState
    data class Failed(val entryId: String?, val message: String, val reason: FailReason = FailReason.Start) : RecState
}

/**
 * Why a recording failed, for the record screen's copy (strings.xml; [RecState.Failed.message]
 * stays the fixed English text logs and tests read). [Storage] and [Encoder] stop a recording
 * that was running, so what came before is kept; the others never got an entry going.
 */
enum class FailReason { Start, NoKey, Mic, Storage, Encoder, Background, Cancel }

private const val SAMPLE_RATE = 16000

// User-facing failure copy: fixed text, never the underlying exception's message (that may
// leak paths or otherwise not be meant for a person to read). Storage failures (appendAudio,
// or the meta rewrite that writes codecConfig - both are EntryStore I/O) get the "saved up to
// here" copy; an encoder throwing (MediaCodec dying) gets a different one, since nothing about
// disk space is at fault there.
private const val STORAGE_FAILED_MESSAGE = "Storage is full: the recording was saved up to here"
private const val ENCODER_FAILED_MESSAGE = "Recording stopped: the audio encoder failed"
private const val START_FAILED_MESSAGE = "Could not start a diary entry"
private const val MIC_FAILED_MESSAGE = "Could not start the microphone"
private const val CANCEL_FAILED_MESSAGE = "The cancelled reading could not be removed; the entry is kept"

/**
 * What [DiaryRecording.start] records into: a new spoken entry (every capture entry point), a
 * new paper entry (the paper loop read aloud before any photo), or the paper entry its photos
 * already made ([Into], public-key handle; see [EntryStore.OpenEntry.resume]).
 */
sealed interface RecTarget {
    data object Spoken : RecTarget
    data object NewPaper : RecTarget
    data class Into(val entry: EntryStore.OpenEntry) : RecTarget
}

/** Below this length a just-saved recording may be discarded instead of hidden (D4). */
const val DISCARD_UNDER_MS = 5_000L

/**
 * Whether the wrap-up offers Discard for a recording [durationMs] long (D4): only a very short
 * one that has never left this phone ([uploaded] is always false until sync lands, D0b);
 * anything else can only be hidden.
 */
fun canDiscard(durationMs: Long, uploaded: Boolean): Boolean = durationMs < DISCARD_UNDER_MS && !uploaded

/**
 * Records one diary entry. Implements [PcmSink]: it is what [AudioSource.start]
 * writes into, so [write] and [flush] run on the recorder thread while [start]
 * and [stop] run on the main thread - [lock] guards the encoder and the
 * not-yet-sealed byte buffer, the only state both sides touch.
 *
 * [write] only encodes and buffers; it never touches the store on its own, but the
 * encoder it calls can still throw (MediaCodec dying) - handled the same way as a
 * storage failure, just with a different message. [flush] (called by [audio] roughly
 * every [flushMs], and once more at [stop]) seals whatever is buffered as one audio
 * frame - skipped if nothing is buffered. The encoder's codec-config (Opus CSD) is
 * written to the entry's meta, as its raw OpusHead ([opusHeadOf]) base64-encoded, as
 * soon as the encoder has produced one - at or before the first frame.
 *
 * On any failure (appendAudio/the meta rewrite throwing IOException, or the encoder
 * throwing): the audio source is stopped, the encoder is closed, the entry is finished
 * with the duration captured so far (best-effort - a second failure there is ignored),
 * and the state becomes [RecState.Failed] with a fixed, user-facing message. Whatever
 * was already sealed (earlier frames) stays on disk and readable. [fail] is idempotent
 * (and the only place that closes the encoder on a failure path), so it is safe to call
 * from more than one of [write]/[flush]/[stop] without double-closing or double-reporting.
 */
class DiaryRecording(
    private val store: EntryStore,
    private val audio: AudioSource,
    private val encoder: () -> AudioEncoder,
    private val zone: () -> String,
    private val flushMs: Long = 2000,
    private val now: () -> Long,
) : PcmSink {
    private val mutableState = MutableStateFlow<RecState>(RecState.Idle)
    val state: StateFlow<RecState> = mutableState.asStateFlow()

    /** [flushMs] is the cadence the audio source is expected to call [flush] at; kept for callers/tests to read. */
    val flushIntervalMs: Long get() = flushMs

    private val lock = Any()
    private var open: EntryStore.OpenEntry? = null
    private var activeEncoder: AudioEncoder? = null
    private var buffer = ByteArrayOutputStream()
    private var samplesWritten = 0L
    private var levels = LevelSummary()
    private var configWritten = false

    /**
     * The entry [stop] most recently finished, kept until the next [start] - lets a caller
     * (RecordActivity's wrap-up) reseal its meta after the fact without the private
     * key ([EntryStore.OpenEntry.update] only ever uses public keys). Never set for a [stop]
     * that itself failed (there, [fail] already reported why - nothing to tap a mood onto).
     * Volatile: set under [lock] (by [begin]/[start]/[stop]), read without it by [updateLast] -
     * a caller on a different thread (RecordActivity, after a `Dispatchers.IO` hop) must see
     * whichever entry [stop] most recently set, not a stale null or a torn reference.
     */
    @Volatile private var lastOpen: EntryStore.OpenEntry? = null

    /**
     * True once this claimed attempt's [start] has actually run (claimed the attempt for
     * itself, under [lock]) - guards against *two* [start] calls for the *same* claim (e.g.
     * [begin] then [start] from the activity's and the service's separate callers, or a
     * duplicate service dispatch) both seeing [RecState.Starting] and both creating an entry.
     * Reset to false only by [begin] (a fresh claim) or by [start] itself claiming fresh.
     */
    private var claimStarted = false

    /**
     * True when [stop] was called while still [RecState.Starting] - too early (there is no
     * [open] entry yet to seal). Honoured as soon as [start] reaches [RecState.Recording]:
     * the entry is created and immediately stopped again (saved with whatever was captured,
     * possibly 0 ms), rather than the tap being silently lost.
     */
    private var pendingStop = false

    /**
     * Claimed (under [lock]) by the one [stop] that actually stops this entry; any other
     * [stop] while it runs - the notification's Stop and the screen's both tapped, or a
     * Stop landing mid-stop - returns at once instead of draining/finishing a second time.
     * Reset when [start] opens the next entry.
     */
    private var stopping = false

    /**
     * Set by [cancel]: the [stop] it triggers deletes the entry instead of saving it. Reset with
     * [pendingStop] on a fresh claim, not when [start] opens the entry, so a Cancel tapped while
     * still Starting holds.
     */
    private var discardOnStop = false

    /** What this claim records into: set by [begin], [RecTarget.Spoken] for a [start] that claims itself. */
    private var target: RecTarget = RecTarget.Spoken

    /**
     * Atomically claims the right to start one new entry: Idle/Saved/Failed -> [RecState.Starting].
     * False (no state change) if a recording is already Starting or Recording - the caller must
     * not then also run [start] itself for this attempt.
     *
     * This is what a caller that can act fast (RecordActivity, on the main thread, before it
     * even starts the foreground service) uses to reserve the slot *before* the slow part - a
     * device key may still be generating, the microphone may still be opening - runs on [start].
     * Without this split: (1) two almost-simultaneous callers (e.g. the tile while the lock
     * screen's own entry point is also live) could both see "not Recording yet" and both start
     * an entry; (2) a UI that only re-triggers [start] while [state] reads [RecState.Idle] can
     * never record a *second* entry in the same process (state never returns to Idle - it goes
     * Saved/Failed instead); and (3) a service that restarts for a new recording subscribes to
     * [state] and may see a *stale* terminal value left over from the previous entry before
     * [start] has had any chance to run, and wrongly treats that as "done, stop" - [begin]
     * flips the state to Starting synchronously, before that subscription ever happens, so
     * there is no stale value left to misread.
     */
    fun begin(target: RecTarget = RecTarget.Spoken): Boolean = synchronized(lock) {
        if (mutableState.value is RecState.Starting || mutableState.value is RecState.Recording) return@synchronized false
        this.target = target
        lastOpen = null
        pendingStop = false
        discardOnStop = false
        claimStarted = false
        mutableState.value = RecState.Starting
        true
    }

    /**
     * Reports that this attempt never got far enough to even try the microphone (e.g. the
     * foreground service itself could not start) - only meaningful from [RecState.Starting],
     * the slot [begin] claimed; a no-op from any other state (nothing to fail out of).
     */
    fun failToStart(message: String) {
        synchronized(lock) {
            if (mutableState.value !is RecState.Starting) return
            mutableState.value = RecState.Failed(null, message, FailReason.Background)
        }
    }

    /**
     * Starts a new entry and the microphone. Safe to call either after [begin] already claimed
     * the slot (the normal case: a caller that split the two), or on its own - then this claims
     * it itself via the same check [begin] does, so [start] alone still behaves as callers (and
     * every existing test) expect: ignored while a recording is already Starting or Recording.
     * A *second* [start] call for the same claim (whether or not [begin] was involved) is a
     * no-op - [claimStarted] is only ever consumed once per claim.
     */
    fun start() {
        val claimed = synchronized(lock) {
            when (mutableState.value) {
                is RecState.Starting -> {
                    if (claimStarted) return@synchronized false // this claim already started once
                    claimStarted = true
                    true
                }
                is RecState.Recording -> false // already running: ignored, as before
                else -> {
                    target = RecTarget.Spoken
                    lastOpen = null
                    pendingStop = false
                    discardOnStop = false
                    claimStarted = true
                    mutableState.value = RecState.Starting
                    true
                }
            }
        }
        if (!claimed) return
        val enc = encoder()
        val into = synchronized(lock) { target }
        val openEntry = try {
            when (into) {
                RecTarget.Spoken -> store.create(Kind.spoken, enc.codec, zone())
                RecTarget.NewPaper -> store.create(Kind.paper, enc.codec, zone())
                is RecTarget.Into -> into.entry.also { it.resume(enc.codec) }
            }
        } catch (e: Exception) {
            enc.close()
            val message = if (e is NoRecipients) e.message ?: START_FAILED_MESSAGE else START_FAILED_MESSAGE
            mutableState.value = RecState.Failed(null, message, if (e is NoRecipients) FailReason.NoKey else FailReason.Start)
            return
        }
        DiaryLog.i("entry ${openEntry.entry.id}: codec ${enc.codec}")
        // open/activeEncoder are set before the microphone opens (the recorder thread may
        // write() as soon as audio.start() spins it up), but the state stays Starting until
        // audio.start() has returned: a Stop in that window must take the pendingStop path.
        // Published as Recording earlier, a Stop there ran against a Recorder that had no
        // AudioRecord yet (a no-op), saved the entry, and then the microphone opened anyway
        // and stayed open, with no foreground service, for the rest of the process.
        synchronized(lock) {
            open = openEntry
            activeEncoder = enc
            buffer = ByteArrayOutputStream()
            samplesWritten = 0L
            levels = LevelSummary()
            configWritten = false
            stopping = false
        }
        val startedAt = now()
        try {
            audio.start(this)
        } catch (e: Exception) {
            synchronized(lock) { open = null; activeEncoder = null; pendingStop = false }
            try {
                openEntry.finish(0)
            } catch (ignored: IOException) {
                // Best-effort: the start failure itself is what matters.
            }
            enc.close()
            mutableState.value = RecState.Failed(openEntry.entry.id, MIC_FAILED_MESSAGE, FailReason.Mic)
            return
        }
        // Recording only if nothing failed meanwhile: a write()/flush() failure on the
        // recorder thread (already started inside audio.start()) has set Failed and cleared
        // open - that report must stand. Then honour a Stop tapped too early (while still
        // Starting), cleared first so stop() itself (called right below) doesn't see it as
        // still pending and no-op.
        val stopNow = synchronized(lock) {
            if (open === openEntry) mutableState.value = RecState.Recording(openEntry.entry.id, startedAt, 0f)
            pendingStop.also { pendingStop = false }
        }
        if (stopNow) stop()
    }

    override fun write(samples: ShortArray, n: Int) {
        val (entry, enc) = synchronized(lock) {
            val e = open ?: return
            val c = activeEncoder ?: return
            e to c
        }
        val packets = try {
            enc.encode(samples, n)
        } catch (e: IOException) {
            fail(entry, FailReason.Encoder)
            return
        } catch (e: RuntimeException) {
            fail(entry, FailReason.Encoder)
            return
        }
        val level = LevelSummary.rms(samples, n)
        val config = synchronized(lock) {
            if (open !== entry) return
            samplesWritten += n
            levels.add(level, n)
            for (p in packets) appendToBuffer(enc.codec, p)
            pendingConfig(enc)
        }
        if (config != null) writeConfig(entry, config)
    }

    override fun flush() {
        val entry = synchronized(lock) { open } ?: return
        val bytes = synchronized(lock) {
            if (buffer.size() == 0) return
            buffer.toByteArray().also { buffer = ByteArrayOutputStream() }
        }
        try {
            entry.appendAudio(bytes)
        } catch (e: IOException) {
            fail(entry, FailReason.Storage)
        }
    }

    /**
     * Stops the microphone, seals the last frame (encoder drain + whatever is buffered) and
     * finishes the entry. Tapped while still [RecState.Starting] (there is no [open] entry
     * yet): queued as [pendingStop] instead of silently dropped - [start] honours it the
     * moment it reaches [RecState.Recording].
     */
    fun stop() {
        val entry = synchronized(lock) {
            if (mutableState.value is RecState.Starting) {
                pendingStop = true
                return
            }
            if (stopping) return // another stop() already owns this entry
            val e = open ?: return
            stopping = true
            e
        }
        audio.stop()
        val enc = synchronized(lock) { activeEncoder } ?: return
        // A cancel needs no tail, so it is decided before the drain (whose failure would
        // otherwise finish the entry with the audio the user cancelled). Either way the audio
        // goes while the entry is still the active one, never finished with audio first: in
        // between, sync would see a Done entry with audio and could send it to the brain.
        val (cancelled, into) = synchronized(lock) {
            if (open !== entry) return
            discardOnStop to ((target as? RecTarget.Into)?.entry === entry)
        }
        if (cancelled && into) {
            dropCancelledAudio(entry, enc)
            return
        }
        if (cancelled) {
            discardCancelled(entry, enc)
            return
        }
        val packets = try {
            enc.drain()
        } catch (e: IOException) {
            fail(entry, FailReason.Encoder)
            return
        } catch (e: RuntimeException) {
            fail(entry, FailReason.Encoder)
            return
        }
        val config = synchronized(lock) {
            if (open !== entry) return
            for (p in packets) appendToBuffer(enc.codec, p)
            pendingConfig(enc)
        }
        if (config != null && !writeConfig(entry, config)) return // writeConfig already failed us
        val bytes = synchronized(lock) {
            if (open !== entry) return
            if (buffer.size() == 0) null else buffer.toByteArray().also { buffer = ByteArrayOutputStream() }
        }
        try {
            bytes?.let { entry.appendAudio(it) }
            val durationMs = samplesWritten * 1000 / SAMPLE_RATE
            entry.finish(durationMs, synchronized(lock) { levels.bars() })
            synchronized(lock) { open = null; activeEncoder = null }
            enc.close()
            lastOpen = entry
            mutableState.value = RecState.Saved(entry.entry.id, durationMs)
        } catch (e: IOException) {
            fail(entry, FailReason.Storage)
        }
    }

    /**
     * The record screen's Cancel: stops as [stop] does, then deletes the entry, so nothing of
     * it is kept ([RecState.Discarded]). Tapped while still Starting it is queued, as a Stop is.
     * If the delete fails the entry is saved after all ([RecState.Saved]), never left half-gone.
     * Storage I/O: call it off the main thread.
     */
    fun cancel() {
        synchronized(lock) {
            if (!mutableState.value.isLive()) return
            discardOnStop = true
        }
        stop()
    }

    // [stop] for a [cancel] into a photos entry: drops the audio (activeId held until it is
    // gone) and reports it Discarded but kept. If that fails, the entry and its photos are still
    // kept, never deleted and never "saved" from a half-dropped audio file: activeId is let go
    // and the meta stays as it is on disk (Recording, which every reader reports as
    // Interrupted - the normal recovery for a recording with no live writer), reported Failed
    // with [FailReason.Cancel]. The audio is gone unless deleting the file itself failed.
    private fun dropCancelledAudio(entry: EntryStore.OpenEntry, enc: AudioEncoder) {
        val id = entry.entry.id
        val dropped = try {
            entry.dropAudio()
            true
        } catch (e: Exception) {
            DiaryLog.w("entry $id: cancel could not drop the audio, entry kept: ${e.javaClass.simpleName}")
            if (store.activeId == id) store.activeId = null
            false
        }
        synchronized(lock) { open = null; activeEncoder = null }
        try {
            enc.close()
        } catch (e: RuntimeException) {
            DiaryLog.w("entry $id: closing the encoder after a cancel failed: ${e.javaClass.simpleName}")
        }
        mutableState.value = if (dropped) RecState.Discarded(id, kept = true) else RecState.Failed(id, CANCEL_FAILED_MESSAGE, FailReason.Cancel)
    }

    // [stop] for a [cancel] of a new entry (spoken, or paper read aloud before any photo): deletes
    // it while it is still the active one ([EntryStore.OpenEntry.discard]) and reports it
    // Discarded. If the delete fails the entry is saved after all, with what was sealed so far
    // (the cancelled tail is never drained), never left half-gone.
    private fun discardCancelled(entry: EntryStore.OpenEntry, enc: AudioEncoder) {
        val id = entry.entry.id
        val gone = try {
            entry.discard()
            true
        } catch (e: Exception) {
            DiaryLog.w("entry $id: cancel could not delete it, kept: ${e.javaClass.simpleName}")
            false
        }
        synchronized(lock) { open = null; activeEncoder = null }
        try {
            enc.close()
        } catch (e: RuntimeException) {
            DiaryLog.w("entry $id: closing the encoder after a cancel failed: ${e.javaClass.simpleName}")
        }
        if (gone) {
            mutableState.value = RecState.Discarded(id)
            return
        }
        val durationMs = samplesWritten * 1000 / SAMPLE_RATE
        try {
            entry.finish(durationMs, synchronized(lock) { levels.bars() })
        } catch (e: IOException) {
            mutableState.value = RecState.Failed(id, STORAGE_FAILED_MESSAGE, FailReason.Storage)
            return
        }
        lastOpen = entry
        mutableState.value = RecState.Saved(id, durationMs)
    }

    /**
     * Applies [f] to the entry [stop] most recently finished - a no-op once [start] begins a
     * new one, or if the last entry failed rather than saved. Needs no private key: it goes
     * through [EntryStore.OpenEntry.update], which re-seals meta with public keys only.
     * True if [f] was applied; false if there was no entry to apply it to (e.g. the process
     * died between Stop and the wrap-up, so this is a fresh instance) - the caller reports
     * that as not saved. A failed reseal throws, as [EntryStore.OpenEntry.update] does.
     */
    fun updateLast(f: (Entry) -> Entry): Boolean {
        val entry = lastOpen ?: return false
        entry.update(f)
        return true
    }

    /**
     * The entry [stop] most recently saved, still open for meta updates (null after a new
     * [begin]/[start] or a process restart). The wrap-up keeps this handle, so its last write
     * still lands on its own entry when a new recording has meanwhile been claimed.
     */
    fun lastSavedEntry(): EntryStore.OpenEntry? = lastOpen

    /**
     * Drops a bookmark (the record screen's Mark) at the current position: the audio written so
     * far, in ms, appended to [Entry.marks] through the open entry's [EntryStore.OpenEntry.update]
     * (public keys only, like every capture write). The offset, or null when nothing is
     * recording (still starting, already stopping) or the reseal failed - a lost mark must
     * never stop the recording itself. Storage I/O: call it off the main thread.
     */
    fun mark(): Long? {
        val (entry, offsetMs) = synchronized(lock) {
            if (mutableState.value !is RecState.Recording || stopping) return null
            val e = open ?: return null
            e to samplesWritten * 1000 / SAMPLE_RATE
        }
        return try {
            entry.update { it.copy(marks = it.marks + offsetMs) }
            offsetMs
        } catch (e: Exception) {
            DiaryLog.w("entry ${entry.entry.id}: mark not saved: ${e.javaClass.simpleName}")
            null
        }
    }

    /**
     * Deletes the entry [stop] most recently saved, when [canDiscard] allows it (the wrap-up's
     * Discard, D4): shorter than [DISCARD_UNDER_MS] and not [uploaded] yet. Uses the in-memory
     * entry, so it needs no private key. True if it was deleted; false when there is no last
     * entry (a new recording began, or the process died since) or it may not go. A failed
     * delete throws, as [EntryStore.discard] does.
     */
    fun discardLast(uploaded: (String) -> Boolean): Boolean {
        val last = lastOpen ?: return false
        val entry = last.entry
        if (!canDiscard(entry.durationMs, uploaded(entry.id))) return false
        if (!store.discard(entry.id)) return false
        if (lastOpen === last) lastOpen = null
        return true
    }

    // Must be called holding [lock]. The encoder's config, if it has produced one and
    // [configWritten] is still false - null otherwise (nothing yet, or already handled).
    private fun pendingConfig(enc: AudioEncoder): ByteArray? {
        if (configWritten) return null
        return enc.config
    }

    // Must be called holding [lock]. Opus packets are length-prefixed (u16 BE) so the frame can hold several;
    // PCM packets are raw bytes, concatenated directly (see the on-disk audio frame format).
    private fun appendToBuffer(codec: Codec, packet: ByteArray) {
        if (codec == Codec.opus) {
            buffer.write((packet.size ushr 8) and 0xFF)
            buffer.write(packet.size and 0xFF)
        }
        buffer.write(packet)
    }

    // Writes [rawConfig]'s OpusHead (see opusHeadOf) to the entry's meta, outside [lock]
    // (a meta rewrite, like appendAudio, is storage I/O - never done while holding it), and
    // marks configWritten on success so later calls stop checking. An unrecognised config
    // (opusHeadOf returns null) still marks configWritten - there is nothing more sensible to
    // try for this encoder - and logs a warning instead of storing bytes a reader might
    // mistake for a real OpusHead. False on a failure, which already called [fail] - storage
    // for an IOException (a real disk failure), the encoder copy for anything else (a crash
    // writing meta is not a disk-full story, but it is not a storage one either).
    private fun writeConfig(entry: EntryStore.OpenEntry, rawConfig: ByteArray): Boolean {
        val head = opusHeadOf(rawConfig)
        if (head == null) {
            DiaryLog.w("entry ${entry.entry.id}: unrecognised opus codec-config (${rawConfig.size} bytes), storing none")
            synchronized(lock) { configWritten = true }
            return true
        }
        return try {
            entry.update { it.copy(codecConfig = Base64.getEncoder().encodeToString(head)) }
            synchronized(lock) { configWritten = true }
            true
        } catch (e: IOException) {
            fail(entry, FailReason.Storage)
            false
        } catch (e: RuntimeException) {
            fail(entry, FailReason.Encoder)
            false
        }
    }

    // Idempotent: a second call for an [entry] already handled (open no longer points at
    // it) does nothing, so write()/flush()/stop() can each reach a failure for the same
    // recording without double-closing the encoder or double-reporting the state. The state
    // is set to Failed *before* closing the encoder: a second failure while closing (the
    // encoder is already in a bad enough state to have failed once) must not stop the first
    // one from ever being reported, and must not escape to whichever thread called [fail]
    // (the recorder thread, for a failure from write()/flush()).
    private fun fail(entry: EntryStore.OpenEntry, reason: FailReason) {
        val enc = synchronized(lock) {
            if (open !== entry) return
            val e = activeEncoder
            open = null
            activeEncoder = null
            e
        }
        audio.stop()
        val durationMs = samplesWritten * 1000 / SAMPLE_RATE
        try {
            entry.finish(durationMs, synchronized(lock) { levels.bars() })
        } catch (ignored: IOException) {
            // Best-effort: the original failure is what the state reports.
        }
        val message = if (reason == FailReason.Storage) STORAGE_FAILED_MESSAGE else ENCODER_FAILED_MESSAGE
        mutableState.value = RecState.Failed(entry.entry.id, message, reason)
        try {
            enc?.close()
        } catch (e: RuntimeException) {
            DiaryLog.w("entry ${entry.entry.id}: closing the encoder after a failure also failed: ${e.javaClass.simpleName}")
        }
    }
}
