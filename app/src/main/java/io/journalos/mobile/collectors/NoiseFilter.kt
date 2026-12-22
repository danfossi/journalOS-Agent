package io.journalos.mobile.collectors

/**
 * Client-side Zero-Junk filter discarding 2FA/OTP codes, telecom/marketing SMS spam,
 * system notifications, and sub-5-second or missed spam calls from unknown numbers
 * before queuing or transmitting over the network.
 */
object NoiseFilter {

    private val AUTOMATED_SENDERS = setOf(
        "vodafone", "tim", "windtre", "iliad", "fastweb", "verymobile", "homobile",
        "kena", "posteinfo", "poste", "nexi", "findomestic", "agos", "compass",
        "brt", "gls", "dhl", "sda", "ups", "fedex", "amazon", "noreply", "infosms",
        "verify", "authmsg", "190", "159", "119", "404", "40916", "4033",
    )

    private val OTP_REGEX = Regex(
        """(^<#>|\b(otp|2fa|codice\s+(di\s+)?(verifica|sicurezza|accesso|conferma|autenticazione)|il\s+tuo\s+codice(\s+[a-z0-9]+){0,2}\s*(:|è|e')\s*\d{4,8}|verification\s+code|security\s+code|one[- ]time\s+password|pin\s+temporaneo|non\s+condividere\s+(questo\s+)?codice|non\s+condividerlo\s+mai|g-\d{5,8})\b)""",
        RegexOption.IGNORE_CASE,
    )

    private val CARRIER_PROMO_REGEX = Regex(
        """\b(giga\s+residui|rinnovo\s+della\s+tua\s+offerta|traffico\s+insufficiente|ti\s+ho\s+cercato|ho\s+chiamato\s+alle\s+\d{1,2}:\d{2}|per\s+essere\s+sempre\s+raggiungibile|lo\s+sai\s+di\s+tim|chiamami\s+ora|segreteria\s+telefonica|disiscriviti|unsubscribe|pacco\s+in\s+consegna)\b""",
        RegexOption.IGNORE_CASE,
    )

    private val SYSTEM_NOTIF_REGEX = Regex(
        """^(controllo\s+nuovi\s+messaggi.*|checking\s+for\s+new\s+messages.*|backup\s+(dei\s+messaggi\s+)?in\s+corso.*|whatsapp\s+web\s+è\s+attivo.*|chiamata\s+(vocale|video)\s+in\s+corso.*|questo\s+messaggio\s+è\s+stato\s+eliminato|this\s+message\s+was\s+deleted)$""",
        RegexOption.IGNORE_CASE,
    )

    private val RAW_PHONE_REGEX = Regex("""^[+\d\s().-]{3,}$""")
    private val SHORTCODE_REGEX = Regex("""^\d{3,6}$""")

    fun isNoisyMessage(isSms: Boolean, sender: String, body: String): Boolean {
        val cleanBody = body.trim()
        if (cleanBody.isEmpty()) return true
        if (SYSTEM_NOTIF_REGEX.matches(cleanBody)) return true
        if (OTP_REGEX.containsMatchIn(cleanBody)) return true
        if (CARRIER_PROMO_REGEX.containsMatchIn(cleanBody)) return true

        if (isSms) {
            val cleanSender = sender.trim()
            if (SHORTCODE_REGEX.matches(cleanSender)) return true
            val normSender = cleanSender.lowercase().replace(Regex("""[\s._-]+"""), "")
            if (AUTOMATED_SENDERS.any { normSender == it || (it.length >= 4 && normSender.contains(it)) }) {
                return true
            }
        }
        return false
    }

    fun isNoisyCall(contactName: String, direction: String, durationSeconds: Long): Boolean {
        val clean = contactName.trim()
        val isUnknown = clean.isEmpty() ||
            clean.equals("Private Number", ignoreCase = true) ||
            clean.equals("Unknown", ignoreCase = true) ||
            RAW_PHONE_REGEX.matches(clean)

        if (isUnknown && (durationSeconds < 5L || direction == "missed")) {
            return true
        }
        if (direction == "outgoing" && durationSeconds < 3L) {
            return true
        }
        return false
    }
}
