package nixconf.grove

import java.util.concurrent.ConcurrentHashMap

/**
 * [ResumeKeys] in memory, for tests. Share one instance across [EntryStore]s over the same root
 * to simulate a kill (the key survives the process, as KeystoreResumeKeys' file does); give a
 * fresh store a fresh instance to simulate an entry with no key.
 */
class InMemoryResumeKeys : ResumeKeys {
    private val keys = ConcurrentHashMap<String, Pair<ByteArray, ByteArray>>()

    override fun save(entryId: String, secret: ByteArray, noncePrefix: ByteArray) {
        keys[entryId] = secret.copyOf() to noncePrefix.copyOf()
    }

    override fun load(entryId: String): Pair<ByteArray, ByteArray>? = keys[entryId]?.let { (s, p) -> s.copyOf() to p.copyOf() }

    override fun delete(entryId: String) {
        keys.remove(entryId)
    }
}
