package com.jombantu.app

import com.jombantu.app.translation.ScreenTranslator
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM unit tests for the pure-Kotlin accessibility/social-UI noise filter used
 * by one-tap screen translation. Real social content, bills and functional
 * labels must survive; TalkBack boilerplate and pure counters must not.
 */
class TranslationNoiseFilterTest {

    private fun isNoise(text: String): Boolean =
        ScreenTranslator.isUiChromeOrA11yNoise(text)

    @Test
    fun blocksTalkBackAndSocialUiChrome() {
        assertTrue(isNoise("167次心情，查看留下心情的用户"))
        assertTrue(isNoise("赞了 Sih Jan Hong 的评论按钮。点按两次并按住可显示心情栏。"))
        assertTrue(isNoise("踩了 Sih Jan Hong 的评论"))
        assertTrue(isNoise("Calvin Soon 的头像，未读快拍"))
        assertTrue(isNoise("Reply to Sih Jan Hong's comment"))
        assertTrue(
            isNoise(
                "Like Sih Jan Hong's comment button. " +
                    "Double-tap and hold to show the mood bar."
            )
        )
    }

    @Test
    fun blocksPureTimestampsAndSocialCounters() {
        assertTrue(isNoise("33分钟"))
        assertTrue(isNoise("1小时"))
        assertTrue(isNoise("13次分享"))
        assertTrue(isNoise("23次分享"))
        assertTrue(isNoise("5 mins"))
        assertTrue(isNoise("3 likes"))
    }

    @Test
    fun blocksStandaloneSocialChromeWords() {
        assertTrue(isNoise("回复"))
        assertTrue(isNoise("展开"))
        assertTrue(isNoise("更多"))
        assertTrue(isNoise("写评论..."))
    }

    @Test
    fun blocksShortSymbolOnlyStrings() {
        assertTrue(isNoise(""))
        assertTrue(isNoise(" "))
        assertTrue(isNoise("•"))
        assertTrue(isNoise("---"))
    }

    @Test
    fun keepsRealSocialContentAndConversation() {
        assertFalse(isNoise("Which side jam? Sg custom or malaysia?"))
        assertFalse(isNoise("Marsiling mrt可以直接出到JB 吗？路线能教下吗"))
        assertFalse(isNoise("说难听一点，她姐夫的事情根本不关你的事情"))
    }

    @Test
    fun keepsBillsNoticesAndFunctionalLabels() {
        assertFalse(isNoise("Jumlah bil: RM 189.50"))
        assertFalse(isNoise("Hospital Sungai Buloh: temujanji klinik pada 18 Disember, 10:00 pagi."))
        assertFalse(isNoise("Bills / 账单"))
        assertFalse(isNoise("Settings"))
        assertFalse(isNoise("Pay"))
    }

    @Test
    fun detectsCanvasRenderedBookOrImageScreensWithHeaderOnly() {
        val screenH = 3168
        // Novel reader / PDF viewer: only top chapter header and bottom page counter
        // exist in the accessibility tree while the entire page body is Canvas-drawn.
        val novelHeaderOnly = listOf(
            Triple("< 第127章 明天我不管做什么，你都会配合我...", 90, 180),
            Triple("2848/3443", 2980, 3050),
            Triple("19:12", 2980, 3050)
        )
        assertFalse(
            "Header-only Canvas reader screen must trigger full-page Vision translation",
            ScreenTranslator.hasMainBodyAccessibilityText(novelHeaderOnly, screenH)
        )

        // Normal readable Android screen (Settings / SMS / web article) has real text
        // inside the main body band (14%..88%) and must stay on the fast text path.
        val normalArticle = listOf(
            Triple("Chapter 127", 90, 180),
            Triple("Chen Hui was frantically stuffing the script into her bag.", 700, 860),
            Triple("Suddenly a bottle of water appeared in front of her.", 900, 1060)
        )
        assertTrue(
            "Normal screen with readable body nodes must use fast accessibility text path",
            ScreenTranslator.hasMainBodyAccessibilityText(normalArticle, screenH)
        )
    }
}
