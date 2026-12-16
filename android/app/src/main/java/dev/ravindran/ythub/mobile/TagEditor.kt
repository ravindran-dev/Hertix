package dev.ravindran.ythub.mobile

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/** Applies a tag edit to a real file without ever leaving a half-written original behind. */
internal object TagEditor {
    data class Current(val albumArtist: String, val track: String, val disc: String, val genre: String, val year: String)

    fun editable(track: LocalTrack) = track.available && track.filename.endsWith(".mp3", true)

    private fun <T> retrieve(block: MediaMetadataRetriever.() -> T): T {
        val reader = MediaMetadataRetriever()
        try { return reader.block() } finally { reader.release() }
    }

    suspend fun read(context: Context, track: LocalTrack): Current = withContext(Dispatchers.IO) {
        retrieve {
            setDataSource(context, Uri.parse(track.uri))
            fun field(key: Int) = extractMetadata(key).orEmpty()
            Current(field(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST), field(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER),
                field(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER), field(MediaMetadataRetriever.METADATA_KEY_GENRE), field(MediaMetadataRetriever.METADATA_KEY_YEAR))
        }
    }

    suspend fun save(context: Context, track: LocalTrack, edit: TagEdit) = withContext(Dispatchers.IO) {
        require(editable(track)) { "Only MP3 files can be edited safely" }
        val uri = Uri.parse(track.uri)
        val original = File.createTempFile("tag-original", ".mp3", context.cacheDir)
        val edited = File.createTempFile("tag-edited", ".mp3", context.cacheDir)
        var keepBackup = false
        try {
            context.contentResolver.openInputStream(uri)?.use { input -> original.outputStream().use { input.copyTo(it) } } ?: error("File is unavailable")
            edited.outputStream().buffered().use { out -> original.inputStream().buffered().use { Id3Writer.write(it, out, edit) } }
            // The rewritten file must still decode to the same length before it replaces anything.
            val before = retrieve { setDataSource(original.path); extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0 }
            val after = retrieve { setDataSource(edited.path); extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0 }
            check(before > 0 && kotlin.math.abs(before - after) < 1_500) { "The edited file failed verification. Nothing was changed." }
            try {
                copyOver(context, edited, uri)
                check(digest(context, uri) == edited.inputStream().use(::sha256)) { "The file did not save completely" }
            } catch (failure: Exception) {
                runCatching { copyOver(context, original, uri) }.onFailure { keepBackup = true }
                if (keepBackup) error("Saving failed. A copy of the original was kept at ${original.path}")
                if (failure is SecurityException) error("HERTIX has no permission to change this file")
                throw failure
            }
        } finally {
            edited.delete()
            if (!keepBackup) original.delete()
        }
        MusicRepository.tagsEdited(track, edit)
    }

    private fun copyOver(context: Context, source: File, target: Uri) {
        context.contentResolver.openOutputStream(target, "wt")?.use { out -> source.inputStream().use { it.copyTo(out) } } ?: error("File cannot be written")
    }
    private fun digest(context: Context, uri: Uri) = context.contentResolver.openInputStream(uri)?.use(::sha256)
    fun sha256(input: java.io.InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(65536)
        while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
