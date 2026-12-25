package dev.ravindran.ythub.mobile

import org.junit.Assert.*
import org.junit.Test

class LyricsLanguageTest {
    @Test fun tamilReadsTheWayItIsTyped() {
        val expected = mapOf("வீழா வீரா தான் நெஞ்சம்" to "veezhaa veeraa thaan nenjam", "காதல்" to "kaadhal", "தமிழ்" to "thamizh",
            "பாட்டு" to "paattu", "காற்று" to "kaatru", "கன்று" to "kandru", "அங்கே" to "ange", "மச்சான்" to "macchaan",
            "சந்தோஷம்" to "sandhosham", "அம்பு" to "ambu", "பக்கம்" to "pakkam", "ஃபோன்" to "fon", "என்ன" to "enna")
        expected.forEach { (tamil, latin) -> assertEquals(latin, Tanglish.convert(tamil)) }
        assertEquals("Hello 123, baby!", Tanglish.convert("Hello 123, baby!"))
    }
    @Test fun savedChoicesSurviveOldOrDamagedFiles() {
        assertEquals("Tanglish", LyricsLanguage.validWriting(null)); assertEquals("Tamil", LyricsLanguage.validWriting("Tamil"))
        assertEquals("Off", LyricsLanguage.validTranslation("Klingon")); assertEquals("English", LyricsLanguage.validTranslation("English"))
    }
    @Test fun eachLineIsTranslatedFromItsOwnLanguage() {
        val lines = listOf("ஆஜா ராஜா", "आजा राजा", "", "♪", "nana na")
        assertEquals(listOf("ta", "hi", null, null, null), LyricsLanguage.sources(lines, "en"))
        assertEquals(listOf(null, "hi", null, null, null), LyricsLanguage.sources(lines, "ta"))
        assertEquals(listOf("en", "en"), LyricsLanguage.sources(listOf("I know that you love me", "and I want to be with you"), "ta"))
        assertFalse(LyricsLanguage.isEnglish("unnai naan paartha nodiyil en nenjam"))
    }
    @Test fun hindiEndingsAreSpoken() = assertEquals("मेरे दिल् मेन् राजा", LyricsLanguage.spokenHindi("मेरे दिल में राजा"))
    @Test fun otherScriptsUseEverydaySpelling() {
        assertEquals("aaja", LyricsLanguage.spell("ājā")); assertEquals("shaanti", LyricsLanguage.spell("śānti")); assertEquals("sach", LyricsLanguage.spell("sac"))
        assertEquals("sambandh", LyricsLanguage.spell("saṁbandh")); assertEquals("zindagee", LyricsLanguage.spell("zindagī"))
        assertEquals("dance <राजा> ok", LyricScript.Devanagari.replace("dance राजा ok") { "<$it>" })
    }
    @Test fun highlightFollowsTheClock() {
        val lines = parseLyrics("[00:01.00]a\n[00:03.00]b\n[00:03.00]c\n[00:05.00]d")
        assertEquals(-1, LyricText.lineAt(lines, 500)); assertEquals(0, LyricText.lineAt(lines, 1_000)); assertEquals(0, LyricText.lineAt(lines, 2_800))
        assertEquals(2, LyricText.lineAt(lines, 2_900)); assertEquals(3, LyricText.lineAt(lines, 60_000)); assertEquals(-1, LyricText.lineAt(emptyList(), 10))
    }
    @Test fun automaticLyricsNeverReplaceTimedOnes() {
        val timed = "[00:01.00]a\n[00:02.00]b"; val stuck = "[00:00.00]a\n[00:00.00]b"
        assertTrue(LyricText.improves("", "a")); assertTrue(LyricText.improves("a", timed)); assertTrue(LyricText.improves(stuck, timed))
        assertFalse(LyricText.improves(timed, "[00:05.00]c\n[00:06.00]d")); assertFalse(LyricText.improves("a", "b")); assertFalse(LyricText.improves("a", ""))
        assertEquals("a\nb", LyricText.plain("[ar:Someone]\n$stuck"))
    }
    @Test fun otherVersionWalksThroughAllOfThem() {
        val all = listOf("a", "b", "b", "c")
        assertEquals("b", LyricText.next(all, "a")); assertEquals("a", LyricText.next(all, "c")); assertEquals("a", LyricText.next(all, "mine"))
        assertNull(LyricText.next(listOf("a"), "a")); assertNull(LyricText.next(emptyList(), "a"))
        assertNull(LyricText.next(listOf("[00:01.00]a\n[00:02.00]b"), "[00:01.00] a\n[00:02.00] b"))
    }
    @Test fun importedFilesMayBeUtf16() {
        assertEquals("காதல்", LyricText.decode(byteArrayOf(-1, -2) + "காதல்".toByteArray(Charsets.UTF_16LE)))
        assertEquals("காதல்", LyricText.decode("\uFEFFகாதல்".toByteArray()))
    }
}
