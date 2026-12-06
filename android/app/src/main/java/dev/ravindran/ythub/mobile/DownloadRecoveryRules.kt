package dev.ravindran.ythub.mobile

import java.io.File

/** Pure recovery, partial-file cleanup, and output-validation rules for DownloadStore. */
internal object DownloadRecoveryRules {
    private val mediaExtensions = setOf("mp3", "mp4", "mkv", "webm", "m4a", "opus", "ogg", "flac", "wav")
    private val tempExtensions = setOf("part", "ytdl", "tmp")

    fun recoverOnStartup(items: List<DownloadItem>): List<DownloadItem> = items.map { item ->
        when {
            item.working || item.state == "Queued" || item.state == "Interrupted" ->
                item.copy(state = "Queued", line = "Recovering interrupted download…")
            else -> item
        }
    }

    fun hasRecoverableWork(items: List<DownloadItem>): Boolean =
        items.any { it.working || it.state == "Queued" }

    fun preparePartialDirectory(directory: File) {
        if (!directory.isDirectory) return
        directory.listFiles()?.forEach { file ->
            if (file.isFile && file.length() == 0L) {
                file.delete()
            }
        }
    }

    fun clearCorruptPartials(directory: File): Int {
        if (!directory.isDirectory) return 0
        var removed = 0
        directory.listFiles()?.forEach { file ->
            val name = file.name.lowercase()
            if (file.isFile && (file.extension.lowercase() in tempExtensions || name.endsWith(".part") || name.contains(".part-"))) {
                if (file.delete()) removed++
            }
        }
        return removed
    }

    fun validateOutputFile(file: File): Boolean {
        if (!file.isFile || file.length() <= 0L) return false
        val ext = file.extension.lowercase()
        if (ext in tempExtensions || ext !in mediaExtensions) return false
        val head = runCatching {
            file.inputStream().use { input ->
                val buf = ByteArray(16)
                val read = input.read(buf)
                if (read <= 0) "" else String(buf, 0, read, Charsets.UTF_8).trimStart().lowercase()
            }
        }.getOrDefault("")
        if (head.startsWith("<!doctype") || head.startsWith("<html")) return false
        return true
    }
}
