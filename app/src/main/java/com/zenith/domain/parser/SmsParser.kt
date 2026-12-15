package com.zenith.domain.parser

import com.zenith.domain.model.*
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.abs

object SmsParser {

    // Thread-safe, strict (non-lenient) date formatters using ThreadLocal.
    // Sharing a single SimpleDateFormat across concurrent WorkManager threads corrupts
    // its internal Calendar and produces bogus future dates (e.g. year 2032).
    private fun threadLocalFmt(pattern: String): ThreadLocal<SimpleDateFormat> =
        object : ThreadLocal<SimpleDateFormat>() {
            override fun initialValue(): SimpleDateFormat =
                SimpleDateFormat(pattern, Locale.US).apply { isLenient = false }
        }

    private val fmtDdMmYyyyAmPm = threadLocalFmt("dd/MM/yyyy hh:mm a")
    private val fmtDdMmYyAmPm   = threadLocalFmt("dd/MM/yy hh:mm a")
    private val fmtDdMmYyyy24   = threadLocalFmt("dd/MM/yyyy HH:mm")
    private val fmtDdMmYy24     = threadLocalFmt("dd/MM/yy HH:mm")
    private val fmtDdMmYyyy     = threadLocalFmt("dd/MM/yyyy")
    private val fmtDdMmYy       = threadLocalFmt("dd/MM/yy")
    private val fmtIsoFull      = threadLocalFmt("yyyy-MM-dd HH:mm:ss")
    private val fmtIsoMin       = threadLocalFmt("yyyy-MM-dd HH:mm")
    private val fmtIsoDate      = threadLocalFmt("yyyy-MM-dd")
    private val fmtMonthTime    = threadLocalFmt("dd MMM yyyy hh:mm a")
    private val fmtMonthTime24  = threadLocalFmt("dd MMM yyyy HH:mm")
    private val fmtMonthDate    = threadLocalFmt("dd MMM yyyy")

    // Pre-compiled M-Pesa regexes
    private val rxMpesaStart       = Regex("^([A-Z0-9]{10,12})\\s+Confirmed", RegexOption.IGNORE_CASE)
    private val rxMpesaRef         = Regex("Ref:\\s*([A-Z0-9]{10,12})", RegexOption.IGNORE_CASE)
    private val rxMpesaDate        = Regex("on\\s+(\\d{1,2}[/-]\\d{1,2}[/-]\\d{2,4})\\s+at\\s+(\\d{1,2}:\\d{2}\\s*[AP]M)", RegexOption.IGNORE_CASE)
    private val rxMpesaNewBal      = Regex("New\\s+M-?PESA\\s+balance\\s+is\\s*(?:Kshs?|KES)[.]?\\s*([\\d,]+(?:\\.\\d{1,2})?)", RegexOption.IGNORE_CASE)
    private val rxSafeBalance      = Regex("(?:available\\s+bal(?:ance)?|new\\s+bal(?:ance)?|account\\s+bal(?:ance)?|current\\s+bal(?:ance)?|bal(?:ance)?)\\s*(?:is|:|=)?\\s*(?:KES|Kshs?|USD|EUR|GBP)[.]?\\s*([\\d,]+(?:\\.\\d{1,2})?)", RegexOption.IGNORE_CASE)
    private val rxSafeBalanceNoCur = Regex("(?:available\\s+bal(?:ance)?|new\\s+bal(?:ance)?|account\\s+bal(?:ance)?|bal(?:ance)?)\\s*(?:is|:|=)\\s*([\\d,]+(?:\\.\\d{1,2})?)", RegexOption.IGNORE_CASE)
    private val rxFeeCost          = Regex("(?:Transaction\\s+cost|Txn\\s+cost|Fee|Charge|Charges|Commission|Excise\\s+duty)[,:]?\\s*(?:is\\s*)?(?:Kshs?|KES|USD|EUR)[.]?\\s*([\\d,]+(?:\\.\\d{1,2})?)", RegexOption.IGNORE_CASE)
    private val rxMpesaReceived    = Regex("received\\s+Kshs?[.]?\\s*([\\d,]+\\.?\\d*)\\s+from\\s+(.+?)(?:\\s+\\d{10}|\\s+on)", RegexOption.IGNORE_CASE)
    private val rxMpesaSentAcct    = Regex("Kshs?[.]?\\s*([\\d,]+\\.?\\d*)\\s+sent\\s+to\\s+(.+?)\\s+for\\s+account", RegexOption.IGNORE_CASE)
    private val rxMpesaSent        = Regex("Kshs?[.]?\\s*([\\d,]+\\.?\\d*)\\s+sent\\s+to\\s+(.+?)(?:\\s+\\d{10}|\\s+on)", RegexOption.IGNORE_CASE)
    private val rxMpesaPaid        = Regex("Kshs?[.]?\\s*([\\d,]+\\.?\\d*)\\s+paid\\s+to\\s+(.+?)\\.", RegexOption.IGNORE_CASE)
    private val rxMpesaWithdraw    = Regex("Kshs?[.]?\\s*([\\d,]+\\.?\\d*)\\s+withdrawn\\s+from\\s+(?:agent\\s+)?(.+?)(?:\\s+\\d{10}|\\s+on)", RegexOption.IGNORE_CASE)
    private val rxMpesaDeposit     = Regex("Give\\s+Kshs?[.]?\\s*([\\d,]+\\.?\\d*)\\s+cash\\s+to\\s+(.+?)(?:\\s+on|\\.)", RegexOption.IGNORE_CASE)
    private val rxMpesaAirtime     = Regex("bought\\s+Kshs?[.]?\\s*([\\d,]+\\.?\\d*)\\s+of\\s+airtime", RegexOption.IGNORE_CASE)
    private val rxMpesaReversal    = Regex("Reversal\\s+of\\s+transaction\\s+[A-Z0-9]+\\s+has\\s+been\\s+confirmed.*?Kshs?[.]?\\s*([\\d,]+\\.?\\d*)", RegexOption.IGNORE_CASE)
    private val rxMpesaTransferred = Regex("Kshs?[.]?\\s*([\\d,]+\\.?\\d*)\\s+transferred\\s+(?:from\\s+.+?\\s+)?to\\s+(.+?)(?:\\s+on|\\.)", RegexOption.IGNORE_CASE)

    // Unified bank regexes
    private val rxCurrencyBefore   = Regex("(?:KES|Kshs?|Shs?|USD|EUR|GBP)[.]?\\s*([\\d,]+(?:\\.\\d{1,2})?)", RegexOption.IGNORE_CASE)
    private val rxCurrencyAfter    = Regex("([\\d,]+(?:\\.\\d{1,2})?)\\s*(?:KES|Kshs?|USD|EUR|GBP)\\b", RegexOption.IGNORE_CASE)
    private val rxAmountOf         = Regex("(?:amount|sum|transaction|debit|credit|payment|transfer|deposit|withdrawal)\\s+of\\s+(?:KES|Kshs?|USD|EUR|GBP)?[.]?\\s*([\\d,]+(?:\\.\\d{1,2})?)", RegexOption.IGNORE_CASE)
    private val rxBankRef          = Regex("(?:Transaction\\s+Ref(?:erence)?\\s*(?:ID|No)?|Ref(?:erence)?[.]?\\s*(?:Number|No|ID)?[.]?|Txn\\s*Id|Transaction\\s*Id|Tran\\s*Id|Receipt\\s*(?:No)?)[:.\\s]+([A-Z0-9-]{5,24})", RegexOption.IGNORE_CASE)

    // High-priority real Kenyan bank sentence patterns (I&M Bank, Equity Bank, NBK, Boresha, etc.)
    private val rxImBankToMpesa    = Regex("transfer\\s+of\\s+(?:KES|Kshs?|USD|EUR)[.]?\\s*([\\d,]+(?:\\.\\d{1,2})?)\\s+to\\s+(?:[0-9+]+\\s*-\\s*)?(.+?)\\s+successfully", RegexOption.IGNORE_CASE)
    private val rxEquityCreditedTo = Regex("has\\s+been\\s+credited\\s+to\\s+(?:[0-9+]+\\s+)?([A-Za-z][A-Za-z\\s.'-]{2,45}?)(?:\\.|\\s+Ref|$)", RegexOption.IGNORE_CASE)
    private val rxPaidToWithAcc    = Regex("paid\\s+to\\s+([A-Za-z0-9\\s.&'-]{2,45}?)(?:\\s*,|\\s*\\(Acc|\\s+on\\s+\\d|\\.|\\s+Ref|$)", RegexOption.IGNORE_CASE)
    private val rxReceivedFromAcc  = Regex("received\\s+(?:KES|Kshs?|USD|EUR)[.]?\\s*[\\d,]+(?:\\.\\d{1,2})?\\s+from\\s+(.+?)(?:\\s*-\\s*KES\\s+ACC|\\s+on\\s+\\d|\\.|\\s+Transaction|\\s+Ref|$)", RegexOption.IGNORE_CASE)
    private val rxTxnToReceived    = Regex("transaction\\s+of\\s+(?:KES|Kshs?)[.]?\\s*[\\d,]+(?:\\.\\d{1,2})?\\s+to\\s+(.+?)(?:\\s+Account|\\s+has\\s+been\\s+received)", RegexOption.IGNORE_CASE)
    private val rxDepositedToParty = Regex("has\\s+been\\s+deposited\\s+to\\s+(?!Equity\\s+Account|your\\s+account)([A-Za-z0-9\\s.&'-]{2,45}?)(?:\\s+on\\s+\\d|\\.|\\s+Ref|$)", RegexOption.IGNORE_CASE)

    private val rxInFavorOf        = Regex("in\\s+favou?r\\s+of\\s+(.+?)(?:\\s+Ref|\\s+on\\s+\\d|\\.|,|$)", RegexOption.IGNORE_CASE)
    private val rxDebitParty       = Regex("(?:sent\\s+to|paid\\s+to|transferred\\s+to|payment\\s+to|merchant[:\\s]+|beneficiary[:\\s]+|used\\s+at|purchase\\s+at|\\bto\\b|\\bat\\b)\\s+([A-Za-z0-9\\s,&.'/-]{2,48}?)(?:\\s+for\\s+account|\\s*\\(Acc|\\s+on\\s+\\d|\\s+ref|\\s+bal|\\s+avail|\\s+via|\\s+using|\\s+successfully|\\.|,|$)", RegexOption.IGNORE_CASE)
    private val rxCreditParty      = Regex("(?:received\\s+from|deposited\\s+by|credited\\s+by|transfer\\s+from|\\bfrom\\b|\\bby\\b)\\s+([A-Za-z0-9\\s,&.'/-]{2,48}?)(?:\\s*-\\s*KES\\s+ACC|\\s+on\\s+\\d|\\s+ref|\\s+bal|\\s+avail|\\s+via|\\.|,|$)", RegexOption.IGNORE_CASE)

    private val rxLeadingPhone     = Regex("^(?:\\+?254|0)?[0-9*]{7,13}\\s*[-:]?\\s*")
    private val rxTrailingAccLabel = Regex("\\s*-\\s*(?:KES|USD|EUR)\\s+ACC(?:OUNT)?$", RegexOption.IGNORE_CASE)

    private val rxTrailingPhone    = Regex("\\s+(?:\\+?254|0)?[0-9*]{7,13}$")
    private val rxMultiSpace       = Regex("\\s+")
    private val rxNonAlphaNum      = Regex("[^A-Z0-9]")

    private val rxDmDate           = Regex("(\\d{1,2}[/-]\\d{1,2}[/-]\\d{2,4})\\s*(?:at)?\\s*(\\d{1,2}:\\d{2}(?::\\d{2})?\\s*[AP]M|\\d{1,2}:\\d{2})?", RegexOption.IGNORE_CASE)
    private val rxIsoDate          = Regex("(\\d{4}[/-]\\d{1,2}[/-]\\d{1,2})(?:\\s*(?:at|T)?\\s*(\\d{1,2}:\\d{2}(?::\\d{2})?))?", RegexOption.IGNORE_CASE)
    private val rxWordMonthDate    = Regex("(\\d{1,2})[- ]([A-Za-z]{3,9})[- ](\\d{2,4})\\s*(?:at)?\\s*(\\d{1,2}:\\d{2}\\s*[AP]M|\\d{1,2}:\\d{2})?", RegexOption.IGNORE_CASE)

    // Strong direction markers with priority-ordered matching
    private val rxStrongCredit = Regex(
        "\\b(?:credited|credit\\s+of|credit\\s+alert|deposited|deposit\\s+of|received|incoming|reversal|reversed|refund|refunded|in\\s+favou?r\\s+of|cr\\b)",
        RegexOption.IGNORE_CASE
    )
    private val rxStrongDebit = Regex(
        "\\b(?:debited|debit\\s+of|debit\\s+alert|withdrawn|withdrawal|paid|payment\\s+(?:of|to)|purchase|spent|used\\s+(?:for|at)|charged|deducted|sent\\s+to|you\\s+have\\s+sent|transferred\\s+to|transfer\\s+to|pos\\s+purchase|atm\\s+withdrawal|dr\\b)",
        RegexOption.IGNORE_CASE
    )

    private const val MIN_VALID_EPOCH_MS = 1420070400000L // 2015-01-01 00:00:00 UTC

    private val NON_PARTY_FILLER = setOf(
        "your", "your account", "account", "equity account", "your equity account",
        "the", "bank", "your bank", "your card", "card", "customer", "dear customer"
    )

    /**
     * Source-scoped deterministic transaction ID so an M-Pesa SMS and a Bank SMS
     * sharing the same M-Pesa ref (e.g. UL5HU4HFHV) NEVER collide in SQLite.
     */
    private fun generateId(
        source: TransactionSource,
        reference: String?,
        rawText: String,
        smsTimestamp: Long?
    ): String {
        if (!reference.isNullOrBlank()) {
            val cleanRef = reference.trim().uppercase()
            // Keep bare ref for M-Pesa only if needed, or prefix all sources cleanly
            return "${source.name}-$cleanRef"
        }
        val key = "${source.name}|${smsTimestamp ?: 0L}|${rawText.trim()}"
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        val hex = digest.take(10).joinToString("") { "%02x".format(it) }
        return "${source.name}-SMS-$hex"
    }

    private fun parseAmount(raw: String): Double {
        return raw.replace(",", "").toDoubleOrNull() ?: 0.0
    }

    private fun cleanPartyName(raw: String): String {
        return raw
            .replace(rxLeadingPhone, "")
            .replace(rxTrailingPhone, "")
            .replace(rxTrailingAccLabel, "")
            .replace(rxMultiSpace, " ")
            .trim(' ', '.', ',', ':', '-', ';')
            .ifBlank { raw.replace(rxMultiSpace, " ").trim() }
    }

    /**
     * Identifies the bank / financial provider from the SMS sender ID first (crucial because
     * Kenyan bank SMSes often say "Dear Customer..." without repeating the bank name in the body),
     * falling back to body text only when sender is generic/numeric.
     */
    fun detectSource(text: String, senderAddress: String?): TransactionSource? {
        val rawSender = (senderAddress ?: "").uppercase().trim()
        val normSender = rawSender.replace(rxNonAlphaNum, "")
        val upperText = text.uppercase()

        // 1. Check explicit M-Pesa sender or M-Pesa Confirmed format FIRST
        if (normSender.contains("MPESA") ||
            rxMpesaStart.containsMatchIn(text.trim()) ||
            ((upperText.contains("M-PESA") || upperText.contains("MPESA")) && upperText.contains("CONFIRMED"))
        ) {
            return TransactionSource.MPESA
        }

        // 2. Check normalized SMS sender ID (handles "I&M Bank", "I & M", "IMBANK", "Equity Bank", "247247", etc.)
        val bySender: TransactionSource? = when {
            rawSender.contains("I&M") || rawSender.contains("I & M") ||
                normSender.contains("IMBANK") || normSender.contains("IANDM") ||
                normSender == "IM" || normSender == "OTG" || normSender == "20660" || normSender == "22588" ->
                TransactionSource.IM_BANK
            normSender.contains("EQUITY") || normSender.contains("EQUITEL") ||
                normSender.contains("EAZZY") || normSender == "247247" ->
                TransactionSource.EQUITY
            normSender.contains("KCB") || normSender.contains("VOOMA") || normSender == "22522" ->
                TransactionSource.KCB
            normSender.contains("COOP") || normSender.contains("MCOOP") ->
                TransactionSource.COOP
            normSender.contains("NCBA") || normSender == "LOOP" || normSender == "CBA" ->
                TransactionSource.NCBA
            normSender.contains("ABSA") || normSender.contains("BARCLAYS") ->
                TransactionSource.ABSA
            normSender.contains("STANBIC") || normSender.contains("CFCSTANBIC") ->
                TransactionSource.STANBIC
            normSender.contains("DTB") || normSender.contains("DIAMONDTRUST") ->
                TransactionSource.DTB
            normSender.contains("FAMILY") || normSender.contains("PESAPAP") ->
                TransactionSource.FAMILY_BANK
            normSender.contains("AIRTEL") ->
                TransactionSource.AIRTEL_MONEY
            normSender.contains("STANCHART") || normSender.contains("STANDARDCHARTERED") ||
                normSender.contains("SIDIAN") || normSender.contains("HFGROUP") ||
                normSender.contains("PRIMEBANK") || normSender.contains("GULF") ||
                normSender.contains("KINGDOM") || normSender.contains("BANK") ->
                TransactionSource.OTHER
            else -> null
        }
        if (bySender != null) return bySender

        // 3. Fall back to bank name mentioned in the SMS body
        return when {
            upperText.contains("I&M") || upperText.contains("I & M") ||
                upperText.contains("I AND M") || upperText.contains("IMBANK") -> TransactionSource.IM_BANK
            upperText.contains("EQUITY") || upperText.contains("EQUITEL") || upperText.contains("EAZZY") -> TransactionSource.EQUITY
            upperText.contains("KCB") || upperText.contains("VOOMA") -> TransactionSource.KCB
            upperText.contains("CO-OP BANK") || upperText.contains("MCO-OP") || upperText.contains("COOP BANK") -> TransactionSource.COOP
            upperText.contains("NCBA") -> TransactionSource.NCBA
            upperText.contains("ABSA") -> TransactionSource.ABSA
            upperText.contains("STANBIC") -> TransactionSource.STANBIC
            upperText.contains("DIAMOND TRUST") || Regex("\\bDTB\\b").containsMatchIn(upperText) -> TransactionSource.DTB
            upperText.contains("FAMILY BANK") -> TransactionSource.FAMILY_BANK
            upperText.contains("AIRTEL MONEY") -> TransactionSource.AIRTEL_MONEY
            else -> null
        }
    }

    private fun resolveValidDate(parsed: Date?, fallbackTimestamp: Long?): Date {
        val now = System.currentTimeMillis()
        val maxAllowed = now + 24L * 60 * 60 * 1000

        if (parsed != null && parsed.time in MIN_VALID_EPOCH_MS..maxAllowed) {
            if (fallbackTimestamp != null &&
                fallbackTimestamp in MIN_VALID_EPOCH_MS..maxAllowed &&
                abs(parsed.time - fallbackTimestamp) <= 15L * 60 * 1000
            ) {
                return Date(fallbackTimestamp)
            }
            return parsed
        }
        if (fallbackTimestamp != null && fallbackTimestamp in MIN_VALID_EPOCH_MS..maxAllowed) {
            return Date(fallbackTimestamp)
        }
        return Date()
    }

    private fun parseSlashDate(dateStr: String, timeStr: String?, fallbackTimestamp: Long?): Date {
        val cleanDate = dateStr.trim().replace("-", "/")
        val cleanTime = timeStr?.trim()?.replace(rxMultiSpace, " ")?.uppercase() ?: ""
        val yearPart = cleanDate.substringAfterLast("/", "")
        val isFourDigitYear = yearPart.length == 4

        val parsed: Date? = try {
            when {
                cleanTime.endsWith("AM") || cleanTime.endsWith("PM") -> {
                    val fmt = if (isFourDigitYear) fmtDdMmYyyyAmPm.get() else fmtDdMmYyAmPm.get()
                    fmt?.parse("$cleanDate $cleanTime")
                }
                cleanTime.contains(":") -> {
                    val hhmm = cleanTime.split(":").take(2).joinToString(":")
                    val fmt = if (isFourDigitYear) fmtDdMmYyyy24.get() else fmtDdMmYy24.get()
                    fmt?.parse("$cleanDate $hhmm")
                }
                else -> {
                    val fmt = if (isFourDigitYear) fmtDdMmYyyy.get() else fmtDdMmYy.get()
                    fmt?.parse(cleanDate)
                }
            }
        } catch (e: Exception) {
            null
        }

        return resolveValidDate(parsed, fallbackTimestamp)
    }

    private fun extractFee(text: String): Double {
        return rxFeeCost.find(text)?.groupValues?.get(1)?.let { parseAmount(it) } ?: 0.0
    }

    private fun extractSafeBalance(text: String, isMpesa: Boolean = false): Double? {
        if (isMpesa) {
            rxMpesaNewBal.find(text)?.groupValues?.get(1)?.let { return parseAmount(it) }
        }
        val match = rxSafeBalance.find(text) ?: rxSafeBalanceNoCur.find(text) ?: return null
        val raw = match.groupValues[1]
        // Reject obvious USSD codes or unformatted phone numbers
        if (match.value.contains("*") || match.value.contains("#")) return null
        return parseAmount(raw)
    }

    private fun isNoiseOrNonTransaction(lower: String, senderAddress: String? = null): String? {
        val upperSender = (senderAddress ?: "").uppercase().trim()
        if (upperSender.contains("OFAMOTO") || upperSender.contains("PROMO")) return "Promotional"
        // Ignore personal phone numbers spamming data bundle ads
        if (Regex("^\\+?254\\d{9}$").matches(upperSender) && (lower.contains("bundle") || lower.contains("okoa") || lower.contains("gb "))) {
            return "Promotional"
        }
        return when {
            lower.contains("otp") || lower.contains("one-time") || lower.contains("one time password") ||
                lower.contains("verification code") || lower.contains("security code") ||
                lower.contains("login code") || lower.contains("pin reset") -> "OTP / Security code"
            lower.contains("insufficient") || lower.contains("failed") || lower.contains("unsuccessful") ||
                lower.contains("declined") || lower.contains("rejected") || lower.contains("could not be completed") ||
                lower.contains("unable to process") -> "Failed / Declined"
            lower.contains("promotional") || lower.contains("apply now") ||
                lower.contains("you qualify for") || lower.contains("loan limit is") ||
                lower.contains("are now free") || lower.contains("are free,") || lower.contains("are free.") ||
                lower.contains("pata more") || lower.contains("pata affordable") ||
                lower.contains("save more when you") || lower.contains("night bundle") ||
                lower.contains("valid 3hrs") || lower.contains("valid till midnight") ||
                Regex("=\\s*\\d+\\s*mins", RegexOption.IGNORE_CASE).containsMatchIn(lower) ||
                Regex("mb\\s*@\\s*(?:sh|ksh)", RegexOption.IGNORE_CASE).containsMatchIn(lower) ||
                (lower.contains("offer") && lower.contains("save")) -> "Promotional"
            else -> null
        }
    }

    fun parseSingleSms(text: String, senderAddress: String? = null, smsTimestamp: Long? = null): Transaction? {
        if (text.isBlank()) return null

        val detectedSource = detectSource(text, senderAddress)
        if (detectedSource == TransactionSource.MPESA) {
            return parseMpesa(text, smsTimestamp)
        }

        if (detectedSource != null) {
            return parseBankSms(text, detectedSource, senderAddress, smsTimestamp)
        }

        // Unknown sender and no bank name in body: still parse if it clearly looks like a financial alert
        // (e.g. "Dear Customer, your account was debited KES 1,750.00...")
        val hasCurrency = rxCurrencyBefore.containsMatchIn(text) || rxCurrencyAfter.containsMatchIn(text)
        if (hasCurrency && (rxStrongCredit.containsMatchIn(text) || rxStrongDebit.containsMatchIn(text) ||
                text.contains("transfer", ignoreCase = true) || text.contains("transaction", ignoreCase = true) ||
                text.contains("account", ignoreCase = true))
        ) {
            return parseBankSms(text, TransactionSource.OTHER, senderAddress, smsTimestamp)
        }

        return null
    }

    /**
     * Diagnostic helper: returns a human-readable skip reason if an SMS looks financial
     * (from a known bank sender OR contains a currency + digits) so the user can inspect it on-device.
     */
    fun diagnoseSkippedReason(text: String, senderAddress: String?): String? {
        if (text.isBlank()) return null
        val source = detectSource(text, senderAddress)
        val hasCurrency = rxCurrencyBefore.containsMatchIn(text) || rxCurrencyAfter.containsMatchIn(text)
        if (source == null && !hasCurrency) return null

        val lower = text.lowercase()
        isNoiseOrNonTransaction(lower, senderAddress)?.let { return it }

        if (!hasCurrency && !rxAmountOf.containsMatchIn(text)) return "No amount detected"
        if (!rxStrongCredit.containsMatchIn(text) && !rxStrongDebit.containsMatchIn(text)) {
            return "Unclear credit/debit wording"
        }
        return "Unmatched pattern"
    }

    private fun parseMpesa(text: String, smsTimestamp: Long? = null): Transaction? {
        val confirmRef = rxMpesaStart.find(text.trim())?.groupValues?.get(1)
            ?: rxMpesaRef.find(text)?.groupValues?.get(1)

        val dateMatch = rxMpesaDate.find(text)
        val date = if (dateMatch != null) {
            parseSlashDate(dateMatch.groupValues[1], dateMatch.groupValues[2], smsTimestamp)
        } else {
            resolveValidDate(null, smsTimestamp)
        }

        val balance = extractSafeBalance(text, isMpesa = true)
        val fee = extractFee(text)

        // 1. Received
        rxMpesaReceived.find(text)?.let { m ->
            val amount = parseAmount(m.groupValues[1])
            val rawParty = cleanPartyName(m.groupValues[2])
            val description = "Received from $rawParty"
            return Transaction(
                id = generateId(TransactionSource.MPESA, confirmRef, text, smsTimestamp),
                date = date,
                amount = amount,
                type = TransactionType.CREDIT,
                description = description,
                category = FinanceCategories.categorize(description, TransactionType.CREDIT),
                source = TransactionSource.MPESA,
                rawText = text,
                balance = balance,
                reference = confirmRef,
                fee = fee,
                partyName = rawParty
            )
        }

        // 2. Sent
        (rxMpesaSentAcct.find(text) ?: rxMpesaSent.find(text))?.let { m ->
            val amount = parseAmount(m.groupValues[1])
            val rawParty = cleanPartyName(m.groupValues[2])
            val description = "Sent to $rawParty"
            return Transaction(
                id = generateId(TransactionSource.MPESA, confirmRef, text, smsTimestamp),
                date = date,
                amount = amount,
                type = TransactionType.DEBIT,
                description = description,
                category = FinanceCategories.categorize(description, TransactionType.DEBIT),
                source = TransactionSource.MPESA,
                rawText = text,
                balance = balance,
                reference = confirmRef,
                fee = fee,
                partyName = rawParty
            )
        }

        // 3. Paid (Till/Paybill)
        rxMpesaPaid.find(text)?.let { m ->
            val amount = parseAmount(m.groupValues[1])
            val rawParty = cleanPartyName(m.groupValues[2])
            val description = "Paid to $rawParty"
            return Transaction(
                id = generateId(TransactionSource.MPESA, confirmRef, text, smsTimestamp),
                date = date,
                amount = amount,
                type = TransactionType.DEBIT,
                description = description,
                category = FinanceCategories.categorize(description, TransactionType.DEBIT),
                source = TransactionSource.MPESA,
                rawText = text,
                balance = balance,
                reference = confirmRef,
                fee = fee,
                partyName = rawParty
            )
        }

        // 4. Withdrawal
        rxMpesaWithdraw.find(text)?.let { m ->
            val amount = parseAmount(m.groupValues[1])
            val rawParty = cleanPartyName(m.groupValues[2])
            val description = "Withdrawal from $rawParty"
            return Transaction(
                id = generateId(TransactionSource.MPESA, confirmRef, text, smsTimestamp),
                date = date,
                amount = amount,
                type = TransactionType.DEBIT,
                description = description,
                category = Category.CASH_WITHDRAWAL,
                source = TransactionSource.MPESA,
                rawText = text,
                balance = balance,
                reference = confirmRef,
                fee = fee,
                partyName = rawParty
            )
        }

        // 5. Cash Deposit at Agent
        rxMpesaDeposit.find(text)?.let { m ->
            val amount = parseAmount(m.groupValues[1])
            val rawParty = cleanPartyName(m.groupValues[2])
            val description = "Deposit at $rawParty"
            return Transaction(
                id = generateId(TransactionSource.MPESA, confirmRef, text, smsTimestamp),
                date = date,
                amount = amount,
                type = TransactionType.CREDIT,
                description = description,
                category = Category.TRANSFER,
                source = TransactionSource.MPESA,
                rawText = text,
                balance = balance,
                reference = confirmRef,
                fee = fee,
                partyName = rawParty
            )
        }

        // 6. Airtime
        rxMpesaAirtime.find(text)?.let { m ->
            val amount = parseAmount(m.groupValues[1])
            val description = "Bought Airtime"
            return Transaction(
                id = generateId(TransactionSource.MPESA, confirmRef, text, smsTimestamp),
                date = date,
                amount = amount,
                type = TransactionType.DEBIT,
                description = description,
                category = Category.UTILITIES,
                source = TransactionSource.MPESA,
                rawText = text,
                balance = balance,
                reference = confirmRef,
                fee = fee,
                partyName = "Safaricom"
            )
        }

        // 7. Reversal
        rxMpesaReversal.find(text)?.let { m ->
            val amount = parseAmount(m.groupValues[1])
            return Transaction(
                id = generateId(TransactionSource.MPESA, confirmRef, text, smsTimestamp),
                date = date,
                amount = amount,
                type = TransactionType.CREDIT,
                description = "M-Pesa reversal credited",
                category = Category.TRANSFER,
                source = TransactionSource.MPESA,
                rawText = text,
                balance = balance,
                reference = confirmRef,
                fee = 0.0,
                partyName = "M-Pesa"
            )
        }

        // 8. Transferred (e.g. M-Shwari / KCB M-Pesa / Ziidi)
        rxMpesaTransferred.find(text)?.let { m ->
            val amount = parseAmount(m.groupValues[1])
            val rawParty = cleanPartyName(m.groupValues[2])
            val isIncoming = text.contains("to your M-PESA", ignoreCase = true) ||
                text.contains("to M-PESA account", ignoreCase = true)
            val type = if (isIncoming) TransactionType.CREDIT else TransactionType.DEBIT
            val description = if (isIncoming) "Transferred from $rawParty" else "Transferred to $rawParty"
            return Transaction(
                id = generateId(TransactionSource.MPESA, confirmRef, text, smsTimestamp),
                date = date,
                amount = amount,
                type = type,
                description = description,
                category = FinanceCategories.categorize(description, type),
                source = TransactionSource.MPESA,
                rawText = text,
                balance = balance,
                reference = confirmRef,
                fee = fee,
                partyName = rawParty
            )
        }

        return null
    }

    /**
     * Unified parser for ALL non-M-Pesa Kenyan banks & mobile wallets:
     * Equity, I&M Bank, KCB, Co-op, NCBA/Loop, Absa, Stanbic, DTB, Family Bank, Airtel Money,
     * and generic "Dear Customer..." bank alerts that omit the bank name from the SMS body.
     */
    private fun parseBankSms(
        text: String,
        source: TransactionSource,
        senderAddress: String?,
        smsTimestamp: Long?
    ): Transaction? {
        val lower = text.lowercase()
        if (isNoiseOrNonTransaction(lower, senderAddress) != null) return null

        // Extract balance & fee FIRST so we can strip them before searching for the transaction amount
        val balanceMatch = rxSafeBalance.find(text) ?: rxSafeBalanceNoCur.find(text)
        val balance = extractSafeBalance(text, isMpesa = false)
        val feeMatch = rxFeeCost.find(text)
        val fee = feeMatch?.groupValues?.get(1)?.let { parseAmount(it) } ?: 0.0

        // Strip balance and fee phrases when locating the primary transaction amount
        var amountSearchText = text
        if (balanceMatch != null) amountSearchText = amountSearchText.replace(balanceMatch.value, " ")
        if (feeMatch != null) amountSearchText = amountSearchText.replace(feeMatch.value, " ")

        val imTransferMatch = rxImBankToMpesa.find(text)
        val equityCreditedToMatch = rxEquityCreditedTo.find(text)
        val txnToReceivedMatch = rxTxnToReceived.find(text)
        val depositedToMerchantMatch = rxDepositedToParty.find(text)
        val paidToAccMatch = rxPaidToWithAcc.find(text)
        val receivedFromAccMatch = rxReceivedFromAcc.find(text)

        val amountRaw = imTransferMatch?.groupValues?.get(1)
            ?: rxAmountOf.find(amountSearchText)?.groupValues?.get(1)
            ?: rxCurrencyBefore.find(amountSearchText)?.groupValues?.get(1)
            ?: rxCurrencyAfter.find(amountSearchText)?.groupValues?.get(1)
            ?: return null

        val amount = parseAmount(amountRaw)
        if (amount <= 0.0) return null

        // Determine CREDIT vs DEBIT accurately:
        // 1. Explicit outgoing Kenyan bank patterns FIRST:
        //    - I&M: "Bank to M-PESA transfer of KES 16,100.00 to 0700... - Alex ... successfully processed" -> DEBIT
        //    - Equity: "Your transaction of Kshs. 3000.0 has been credited to 0700... Alex" -> DEBIT (sent OUT of Equity!)
        //    - NBK/Merchant receipt: "Your transaction of Ksh. 50.00 to SAMPLE MERCHANT ... has been received" -> DEBIT
        //    - Boresha receipt: "KES 150.00 has been deposited to ACME CHEMIST" -> DEBIT
        val type: TransactionType = when {
            imTransferMatch != null -> TransactionType.DEBIT
            equityCreditedToMatch != null && !lower.contains("credited to your") -> TransactionType.DEBIT
            txnToReceivedMatch != null -> TransactionType.DEBIT
            depositedToMerchantMatch != null && !lower.contains("in favor of") && !lower.contains("in favour of") -> TransactionType.DEBIT
            else -> {
                val creditMatch = rxStrongCredit.find(text)
                val debitMatch = rxStrongDebit.find(text)
                when {
                    creditMatch != null && debitMatch == null -> TransactionType.CREDIT
                    debitMatch != null && creditMatch == null -> TransactionType.DEBIT
                    creditMatch != null && debitMatch != null -> {
                        if (creditMatch.range.first < debitMatch.range.first) TransactionType.CREDIT
                        else TransactionType.DEBIT
                    }
                    lower.contains("transfer") || lower.contains("transaction") -> {
                        if (lower.contains("from ") && !lower.contains("to ")) TransactionType.CREDIT
                        else if (lower.contains("to ") || lower.contains("at ")) TransactionType.DEBIT
                        else return null
                    }
                    else -> return null
                }
            }
        }

        val reference = rxBankRef.find(text)?.groupValues?.get(1)?.trim()
        val date = extractGenericDate(text, smsTimestamp)

        // Extract counterparty / merchant cleanly (specific bank patterns BEFORE generic "to"/"from")
        val rawParty = (
            imTransferMatch?.groupValues?.get(2)
                ?: equityCreditedToMatch?.groupValues?.get(1)
                ?: txnToReceivedMatch?.groupValues?.get(1)
                ?: depositedToMerchantMatch?.groupValues?.get(1)
                ?: paidToAccMatch?.groupValues?.get(1)
                ?: receivedFromAccMatch?.groupValues?.get(1)
                ?: if (type == TransactionType.CREDIT) {
                    rxInFavorOf.find(text)?.groupValues?.get(1)
                        ?: rxCreditParty.find(text)?.groupValues?.get(1)
                } else {
                    rxDebitParty.find(text)?.groupValues?.get(1)
                }
        )?.let { cleanPartyName(it) }
            ?.takeIf { candidate ->
                candidate.length in 2..45 &&
                    candidate.lowercase() !in NON_PARTY_FILLER &&
                    !candidate.all { it.isDigit() || it == '*' }
            }

        val sourceLabel = when (source) {
            TransactionSource.IM_BANK -> "I&M Bank"
            TransactionSource.EQUITY -> "Equity"
            TransactionSource.KCB -> "KCB"
            TransactionSource.COOP -> "Co-op"
            TransactionSource.NCBA -> "NCBA"
            TransactionSource.ABSA -> "Absa"
            TransactionSource.STANBIC -> "Stanbic"
            TransactionSource.DTB -> "DTB"
            TransactionSource.FAMILY_BANK -> "Family Bank"
            TransactionSource.AIRTEL_MONEY -> "Airtel Money"
            else -> senderAddress?.trim()?.take(20)?.ifBlank { "Bank" } ?: "Bank"
        }

        val description = when {
            rawParty != null && type == TransactionType.DEBIT -> "$sourceLabel: $rawParty"
            rawParty != null -> "$sourceLabel: Received from $rawParty"
            type == TransactionType.DEBIT -> "$sourceLabel: Debit"
            else -> "$sourceLabel: Credit"
        }

        return Transaction(
            id = generateId(source, reference, text, smsTimestamp),
            date = date,
            amount = amount,
            type = type,
            description = description,
            category = FinanceCategories.categorize(description, type),
            source = source,
            rawText = text,
            balance = balance,
            reference = reference,
            fee = fee,
            partyName = rawParty
        )
    }

    private fun extractGenericDate(text: String, fallbackTimestamp: Long? = null): Date {
        // 1. ISO: yyyy-MM-dd or yyyy/MM/dd
        rxIsoDate.find(text)?.let { m ->
            val dStr = m.groupValues[1].replace("/", "-")
            val tStr = m.groupValues[2]
            val parsed = try {
                when {
                    tStr.count { it == ':' } == 2 -> fmtIsoFull.get()?.parse("$dStr $tStr")
                    tStr.contains(":") -> fmtIsoMin.get()?.parse("$dStr $tStr")
                    else -> fmtIsoDate.get()?.parse(dStr)
                }
            } catch (e: Exception) { null }
            if (parsed != null) return resolveValidDate(parsed, fallbackTimestamp)
        }

        // 2. dd/MM/yy or dd/MM/yyyy or dd-MM-yyyy
        rxDmDate.find(text)?.let { m ->
            return parseSlashDate(m.groupValues[1], m.groupValues[2], fallbackTimestamp)
        }

        // 3. 12-May-2025, 12 May 2025, 12-May-25
        rxWordMonthDate.find(text)?.let { m ->
            val yrRaw = m.groupValues[3]
            val yr = if (yrRaw.length == 2) "20$yrRaw" else yrRaw
            val dStr = "${m.groupValues[1]} ${m.groupValues[2].take(3)} $yr"
            val tStr = m.groupValues[4].trim().replace(rxMultiSpace, " ").uppercase()
            val parsed = try {
                when {
                    tStr.endsWith("AM") || tStr.endsWith("PM") -> fmtMonthTime.get()?.parse("$dStr $tStr")
                    tStr.contains(":") -> fmtMonthTime24.get()?.parse("$dStr $tStr")
                    else -> fmtMonthDate.get()?.parse(dStr)
                }
            } catch (e: Exception) { null }
            if (parsed != null) return resolveValidDate(parsed, fallbackTimestamp)
        }

        // 4. Default to carrier SMS timestamp
        return resolveValidDate(null, fallbackTimestamp)
    }
}
