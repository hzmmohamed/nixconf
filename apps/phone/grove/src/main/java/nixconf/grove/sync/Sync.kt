package nixconf.grove.sync

import nixconf.grove.EntryStore

/**
 * The seam for getting sealed entries off the phone (design §5.2: a later task uploads them
 * to a service on peacelily over Tailscale). Called with the store whenever its entries may
 * have changed; an implementation diffs what is on disk against what it already sent, so a
 * missed or repeated call is harmless. It only ever reads the sealed files (the ciphertext the
 * recovery key opens), never anything decrypted. Grove works fully without it: [Offline].
 */
interface Sync {
    suspend fun entriesChanged(store: EntryStore)

    /**
     * Whether entry [id] has already left this phone. Discard (D4) is offered only while it
     * hasn't: an uploaded entry can only be hidden, so the copy elsewhere never outlives one
     * deleted here without the user knowing.
     */
    fun uploaded(id: String): Boolean

    companion object {
        /** No upload: everything stays on this phone (Grove today). */
        val Offline: Sync = object : Sync {
            override suspend fun entriesChanged(store: EntryStore) = Unit

            override fun uploaded(id: String) = false
        }
    }
}
