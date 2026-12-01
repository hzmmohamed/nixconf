package nixconf.phone.ime

import java.net.URI
import nixconf.core.audio.MicInput
import nixconf.core.audio.MicKind
import nixconf.core.audio.MicMode
import nixconf.phone.drafts.Draft
import nixconf.phone.drafts.TIER_WORK
import nixconf.phone.engine.Engine
import nixconf.phone.engine.Where
import nixconf.phone.session.DictationSession
import nixconf.phone.session.Delivery
import nixconf.phone.session.SessionState

// The words on the keyboard panel and the drafts list, kept out of the
// Compose code so they can be tested on the JVM.

/** The tier chip's text: who may read this draft. */
fun tierLabel(tier: String): String = if (tier == TIER_WORK) "Work" else "Personal"

/** What TalkBack says for the tier chip. */
fun tierAnnouncement(tier: String): String =
    "Tier: ${tierLabel(tier)}. Double-tap to make this draft ${tierLabel(flipped(tier))}"

/** Who transcribes: the server's host label ("butternut"), "on phone" or "no server"; null while probing. */
fun engineLabel(engine: Engine?): String = when (engine) {
    null -> "finding server…"
    is Engine.Remote -> hostOf(engine.url)
    Engine.Local -> "on phone"
    Engine.Unavailable -> "no server · will save as draft"
}

/** The Auto / On phone toggle's text. */
fun whereLabel(where: Where): String = when (where) {
    Where.AUTO -> "Auto"
    Where.PHONE -> "On phone"
}

/** What the toggle means, for TalkBack. */
fun whereDescription(where: Where): String = when (where) {
    Where.AUTO -> "Transcribes on a plugged-in server, else on the phone"
    Where.PHONE -> "Transcribes on the phone"
}

/**
 * The mic chip: "Phone mic · kept" when pinned to the phone, else the mic
 * Auto records from ("Galaxy Buds", "Phone mic"); [input] null: none known.
 */
fun micLabel(mode: MicMode, input: MicInput?): String = when {
    mode == MicMode.PHONE -> "Phone mic · kept"
    input == null || input.kind == MicKind.PHONE -> "Phone mic"
    else -> micName(input)
}

/** What the mic chip means and what a tap does, for TalkBack. */
fun micInputDescription(mode: MicMode, input: MicInput?): String = when {
    mode == MicMode.PHONE -> "Microphone: phone, kept. Double-tap to use a headset's when connected"
    input == null || input.kind == MicKind.PHONE -> "Microphone: phone. Double-tap to keep the phone's even with a headset"
    else -> "Microphone: ${micName(input)}. Double-tap to use the phone's instead"
}

/** A headset's product name, or its kind when it has none. */
private fun micName(input: MicInput): String = input.name.ifBlank {
    when (input.kind) {
        MicKind.BLUETOOTH -> "Bluetooth headset"
        MicKind.WIRED -> "Wired headset"
        MicKind.USB -> "USB mic"
        MicKind.PHONE -> "Phone mic"
    }
}

/** The summary line: language, engine, mic, and privacy tier (incognito: no tier, three parts). */
fun sessionSummary(language: String, engine: Engine?, micMode: MicMode, micInput: MicInput?, tier: String?): String =
    listOfNotNull(language.uppercase(), engineLabel(engine), micLabel(micMode, micInput), tier?.let(::tierLabel))
        .joinToString(" · ")

/** A draft's engine as stored ([nixconf.phone.drafts.Draft.engine]): server URL or "local". */
fun draftEngineLabel(engine: String?): String? = when (engine) {
    null -> null
    DictationSession.LOCAL_ENGINE -> "on phone"
    else -> hostOf(engine)
}

/** The host's first label (MagicDNS "butternut.<tailnet>.ts.net" → "butternut"); an IP as is. */
fun hostOf(url: String): String = try {
    val host = URI(url).host
    when {
        host == null -> url
        host.all { it.isDigit() || it == '.' } || host.startsWith("[") -> host
        else -> host.substringBefore('.')
    }
} catch (e: Exception) {
    url
}

/**
 * "0:12 · butternut", plus " · transcribing…" while a segment is (recording
 * goes on); "0:16 · nothing heard yet · stops in 4" while the no-speech
 * watchdog counts down.
 */
fun recordingText(elapsedMs: Long, state: SessionState.Recording): String = when (val left = state.stopsInSec) {
    null -> "${elapsed(elapsedMs)} · ${engineLabel(state.engine)}" + if (state.transcribing) " · transcribing…" else ""
    else -> "${elapsed(elapsedMs)} · nothing heard yet · stops in $left"
}

/** The Keep on toggle under the level meter, off and on. */
fun keepOnLabel(on: Boolean): String = if (on) "✓ Keeps on" else "Keep on"

/**
 * After stop: "Stopped · finding server…" until the probe answers, then
 * "Finishing 2 of 5 · butternut" while segments are queued, else "Transcribing… · butternut".
 */
fun finishingText(state: SessionState.Finishing): String = when {
    state.engine == null -> "Stopped · finding server…"
    state.total > state.done -> "Finishing ${state.done} of ${state.total} · ${engineLabel(state.engine)}"
    else -> "Transcribing… · ${engineLabel(state.engine)}"
}

/** The status line when nothing is running, by field. */
fun idleText(field: FieldKind, incognito: Boolean): String = when (field) {
    FieldKind.PASSWORD -> "Password field: switch keyboard to type"
    FieldKind.NUMERIC -> "Number field: dictated words may not fit"
    FieldKind.DIARY -> "Dictation is off in the diary"
    FieldKind.TEXT -> if (incognito) "Tap to dictate · incognito, no draft kept" else "Tap to dictate"
}

/** What TalkBack announces (liveRegion) for a state: short, no timer. */
fun announcement(state: SessionState, field: FieldKind, incognito: Boolean): String = when (state) {
    SessionState.Idle -> idleText(field, incognito)
    // Not the seconds: a polite announcement for each would pile up.
    is SessionState.Recording -> if (state.stopsInSec != null) "Nothing heard yet, stopping soon" else "Recording"
    is SessionState.Finishing -> when {
        state.engine == null -> "Stopped, finding server"
        state.total > state.done -> "Finishing ${state.done} of ${state.total}"
        else -> "Transcribing"
    }
    is SessionState.Done -> "Typed"
    is SessionState.Kept -> keptText(state.reason)
}

/** The mic button for TalkBack: what a tap does. */
fun micDescription(state: SessionState): String = when (state) {
    is SessionState.Recording -> "Stop recording"
    is SessionState.Finishing -> "Transcribing"
    else -> "Start dictation"
}

/** "3 drafts", "1 draft". */
fun draftsLabel(n: Int): String = if (n == 1) "1 draft" else "$n drafts"

/** The drafts list link under the status line: "3 drafts ›", "1 draft ›". */
fun draftsLink(n: Int): String = "${draftsLabel(n)} ›"

/** A draft row's action: "Insert" once it has text, else "Transcribe" ("Transcribing…" while busy). */
fun draftRowAction(draft: Draft, busy: Boolean): String = when {
    draft.text != null -> "Insert"
    busy -> "Transcribing…"
    else -> "Transcribe"
}

/** A draft's age, short: "just now", "5 min", "3 h", "2 d". */
fun peekAge(ms: Long): String {
    val min = ms / 60_000
    return when {
        min < 1 -> "just now"
        min < 60 -> "$min min"
        min < 24 * 60 -> "${min / 60} h"
        else -> "${min / (24 * 60)} d"
    }
}

/** A draft's age: "just now", "5 min ago", "3 h ago", "2 d ago". */
fun ageText(ms: Long): String {
    val age = peekAge(ms)
    return if (age == "just now") age else "$age ago"
}

/** Why start() failed, in plain words: [storage] (the draft) or the microphone. */
fun startError(storage: Boolean, message: String?): String = when {
    storage -> "Can't save the recording: storage full?"
    message != null && ("busy" in message || "unavailable" in message) -> "Microphone in use by another app"
    message != null && "already recording" in message -> "Microphone still in use by the last recording"
    else -> "Microphone failed" + (message?.let { ": $it" } ?: "")
}

/** Why a draft did not go in; null when it did. */
fun deliveryText(result: Delivery): String? = when (result) {
    Delivery.TYPED -> null
    Delivery.NO_TEXT -> "Not transcribed yet"
    Delivery.GONE -> "Already typed or discarded"
    Delivery.NO_FIELD -> "No field to type into"
    Delivery.BUSY -> "Finish the dictation first"
}

/** Undo found other text before the cursor (typed, moved, or another field): it leaves the field alone. */
const val UNDO_FAILED = "Can't undo: the text before the cursor changed"

/** m:ss */
fun elapsed(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}

/** Why the last recording is a draft instead of typed text. */
fun keptText(reason: String): String = when (reason) {
    DictationSession.FIELD_CHANGED -> "Saved as draft (field changed)"
    DictationSession.NO_SERVER -> "Saved as draft: no server. Transcribes when one is back"
    DictationSession.NOTHING_HEARD -> "Nothing heard: check the level bar"
    DictationSession.NO_SPEECH -> "Stopped: nothing heard. Mic muted or in use by another app? Tap to try again"
    DictationSession.LOCAL_FAILED -> "On-phone transcription failed: saved as draft"
    DictationSession.UNDONE -> "Removed from the field"
    DictationSession.STOPPED_WAITING -> "Stopped waiting: saved as draft"
    DictationSession.UNSEEN -> "Typed with the keyboard closed: kept as draft"
    DictationSession.LOST -> "Not in the field: saved as draft"
    else -> "Saved as draft: $reason"
}

/** The language after [current] in [languages], wrapping around. */
fun nextLanguage(languages: List<String>, current: String): String {
    if (languages.isEmpty()) return current
    val i = languages.indexOf(current)
    return languages[(i + 1) % languages.size]
}
