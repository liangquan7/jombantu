package com.jombantu.app

import com.jombantu.app.accessibility.Redactor
import com.jombantu.app.api.IlmuApiClient
import com.jombantu.app.ui.i18n.AppLanguage
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RedactorAndScamTest {

    @Test
    fun redactorMasksNricTacAndAccountNumbers() {
        val nric = Redactor.scrub("No. KP: 901231-14-5678")
        assertTrue("Expected [IC] marker: $nric", nric.contains("[IC]"))
        assertFalse("Raw NRIC leaked: $nric", nric.contains("901231"))

        val compactNric = Redactor.scrub("IC 850615085432")
        assertTrue("Expected [IC] marker: $compactNric", compactNric.contains("[IC]"))
        assertFalse("Raw compact NRIC leaked: $compactNric", compactNric.contains("850615085432"))

        val tac = Redactor.scrub("Your TAC is 482910")
        assertFalse("Raw TAC leaked: $tac", tac.contains("482910"))
        assertTrue("Expected mask in: $tac", tac.contains("••••"))

        val zhOtp = Redactor.scrub("您的验证码是 739104")
        assertFalse("Raw Chinese OTP leaked: $zhOtp", zhOtp.contains("739104"))

        val acct = Redactor.scrub("Account 123456789012")
        assertTrue("Expected [NUM] marker: $acct", acct.contains("[NUM]"))
        assertFalse("Raw account leaked: $acct", acct.contains("123456789012"))
    }

    @Test
    fun redactorPreservesPricesAndDates() {
        val bill = Redactor.scrub("Jumlah RM 189.50 sebelum 18 Disember 2026")
        assertTrue("Price corrupted: $bill", bill.contains("189.50"))
        assertTrue("Date corrupted: $bill", bill.contains("18 Disember 2026"))
    }

    @Test
    fun needsTranslationSkipsNoiseAndSameLanguage() {
        assertFalse(IlmuApiClient.needsTranslation("14:30", AppLanguage.ZH))
        assertFalse(IlmuApiClient.needsTranslation("85%", AppLanguage.ZH))
        assertFalse(IlmuApiClient.needsTranslation("设置密码", AppLanguage.ZH))
        assertFalse(IlmuApiClient.needsTranslation("Settings", AppLanguage.EN))
        assertFalse(IlmuApiClient.needsTranslation("Save", AppLanguage.EN))

        assertTrue(IlmuApiClient.needsTranslation("Bayar Sekarang", AppLanguage.ZH))
        assertTrue(IlmuApiClient.needsTranslation("Bayar Sekarang", AppLanguage.EN))
        assertTrue(IlmuApiClient.needsTranslation("What's on your mind?", AppLanguage.ZH))
    }

    @Test
    fun scamDetectorFlagsRealThreatsAndIgnoresLegitBankSms() {
        assertNotNull(
            IlmuApiClient.detectLocalScamPatterns(
                listOf("Please share your TAC 123456 with me"),
                AppLanguage.EN
            )
        )
        assertNotNull(
            IlmuApiClient.detectLocalScamPatterns(
                listOf("请把验证码发给我"),
                AppLanguage.ZH
            )
        )
        assertNotNull(
            IlmuApiClient.detectLocalScamPatterns(
                listOf("Download security_update.apk now"),
                AppLanguage.EN
            )
        )
        assertNotNull(
            IlmuApiClient.detectLocalScamPatterns(
                listOf("您的账户被冻结，请立即转账解冻"),
                AppLanguage.ZH
            )
        )
        assertNotNull(
            IlmuApiClient.detectLocalScamPatterns(
                listOf("PDRM waran tangkap, pindahkan wang segera"),
                AppLanguage.BM
            )
        )

        // Legitimate messages must NOT trigger false alarms!
        assertNull(
            IlmuApiClient.detectLocalScamPatterns(
                listOf("RM0 Maybank: Your TAC is 654321. Do not share with anyone."),
                AppLanguage.EN
            )
        )
        assertNull(
            IlmuApiClient.detectLocalScamPatterns(
                listOf("Contact Support"),
                AppLanguage.EN
            )
        )
    }
}
