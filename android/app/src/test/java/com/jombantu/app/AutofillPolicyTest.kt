package com.jombantu.app

import com.jombantu.app.accessibility.ElderAccessibilityService
import com.jombantu.app.vault.ElderAutofillService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM unit tests for Autofill identity binding, browser verification,
 * banking domain blocking, and login vs registration form classification.
 */
class AutofillPolicyTest {

    @Test
    fun verifiedBrowsersKeyStrictlyByWebDomainAndFailClosedWhenMissing() {
        assertEquals(
            "web:example.com",
            ElderAutofillService.resolveLookupKey("com.android.chrome", "Example.COM")
        )
        assertEquals(
            "web:portal.gov.my",
            ElderAutofillService.resolveLookupKey("org.mozilla.firefox", "  portal.gov.my  ")
        )
        // Missing domain inside a browser must NEVER fall back to the browser package.
        assertNull(ElderAutofillService.resolveLookupKey("com.android.chrome", null))
        assertNull(ElderAutofillService.resolveLookupKey("com.microsoft.emmx", ""))
        assertNull(ElderAutofillService.resolveLookupKey("com.sec.android.app.sbrowser", "   "))
    }

    @Test
    fun spoofedBrowserSubstringPackageIsNotTreatedAsVerifiedBrowser() {
        // An untrusted app with "browser" or "chrome" in its package name must
        // stay bound strictly to its own package ID, never to a web:<domain> key.
        assertEquals(
            "com.evil.mybrowser",
            ElderAutofillService.resolveLookupKey("com.evil.mybrowser", "facebook.com")
        )
        assertEquals(
            "com.fake.chromehelper",
            ElderAutofillService.resolveLookupKey("com.fake.chromehelper", "google.com")
        )
        assertEquals(
            "com.facebook.katana",
            ElderAutofillService.resolveLookupKey("com.facebook.katana", null)
        )
    }

    @Test
    fun bankingDomainsAreBlockedConsistently() {
        assertTrue(ElderAccessibilityService.isBankingDomain("www.maybank2u.com.my"))
        assertTrue(ElderAccessibilityService.isBankingDomain("cimbclicks.com.my"))
        assertTrue(ElderAccessibilityService.isBankingDomain("s.hlb.com.my"))
        assertFalse(ElderAccessibilityService.isBankingDomain("example.com"))
        assertFalse(ElderAccessibilityService.isBankingDomain(null))
    }

    @Test
    fun registrationClassifierDistinguishesLoginLinksAndChangePasswordForms() {
        // Plain login screen with a "Don't have an account? Sign up" link must
        // NOT be misclassified as registration.
        assertFalse(
            ElderAutofillService.isLikelyRegistrationForm(
                hasNewPasswordHint = false,
                passwordFieldCount = 1,
                allTexts = listOf("Log in", "Email", "Password", "Don't have an account? Sign up")
            )
        )
        assertFalse(
            ElderAutofillService.isLikelyRegistrationForm(
                hasNewPasswordHint = false,
                passwordFieldCount = 1,
                allTexts = listOf("登录", "还没有账号？注册", "忘记密码")
            )
        )
        // Change-password screen with current/old password must NOT be treated
        // as plain registration that overwrites the current password field.
        assertFalse(
            ElderAutofillService.isLikelyRegistrationForm(
                hasNewPasswordHint = false,
                passwordFieldCount = 2,
                allTexts = listOf("Change password", "Current password", "New password")
            )
        )
        // Real sign-up screens: newPassword hint, 2 password fields (password +
        // confirm), or dedicated sign-up heading/CTA without login heading.
        assertTrue(
            ElderAutofillService.isLikelyRegistrationForm(
                hasNewPasswordHint = true,
                passwordFieldCount = 1,
                allTexts = listOf("Sign up")
            )
        )
        assertTrue(
            ElderAutofillService.isLikelyRegistrationForm(
                hasNewPasswordHint = false,
                passwordFieldCount = 2,
                allTexts = listOf("Create account", "Password", "Confirm password")
            )
        )
        assertTrue(
            ElderAutofillService.isLikelyRegistrationForm(
                hasNewPasswordHint = false,
                passwordFieldCount = 1,
                allTexts = listOf("Create Account", "Full Name", "Email", "Password")
            )
        )
        // Multi-step sign-up password screens (e.g. Google Account) show only
        // a single password box with a "Create a strong password" heading.
        assertTrue(
            ElderAutofillService.isLikelyRegistrationForm(
                hasNewPasswordHint = false,
                passwordFieldCount = 1,
                allTexts = listOf("设置安全系数高的密码", "密码", "显示密码", "下一步")
            )
        )
        assertTrue(
            ElderAutofillService.isLikelyRegistrationForm(
                hasNewPasswordHint = false,
                passwordFieldCount = 1,
                allTexts = listOf("Create a strong password", "Password", "Show password", "Next")
            )
        )
        assertTrue(
            ElderAutofillService.isLikelyRegistrationForm(
                hasNewPasswordHint = false,
                passwordFieldCount = 1,
                allTexts = listOf("Cipta kata laluan yang kukuh", "Kata laluan", "Seterusnya")
            )
        )
    }

    @Test
    fun multiDomainExtractionRejectsAmbiguousMixedDomains() {
        assertEquals(
            "example.com",
            ElderAutofillService.resolveSingleConsistentDomain(listOf("example.com", "EXAMPLE.COM", null))
        )
        assertNull(
            ElderAutofillService.resolveSingleConsistentDomain(listOf("example.com", "attacker.org"))
        )
        assertNull(
            ElderAutofillService.resolveSingleConsistentDomain(listOf(null, "  "))
        )
    }

    @Test
    fun autofillSaveRequiresSystemAuthOrRegisteredVaultPin() {
        assertFalse(
            ElderAutofillService.canPersistAutofillSave(
                hasSystemAuth = false,
                hasVaultPin = false
            )
        )
        assertTrue(
            ElderAutofillService.canPersistAutofillSave(
                hasSystemAuth = true,
                hasVaultPin = false
            )
        )
        assertTrue(
            ElderAutofillService.canPersistAutofillSave(
                hasSystemAuth = false,
                hasVaultPin = true
            )
        )
        assertTrue(
            ElderAutofillService.canPersistAutofillSave(
                hasSystemAuth = true,
                hasVaultPin = true
            )
        )
    }

    @Test
    fun generatedPasswordOfferedOnEmptyWebViewButBlockedOnUnmarkedChangePassword() {
        // WebView password box where Chromium stripped <h1> headings and the
        // vault has no saved entry yet MUST offer strong password generation.
        assertTrue(
            ElderAutofillService.shouldOfferGeneratedPassword(
                isRegistration = false,
                isChangePassword = false,
                hasSavedEntries = false,
                hasPasswordFields = true,
                hasNewPasswordHint = false
            )
        )
        // Login screen that ALREADY has saved credentials should NOT clutter with generate.
        assertFalse(
            ElderAutofillService.shouldOfferGeneratedPassword(
                isRegistration = false,
                isChangePassword = false,
                hasSavedEntries = true,
                hasPasswordFields = true,
                hasNewPasswordHint = false
            )
        )
        // Change-password screen without an explicit newPassword hint must NOT offer generate.
        assertFalse(
            ElderAutofillService.shouldOfferGeneratedPassword(
                isRegistration = false,
                isChangePassword = true,
                hasSavedEntries = false,
                hasPasswordFields = true,
                hasNewPasswordHint = false
            )
        )
    }
}
