package dev.ravindran.ythub.mobile

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class AlertRulesTest {
    private fun track(id: String, artist: String = "A", title: String = id) = LocalTrack(id, "content://$id", title, artist)
    private fun release(id: String, title: String = id, year: Int = 2026) = Release(id, title, "A", year, "")

    @Test fun artistsAreRankedByPlaysAcrossCredits() {
        val state = MusicState(tracks = listOf(track("1", "Anirudh Ravichander, Sid Sriram"), track("2", "Yuvan Shankar Raja"), track("3", "Unknown artist"), track("4", "sid sriram & Chinmayi")),
            history = mapOf("1" to PlayRecord(10), "4" to PlayRecord(5), "3" to PlayRecord(99)))
        assertEquals(listOf("Sid Sriram", "Anirudh Ravichander", "Chinmayi", "Yuvan Shankar Raja"), AlertRules.favouriteArtists(state))
        assertEquals(1, AlertRules.favouriteArtists(state, 1).size)
    }
    @Test fun onlyEntriesAboveTheKnownOnesAreNew() {
        val shelf = listOf(release("new"), release("old"), release("scrolledIn"))
        assertEquals(listOf("new"), AlertRules.newReleases(shelf, setOf("old"), 2026).map { it.id })
        assertTrue(AlertRules.newReleases(shelf, null, 2026).isEmpty())
        assertTrue(AlertRules.newReleases(shelf, setOf("new"), 2026).isEmpty())
    }
    @Test fun remakesOldYearsAndChangedPagesStayQuiet() {
        val shelf = listOf(release("a", "Kolar (Slowed & Reverbed)"), release("b", "Hits", 2019), release("c", "Kolar"), release("known"))
        assertEquals(listOf("c"), AlertRules.newReleases(shelf, setOf("known"), 2026).map { it.id })
        assertTrue(AlertRules.newReleases((1..5).map { release("n$it") }, setOf("known"), 2026).isEmpty())
    }
    @Test fun songsAlreadyDownloadedAreRecognised() {
        val tracks = listOf(track("1", title = "Kolar Lyrical | Cast"), track("2", title = "Kolar | Mr. Bhaarath"))
        assertTrue(AlertRules.inLibrary("Kolar (From \"Mr. Bhaarath\")", tracks))
        assertFalse(AlertRules.inLibrary("Velicha Poove", tracks))
    }
    @Test fun weekMilestoneAndRediscovery() {
        assertEquals(LocalDate.of(2026, 12, 20), AlertRules.lastSunday(LocalDate.of(2026, 12, 25)))
        assertEquals(LocalDate.of(2026, 12, 20), AlertRules.lastSunday(LocalDate.of(2026, 12, 27)))
        assertEquals(LocalDate.of(2026, 12, 27), AlertRules.lastSunday(LocalDate.of(2026, 12, 28)))
        assertEquals(500, AlertRules.milestone(930)); assertEquals(1000, AlertRules.milestone(1000)); assertEquals(0, AlertRules.milestone(99))
        val day = 86_400_000L; val now = 100 * day
        val state = MusicState(tracks = listOf(track("recent"), track("rare"), track("liked"), track("loved")), favorites = setOf("liked"),
            history = mapOf("recent" to PlayRecord(50, now - day), "rare" to PlayRecord(2, now - 60 * day), "liked" to PlayRecord(1, now - 60 * day), "loved" to PlayRecord(20, now - 60 * day)))
        assertEquals("loved", AlertRules.rediscover(state, emptySet(), now)?.id)
        assertEquals("liked", AlertRules.rediscover(state, setOf("loved"), now)?.id)
        assertNull(AlertRules.rediscover(state, setOf("loved", "liked"), now))
    }
    @Test fun updateNotesStopAtTheInstalledVersion() {
        val notes = "Hertix 1.0.29\n- a\n\nHertix 1.0.28\n- b\n\nHertix 1.0.27\n- c"
        assertEquals("Hertix 1.0.29\n- a\n", notesSince(notes, 1_000_028))
        assertEquals("Hertix 1.0.29\n- a\n\nHertix 1.0.28\n- b\n", notesSince(notes, 1_000_027))
        assertEquals("- plain", notesSince("- plain", 1_000_028))
    }
}
