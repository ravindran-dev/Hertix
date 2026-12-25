package dev.ravindran.ythub.mobile

import android.icu.text.Transliterator
import android.os.Build
import java.util.concurrent.ConcurrentHashMap

/** Writing systems lyrics arrive in. [icu] is the platform transliterator's name, [language] the usual language. */
internal enum class LyricScript(val icu: String, val language: String, private val range: IntRange) {
    Tamil("Tamil", "ta", 0x0B80..0x0BFF), Devanagari("Devanagari", "hi", 0x0900..0x097F),
    Telugu("Telugu", "te", 0x0C00..0x0C7F), Malayalam("Malayalam", "ml", 0x0D00..0x0D7F),
    Kannada("Kannada", "kn", 0x0C80..0x0CFF), Bengali("Bengali", "bn", 0x0980..0x09FF),
    Gujarati("Gujarati", "gu", 0x0A80..0x0AFF), Gurmukhi("Gurmukhi", "pa", 0x0A00..0x0A7F);

    private val run = Regex("[\\u%04X-\\u%04X]+".format(range.first, range.last))
    fun count(text: String) = text.count { it.code in range }
    /** Changes only this script's letters; English words on the same line are left alone. */
    fun replace(text: String, change: (String) -> String) = run.replace(text) { change(it.value) }

    companion object {
        /** The script most of [text] is written in, or null for English letters. */
        fun of(text: String): LyricScript? = entries.maxByOrNull { it.count(text) }?.takeIf { it.count(text) > 0 }
    }
}

/** The one lyrics choice that applies to every song: how lines are written, and what they are translated to. */
internal object LyricsLanguage {
    const val ORIGINAL = "Original"
    const val TANGLISH = "Tanglish"
    const val OFF = "Off"
    private val scripts = linkedMapOf("Tamil" to LyricScript.Tamil, "Hindi" to LyricScript.Devanagari,
        "Telugu" to LyricScript.Telugu, "Malayalam" to LyricScript.Malayalam, "Kannada" to LyricScript.Kannada)
    /** Languages with an on-device translation model, by setting name. */
    val translations = linkedMapOf("English" to "en", "Tamil" to "ta", "Hindi" to "hi", "Telugu" to "te", "Kannada" to "kn")
    val writingChoices = listOf(ORIGINAL, TANGLISH) + scripts.keys
    val translationChoices = listOf(OFF) + translations.keys

    /** Language names stay in their own script so they can be found whatever the app's language is. */
    fun label(choice: String) = when (choice) {
        "Tamil" -> "தமிழ்"; "Hindi" -> "हिन्दी"; "Telugu" -> "తెలుగు"; "Malayalam" -> "മലയാളം"; "Kannada" -> "ಕನ್ನಡ"; else -> choice
    }
    fun validWriting(value: String?) = value.takeIf { it in writingChoices } ?: TANGLISH
    fun validTranslation(value: String?) = value.takeIf { it in translationChoices } ?: OFF
    fun wantsNativeScript(writing: String) = writing in scripts

    /** Every line in the chosen writing, including songs that mix Tamil with Hindi. English words stay as they are. */
    fun write(text: String, writing: String): String {
        if (writing == ORIGINAL) return text
        val target = scripts[writing]
        var result = text
        for (script in LyricScript.entries) {
            if (script == target || script.count(result) == 0) continue
            result = if (target == null) romanize(result, script) else convert(result, "${script.icu}-${target.icu}")
        }
        return result
    }

    private fun romanize(text: String, script: LyricScript): String = when (script) {
        LyricScript.Tamil -> Tanglish.convert(text)
        else -> script.replace(if (script == LyricScript.Devanagari) spokenHindi(text) else text) { spell(convert(it, "${script.icu}-Latin")) }
    }

    private val nasalBeforeLip = Regex("[ṁṃ](?=[pbm])")
    private val plainC = Regex("c(?!h)")
    /** Scholarly spelling to everyday spelling: "rājā" to "raaja", "śānti" to "shaanti". */
    fun spell(latin: String): String {
        val everyday = java.text.Normalizer.normalize(latin, java.text.Normalizer.Form.NFC).replace("ch", "chh").replace(plainC, "ch")
            .replace(nasalBeforeLip, "m").replace(Regex("[ṁṃ]"), "n").replace("ś", "sh").replace("ṣ", "sh")
            .replace(Regex("ā(?!\\p{L})"), "a").replace("ā", "aa").replace("ī", "ee").replace("ū", "oo")
        return java.text.Normalizer.normalize(everyday, java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
    }

    private val lastConsonant = Regex("(?<=[\\u0900-\\u097F])([\\u0915-\\u0939\\u0958-\\u095F])(?![\\u0900-\\u097F])")
    private val lastNasal = Regex("[\\u0901\\u0902](?![\\u0900-\\u097F])")
    /** Hindi drops a word's last "a" and says a closing nasal as n: dil, not dila; mein, not mem. */
    fun spokenHindi(text: String) = text.replace(lastConsonant, "$1\u094D").replace(lastNasal, "\u0928\u094D")

    private val transliterators = ConcurrentHashMap<String, Transliterator>()
    private fun convert(text: String, id: String): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return text
        return runCatching { transliterators.getOrPut(id) { Transliterator.getInstance(id) }.transliterate(text) }.getOrDefault(text)
    }

    private val englishWords = setOf("the", "you", "i", "my", "to", "and", "it", "is", "of", "on", "that", "your", "love", "we", "be",
        "this", "for", "all", "with", "so", "are", "just", "like", "what", "know", "but", "can", "don't", "i'm", "was", "when", "got", "want", "never")
    /** Real English, as opposed to Tamil or Hindi typed in English letters, which has no translation model. */
    fun isEnglish(text: String): Boolean {
        val words = text.lowercase().split(Regex("[^a-z']+")).filter { it.isNotEmpty() }
        return words.size >= 4 && words.count { it in englishWords } * 5 >= words.size
    }

    /** Source language of each line for translation; null when a line is empty, already in [target], or not translatable. */
    fun sources(lines: List<String>, target: String): List<String?> {
        val english = isEnglish(lines.filter { LyricScript.of(it) == null }.joinToString(" "))
        return lines.map { line ->
            val source = if (line.none { it.isLetter() }) null else LyricScript.of(line)?.language ?: if (english) "en" else null
            source.takeIf { it != target && it !in setOf("ml", "pa") }
        }
    }
}

/** Lyric text rules shared by lookup, storage and display. */
internal object LyricText {
    private val header = Regex("^\\s*\\[(ar|ti|al|by|offset|length|re|ve|au|la|tool|id):[^]]*]\\s*$", RegexOption.IGNORE_CASE)
    private val stamp = Regex("\\[\\d+:\\d{2}(?:[.:]\\d{1,3})?]")

    /** True only when the lines have times of their own; some files stamp every line at zero. */
    fun isTimed(lyrics: String) = SongQuery.progresses(parseLyrics(lyrics).map { it.timeMs })
    /** An automatic result fills a gap or adds timing. It never replaces timed or imported words. */
    fun improves(current: String, found: String) = found.isNotBlank() && (current.isBlank() || !isTimed(current) && isTimed(found))
    /** Untimed lyrics without file headers or meaningless stamps. */
    fun plain(lyrics: String) = lyrics.lines().filterNot(header::matches).joinToString("\n") { it.replace(stamp, "").trim() }.trim()
    /** The version after [current] in a fixed order, so repeated taps walk through all of them. Copies that differ only in spacing count once. */
    fun next(versions: List<String>, current: String): String? {
        fun content(text: String) = parseLyrics(text).ifEmpty { listOf(LyricLine(0, text.trim())) }
        val all = versions.distinctBy(::content)
        if (all.isEmpty()) return null
        val now = content(current)
        return all[(all.indexOfFirst { content(it) == now } + 1) % all.size].takeIf { content(it) != now }
    }
    /** Lines light up slightly early, because the change itself takes a moment to be seen. */
    private const val LEAD_MS = 120L
    /** The line being sung at [position], or -1 before the first one. [lines] are in time order. */
    fun lineAt(lines: List<LyricLine>, position: Long): Int {
        var low = 0; var high = lines.size
        while (low < high) { val middle = (low + high) / 2; if (lines[middle].timeMs <= position + LEAD_MS) low = middle + 1 else high = middle }
        return low - 1
    }
    fun decode(bytes: ByteArray): String = when {
        bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> String(bytes, Charsets.UTF_16LE)
        bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> String(bytes, Charsets.UTF_16BE)
        else -> String(bytes, Charsets.UTF_8)
    }.removePrefix("\uFEFF")
}
