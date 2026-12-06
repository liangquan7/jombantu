package com.jombantu.app

import com.jombantu.app.accessibility.Redactor
import com.jombantu.app.api.IlmuApiClient
import com.jombantu.app.ui.i18n.AppLanguage
import com.jombantu.app.voice.VoiceHelper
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
    fun scrubFinancialMasksBalancesPhonesAndEmailsWhileKeepingUiButtons() {
        val out = Redactor.scrubFinancial(
            "Baki RM 358.10 • 012-345 6789 • ahma@mail.com • GOfinance • 账单 • RM1,250.00"
        )
        assertFalse("Balance leaked: $out", out.contains("358.10"))
        assertFalse("Balance leaked: $out", out.contains("1,250.00"))
        assertFalse("Phone leaked: $out", out.contains("012-345 6789"))
        assertFalse("Email leaked: $out", out.contains("ahma@mail.com"))
        assertTrue("Expected [RM] marker: $out", out.contains("[RM]"))
        assertTrue("Expected [PHONE] marker: $out", out.contains("[PHONE]"))
        assertTrue("Expected [EMAIL] marker: $out", out.contains("[EMAIL]"))
        assertTrue("UI button lost: $out", out.contains("GOfinance"))
        assertTrue("UI button lost: $out", out.contains("账单"))
    }

    @Test
    fun plainScrubMasksEmails() {
        val out = Redactor.scrub("Email saya ahma@mail.com untuk resit")
        assertTrue("Expected [EMAIL] marker: $out", out.contains("[EMAIL]"))
        assertFalse("Raw email leaked: $out", out.contains("ahma@mail.com"))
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

        // BM same-language filter: plain Malay UI text needs no badge to BM,
        // but English UI text still does.
        assertFalse(IlmuApiClient.needsTranslation("Sila tekan butang seterusnya", AppLanguage.BM))
        assertTrue(IlmuApiClient.needsTranslation("Please tap the next button", AppLanguage.BM))
    }

    @Test
    fun expandedMalayVocabularyTriggersEnTranslation() {
        // Everyday Malaysian bill/hospital/banking/UI phrases must be
        // recognized as Malay so the EN target actually translates them.
        assertTrue(IlmuApiClient.needsTranslation("Caj perkhidmatan", AppLanguage.EN))
        assertTrue(IlmuApiClient.needsTranslation("Temujanji klinik esok", AppLanguage.EN))
        assertTrue(IlmuApiClient.needsTranslation("Jumlah bayaran baki", AppLanguage.EN))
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
        assertNotNull(
            IlmuApiClient.detectLocalScamPatterns(
                listOf("Tahniah! Anda memenangi hadiah wang tunai RM10,000"),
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
        assertNull(
            "Negated BM bank reminder must not false-alarm",
            IlmuApiClient.detectLocalScamPatterns(
                listOf("Jangan sekali-kali kongsi kod TAC anda dengan sesiapa."),
                AppLanguage.BM
            )
        )
        assertNull(
            "Negated EN bank reminder must not false-alarm",
            IlmuApiClient.detectLocalScamPatterns(
                listOf("Don’t ever share your OTP with anyone."),
                AppLanguage.EN
            )
        )
        assertNull(
            "Postal code request must not false-alarm",
            IlmuApiClient.detectLocalScamPatterns(
                listOf("Sila hantar kod pos anda"),
                AppLanguage.BM
            )
        )
        assertNull(
            "Ordinary Bank Negara news must not false-alarm",
            IlmuApiClient.detectLocalScamPatterns(
                listOf("Bank Negara mengumumkan kadar faedah segera"),
                AppLanguage.BM
            )
        )
    }

    @Test
    fun compoundNegationScamBypassIsBlocked() {
        // Scammers prepend a negated clause to smuggle the request past a
        // naive "contains don't" filter: the negation lives in a DIFFERENT
        // clause, so the alert must still fire.
        assertNotNull(
            "Reassurance + request must alert",
            IlmuApiClient.detectLocalScamPatterns(
                listOf("Do not worry, please send me your TAC 123456"),
                AppLanguage.EN
            )
        )
        assertNotNull(
            "Don't tell anyone + just send must alert",
            IlmuApiClient.detectLocalScamPatterns(
                listOf("Don't tell anyone else, just send your OTP 889900"),
                AppLanguage.EN
            )
        )
        assertNotNull(
            "Chinese compound negation must alert",
            IlmuApiClient.detectLocalScamPatterns(
                listOf("不要告诉别人，把验证码发给我"),
                AppLanguage.ZH
            )
        )
    }

    @Test
    fun legitNegatedBankRemindersStillPass() {
        assertNull(
            IlmuApiClient.detectLocalScamPatterns(
                listOf("RM0 Maybank: Your TAC is 654321. Do not share with anyone."),
                AppLanguage.EN
            )
        )
        assertNull(
            IlmuApiClient.detectLocalScamPatterns(
                listOf("Jangan sekali-kali kongsi kod TAC anda dengan sesiapa."),
                AppLanguage.BM
            )
        )
        assertNull(
            "Don't ever share your OTP with anyone. must not false-alarm",
            IlmuApiClient.detectLocalScamPatterns(
                listOf("Don't ever share your OTP with anyone."),
                AppLanguage.EN
            )
        )
        assertNull(
            IlmuApiClient.detectLocalScamPatterns(
                listOf("请勿将验证码告诉任何人"),
                AppLanguage.ZH
            )
        )
    }

    @Test
    fun prizeBaitIsContextAware() {
        // Game victories without money/prize context are harmless.
        assertNull(
            "Game win must not false-alarm",
            IlmuApiClient.detectLocalScamPatterns(
                listOf("You have won the game!"),
                AppLanguage.EN
            )
        )
        assertNull(
            "Level win must not false-alarm",
            IlmuApiClient.detectLocalScamPatterns(
                listOf("You have won level 3"),
                AppLanguage.EN
            )
        )
        // Cash-prize bait must trigger.
        assertNotNull(
            IlmuApiClient.detectLocalScamPatterns(
                listOf("Congratulations you have won RM10,000"),
                AppLanguage.EN
            )
        )
        assertNotNull(
            IlmuApiClient.detectLocalScamPatterns(
                listOf("You have won a cash prize"),
                AppLanguage.EN
            )
        )
        assertNotNull(
            IlmuApiClient.detectLocalScamPatterns(
                listOf("Tahniah! Anda memenangi hadiah wang tunai RM10,000"),
                AppLanguage.BM
            )
        )
        assertNotNull(
            IlmuApiClient.detectLocalScamPatterns(
                listOf("恭喜中奖"),
                AppLanguage.ZH
            )
        )
        assertNotNull(
            "Account suspended bait must trigger",
            IlmuApiClient.detectLocalScamPatterns(
                listOf("Your account has been suspended, verify now"),
                AppLanguage.EN
            )
        )
        assertNotNull(
            IlmuApiClient.detectLocalScamPatterns(
                listOf("akaun anda telah disekat"),
                AppLanguage.BM
            )
        )
        assertNotNull(
            IlmuApiClient.detectLocalScamPatterns(
                listOf("您的账户被冻结"),
                AppLanguage.ZH
            )
        )
    }

    @Test
    fun parcelFeePhishingScamIsDetected() {
        assertNotNull(
            "PosLaju RM1 parcel-fee link scam must trigger",
            IlmuApiClient.detectLocalScamPatterns(
                listOf("POS LAJU: Parcel anda ditahan. Sila bayar RM1.00 di pautan: poslaju-my.online"),
                AppLanguage.BM
            )
        )
        assertNotNull(
            "English parcel held + link must trigger",
            IlmuApiClient.detectLocalScamPatterns(
                listOf("Your parcel is held at customs. Pay RM2 via link: pos-parcel.top"),
                AppLanguage.EN
            )
        )
    }

    @Test
    fun everydayMalayPhrasesNeedEnTranslation() {
        assertTrue(IlmuApiClient.needsTranslation("Selamat pagi", AppLanguage.EN))
        assertTrue(IlmuApiClient.needsTranslation("Terima kasih", AppLanguage.EN))
        assertTrue(IlmuApiClient.needsTranslation("Harga RM 20", AppLanguage.EN))
    }

    @Test
    fun voiceSilenceAndHallucinationFilterRejectsNoiseAndAcceptsRealTasks() {
        // Noise: blank, ASR silence hallucinations, fillers, too-short input.
        assertTrue(VoiceHelper.isLikelySilenceOrIncomplete(""))
        assertTrue(VoiceHelper.isLikelySilenceOrIncomplete("   "))
        assertTrue(VoiceHelper.isLikelySilenceOrIncomplete("谢谢观看"))
        assertTrue(VoiceHelper.isLikelySilenceOrIncomplete("Thank you for watching."))
        assertTrue(VoiceHelper.isLikelySilenceOrIncomplete("嗯"))
        assertTrue(VoiceHelper.isLikelySilenceOrIncomplete("你好"))
        assertTrue(VoiceHelper.isLikelySilenceOrIncomplete("a"))
        assertTrue(VoiceHelper.isLikelySilenceOrIncomplete("ok"))

        // Real tasks must pass through and start guidance.
        assertFalse(VoiceHelper.isLikelySilenceOrIncomplete("帮我缴 TNB 电费"))
        assertFalse(VoiceHelper.isLikelySilenceOrIncomplete("翻译"))
        assertFalse(VoiceHelper.isLikelySilenceOrIncomplete("pay my electricity bill"))
        assertFalse(VoiceHelper.isLikelySilenceOrIncomplete("bantu saya bayar bil"))
    }

    @Test
    fun ttsChunkSplitterPreservesFullLongTextWithinLimit() {
        val longText = buildString {
            repeat(12) { idx ->
                append("Sentence number ${idx + 1} explains how to safely pay your TNB electricity bill without sharing any TAC codes. ")
            }
        }
        val chunks = VoiceHelper.splitIntoTtsChunks(longText, maxChars = 200)
        assertTrue("Expected multiple chunks for long text", chunks.size >= 4)
        chunks.forEach { chunk ->
            assertTrue("Chunk exceeded limit (${chunk.length}): $chunk", chunk.length <= 200)
        }
        val rejoined = chunks.joinToString(" ")
        assertTrue("Last sentence dropped in chunking", rejoined.contains("Sentence number 12"))
    }
}
