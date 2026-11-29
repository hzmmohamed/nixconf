package nixconf.phone.ime

import java.io.File
import nixconf.phone.drafts.Draft
import nixconf.phone.drafts.DraftStatus
import nixconf.phone.engine.Engine

/** A server reachable in tests, without naming a real host. */
val butternut = Engine.Remote("http://butternut:8178")

/** A pending draft with invented text, for panel-copy and drafts-list tests. */
fun draft(id: String = "d1", text: String? = "invented text", createdMs: Long = 0, error: String? = null): Draft =
    Draft(
        id = id,
        dir = File("/tmp/$id"),
        status = DraftStatus.PENDING,
        createdMs = createdMs,
        language = "en",
        engine = null,
        text = text,
        error = error,
    )
