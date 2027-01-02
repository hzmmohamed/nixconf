package nixconf.grove

import java.time.LocalDate
import java.time.ZoneId
import nixconf.grove.sync.Analysis
import nixconf.grove.sync.Mention
import nixconf.grove.sync.MoodGuess
import nixconf.grove.sync.Sentence
import nixconf.grove.sync.Transcript

// Synthetic entries, transcripts and analyses for the review and search tests.

val cairo: ZoneId = ZoneId.of("Africa/Cairo")

/** An entry recorded [date] at [hour]:[minute] in Cairo. Ids are ULIDs, so they sort by time. */
fun entryOn(
    date: LocalDate,
    hour: Int = 10,
    minute: Int = 0,
    kind: Kind = Kind.spoken,
    scale: Int? = null,
    words: List<String> = emptyList(),
    about: About? = null,
    text: String? = null,
    hidden: Boolean = false,
): Entry {
    val recordedAt = date.atTime(hour, minute).atZone(cairo).toInstant().toEpochMilli()
    return Entry(
        id = Ulid.next(recordedAt),
        recordedAt = recordedAt,
        zone = cairo.id,
        about = about,
        kind = kind,
        codec = if (kind == Kind.typed) null else Codec.opus,
        mood = if (scale == null && words.isEmpty()) null else Mood(scale, words),
        text = text,
        state = State.Done,
        hidden = hidden,
    )
}

/** Sentence i starts at i * 10 s and lasts 8 s. */
fun transcriptOf(id: String, vararg texts: String): Transcript = Transcript(
    entryId = id,
    runId = "run",
    modelId = "model",
    createdAt = 0,
    sentences = texts.mapIndexed { i, text -> Sentence(index = i, startMs = i * 10_000L, endMs = i * 10_000L + 8_000, text = text) },
)

fun analysisOf(sourceEtag: String = "\"R.1\"", guess: MoodGuess? = null, vararg mentions: Mention): Analysis =
    Analysis(runId = "run", modelId = "model", sourceEtag = sourceEtag, moodGuess = guess, mentions = mentions.toList())
