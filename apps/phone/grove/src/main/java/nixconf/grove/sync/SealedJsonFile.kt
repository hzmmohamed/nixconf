package nixconf.grove.sync

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.security.PrivateKey
import javax.crypto.spec.OAEPParameterSpec
import nixconf.grove.EntryKey
import nixconf.grove.FrameReader
import nixconf.grove.FrameWriter
import nixconf.grove.Recipient
import nixconf.grove.readHeader

private const val DEVICE_PREFIX = "device:"

/**
 * JSON sealed at rest as `<dir>/<fileName>`: one [role] frame under a fresh key wrapped to
 * [recipients] (this phone's own: device + recovery, public keys only, so it can be written
 * locked). The plaintext never touches disk. Reading needs the device key.
 */
internal class SealedJsonFile(
    private val fileName: String,
    private val role: Byte,
    private val recipients: () -> List<Recipient>,
    private val openOaep: OAEPParameterSpec,
) {
    /** Seals [json] into [dir], which must exist; the file is replaced whole or not at all. */
    fun write(dir: File, json: ByteArray) {
        if (!dir.isDirectory) throw IOException("no such directory")
        val key = EntryKey.new(recipients())
        val tmp = File(dir, "$fileName.tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(key.header())
                FrameWriter(out, key, role).write(json)
                out.fd.sync()
            }
            if (!tmp.renameTo(File(dir, fileName))) throw IOException("cannot write $fileName")
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
        FileChannel.open(dir.toPath(), StandardOpenOption.READ).use { it.force(true) }
    }

    fun has(dir: File): Boolean = File(dir, fileName).isFile

    /** The JSON, or null when there is no file or its frame doesn't authenticate. */
    fun read(dir: File, privateKey: PrivateKey): ByteArray? {
        val file = File(dir, fileName)
        if (!file.isFile) return null
        return FileInputStream(file).use { input ->
            val header = readHeader(input)
            val key = EntryKey.open(header, privateKey, DEVICE_PREFIX, openOaep)
            val reader = FrameReader(input, key, role)
            if (reader.hasNext()) reader.next() else null
        }
    }

    fun delete(dir: File) {
        File(dir, fileName).delete()
    }
}
