package com.jombantu.app

import com.jombantu.app.vault.PasswordGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PasswordGeneratorTest {

    private val ambiguous = setOf('O', '0', 'l', '1', 'I')
    private val symbols = setOf('!', '@', '#', '$', '%', '&', '*', '?')

    @Test
    fun randomModeCoversAllFourClassesAndNoAmbiguousChars() {
        repeat(100) {
            val pw = PasswordGenerator.generate(PasswordGenerator.Mode.RANDOM)
            assertEquals("Expected 16-char random password: $pw", 16, pw.length)
            assertTrue("Missing lowercase in $pw", pw.any { it in 'a'..'z' })
            assertTrue("Missing uppercase in $pw", pw.any { it in 'A'..'Z' })
            assertTrue("Missing digit in $pw", pw.any { it in '0'..'9' })
            assertTrue("Missing symbol in $pw", pw.any { it in symbols })
            assertFalse("Ambiguous char found in $pw", pw.any { it in ambiguous })
        }
    }

    @Test
    fun memorableModeHasExpectedFormatAndNoZeroOrOneDigits() {
        val pattern = Regex("^[A-Za-z]+-[A-Za-z]+-[A-Za-z]+-[2-9]{4}[!@#\$%&*]{2}$")
        repeat(50) {
            val pw = PasswordGenerator.generate(PasswordGenerator.Mode.MEMORABLE)
            assertTrue("Unexpected memorable format: $pw", pattern.matches(pw))
            val parts = pw.split("-")
            assertEquals(4, parts.size)
            // Three distinct words
            assertEquals(3, parts.take(3).toSet().size)
        }
    }

    @Test
    fun backupPassphraseIsLongAndStrong() {
        repeat(20) {
            val phrase = PasswordGenerator.generateBackupPassphrase()
            assertTrue("Backup passphrase too short: $phrase", phrase.length >= 16)
            assertEquals(5, phrase.split("-").size)
        }
    }

    @Test
    fun spellOutHandlesExtendedSymbols() {
        val spoken = PasswordGenerator.spellOut("\$%&*?")
        assertTrue(spoken.contains("dollar"))
        assertTrue(spoken.contains("percent"))
        assertTrue(spoken.contains("and"))
        assertTrue(spoken.contains("star"))
        assertTrue(spoken.contains("question mark"))
    }
}
