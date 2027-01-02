package nixconf.grove

import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

// What Settings -> "Export sealed entries" shares, and the only way to get entries off a
// release build onto a machine that can run diary_recover.py (app-private files can't be
// pulled there). Needs no private key: it only ever copies ciphertext bytes as they already
// sit on disk. See constraints.md - no plaintext at rest, nothing here ever decrypts.

private val SEALED_NAMES = listOf("meta.pdy", "audio.pdy")

/** The keep/drop book of names ([NameStore]), at the top of the diary: already sealed to the recovery key. */
private const val NAMES_BOOK = "names.pdy"

/**
 * A zip of every entry dir under [root]: just `<id>/meta.pdy`, `<id>/audio.pdy` and each
 * `<id>/photo-<photoId>.pdy` (whichever exist - a typed entry has no audio.pdy), stored without compression (ciphertext doesn't
 * compress, and compressing it would cost CPU for nothing). `meta.pdy.tmp` (a leftover from an
 * interrupted rewrite), a photo's `.tmp`/`.rewrap`, the wrapped resume key (`resume.key`: never
 * exported, see [ResumeKeys]) and anything else under an entry's directory
 * is left out: apps/phone/grove/tools/diary_recover.py only ever reads the names above. The
 * names book ([NAMES_BOOK], without its `.tmp`) goes at the top of the zip, as it sits on disk.
 *
 * audio.pdy is copied only up to its last whole frame ([wholeFramesEnd]), as uploads are: a
 * frame a kill left half-written is re-sealed under the same index (and nonce) when the entry
 * is resumed, so its partial ciphertext must never leave the phone.
 */
fun exportSealed(root: File, out: OutputStream) {
    val zip = ZipOutputStream(out)
    val dirs = root.listFiles { f -> f.isDirectory }?.sortedBy { it.name } ?: emptyList()
    for (dir in dirs) {
        val photos = dir.list()?.filter { PHOTO_FILE.matches(it) }?.sorted() ?: emptyList()
        for (name in SEALED_NAMES + photos) {
            val file = File(dir, name)
            if (!file.isFile) continue
            zip.putStored("${dir.name}/$name", if (name == "audio.pdy") wholeFrames(file) else file.readBytes())
        }
    }
    File(root, NAMES_BOOK).takeIf { it.isFile }?.let { zip.putStored(NAMES_BOOK, it.readBytes()) }
    zip.finish()
}

private fun ZipOutputStream.putStored(name: String, bytes: ByteArray) {
    val entry = ZipEntry(name)
    entry.method = ZipEntry.STORED
    entry.size = bytes.size.toLong()
    entry.compressedSize = bytes.size.toLong()
    entry.crc = crc32(bytes)
    putNextEntry(entry)
    write(bytes)
    closeEntry()
}

/**
 * [file]'s bytes up to its last whole frame, measured and read through one channel so a file
 * still growing (the live recording) is cut consistently. A file whose header doesn't parse
 * holds no frame anything could decrypt: it is copied as it is.
 */
private fun wholeFrames(file: File): ByteArray = FileChannel.open(file.toPath()).use { ch ->
    val headerLength = try {
        readHeader(Channels.newInputStream(ch.position(0))).length()
    } catch (e: IOException) {
        return file.readBytes()
    }
    val end = wholeFramesEnd(ch, headerLength)
    val buf = ByteBuffer.allocate(Math.toIntExact(end))
    while (buf.hasRemaining()) {
        if (ch.read(buf, buf.position().toLong()) < 0) throw IOException("audio.pdy shrank while exporting")
    }
    buf.array()
}

private fun crc32(bytes: ByteArray): Long {
    val crc = CRC32()
    crc.update(bytes)
    return crc.value
}
