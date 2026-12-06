package com.jombantu.app.accessibility

/**
 * Pre-LLM privacy redaction for screen text AND chat messages. Everything that
 * leaves the device for guidance/translation/chat passes through [scrub] first
 * so NRIC numbers, TAC/OTP codes, email addresses and long account/card numbers
 * are masked before they reach the API.
 */
object Redactor {

    /** Malaysian NRIC: YYMMDD-PB-#### (12 digits with valid MM/DD and optional dashes). */
    private val NRIC = Regex("\\b\\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\\d|3[01])-?\\d{2}-?\\d{4}\\b")

    /**
     * A TAC/OTP/PIN keyword followed (within 12 non-digit chars) by a 4-8 digit
     * code, e.g. "Your TAC is 123456" or "Kod pengesahan: 987654".
     * Bare "kod" alone never matches so "kod pos 50450" stays intact.
     */
    private val CODE_AFTER_KEYWORD = Regex(
        "(?i)(?:\\b(?:tac|otp|kod\\s+(?:tac|otp|pengesahan)|pin|verification\\s+code|security\\s+code|one[- ]time\\s+(?:code|pass(?:word|code))|msos)\\b|验证码|驗證碼|安全码|动态码)([^\\d]{0,12})(\\d{4,8})\\b"
    )

    /** A 4-8 digit code immediately followed by a nearby TAC/OTP keyword. */
    private val CODE_BEFORE_KEYWORD = Regex(
        "(?i)\\b(\\d{4,8})\\b([^\\d]{0,12})(?:\\b(?:tac|otp|kod\\s+(?:tac|otp|pengesahan)|verification\\s+code|security\\s+code|one[- ]time\\s+(?:code|pass(?:word|code))|msos)\\b|验证码|驗證碼|安全码|动态码)"
    )

    /**
     * ISO date (optionally with HH:MM time), e.g. "2026-12-05" or
     * "2026-12-05 10:30" — preserved intact so [LONG_NUMBER] never swallows
     * dates/timestamps into [NUM].
     */
    private val ISO_DATE_OR_TIMESTAMP = Regex(
        "\\b(?:19|20)\\d{2}-(?:0[1-9]|1[0-2])-(?:0[1-9]|[12]\\d|3[01])(?:[ T]\\d{1,2}:\\d{2}(?::\\d{2})?)?\\b"
    )

    /**
     * Long account/card style numbers: 9+ digits (IBAN/reference numbers can
     * exceed 19) possibly separated by spaces or dashes. Short numbers, prices
     * and timestamps stay untouched.
     */
    private val LONG_NUMBER = Regex("\\b(?:\\d[ -]?){9,}\\b")

    /** Currency amounts / balances, e.g. "RM 358.10", "MYR1,250.00", "50.20 RM". */
    private val CURRENCY_PREFIX = Regex(
        "(?i)\\b(?:RM|MYR|USD|SGD)[\\s\\u00A0]*\\d[\\d,]*(?:\\.\\d{1,2})?\\b"
    )

    private val CURRENCY_SUFFIX = Regex(
        "(?i)\\b\\d[\\d,]*(?:\\.\\d{1,2})?[\\s\\u00A0]+(?:RM|MYR)\\b"
    )

    /** Malaysian / international phone numbers, e.g. "012-345 6789", "+60 12-345 6789". */
    private val PHONE = Regex(
        "(?<!\\d)(?:\\+?60|01)[ -]?\\d{1,2}[ -]?\\d{3,4}[ -]?\\d{3,4}(?!\\d)"
    )

    private val EMAIL = Regex("\\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\b")

    fun scrub(raw: String): String {
        if (raw.isBlank()) return raw
        // Email first so later digit-based regexes cannot mangle the address
        // into something that escapes masking.
        var out = EMAIL.replace(raw, "[EMAIL]")
        out = NRIC.replace(out, "[IC]")
        out = CODE_AFTER_KEYWORD.replace(out) { m ->
            val digits = m.groupValues[2]
            m.value.dropLast(digits.length) + "••••"
        }
        out = CODE_BEFORE_KEYWORD.replace(out) { m ->
            val digits = m.groupValues[1]
            "••••" + m.value.drop(digits.length)
        }
        // Protect ISO dates/timestamps (e.g. "2026-12-05 10:30") before masking
        // 9+ digit account/card numbers so timestamps are never turned into [NUM].
        val savedDates = mutableListOf<String>()
        out = ISO_DATE_OR_TIMESTAMP.replace(out) { m ->
            val idx = savedDates.size
            savedDates.add(m.value)
            "\u0000DATE$idx\u0000"
        }
        out = LONG_NUMBER.replace(out) { m ->
            val digitCount = m.value.count { it.isDigit() }
            if (digitCount >= 9) "[NUM]" else m.value
        }
        savedDates.forEachIndexed { idx, original ->
            out = out.replace("\u0000DATE$idx\u0000", original)
        }
        return out
    }

    /**
     * Financial-assist redaction for opted-in banking screens: balances (RM)
     * and phone numbers first, then everything [scrub] masks (emails, NRIC,
     * TAC/OTP codes, long account numbers). UI button labels ("GOfinance",
     * "账单", "Scan", "Transfer") stay readable so guidance can still locate
     * them. Phone/currency run before the generic pass so they get their
     * specific tags instead of the generic [NUM] mask.
     */
    fun scrubFinancial(raw: String): String {
        if (raw.isBlank()) return raw
        var out = CURRENCY_PREFIX.replace(raw, "[RM]")
        out = CURRENCY_SUFFIX.replace(out, "[RM]")
        out = PHONE.replace(out, "[PHONE]")
        return scrub(out)
    }
}
