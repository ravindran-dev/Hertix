package dev.ravindran.ythub.mobile

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

/** The editable fields. A null value leaves the file's existing frame untouched; blank removes it. */
data class TagEdit(
    val title: String? = null, val artist: String? = null, val album: String? = null, val albumArtist: String? = null,
    val track: String? = null, val disc: String? = null, val genre: String? = null, val year: String? = null,
    val cover: ByteArray? = null, val coverMime: String = "image/jpeg",
)

/**
 * Rewrites an MP3's ID3v2.3/2.4 tag. Frames that are not edited are copied byte for byte and the
 * audio stream is untouched. Layouts that cannot be preserved safely are refused.
 */
internal object Id3Writer {
    private class Frame(val id: String, val flags: ByteArray, val body: ByteArray)

    fun write(input: InputStream, output: OutputStream, edit: TagEdit) {
        val header = input.readFully(10)
        var version = 3
        val frames = mutableListOf<Frame>()
        var leading = header
        if (header.size == 10 && String(header, 0, 3, Charsets.ISO_8859_1) == "ID3") {
            version = header[3].toInt()
            require(version == 3 || version == 4) { "This ID3 tag version cannot be edited safely" }
            require(header[5].toInt() == 0) { "This tag uses features that cannot be edited safely" }
            val size = syncSafe(header, 6)
            require(size <= 32 * 1024 * 1024) { "The existing tag is too large" }
            val body = input.readFully(size)
            require(body.size == size) { "The file is truncated" }
            var at = 0
            while (at + 10 <= size && body[at] != 0.toByte()) {
                val id = String(body, at, 4, Charsets.ISO_8859_1)
                require(id.all { it in 'A'..'Z' || it in '0'..'9' }) { "The existing tag is damaged" }
                val length = if (version == 4) syncSafe(body, at + 4) else bigEndian(body, at + 4)
                require(length >= 0 && length <= size - at - 10) { "The existing tag is damaged" }
                frames.add(Frame(id, body.copyOfRange(at + 8, at + 10), body.copyOfRange(at + 10, at + 10 + length)))
                at += 10 + length
            }
            leading = ByteArray(0)
        } else {
            require(header.size == 10 && header[0] == 0xFF.toByte() && (header[1].toInt() and 0xE0) == 0xE0) { "This does not look like an MP3 file" }
        }

        fun replace(id: String, body: ByteArray?, also: String? = null) {
            frames.removeAll { it.id == id || it.id == also }
            if (body != null) frames.add(Frame(id, ByteArray(2), body))
        }
        fun text(id: String, value: String?, also: String? = null) {
            if (value != null) replace(id, value.trim().takeIf { it.isNotEmpty() }?.let { encodeText(it, version) }, also)
        }
        text("TIT2", edit.title); text("TPE1", edit.artist); text("TALB", edit.album); text("TPE2", edit.albumArtist)
        text("TRCK", edit.track); text("TPOS", edit.disc); text("TCON", edit.genre)
        text(if (version == 4) "TDRC" else "TYER", edit.year, if (version == 4) "TYER" else "TDRC")
        if (edit.cover != null) replace("APIC", ByteArrayOutputStream().apply {
            write(0); write(edit.coverMime.toByteArray(Charsets.ISO_8859_1)); write(0); write(3); write(0); write(edit.cover)
        }.toByteArray())

        val tag = ByteArrayOutputStream()
        frames.forEach { frame ->
            tag.write(frame.id.toByteArray(Charsets.ISO_8859_1))
            tag.write(if (version == 4) toSyncSafe(frame.body.size) else toBigEndian(frame.body.size))
            tag.write(frame.flags); tag.write(frame.body)
        }
        output.write(byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), version.toByte(), 0, 0))
        output.write(toSyncSafe(tag.size())); tag.writeTo(output)
        output.write(leading); input.copyTo(output)
    }

    private fun encodeText(value: String, version: Int): ByteArray =
        if (version == 4) byteArrayOf(3) + value.toByteArray(Charsets.UTF_8)
        else byteArrayOf(1) + value.toByteArray(Charsets.UTF_16) // includes the BOM that 2.3 requires

    private fun InputStream.readFully(count: Int): ByteArray {
        val buffer = ByteArray(count)
        var read = 0
        while (read < count) { val n = read(buffer, read, count - read); if (n < 0) break; read += n }
        return if (read == count) buffer else buffer.copyOf(read)
    }
    private fun syncSafe(b: ByteArray, at: Int) = (0..3).fold(0) { v, i -> (v shl 7) or (b[at + i].toInt() and 0x7F) }
    private fun bigEndian(b: ByteArray, at: Int) = (0..3).fold(0) { v, i -> (v shl 8) or (b[at + i].toInt() and 0xFF) }
    private fun toSyncSafe(v: Int) = ByteArray(4) { ((v shr (7 * (3 - it))) and 0x7F).toByte() }
    private fun toBigEndian(v: Int) = ByteArray(4) { ((v shr (8 * (3 - it))) and 0xFF).toByte() }
}
