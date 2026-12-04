package com.jombantu.app.accessibility

/**
 * Pre-LLM privacy redaction for screen text. Everything that leaves the device
 * for guidance/translation passes through [scrub] first so NRIC numbers, TAC/OTP
 * codes and long account/card numbers are masked before they reach the API.
 */
object Redactor {

    /** Malaysian NRIC: 12 digits with optional xx-xx-xx dashes. */
    private val NRIC = Regex("\\b\\d{6}-?\\d{2}-?\\d{4}\\b")

    /**
     * A TAC/OTP/PIN keyword followed (within 12 non-digit chars) by a 4-8 digit
     * code, e.g. "Your TAC is 123456" or "Kod pengesahan: 987654".
     */
    private val CODE_AFTER_KEYWORD = Regex(
        "(?i)\\b(tac|otp|验证码|驗證碼|kod(?:\\s+pengesahan)?|pin)\\b([^\\d]{0,12})(\\d{4,8})\\b"
    )

    /** A 4-8 digit code immediately preceded by a nearby TAC/OTP keyword. */
    private val CODE_BEFORE_KEYWORD = Regex(
        "(?i)\\b(\\d{4,8})\\b([^\\d]{0,12})(?:\\b(tac|otp|验证码|驗證碼)\\b)"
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
            "${m.groupValues[1]}${m.groupValues[2]}••••"
        }
        out = CODE_BEFORE_KEYWORD.replace(out) { m ->
            "••••${m.groupValues[2]}${m.groupValues[3]}"
        }
        out = LONG_NUMBER.replace(out) { m ->
            val digitCount = m.value.count { it.isDigit() }
            if (digitCount >= 9) "[NUM]" else m.value
        }
        return out
    }
}
