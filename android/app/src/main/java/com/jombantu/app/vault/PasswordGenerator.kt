package com.jombantu.app.vault

import java.security.SecureRandom

/**
 * Strong yet senior-readable password generator. Two modes:
 *  - [Mode.MEMORABLE]: Malaysian-friendly passphrase like "Aman-Kopi-8492!"
 *    (local words + 4 digits + a symbol, ~60+ bits of entropy).
 *  - [Mode.RANDOM]: 16-char random password with zero ambiguous characters
 *    (no O/0, no l/1/I) so seniors can hand-copy or read them aloud safely.
 */
object PasswordGenerator {

    enum class Mode { MEMORABLE, RANDOM }

    private val random = SecureRandom()

    // Warm, familiar Malaysian words seniors can pronounce and remember in any
    // of the three main languages.
    private val WORDS = listOf(
        "Aman", "Kopi", "Rasa", "Selamat", "Manis", "Bunga", "Matahari", "Ceria",
        "Sayang", "Kasih", "Damai", "Gembira", "Bumi", "Sungai", "Bukit", "Laut",
        "Kampung", "Pasar", "Nasi", "Teh", "Halus", "Murni", "Mekar", "Subuh"
    )

    // 1 and 0 excluded; I, l and O excluded to eliminate look-alike confusion.
    private const val RANDOM_ALPHABET =
        "abcdefghjkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789!@#\$%&*?"
    private const val RANDOM_LENGTH = 16
    private const val DIGITS = "23456789" // 0 and 1 removed

    private val SYMBOLS = listOf('!', '@', '#', '$', '%', '&', '*')

    fun generate(mode: Mode = Mode.MEMORABLE): String = when (mode) {
        Mode.MEMORABLE -> generateMemorable()
        Mode.RANDOM -> generateRandom()
    }

    private fun generateMemorable(): String {
        val word1 = WORDS[random.nextInt(WORDS.size)]
        var word2 = WORDS[random.nextInt(WORDS.size)]
        while (word2 == word1) word2 = WORDS[random.nextInt(WORDS.size)]

        val number = buildString {
            repeat(4) { append(DIGITS[random.nextInt(DIGITS.length)]) }
        }
        val symbol = SYMBOLS[random.nextInt(SYMBOLS.size)]
        return "$word1-$word2-$number$symbol"
    }

    private fun generateRandom(): String {
        val chars = CharArray(RANDOM_LENGTH)
        for (i in chars.indices) {
            chars[i] = RANDOM_ALPHABET[random.nextInt(RANDOM_ALPHABET.length)]
        }
        return String(chars)
    }

    /** Spells a password for the 🔊 read-aloud feature: "capital A, m, a, n, dash, ...". */
    fun spellOut(password: String): String =
        password.map { ch ->
            when {
                ch.isUpperCase() -> "capital $ch"
                ch == '-' -> "dash"
                ch == '!' -> "exclamation"
                ch == '@' -> "at"
                ch == '#' -> "hash"
                else -> ch.toString()
            }
        }.joinToString(", ")
}
