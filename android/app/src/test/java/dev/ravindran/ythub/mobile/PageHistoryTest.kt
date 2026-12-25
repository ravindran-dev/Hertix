package dev.ravindran.ythub.mobile

import org.junit.Assert.assertEquals
import org.junit.Test

class PageHistoryTest {
    /** Opens each page in turn and returns the pages Back then visits. */
    private fun backFrom(vararg pages: String): List<String> =
        pages.toList().zipWithNext().fold(emptyList<String>()) { path, (from, to) -> openedFrom(path, from, to) }.reversed()

    @Test fun appUpdatesReturnsToAboutThenHome() =
        assertEquals(listOf("About", "Home"), backFrom("Home", "About", "App Updates"))

    @Test fun longerPathsStepBackOnePageAtATime() =
        assertEquals(listOf("About", "Account", "Library"), backFrom("Library", "Account", "About", "Logs"))

    @Test fun playerSettingsReturnsThroughThePlayer() =
        assertEquals(listOf("Player Settings", "Player", "About", "Home"), backFrom("Home", "About", "Player", "Player Settings", "Storage"))

    @Test fun reopeningAPageDoesNotLoop() {
        assertEquals(listOf("Home"), backFrom("Home", "Account", "Settings", "Account"))
        assertEquals(listOf("Home"), backFrom("Home", "About", "About"))
    }

    @Test fun dockPagesStartANewPath() =
        assertEquals(listOf("Explore"), openedFrom(listOf("Home", "About"), "Explore", "App Updates"))
}
