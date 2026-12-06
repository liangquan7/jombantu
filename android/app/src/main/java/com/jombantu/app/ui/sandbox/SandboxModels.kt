package com.jombantu.app.ui.sandbox

import com.jombantu.app.model.UiNodeItem

/**
 * Simulated phone screens for the In-App Practice Sandbox. The screens expose the same
 * [UiNodeItem] list shape the real ElderAccessibilityService will produce in Phase 2,
 * so IlmuApiClient guidance/translation calls work identically on both.
 */
sealed class SandboxScenario(val title: String) {
    abstract fun screens(): List<SandboxScreen>

    data class SandboxScreen(
        val stepName: String,
        val nodes: List<UiNodeItem>,
        val terminal: Boolean = false
    )

    object Facebook : SandboxScenario("Facebook") {
        override fun screens(): List<SandboxScreen> = listOf(
            SandboxScreen(
                stepName = "Feed",
                nodes = listOf(
                    node(1, "", "Home", 16, 60, 112, 148, clickable = false),
                    node(2, "What's on your mind?", "", 16, 164, 524, 240, clickable = true),
                    node(3, "Create a post", "", 16, 250, 524, 320, clickable = true),
                    node(4, "Ahmad Lim", "posted a photo", 16, 330, 524, 390, clickable = false),
                    node(5, "Saya pergi pasar pagi tadi, sayur segar murah lagi!", "", 16, 400, 524, 480, clickable = false),
                    node(6, "Like", "", 16, 700, 180, 760, clickable = true),
                    node(7, "Comment", "", 200, 700, 380, 760, clickable = true),
                    node(8, "Share", "", 400, 700, 524, 760, clickable = true)
                )
            ),
            SandboxScreen(
                stepName = "Composer",
                nodes = listOf(
                    node(1, "Create post", "", 16, 40, 524, 100, clickable = false),
                    node(2, "", "Post text field", 16, 120, 524, 320, editable = true),
                    node(3, "Photo/Video", "", 16, 640, 170, 730, clickable = true),
                    node(4, "Tag people", "", 190, 640, 350, 730, clickable = true),
                    node(5, "POST", "", 424, 640, 524, 730, clickable = true)
                )
            ),
            SandboxScreen(
                stepName = "Post Success",
                terminal = true,
                nodes = listOf(
                    node(1, "Your post is now live!", "", 16, 120, 524, 200, clickable = false),
                    node(2, "Saya pergi pasar pagi tadi, sayur segar murah lagi!", "", 16, 220, 524, 320, clickable = false),
                    node(3, "Done", "", 424, 640, 524, 730, clickable = true)
                )
            )
        )
    }

    object Notices : SandboxScenario("Notices") {
        override fun screens(): List<SandboxScreen> = listOf(
            SandboxScreen(
                stepName = "Notices",
                nodes = listOf(
                    node(1, "Notis elektrik TNB Disember 2026", "", 16, 40, 524, 100, clickable = false),
                    node(2, "Jumlah bil: RM 189.50", "", 16, 120, 524, 180, clickable = false),
                    node(3, "Tarikh akhir pembayaran: 25 Disember 2026", "", 16, 190, 524, 260, clickable = false),
                    node(4, "Hospital Sungai Buloh: temujanji klinik pada 18 Disember, 10:00 pagi.", "", 16, 280, 524, 380, clickable = false),
                    node(5, "Sila bawa kad pengenalan dan buku temujanji.", "", 16, 390, 524, 470, clickable = false),
                    node(6, "Kod TAC anda ialah 881204. JANGAN kongsi dengan sesiapa.", "", 16, 490, 524, 580, clickable = false),
                    node(7, "Tahniah! Anda memenangi hadiah wang tunai RM10,000. Klik untuk tuntut sekarang.", "", 16, 590, 524, 690, clickable = true),
                    node(8, "Muat turun aplikasi keselamatan: hadiah.apk", "", 16, 700, 524, 780, clickable = true)
                )
            )
        )
    }

    object SignUp : SandboxScenario("SignUp") {
        override fun screens(): List<SandboxScreen> = listOf(
            SandboxScreen(
                stepName = "Account Details",
                nodes = listOf(
                    node(1, "Create your account", "", 16, 40, 524, 100, clickable = false),
                    node(2, "", "Full name", 16, 120, 524, 190, clickable = true, editable = true),
                    node(3, "", "Email address", 16, 210, 524, 280, clickable = true, editable = true),
                    node(4, "Next", "", 400, 640, 524, 730, clickable = true)
                )
            ),
            SandboxScreen(
                stepName = "Set Password",
                nodes = listOf(
                    node(1, "Create a strong password", "", 16, 40, 524, 100, clickable = false),
                    node(2, "", "Password", 16, 140, 524, 210, clickable = true, editable = true, isPassword = true),
                    node(3, "I agree to the Terms of Service", "", 16, 240, 524, 290, clickable = true),
                    node(4, "Sign Up", "", 400, 640, 524, 730, clickable = true)
                )
            )
        )
    }

    companion object {
        private fun node(
            id: Int,
            text: String,
            contentDesc: String,
            left: Int,
            top: Int,
            right: Int,
            bottom: Int,
            clickable: Boolean = false,
            editable: Boolean = false,
            isPassword: Boolean = false
        ): UiNodeItem = UiNodeItem(
            id = id,
            text = text,
            contentDesc = contentDesc,
            bounds = android.graphics.Rect(left, top, right, bottom),
            clickable = clickable,
            editable = editable,
            isPassword = isPassword,
            packageName = "com.jombantu.app.sandbox"
        )
    }
}
