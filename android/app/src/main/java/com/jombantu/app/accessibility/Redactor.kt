package com.jombantu.app.accessibility

/**
 * Pre-LLM privacy redaction for screen text. Everything that leaves the device
 * for guidance/translation passes through [scrub] first so NRIC numbers, TAC/OTP
 * codes and long account/card numbers are masked before they reach the API.
 */
object Redactor {

    /** Malaysian NRIC: YYMMDD-PB-#### (12 digits with valid MM/DD and optional dashes). */
    private val NRIC = Regex("\\b\\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\\d|3[01])-?\\d{2}-?\\d{4}\\b")

    /**
     * A TAC/OTP/PIN keyword followed (within 12 non-digit chars) by a 4-8 digit
     * code, e.g. "Your TAC is 123456" or "Kod pengesahan: 987654".
     */
    private val CODE_AFTER_KEYWORD = Regex(
        "(?i)(?:\\b(?:tac|otp|kod(?:\\s+pengesahan)?|pin)\\b|验证码|驗證碼)([^\\d]{0,12})(\\d{4,8})\\b"
    )

    /** A 4-8 digit code immediately followed by a nearby TAC/OTP keyword. */
    private val CODE_BEFORE_KEYWORD = Regex(
        "(?i)\\b(\\d{4,8})\\b([^\\d]{0,12})(?:\\b(?:tac|otp)\\b|验证码|驗證碼)"
    )

    /**
     * Long account/card style numbers: 9-19 digits possibly separated by spaces
     * or dashes. Short numbers, prices and timestamps stay untouched.
     */
    private val LONG_NUMBER = Regex("\\b(?:\\d[ -]?){9,19}\\b")

    fun scrub(raw: String): String {
        if (raw.isBlank()) return raw
        var out = NRIC.replace(raw, "[IC]")
        out = CODE_AFTER_KEYWORD.replace(out) { m ->
            val digits = m.groupValues[2]
            m.value.dropLast(digits.length) + "••••"
        }
        out = CODE_BEFORE_KEYWORD.replace(out) { m ->
            val digits = m.groupValues[1]
            "••••" + m.value.drop(digits.length)
        }
        out = LONG_NUMBER.replace(out) { m ->
            val digitCount = m.value.count { it.isDigit() }
            if (digitCount >= 9) "[NUM]" else m.value
        }
        return out
    }
}
