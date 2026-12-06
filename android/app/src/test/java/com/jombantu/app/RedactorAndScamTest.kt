package com.jombantu.app

import com.jombantu.app.accessibility.ElderAccessibilityService
import com.jombantu.app.accessibility.Redactor
import com.jombantu.app.api.IlmuApiClient
import com.jombantu.app.guidance.GuidanceController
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

    @Test
    fun sensitivePromptDetectionAllowsNormalEwalletDashboardsAndBlocksRealPinScreens() {
        // Normal Maybank MAE / Touch 'n Go eWallet home & settings pages must NOT false-pause.
        assertFalse(
            "MAE home screen with Secure2u shortcut tile must not false-pause",
            ElderAccessibilityService.isSensitiveScreenNodes(
                listOf("Maybank MAE", "Scan & Pay", "Transfer", "Secure2u", "Pay Bills", "Reload"),
                hasPinKeypad = false
            )
        )
        assertFalse(
            "TNG eWallet home or settings mentioning 6-digit / Kata Laluan / 支付密码 must not false-pause",
            ElderAccessibilityService.isSensitiveScreenNodes(
                listOf(
                    "Touch 'n Go eWallet", "Scan", "Pay", "Transfer", "Bills",
                    "Protected by 6-digit PIN", "Tukar Kata Laluan", "修改支付密码"
                ),
                hasPinKeypad = false
            )
        )
        assertFalse(
            "Calculator or phone dialer keypad without PIN/password label must not pause",
            ElderAccessibilityService.isSensitiveScreenNodes(
                listOf("Phone", "Call", "1", "2", "3", "4", "5", "6", "7", "8", "9", "0"),
                hasPinKeypad = true
            )
        )

        // Real active PIN, password, and Secure2u approval prompts MUST pause.
        assertTrue(
            "Explicit Enter 6-digit PIN prompt must pause",
            ElderAccessibilityService.isSensitiveScreenNodes(
                listOf("Enter your 6-digit PIN", "Forgot PIN?"),
                hasPinKeypad = false
            )
        )
        assertTrue(
            "Malay PIN prompt must pause",
            ElderAccessibilityService.isSensitiveScreenNodes(
                listOf("Masukkan PIN 6-digit anda"),
                hasPinKeypad = false
            )
        )
        assertTrue(
            "Chinese payment password prompt must pause",
            ElderAccessibilityService.isSensitiveScreenNodes(
                listOf("请输入支付密码"),
                hasPinKeypad = false
            )
        )
        assertTrue(
            "Secure2u approval sheet must pause",
            ElderAccessibilityService.isSensitiveScreenNodes(
                listOf("Secure2u Approval", "Approve Secure2u", "Reject"),
                hasPinKeypad = false
            )
        )
        assertTrue(
            "Short PIN header paired with 0..9 numeric keypad must pause",
            ElderAccessibilityService.isSensitiveScreenNodes(
                listOf("6-digit PIN", "1", "2", "3", "4", "5", "6", "7", "8", "9", "0"),
                hasPinKeypad = true
            )
        )
    }

    @Test
    fun transientScreenshotAndRecorderOverlaysAreIgnored() {
        assertTrue(ElderAccessibilityService.isTransientSystemOverlayPackage("com.oplus.screenshot"))
        assertTrue(ElderAccessibilityService.isTransientSystemOverlayPackage("com.oplus.screenrecorder"))
        assertTrue(ElderAccessibilityService.isTransientSystemOverlayPackage("com.samsung.android.app.smartcapture"))
        assertTrue(ElderAccessibilityService.isTransientSystemOverlayPackage("com.miui.screenshot"))
        assertTrue(ElderAccessibilityService.isTransientSystemOverlayPackage("com.android.systemui"))
        assertFalse(ElderAccessibilityService.isTransientSystemOverlayPackage("my.com.tngdigital.ewallet"))
        assertFalse(ElderAccessibilityService.isTransientSystemOverlayPackage("com.whatsapp"))
    }

    @Test
    fun structuralScreenDiffIgnoresAdCarouselsAndDetectsRealTabSwitches() {
        val tngHome = setOf(
            "规划旅行", "总资产", "充值", "GOfinance", "Near Me", "账单", "交通",
            "增长财富", "只需RM10起", "BUDI MADANI", "GOrewards", "2,788分",
            "Claim all your Year-End Deals", "Learn More", "推荐服务",
            "首页", "转账", "活动", "我的"
        )
        // Rotating search placeholder + rotating promo banner changes only 2 of 19 labels.
        val tngHomeBannerRotated = tngHome - setOf("规划旅行", "Claim all your Year-End Deals") +
            setOf("买电影票", "Cashback RM5 Promo")
        assertFalse(
            "Rotating ad banner / search ticker must NOT trigger a new guidance step",
            GuidanceController.hasSubstantialScreenChange(tngHome, tngHomeBannerRotated)
        )

        val fbHome = setOf(
            "Facebook", "你在想什么", "快拍", "赞", "评论", "分享", "动态消息",
            "首页", "Reels", "Marketplace", "好友", "通知", "个人主页"
        )
        val fbProfile = setOf(
            "Liangchuan", "221 位好友", "发布快拍", "编辑个人主页", "全部", "照片",
            "总览", "查看全部", "出生于 1997年1月6日", "男性",
            "首页", "Reels", "Marketplace", "好友", "通知", "个人主页"
        )
        assertTrue(
            "Switching Facebook Home -> Profile tab inside one Activity MUST trigger Step 2",
            GuidanceController.hasSubstantialScreenChange(fbHome, fbProfile)
        )
    }

    @Test
    fun clauseStartHandlesMultipleAdversativesAndCommaFreeChineseWithoutCrashing() {
        // Previously threw StringIndexOutOfBoundsException due to double-adding relative offsets.
        val multiAdv = IlmuApiClient.detectLocalScamPatterns(
            listOf("Don't worry, but just please send me your TAC 123456"),
            AppLanguage.EN
        )
        assertNotNull("Multiple adversatives must alert and never throw", multiAdv)
        assertTrue("Expected TAC-specific warning: $multiAdv", multiAdv!!.contains("TAC/OTP"))

        // Previously missed because CJK characters are letters in Kotlin's isLetter().
        val commaFreeZh = IlmuApiClient.detectLocalScamPatterns(
            listOf("不要怕把验证码发给我"),
            AppLanguage.ZH
        )
        assertNotNull("Comma-free Chinese compound negation must alert", commaFreeZh)

        // Legitimate Chinese bank reminder containing "请勿" must NOT be split by "请".
        assertNull(
            "Legitimate '请勿将验证码告诉任何人' must never false-alarm",
            IlmuApiClient.detectLocalScamPatterns(
                listOf("请勿将验证码告诉任何人"),
                AppLanguage.ZH
            )
        )
    }

    @Test
    fun malaysianAidPhishingAndInvestmentScamsAreDetectedWithSpecificWarnings() {
        // Fake STR / MyKasih government-aid phishing link MUST trigger.
        val strFake = IlmuApiClient.detectLocalScamPatterns(
            listOf("Semakan STR & MyKasih RM600: sila klik pautan untuk tuntut di http://str-bantuan-my.xyz"),
            AppLanguage.BM
        )
        assertNotNull("Fake STR link must alert", strFake)
        assertTrue("Expected aid-phishing warning: $strFake", strFake!!.contains("STR/MyKasih"))

        val zhAidFake = IlmuApiClient.detectLocalScamPatterns(
            listOf("马来西亚政府援助金开放领取，请点击 https://bit.ly/aid-claim 登记"),
            AppLanguage.ZH
        )
        assertNotNull("Chinese fake government-aid link must alert", zhAidFake)

        // Official .gov.my government announcement MUST NOT false-alarm.
        assertNull(
            "Official .gov.my STR announcement must not false-alarm",
            IlmuApiClient.detectLocalScamPatterns(
                listOf("Semakan status Sumbangan Tunai Rahmah (STR) di https://bantuantunai.hasil.gov.my"),
                AppLanguage.BM
            )
        )

        // Guaranteed-profit investment / task-brushing scams MUST trigger.
        val zhInvest = IlmuApiClient.detectLocalScamPatterns(
            listOf("内部投资群稳赚不赔，每日返利 15%，兼职刷单轻松日赚500"),
            AppLanguage.ZH
        )
        assertNotNull("Chinese investment/brushing scam must alert", zhInvest)
        assertTrue("Expected investment-specific warning: $zhInvest", zhInvest!!.contains("投资"))

        assertNotNull(
            "English guaranteed-profit scam must alert",
            IlmuApiClient.detectLocalScamPatterns(
                listOf("Join our VIP group for guaranteed daily profit and risk-free return!"),
                AppLanguage.EN
            )
        )
        assertNotNull(
            "BM task-brushing scam must alert",
            IlmuApiClient.detectLocalScamPatterns(
                listOf("Tawaran kerja sambilan like video, pelaburan pulangan lumayan setiap hari"),
                AppLanguage.BM
            )
        )

        // PosLaju warning should specifically identify parcel phishing.
        val parcelWarn = IlmuApiClient.detectLocalScamPatterns(
            listOf("POS LAJU: Parcel anda ditahan. Sila bayar RM1.00 di pautan poslaju-my.online"),
            AppLanguage.ZH
        )
        assertNotNull(parcelWarn)
        assertTrue("Expected PosLaju-specific warning: $parcelWarn", parcelWarn!!.contains("快递"))
    }

    @Test
    fun redactorPreservesIsoTimestampsAndMalaysianPostcodes() {
        val ts = Redactor.scrub("Receipt 2026-12-05 10:30 RM 45.00")
        assertTrue("ISO timestamp was corrupted: $ts", ts.contains("2026-12-05 10:30"))

        val postcode = Redactor.scrub("Alamat: Kuala Lumpur, kod pos 50450")
        assertTrue("Postcode was wrongly masked as TAC: $postcode", postcode.contains("50450"))

        val realKod = Redactor.scrub("Kod pengesahan anda ialah 987654")
        assertFalse("Real kod pengesahan leaked: $realKod", realKod.contains("987654"))

        val secCode = Redactor.scrub("Your security code is 445566")
        assertFalse("Security code leaked: $secCode", secCode.contains("445566"))
    }

    @Test
    fun macauScamRequiresSameLineProximityAndBankingKeywordsAvoidShortFalsePositives() {
        // Two unrelated posts on a Facebook feed must NOT combine into a Macau scam alert.
        assertNull(
            "Unrelated feed posts mentioning PDRM and frozen must not false-alarm",
            IlmuApiClient.detectLocalScamPatterns(
                listOf("PDRM traffic advisory for Jalan Tun Razak", "Frozen yoghurt 50% off today!"),
                AppLanguage.EN
            )
        )
        // Same-line Macau scam threat MUST still trigger.
        assertNotNull(
            IlmuApiClient.detectLocalScamPatterns(
                listOf("PDRM issued an arrest warrant for your account"),
                AppLanguage.EN
            )
        )
        // Verification/security code requests must trigger.
        assertNotNull(
            IlmuApiClient.detectLocalScamPatterns(
                listOf("Please send me your verification code now"),
                AppLanguage.EN
            )
        )
        assertNotNull(
            IlmuApiClient.detectLocalScamPatterns(
                listOf("请把安全码发给我"),
                AppLanguage.ZH
            )
        )

        // Short substrings like "uob"/"hlb"/"rhb" must not block unrelated apps.
        assertFalse(ElderAccessibilityService.isBankingPackage("com.duobao.shopping"))
        assertFalse(ElderAccessibilityService.isBankingPackage("com.phlb.reader"))
        assertTrue(ElderAccessibilityService.isBankingPackage("com.uob.mighty.my"))
        assertTrue(ElderAccessibilityService.isBankingPackage("com.rhbgroup.rhbmobilebanking"))
        assertTrue(ElderAccessibilityService.isBankingPackage("my.com.tngdigital.ewallet"))

        // Affixed Malay banking/notice words must trigger EN translation.
        assertTrue(IlmuApiClient.needsTranslation("Pembayaran semula pinjaman", AppLanguage.EN))
    }

    @Test
    fun postalAddressUpdatePhishingDetectsZhBmEnAndAllowsOfficialTracking() {
        // Traditional Chinese postal address-update phishing SMS (e.g. fake .cc link).
        val tradZh = IlmuApiClient.detectLocalScamPatterns(
            listOf("【中華郵政】您的包裹因地址資訊不全無法投遞，請於24小時內點擊連結更新正確地址並重新安排派送，逾期將退回寄件地：https://tw-post-package.cc/status?id=TW9084"),
            AppLanguage.ZH
        )
        assertNotNull("Traditional Chinese postal phishing must alert", tradZh)

        // English translated version of postal address-update phishing must also alert.
        val enParcel = IlmuApiClient.detectLocalScamPatterns(
            listOf("[Chunghwa Post] Your parcel could not be delivered due to incomplete address information. Click the link within 24 hours to update your address: https://tw-post-package.cc/status?id=TW9084"),
            AppLanguage.EN
        )
        assertNotNull("English parcel address-update phishing must alert", enParcel)

        // Bahasa Melayu PosLaju incomplete-address phishing must alert.
        val bmParcel = IlmuApiClient.detectLocalScamPatterns(
            listOf("PosLaju: Bungkusan anda gagal dihantar kerana alamat tidak lengkap. Kemas kini alamat di pautan poslaju-update.xyz"),
            AppLanguage.BM
        )
        assertNotNull("BM parcel address-update phishing must alert", bmParcel)

        // Official courier notification or normal branch-pickup SMS without link must NOT false-alarm.
        assertNull(
            "Normal delivered parcel tracking must not false-alarm",
            IlmuApiClient.detectLocalScamPatterns(
                listOf("PosLaju: Your parcel has been delivered safely. Track at https://poslaju.com.my/track"),
                AppLanguage.EN
            )
        )
        assertNull(
            "Branch pickup notice without link must not false-alarm",
            IlmuApiClient.detectLocalScamPatterns(
                listOf("PosLaju: Bungkusan anda tidak dapat dihantar. Sila ambil di pejabat pos berdekatan."),
                AppLanguage.BM
            )
        )
    }
}
