package com.jombantu.app.vault

import com.jombantu.app.ui.i18n.AppLanguage
import java.security.SecureRandom

/**
 * Strong yet senior-readable password generator.
 *
 * Entropy (exact):
 *  - [Mode.MEMORABLE]: 3 distinct words from 128 + 4 digits from 8 + 2 symbols
 *    from 7 (128 * 127 * 126 * 8^4 * 7^2) ≈ **38.6 bits** — practical for
 *    seniors who may need to hand-type it once.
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
        "Pandai", "Pantai", "Pelangi", "Perahu", "Perak", "Piala", "Puas", "Purnama",
        "Putih", "Raja", "Rakyat", "Rimba", "Rembulan", "Riang", "Rotan", "Sabar",
        "Satu", "Sawi", "Sejahtera", "Seri", "Setia", "Sinar", "Soleh", "Suka",
        "Sumber", "Syukur", "Taman", "Tapak", "Tarum", "Tawar", "Teguh", "Telur",
        "Tempong", "Tenteram", "Terang", "Timun", "Tongkat", "Topi", "Tuala", "Ubi",
        "Untung", "Wangi", "Warisan", "Wira", "Wau", "Yuran", "Zaman", "Zuriah",
        "Abadi", "Benar", "Cekatan", "Dermawan", "Elok", "Fikir", "Garang", "Harum"
    )

    // 1 and 0 excluded; I, l and O excluded to eliminate look-alike confusion.
    private const val RANDOM_ALPHABET =
        "abcdefghjkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789!@#\$%&*?"
    private const val RANDOM_LENGTH = 16
    private const val DIGITS = "23456789" // 0 and 1 removed
    private const val LOWERCASE = "abcdefghjkmnpqrstuvwxyz" // l removed
    private const val UPPERCASE = "ABCDEFGHJKLMNPQRSTUVWXYZ" // I and O removed

    private val SYMBOLS = listOf('!', '@', '#', '$', '%', '&', '*')

    init {
        require(WORDS.size == 128) { "WORDS must contain exactly 128 entries (7 bits each)" }
        require(WORDS.toSet().size == WORDS.size) { "WORDS must not contain duplicates" }
    }

    fun generate(mode: Mode = Mode.MEMORABLE): String = when (mode) {
        Mode.MEMORABLE -> generateMemorable()
        Mode.RANDOM -> generateRandom()
    }

    /** e.g. "Aman-Kopi-Bunga-8492!@" (~38.6 bits). */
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
        // Guarantee one char from each class in distinct positions so strict
        // sites never reject the password.
        val positions = mutableListOf<Int>()
        while (positions.size < 4) {
            val p = random.nextInt(RANDOM_LENGTH)
            if (p !in positions) positions.add(p)
        }
        chars[positions[0]] = LOWERCASE[random.nextInt(LOWERCASE.length)]
        chars[positions[1]] = UPPERCASE[random.nextInt(UPPERCASE.length)]
        chars[positions[2]] = DIGITS[random.nextInt(DIGITS.length)]
        chars[positions[3]] = SYMBOLS[random.nextInt(SYMBOLS.size)]
        return String(chars)
    }

    /** Spells a password for the 🔊 read-aloud feature: "capital A, m, a, n, dash, ...". */
    fun spellOut(password: String): String = spellOut(password, AppLanguage.EN)

    /** Trilingual read-aloud spelling (EN keeps the original wording for tests). */
    fun spellOut(password: String, language: AppLanguage): String =
        password.map { ch ->
            when (language) {
                AppLanguage.EN -> when {
                    ch.isUpperCase() -> "capital $ch"
                    ch == '-' -> "dash"
                    ch == '!' -> "exclamation"
                    ch == '@' -> "at"
                    ch == '#' -> "hash"
                    ch == '$' -> "dollar"
                    ch == '%' -> "percent"
                    ch == '&' -> "and"
                    ch == '*' -> "star"
                    ch == '?' -> "question mark"
                    else -> ch.toString()
                }
                AppLanguage.ZH -> when {
                    ch.isUpperCase() -> "大写 $ch"
                    ch == '-' -> "横杠"
                    ch == '!' -> "感叹号"
                    ch == '@' -> "艾特"
                    ch == '#' -> "井号"
                    ch == '$' -> "美元符"
                    ch == '%' -> "百分号"
                    ch == '&' -> "和号"
                    ch == '*' -> "星号"
                    ch == '?' -> "问号"
                    else -> ch.toString()
                }
                AppLanguage.BM -> when {
                    ch.isUpperCase() -> "huruf besar $ch"
                    ch == '-' -> "sengkang"
                    ch == '!' -> "tanda seru"
                    ch == '@' -> "et"
                    ch == '#' -> "pagar"
                    ch == '$' -> "dolar"
                    ch == '%' -> "peratus"
                    ch == '&' -> "dan"
                    ch == '*' -> "bintang"
                    ch == '?' -> "tanda soal"
                    else -> ch.toString()
                }
            }
        }.joinToString(", ")
}
