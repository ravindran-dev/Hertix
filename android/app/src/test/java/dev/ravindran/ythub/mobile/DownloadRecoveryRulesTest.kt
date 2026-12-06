package dev.ravindran.ythub.mobile

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DownloadRecoveryRulesTest {
    @get:Rule val temp = TemporaryFolder()

    private fun job(id: String, state: String) = DownloadItem(
        id = id,
        media = MediaInfo("https://youtube.com/watch?v=$id", "Track $id"),
        audio = true,
        quality = "320",
        state = state
    )

    @Test fun recoverOnStartupResumesWorkingAndQueuedOnly() {
        val input = listOf(
            job("dl", "Downloading"),
            job("proc", "Processing"),
            job("exp", "Exporting"),
            job("zip", "Zipping"),
            job("q", "Queued"),
            job("int", "Interrupted"),
            job("pause", "Paused"),
            job("cancel", "Cancelled"),
            job("done", "Completed"),
            job("fail", "Failed")
        )
        val recovered = DownloadRecoveryRules.recoverOnStartup(input).associateBy { it.id }
        listOf("dl", "proc", "exp", "zip", "q", "int").forEach { id ->
            assertEquals("Expected $id to recover to Queued", "Queued", recovered[id]?.state)
        }
        assertEquals("Paused", recovered["pause"]?.state)
        assertEquals("Cancelled", recovered["cancel"]?.state)
        assertEquals("Completed", recovered["done"]?.state)
        assertEquals("Failed", recovered["fail"]?.state)
    }

    @Test fun hasRecoverableWorkExcludesPausedCancelledCompletedAndFailed() {
        assertFalse(
            DownloadRecoveryRules.hasRecoverableWork(
                listOf(job("p", "Paused"), job("c", "Cancelled"), job("d", "Completed"), job("f", "Failed"))
            )
        )
        assertTrue(DownloadRecoveryRules.hasRecoverableWork(listOf(job("p", "Paused"), job("q", "Queued"))))
        assertTrue(DownloadRecoveryRules.hasRecoverableWork(listOf(job("d", "Downloading"))))
    }

    @Test fun preparePartialDirectoryDeletesZeroByteFilesAndPreservesNonEmptyPartials() {
        val dir = temp.newFolder("partial")
        val emptyPart = dir.resolve("song.mp3.part").apply { writeBytes(ByteArray(0)) }
        val validPart = dir.resolve("song2.mp3.part").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val validMp3 = dir.resolve("song3.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }

        DownloadRecoveryRules.preparePartialDirectory(dir)

        assertFalse(emptyPart.exists())
        assertTrue(validPart.exists())
        assertTrue(validMp3.exists())
    }

    @Test fun clearCorruptPartialsRemovesPartAndYtdlFilesWithoutDeletingCompletedMedia() {
        val dir = temp.newFolder("corrupt")
        val part = dir.resolve("track.webm.part").apply { writeBytes(byteArrayOf(1, 2)) }
        val frag = dir.resolve("track.webm.part-Frag1").apply { writeBytes(byteArrayOf(1, 2)) }
        val ytdl = dir.resolve("track.ytdl").apply { writeBytes(byteArrayOf(1)) }
        val done = dir.resolve("finished.mp3").apply { writeBytes(byteArrayOf(1, 2, 3)) }

        val removed = DownloadRecoveryRules.clearCorruptPartials(dir)

        assertEquals(3, removed)
        assertFalse(part.exists())
        assertFalse(frag.exists())
        assertFalse(ytdl.exists())
        assertTrue(done.exists())
    }

    @Test fun validateOutputFileRejectsEmptyTempAndHtmlErrorFiles() {
        val dir = temp.newFolder("validate")
        val empty = dir.resolve("empty.mp3").apply { writeBytes(ByteArray(0)) }
        val part = dir.resolve("partial.mp3.part").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val html = dir.resolve("error.mp3").apply { writeText("<!DOCTYPE html><html><body>403</body></html>") }
        val valid = dir.resolve("real.mp3").apply { writeBytes(byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3)) }

        assertFalse(DownloadRecoveryRules.validateOutputFile(empty))
        assertFalse(DownloadRecoveryRules.validateOutputFile(part))
        assertFalse(DownloadRecoveryRules.validateOutputFile(html))
        assertTrue(DownloadRecoveryRules.validateOutputFile(valid))
    }
}
