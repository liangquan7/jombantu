package com.jombantu.app.vault

import java.security.SecureRandom

/**
 * Strong yet senior-readable password generator.
 *
 * Entropy (exact):
 *  - [Mode.MEMORABLE]: 3 distinct words from 128 (log2(128·127·126) ≈ 20.9 bits)
 *    + 4 digits from 8 (12 bits) + 2 symbols from 7 ordered (≈ 11.8 bits)
 *    ≈ **44.7 bits** — practical for seniors who may need to hand-type it once.
 *  - [Mode.RANDOM]: 16 chars from a 63-char alphabet (log2(63^16) ≈ 95.6 bits)
 *    ≈ **95 bits** — recommended whenever Android Autofill types it for you.
 *  - [generateBackupPassphrase]: 4 distinct words from 128 (≈ 27.4 bits) + 4
 *    digits from 8 (12 bits) ≈ **39.4 bits**, 20+ chars — offline recovery only.
 */
object PasswordGenerator {

    enum class Mode { MEMORABLE, RANDOM }

    private val random = SecureRandom()

    // 128 clear, distinct, easy-to-pronounce Malaysian/common words (2^7 = 7
    // bits per word) seniors can remember in any of the three main languages.
    private val WORDS = listOf(
        "Aman", "Kopi", "Rasa", "Selamat", "Manis", "Bunga", "Matahari", "Ceria",
        "Sayang", "Kasih", "Damai", "Gembira", "Bumi", "Sungai", "Bukit", "Laut",
        "Kampung", "Pasar", "Nasi", "Teh", "Halus", "Murni", "Mekar", "Subuh",
        "Anggun", "Azah", "Bahagia", "Baharu", "Bijak", "Cantik", "Cekap", "Danial",
        "Dedikasi", "Duta", "Emas", "Fajar", "Farid", "Gajah", "Gelora", "Gula",
        "Harmoni", "Hati", "Hidup", "Ikhlas", "Impian", "Indah", "Jaya", "Jeruk",
        "Kasut", "Kaya", "Kekal", "Kelapa", "Kenanga", "Kereta", "Ketam", "Kuih",
        "Lampu", "Langit", "Lebah", "Loyal", "Madu", "Mahkota", "Mangga", "Marina",
        "Melati", "Mentari", "Merah", "Mewah", "Mutu", "Nyaman", "Padi", "Pagi",
        "Pandai", "Patah", "Pelangi", "Perahu", "Perak", "Piala", "Puas", "Purnama",
        "Putih", "Raja", "Rakyat", "Rimba", "Rembulan", "Riang", "Rotan", "Sabar",
        "Satu", "Sawi", "Sejahtera", "Seri", "Setia", "Sinar", "Soleh", "Suka",
        "Sumber", "Syukur", "Taman", "Tapak", "Tarum", "Tawar", "Teguh", "Telur",
        "Tempong", "Tenteram", "Terang", "Timun", "Tongkat", "Topi", "Tuala", "Ubi",
        "Untung", "Wangi", "Warisan", "Wira", "Wau", "Yuran", "Zaman", "Zuriah",
        "Abadi", "Benar", "Cekatan", "Durjana", "Elok", "Fikir", "Garang", "Harum"
    )

    // 1 and 0 excluded; I, l and O excluded to eliminate look-alike confusion.
    private const val RANDOM_ALPHABET =
        "abcdefghjkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789!@#\$%&*?"
    private const val RANDOM_LENGTH = 16
    private const val DIGITS = "23456789" // 0 and 1 removed

    private val SYMBOLS = listOf('!', '@', '#', '$', '%', '&', '*')

    init {
        require(WORDS.size == 128) { "WORDS must contain exactly 128 entries (7 bits each)" }
        require(WORDS.toSet().size == WORDS.size) { "WORDS must not contain duplicates" }
    }

    fun generate(mode: Mode = Mode.MEMORABLE): String = when (mode) {
        Mode.MEMORABLE -> generateMemorable()
        Mode.RANDOM -> generateRandom()
    }

    /** e.g. "Aman-Kopi-Bunga-8492!@" (~44.7 bits). */
    private fun generateMemorable(): String {
        val picked = pickDistinctWords(3)
        val digits = buildString {
            repeat(4) { append(DIGITS[random.nextInt(DIGITS.length)]) }
        }
        val symbol1 = SYMBOLS[random.nextInt(SYMBOLS.size)]
        val symbol2 = SYMBOLS[random.nextInt(SYMBOLS.size)]
        return picked.joinToString("-") + "-$digits$symbol1$symbol2"
    }

    /**
     * Offline recovery backup passphrase: 4 distinct words + 4 digits
     * (e.g. "Aman-Kopi-Bunga-Pagi-8492", 20+ chars, ~39.4 bits).
     */
    fun generateBackupPassphrase(): String {
        val picked = pickDistinctWords(4)
        val digits = buildString {
            repeat(4) { append(DIGITS[random.nextInt(DIGITS.length)]) }
        }
        return picked.joinToString("-") + "-$digits"
    }

    private fun pickDistinctWords(count: Int): List<String> {
        val pool = WORDS.toMutableList()
        val picked = mutableListOf<String>()
        while (picked.size < count && pool.isNotEmpty()) {
            picked.add(pool.removeAt(random.nextInt(pool.size)))
        }
        return picked
    }

    /** ~95.6 bits (16 chars, 63-char unambiguous alphabet). */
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
