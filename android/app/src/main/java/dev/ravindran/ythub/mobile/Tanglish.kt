package dev.ravindran.ythub.mobile

import java.text.Normalizer

/** Tamil written the way people type it in English letters: "வீழா தான் நெஞ்சம்" is "veezhaa thaan nenjam". */
internal object Tanglish {
    private const val PULLI = '்'
    private val vowels = mapOf(
        'அ' to "a", 'ஆ' to "aa", 'இ' to "i", 'ஈ' to "ee", 'உ' to "u", 'ஊ' to "oo",
        'எ' to "e", 'ஏ' to "e", 'ஐ' to "ai", 'ஒ' to "o", 'ஓ' to "o", 'ஔ' to "au"
    )
    private val signs = mapOf(
        'ா' to "aa", 'ி' to "i", 'ீ' to "ee", 'ு' to "u", 'ூ' to "oo", 'ெ' to "e",
        'ே' to "e", 'ை' to "ai", 'ொ' to "o", 'ோ' to "o", 'ௌ' to "au"
    )
    private val fixed = mapOf(
        'ண' to "n", 'ந' to "n", 'ம' to "m", 'ய' to "y", 'ர' to "r", 'ல' to "l", 'வ' to "v", 'ழ' to "zh",
        'ள' to "l", 'ன' to "n", 'ஜ' to "j", 'ஷ' to "sh", 'ஸ' to "s", 'ஹ' to "h", 'ஶ' to "sh"
    )
    private const val CHANGING = "கஙசஞடதபற"

    fun isTamil(text: String): Boolean = text.any { it.code in 0x0B80..0x0BFF }

    fun convert(text: String): String {
        if (!isTamil(text)) return text
        val input = Normalizer.normalize(text, Normalizer.Form.NFC)
        val out = StringBuilder(input.length * 2)
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            when {
                ch in fixed || ch in CHANGING -> {
                    val next = input.getOrNull(i + 1)
                    val closed = next == PULLI
                    out.append(consonant(ch, input, i, closed))
                    when {
                        closed -> i++
                        next != null && next in signs -> { out.append(signs.getValue(next)); i++ }
                        else -> out.append('a')
                    }
                }
                ch in vowels -> out.append(vowels.getValue(ch))
                ch == 'ஃ' -> if (input.getOrNull(i + 1) != 'ப') out.append('h') // ஃப is written f below
                ch != PULLI -> out.append(ch)
            }
            i++
        }
        return out.toString()
    }

    /** Tamil uses one letter for hard and soft sounds; the neighbouring letters decide which is meant. */
    private fun consonant(ch: Char, text: String, at: Int, closed: Boolean): String {
        fixed[ch]?.let { return it }
        val before = text.getOrNull(at - 1)
        val afterPulli = if (before == PULLI) text.getOrNull(at - 2) else null
        val follows = if (closed) text.getOrNull(at + 2) else null
        val start = before == null || before.code !in 0x0B80..0x0BFF
        // A doubled letter, or one after a hard stop, keeps its hard sound.
        val hard = start || closed || afterPulli == ch || afterPulli != null && afterPulli in "கசடதபற"
        return when (ch) {
            'க' -> if (hard) "k" else "g"
            'ங' -> if (closed && follows == 'க') "n" else "ng"
            'ச' -> when {
                closed && follows == 'ச' -> "c"
                afterPulli == 'ஞ' -> "j"
                closed || afterPulli != null && afterPulli in "சடற" -> "ch"
                else -> "s"
            }
            'ஞ' -> if (closed) "n" else "ny"
            'ட' -> if (hard) "t" else "d"
            'த' -> if (closed && follows == 'த') "t" else if (hard) "th" else "dh"
            'ப' -> if (before == 'ஃ') "f" else if (hard) "p" else "b"
            else -> if (closed && follows == 'ற') "t" else if (afterPulli == 'ன') "dr" else "r"
        }
    }
}
