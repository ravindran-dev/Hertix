package dev.ravindran.ythub.mobile

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class PlayerLogicTest {
    private fun track(id: String, title: String = id, added: Long = 1, download: String? = null, available: Boolean = true) =
        LocalTrack(id, "content://$id", title, added = added, downloadId = download, available = available)

    @Test fun shuffleStartsAtCurrentAndKeepsEveryTrack() {
        val order = QueueOrder.startingAt(3, 6, Random(1))
        assertEquals(3, order.first())
        assertEquals((0..5).toList(), order.sorted())
    }

    @Test fun playNextUnderShuffleFollowsCurrentTrack() {
        // Current is item 2 at order position 0; one item is inserted at timeline index 3.
        val order = QueueOrder.insert(intArrayOf(2, 0, 3, 1), insertAt = 3, added = 1, position = 1)
        assertArrayEquals(intArrayOf(2, 3, 0, 4, 1), order)
    }

    @Test fun moveAndShuffleOnlyTouchTheRequestedPart() {
        assertArrayEquals(intArrayOf(0, 2, 1), QueueOrder.move(intArrayOf(0, 1, 2), 2, 1))
        val shuffled = QueueOrder.shuffleAfter(intArrayOf(4, 3, 2, 1, 0), 1, Random(7))
        assertEquals(listOf(4, 3), shuffled.take(2))
        assertEquals(listOf(0, 1, 2), shuffled.drop(2).sorted())
    }

    @Test fun fadeEndsBeforeTheOutgoingFileDoes() {
        assertEquals(5_000L, CrossfadeRules.fadeAtStart(5_000, 6_000))
        assertEquals(4_550L, CrossfadeRules.fadeAtStart(5_000, 4_700))
        assertEquals(0L, CrossfadeRules.fadeAtStart(5_000, 300))
    }

    @Test fun replayGainOnlyAttenuates() {
        assertEquals(0.501f, ReplayGain.volume(mapOf("REPLAYGAIN_TRACK_GAIN" to "-6.00 dB")), .001f)
        assertEquals(1f, ReplayGain.volume(mapOf("REPLAYGAIN_TRACK_GAIN" to "+4.0 dB")), 0f)
        assertEquals(1f, ReplayGain.volume(mapOf("REPLAYGAIN_TRACK_GAIN" to "loud")), 0f)
        assertEquals(0.562f, ReplayGain.volume(mapOf("R128_TRACK_GAIN" to "-2560")), .001f)
    }

    @Test fun lrcOffsetAndWordTimesAreHandled() {
        val lines = parseLyrics("[offset:+500]\n[00:02.00]<00:02.00>Hello <00:02.50>there")
        assertEquals(listOf(LyricLine(1500, "Hello there")), lines)
    }

    @Test fun smartPlaylistsUseRealHistory() {
        val state = MusicState(
            tracks = listOf(track("a"), track("b", download = "d"), track("c")),
            favorites = setOf("a", "c"),
            history = mapOf("a" to PlayRecord(2, 1_000), "c" to PlayRecord(5, SmartPlaylists.FORGOTTEN_AFTER_MS + 5_000), "b" to PlayRecord(skips = 3)),
        )
        val now = SmartPlaylists.FORGOTTEN_AFTER_MS + 10_000
        fun ids(name: String) = SmartPlaylists.tracks(name, state, now).map { it.id }
        assertEquals(listOf("c", "a"), ids(SmartPlaylists.MOST_PLAYED))
        assertEquals(listOf("b"), ids(SmartPlaylists.NEVER_PLAYED))
        assertEquals(listOf("a"), ids(SmartPlaylists.FORGOTTEN))
        assertEquals(listOf("b"), ids(SmartPlaylists.NEW_DOWNLOADS))
        assertEquals(listOf("b"), ids(SmartPlaylists.MOST_SKIPPED))
    }

    @Test fun browsingQueuesTheWholeFolderAndHidesMissingFiles() {
        val state = MusicState(
            tracks = listOf(track("a", "Alpha"), track("b", "Beta"), track("x", "Gone", available = false)),
            playlists = listOf(LocalPlaylist("p", "Mix", listOf("b", "x", "a"))),
        )
        assertEquals(listOf("b", "a"), LibraryTree.tracks("playlist:p", state).map { it.id })
        val (queue, index) = LibraryTree.expand(LibraryTree.childId("playlist:p", "a"), state)!!
        assertEquals(listOf("b", "a"), queue.map { it.id })
        assertEquals(1, index)
        assertEquals(listOf("b"), LibraryTree.search("bet", state).map { it.id })
        assertEquals(2, LibraryTree.search("", state).size)
        assertNull(LibraryTree.expand("a", state))
    }

    @Test fun olderLibraryFilesLoadWithNewFieldsDefaulted() {
        val state = MusicPersistence.decode("""{"version":2,"history":{"a":{"count":4,"lastPlayed":9}},"settings":{"speed":1.0}}""")
        assertEquals(PlayRecord(4, 9, 0), state.history["a"])
        assertEquals(emptyMap<String, Long>(), state.lyricOffsets)
        assertFalse(state.settings.skipSilence)
    }
}
class LibraryToolsTest {
    private fun track(id: String, title: String, ms: Long, bytes: Long = 10, artist: String = "A") =
        LocalTrack(id, "content://$id", title, artist, durationMs = ms, bytes = bytes)

    @Test fun duplicatesIgnoreUploadNoiseButNotVersions() {
        val tracks = listOf(track("1", "Blue (Official Video)", 200_000), track("2", "blue", 201_000), track("3", "Blue (Remix)", 200_000), track("4", "Blue", 260_000))
        assertEquals(listOf(listOf("1", "2")), DuplicateFinder.likely(tracks).map { g -> g.map { it.id } })
        val exact = DuplicateFinder.exact(listOf(track("a", "x", 1, 5), track("b", "y", 1, 5), track("c", "z", 1, 7))) { "same" }
        assertEquals(listOf("a", "b"), exact.single().map { it.id })
    }

    @Test fun keepingOneCopyMovesPlaylistsAndFavorites() {
        val state = DuplicateFinder.replaceReferences(MusicState(playlists = listOf(LocalPlaylist("p", "P", listOf("old", "z", "keep"))), favorites = setOf("old")), "keep", setOf("old"))
        assertEquals(listOf("keep", "z"), state.playlists.single().tracks)
        assertEquals(setOf("keep"), state.favorites)
    }

    @Test fun tagRewriteKeepsAudioAndUneditedFrames() {
        val audio = byteArrayOf(-1, -5, -112, 0, 1, 2, 3, 4, 5, 6, 7, 8)
        fun write(input: ByteArray, edit: TagEdit) = java.io.ByteArrayOutputStream().also { Id3Writer.write(input.inputStream(), it, edit) }.toByteArray()
        val first = write(audio, TagEdit(title = "Old", genre = "Pop"))
        val second = write(first, TagEdit(title = "New"))
        val text = String(second, Charsets.ISO_8859_1)
        assertTrue(second.takeLast(audio.size).toByteArray().contentEquals(audio))
        assertTrue("TCON" in text && "TIT2" in text && text.indexOf("TIT2") == text.lastIndexOf("TIT2"))
        assertThrows(IllegalArgumentException::class.java) { write("not an mp3 at all".toByteArray(), TagEdit(title = "x")) }
    }
}
class SharingTest {
    private fun track(id: String, title: String, ms: Long) = LocalTrack(id, "content://secret/path/$id", title, "Artist", durationMs = ms)

    @Test fun playlistLinkRoundTripsWithoutPathsAndMatchesLocalCopies() {
        val link = PlaylistShare.encode("Mix", listOf(track("1", "Blue (Official Video)", 200_000), track("2", "Red", 100_000)))
        assertFalse("secret" in link)
        val shared = PlaylistShare.decode("look $link thanks")!!
        assertEquals("Mix", shared.name)
        assertEquals(listOf("mine", null), PlaylistShare.match(shared, listOf(track("mine", "blue", 202_000), track("other", "Red", 160_000))).map { it?.id })
        assertNull(PlaylistShare.decode(PlaylistShare.PREFIX + "garbage"))
        assertNull(PlaylistShare.decode(link.dropLast(12)))
    }

    @Test fun onlyYouTubeLinksAreRecognisedOnTheClipboard() {
        assertEquals("https://youtu.be/abc123", ClipboardLinks.find("see https://youtu.be/abc123 now"))
        assertNull(ClipboardLinks.find("password hunter2 https://example.com/watch?v=1"))
    }

    @Test fun allTimeUsesExistingPlayHistoryWithoutInventingTime() {
        val state = MusicState(tracks = listOf(track("a", "A", 1), track("b", "B", 1)),
            history = mapOf("a" to PlayRecord(3, 1_000), "b" to PlayRecord(9, 2_000), "gone" to PlayRecord(5, 500)))
        val all = ListeningStats.allTime(state, java.time.LocalDate.of(2026, 1, 10), java.time.ZoneOffset.UTC)
        assertTrue(all.byPlays && all.enough)
        assertEquals(17L, all.totalMs) // the removed song was still played
        assertEquals(3, all.songCount)
        assertEquals(listOf("B" to 9L, "A" to 3L), all.tracks)
        assertEquals("9 plays", all.amount(9))
    }

    @Test fun yearRecapIsOfferedOnceEachDecember() {
        val december = java.time.LocalDate.of(2026, 12, 1)
        assertTrue(YearRecap.onHome(java.time.LocalDate.of(2026, 12, 31)))
        assertFalse(YearRecap.onHome(java.time.LocalDate.of(2027, 1, 1)))
        assertTrue(YearRecap.due(december, 0))
        assertFalse(YearRecap.due(december, 2026))
        assertFalse(YearRecap.due(java.time.LocalDate.of(2027, 1, 2), 2026))
        assertTrue(YearRecap.due(java.time.LocalDate.of(2027, 12, 31), 2026))
    }

    @Test fun statsCountOnlyTheChosenPeriod() {
        val today = java.time.LocalDate.of(2026, 1, 10)
        var log = ListeningStats.add(emptyMap(), today, "a", 120_000)
        log = ListeningStats.add(log, today.minusDays(20), "b", 600_000)
        val state = MusicState(tracks = listOf(track("a", "A", 1), track("b", "B", 1)), listening = log)
        assertEquals(listOf("A" to 120_000L), ListeningStats.recap(state, 7, today).tracks)
        assertEquals(720_000L, ListeningStats.recap(state, 30, today).totalMs)
        assertEquals(listOf(100, 100, 200, 200), EqBands.resample(listOf(100, 200), 4))
    }
}
class SongQueryTest {
    private fun first(title: String) = SongQuery.candidates(title).first().title

    @Test fun uploadStyleTamilTitlesReduceToTheSongName() {
        assertEquals("Veezha Veera", first("Veezha Veera Lyrical (Tamil) | OM | Dhanush | Mammootty"))
        assertEquals("Pavazha Malli", first("@SaiAbhyankkar - Pavazha Malli (Music Video) _ Kayadu _ Shruti Haasan"))
        assertEquals("Enakenna Yaarum Illaye", first("Aakko_-_Enakenna_Yaarum_Illaye_Lyric_Anirudh_Ravichander_128k"))
        assertEquals("Nee Singam Dhan", first("Pathu Thala - Nee Singam Dhan Video | Silambarasan TR | A. R Rahman"))
        assertEquals("KANIMAA", first("Full_Video_KANIMAA_-_RETRO_Suriya_Karthik_Subbaraj_Pooja_Hegde_Santhosh_Narayanan_128k"))
        assertEquals("Raavana Mavandaa", first("Jana_Nayagan_-_Raavana_Mavandaa_Lyrical_Thalapathy_Vijay_Pooja_Hegde_128k"))
        assertEquals("Salambala", first("Salambala (From \"Madharaasi\") (Tamil)"))
        assertTrue(SongQuery.candidates("Full_Video_OG_SAMBAVAM_Good_Bad_Ugly_Ajith_Trisha_128k").any { it.title == "OG SAMBAVAM" && !it.exact })
    }

    @Test fun instrumentalsAreRecognised() {
        assertTrue(SongQuery.isInstrumental("Alappara Theme (Instrumental)"))
        assertTrue(SongQuery.isInstrumental("Kaththi_BGM"))
        assertFalse(SongQuery.isInstrumental("Hangova (From \"DC\")"))
    }

    @Test fun lyricsStampedAllAtZeroAreNotSynced() {
        assertFalse(SongQuery.progresses(listOf(0, 0, 0, 0)))
        assertTrue(SongQuery.progresses(listOf(1_000, 2_000, 2_000, 4_000)))
    }

    @Test fun theTypicalTimingBeatsAnOddOne() {
        assertEquals(31_900L, listOf(12_000L, 31_700L, 31_900L, 32_000L, 60_000L).let { it[SongQuery.typical(it)] })
        assertEquals(0, SongQuery.typical(listOf(5L)))
    }

    @Test fun ordinaryTitlesAreNotChanged() {
        assertEquals(listOf("Blinding Lights"), SongQuery.candidates("Blinding Lights").map { it.title })
        assertEquals("Video Games", first("Video Games"))
    }
}
