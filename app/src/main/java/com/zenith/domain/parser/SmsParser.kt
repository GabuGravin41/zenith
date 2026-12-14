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
    private val fmtMonthDate    = threadLocalFmt("dd MMM yyyy")

    // Pre-compiled regexes for fast scanning of thousands of SMS messages
    private val rxMpesaStart     = Regex("^([A-Z0-9]{10,12})\\s+Confirmed", RegexOption.IGNORE_CASE)
    private val rxMpesaRef       = Regex("Ref:\\s*([A-Z0-9]{10,12})", RegexOption.IGNORE_CASE)
    private val rxMpesaDate      = Regex("on\\s+(\\d{1,2}/\\d{1,2}/\\d{2,4})\\s+at\\s+(\\d{1,2}:\\d{2}\\s*[AP]M)", RegexOption.IGNORE_CASE)
    private val rxMpesaNewBal    = Regex("New\\s+M-?PESA\\s+balance\\s+is\\s*(?:Ksh|KES)?\\s*([\\d,]+\\.?\\d*)", RegexOption.IGNORE_CASE)
    private val rxGenericBal     = Regex("balance[^\\d]*([\\d,]+\\.?\\d*)", RegexOption.IGNORE_CASE)
    private val rxFeeCost        = Regex("Transaction\\s+cost,?\\s*(?:Ksh|KES)?\\s*([\\d,]+\\.?\\d*)", RegexOption.IGNORE_CASE)
    private val rxFeeAlt         = Regex("(?:Fee|Charge):?\\s*(?:Ksh|KES)?\\s*([\\d,]+\\.?\\d*)", RegexOption.IGNORE_CASE)
    private val rxMpesaReceived  = Regex("received\\s+Ksh\\s*([\\d,]+\\.?\\d*)\\s+from\\s+(.+?)(?:\\s+\\d{10}|\\s+on)", RegexOption.IGNORE_CASE)
    private val rxMpesaSentAcct  = Regex("Ksh\\s*([\\d,]+\\.?\\d*)\\s+sent\\s+to\\s+(.+?)\\s+for\\s+account", RegexOption.IGNORE_CASE)
    private val rxMpesaSent      = Regex("Ksh\\s*([\\d,]+\\.?\\d*)\\s+sent\\s+to\\s+(.+?)(?:\\s+\\d{10}|\\s+on)", RegexOption.IGNORE_CASE)
    private val rxMpesaPaid      = Regex("Ksh\\s*([\\d,]+\\.?\\d*)\\s+paid\\s+to\\s+(.+?)\\.", RegexOption.IGNORE_CASE)
    private val rxMpesaWithdraw  = Regex("Ksh\\s*([\\d,]+\\.?\\d*)\\s+withdrawn\\s+from\\s+(?:agent\\s+)?(.+?)(?:\\s+\\d{10}|\\s+on)", RegexOption.IGNORE_CASE)
    private val rxMpesaTransferred = Regex("Ksh\\s*([\\d,]+\\.?\\d*)\\s+transferred\\s+to\\s+(.+?)\\s+(?:\\d{1,2}/\\d{1,2}/\\d{2,4}|on)", RegexOption.IGNORE_CASE)
    private val rxMpesaReversal = Regex("Reversal\\s+of\\s+transaction\\s+[A-Z0-9]+.*?Ksh\\s*([\\d,]+\\.?\\d*)\\s+is\\s+credited", RegexOption.IGNORE_CASE)
    private val rxMpesaAirtime = Regex("bought\\s+Ksh\\s*([\\d,]+\\.?\\d*)\\s+of\\s+airtime", RegexOption.IGNORE_CASE)
    private val rxTrailingPhone  = Regex("\\s+(?:\\+?254|0)?[0-9*]{7,13}$")
    private val rxMultiSpace     = Regex("\\s+")

    private val rxDmDate         = Regex("(\\d{1,2}[/-]\\d{1,2}[/-]\\d{2,4})\\s*(?:at)?\\s*(\\d{1,2}:\\d{2}(?::\\d{2})?\\s*[AP]M|\\d{1,2}:\\d{2})?", RegexOption.IGNORE_CASE)
    private val rxIsoDate        = Regex("(\\d{4}[/-]\\d{1,2}[/-]\\d{1,2})(?:\\s*(?:at)?\\s*(\\d{1,2}:\\d{2}(?::\\d{2})?))?", RegexOption.IGNORE_CASE)
    private val rxWordMonthDate  = Regex("(\\d{1,2})[- ]([A-Za-z]{3,9})[- ](\\d{2,4})\\s*(?:at)?\\s*(\\d{1,2}:\\d{2}\\s*[AP]M)?", RegexOption.IGNORE_CASE)

    private const val MIN_VALID_EPOCH_MS = 1420070400000L // 2015-01-01 00:00:00 UTC

    /**
     * Generates a deterministic transaction ID so re-scanning the same SMS never inserts duplicates.
     */
    private fun generateId(reference: String?, rawText: String, smsTimestamp: Long?): String {
        if (!reference.isNullOrBlank()) return reference.trim().uppercase()
        val key = "${smsTimestamp ?: 0L}|${rawText.trim()}"
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        val hex = digest.take(10).joinToString("") { "%02x".format(it) }
        return "SMS-$hex"
    }

    private fun parseAmount(raw: String): Double {
        return raw.replace(",", "").toDoubleOrNull() ?: 0.0
    }

    private fun cleanPartyName(raw: String): String {
        return raw
            .replace(rxTrailingPhone, "")
            .replace(rxMultiSpace, " ")
            .trim()
            .ifBlank { raw.replace(rxMultiSpace, " ").trim() }
    }

    /**
     * Validates a parsed date against reality (never in the future, never pre-2015).
     * When the carrier SMS arrival timestamp agrees within 15 minutes, prefer the carrier
     * timestamp because it has exact second/millisecond precision (preserving true order
     * when multiple transactions occur within the same minute).
     */
    private fun resolveValidDate(parsed: Date?, fallbackTimestamp: Long?): Date {
        val now = System.currentTimeMillis()
        val maxAllowed = now + 24L * 60 * 60 * 1000 // +24h tolerance for clock skew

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
        val feeMatch = rxFeeCost.find(text) ?: rxFeeAlt.find(text)
        return feeMatch?.groupValues?.get(1)?.let { parseAmount(it) } ?: 0.0
    }

    fun parseSingleSms(text: String, senderAddress: String? = null, smsTimestamp: Long? = null): Transaction? {
        val upperText = text.uppercase()
        val upperSender = (senderAddress ?: "").uppercase()

        return when {
            // M-Pesa: sender is MPESA, starts with M-Pesa ref code, or is an M-Pesa Confirmed alert.
            // (Avoid grabbing bank SMSes like "I&M Bank transfer to M-PESA"!)
            upperSender.contains("MPESA") ||
                    rxMpesaStart.containsMatchIn(text.trim()) ||
                    ((upperText.contains("M-PESA") || upperText.contains("MPESA")) && upperText.contains("CONFIRMED")) -> {
                parseMpesa(text, smsTimestamp)
            }
            // I&M Bank Kenya (I&M, I & M, IMBANK, OTG)
            upperSender.contains("I&M") || upperSender.contains("I & M") || upperSender.contains("IMBANK") || upperSender == "IANDMBANK" || upperSender == "OTG" ||
                    upperText.contains("I&M") || upperText.contains("I & M") || upperText.contains("I AND M") || upperText.contains("IMBANK") -> {
                parseImBank(text, smsTimestamp) ?: parseGenericFinancialSms(text, senderAddress, smsTimestamp)
            }
            // Equity Bank
            upperSender.contains("EQUITY") || upperSender.contains("EQUITEL") || upperText.contains("EQUITY") || upperText.contains("EQUITEL") -> {
                parseEquity(text, smsTimestamp) ?: parseGenericFinancialSms(text, senderAddress, smsTimestamp)
            }
            // KCB Bank / Vooma
            upperSender.contains("KCB") || upperSender.contains("VOOMA") || upperText.contains("KCB") || upperText.contains("VOOMA") -> {
                parseKcb(text, smsTimestamp)
            }
            // Co-operative Bank / MCo-op Cash
            upperSender.contains("CO-OP") || upperSender.contains("COOP") || upperText.contains("CO-OP BANK") || upperText.contains("MCO-OP") -> {
                parseCoop(text, smsTimestamp)
            }
            // NCBA / LOOP
            upperSender.contains("NCBA") || upperSender.contains("LOOP") || upperText.contains("NCBA") -> {
                parseNcba(text, smsTimestamp)
            }
            // ABSA
            upperSender.contains("ABSA") || upperText.contains("ABSA") -> {
                parseAbsa(text, smsTimestamp)
            }
            // Stanbic
            upperSender.contains("STANBIC") || upperText.contains("STANBIC") -> {
                parseStanbic(text, smsTimestamp)
            }
            // Airtel Money
            upperSender.contains("AIRTEL") || upperText.contains("AIRTEL MONEY") -> {
                parseAirtelMoney(text, smsTimestamp)
            }
            // DTB / Diamond Trust Bank
            upperSender.contains("DTB") || upperText.contains("DIAMOND TRUST") || upperText.contains("DTB") -> {
                parseGenericFinancialSms(text, senderAddress, smsTimestamp)
            }
            // Family Bank
            upperSender.contains("FAMILY") || upperText.contains("FAMILY BANK") -> {
                parseGenericFinancialSms(text, senderAddress, smsTimestamp)
            }
            // Standard Chartered / Stanchart / Sidian / HF
            upperSender.contains("STANCHART") || upperSender.contains("STANDARD CHARTERED") ||
                    upperSender.contains("SIDIAN") || upperSender.contains("HF GROUP") ||
                    upperText.contains("STANDARD CHARTERED") || upperText.contains("STANCHART") ||
                    upperText.contains("SIDIAN") || upperText.contains("HF GROUP") -> {
                parseGenericFinancialSms(text, senderAddress, smsTimestamp)
            }
            // Generic Bank / Financial SMS fallback: sender and bank name are not required
            (upperText.contains("KES") || upperText.contains("KSH") || upperText.contains("USD") || upperText.contains("EUR")) &&
                    (upperText.contains("DEBIT") || upperText.contains("CREDIT") || upperText.contains("TRANSFER") ||
                    upperText.contains("PAYMENT") || upperText.contains("PURCHASE") || upperText.contains("WITHDRAW") ||
                    upperText.contains("DEPOSIT") || upperText.contains("RECEIVED") || upperText.contains("REVERSAL") ||
                    upperText.contains("TRANSACTION") || upperText.contains("ACCOUNT BALANCE") || upperText.contains("AVAILABLE BALANCE")) -> {
                parseGenericFinancialSms(text, senderAddress, smsTimestamp)
            }
            else -> null
        }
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

        val balanceMatch = rxMpesaNewBal.find(text) ?: rxGenericBal.find(text)
        val balance = balanceMatch?.groupValues?.get(1)?.let { parseAmount(it) }
        val fee = extractFee(text)

        // 1. Received
        val receivedMatch = rxMpesaReceived.find(text)
        if (receivedMatch != null) {
            val amount = parseAmount(receivedMatch.groupValues[1])
            val rawParty = cleanPartyName(receivedMatch.groupValues[2])
            val description = "Received from $rawParty"
            return Transaction(
                id = generateId(confirmRef, text, smsTimestamp),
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
        val sentMatch = rxMpesaSentAcct.find(text) ?: rxMpesaSent.find(text)
        if (sentMatch != null) {
            val amount = parseAmount(sentMatch.groupValues[1])
            val rawParty = cleanPartyName(sentMatch.groupValues[2])
            val description = "Sent to $rawParty"
            val initialCategory = FinanceCategories.categorize(description, TransactionType.DEBIT)
            return Transaction(
                id = generateId(confirmRef, text, smsTimestamp),
                date = date,
                amount = amount,
                type = TransactionType.DEBIT,
                description = description,
                category = initialCategory,
                source = TransactionSource.MPESA,
                rawText = text,
                balance = balance,
                reference = confirmRef,
                fee = fee,
                partyName = rawParty
            )
        }

        // 3. Paid (Till/Paybill)
        val paidMatch = rxMpesaPaid.find(text)
        if (paidMatch != null) {
            val amount = parseAmount(paidMatch.groupValues[1])
            val rawParty = cleanPartyName(paidMatch.groupValues[2])
            val description = "Paid to $rawParty"
            return Transaction(
                id = generateId(confirmRef, text, smsTimestamp),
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
        val withdrawalMatch = rxMpesaWithdraw.find(text)
        if (withdrawalMatch != null) {
            val amount = parseAmount(withdrawalMatch.groupValues[1])
            val rawParty = cleanPartyName(withdrawalMatch.groupValues[2])
            val description = "Withdrawal from $rawParty"
            return Transaction(
                id = generateId(confirmRef, text, smsTimestamp),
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

        // 5. Airtime
        val airtimeMatch = rxMpesaAirtime.find(text)
        if (airtimeMatch != null) {
            val amount = parseAmount(airtimeMatch.groupValues[1])
            val description = "Bought Airtime"
            return Transaction(
                id = generateId(confirmRef, text, smsTimestamp),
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

        // 6. Reversal
        val reversalMatch = rxMpesaReversal.find(text)
        if (reversalMatch != null) {
            val amount = parseAmount(reversalMatch.groupValues[1])
            val description = "M-Pesa reversal credited"
            return Transaction(
                id = generateId(confirmRef, text, smsTimestamp),
                date = date,
                amount = amount,
                type = TransactionType.CREDIT,
                description = description,
                category = Category.TRANSFER,
                source = TransactionSource.MPESA,
                rawText = text,
                balance = balance,
                reference = confirmRef,
                fee = 0.0,
                partyName = "M-Pesa"
            )
        }

        // 7. Transferred
        val transferredMatch = rxMpesaTransferred.find(text)
        if (transferredMatch != null) {
            val amount = parseAmount(transferredMatch.groupValues[1])
            val rawParty = cleanPartyName(transferredMatch.groupValues[2])
            val description = "Transferred to $rawParty"
            return Transaction(
                id = generateId(confirmRef, text, smsTimestamp),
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

        return null
    }

    private fun parseEquity(text: String, smsTimestamp: Long? = null): Transaction? {
        val equityDepositMatch = Regex("transaction\\s+of\\s*(?:KES|Ksh)[.]?\\s*([\\d,]+\\.?\\d*)", RegexOption.IGNORE_CASE).find(text)
        if (equityDepositMatch != null && text.contains("deposited", ignoreCase = true)) {
            val amount = parseAmount(equityDepositMatch.groupValues[1])
            val partyMatch = Regex("in\\s+favor\\s+of\\s+(.+?)\\s+Ref(?:erence)?[.]?\\s*(?:Number)?", RegexOption.IGNORE_CASE).find(text)
            val party = cleanPartyName(partyMatch?.groupValues?.get(1) ?: "Equity Account")
            val refMatch = Regex("Ref(?:erence)?[.]?\\s*(?:Number[.]?\\s*)?([A-Z0-9]+)", RegexOption.IGNORE_CASE).find(text)
            val reference = refMatch?.groupValues?.get(1)
            val description = "Equity: Received from $party"
            return Transaction(
                id = generateId(reference, text, smsTimestamp),
                date = extractGenericDate(text, smsTimestamp),
                amount = amount,
                type = TransactionType.CREDIT,
                description = description,
                category = FinanceCategories.categorize(description, TransactionType.CREDIT),
                source = TransactionSource.EQUITY,
                rawText = text,
                balance = null,
                reference = reference,
                fee = extractFee(text),
                partyName = party
            )
        }

        val debitMatch = Regex("(?:debited\\s+(?:with|by)?|debit\\s+of)\\s*(?:KES|Ksh)?\\s*([\\d,]+\\.?\\d*)", RegexOption.IGNORE_CASE).find(text)
            ?: Regex("(?:KES|Ksh)\\s*([\\d,]+\\.?\\d*)\\s+debited", RegexOption.IGNORE_CASE).find(text)
        val creditMatch = Regex("(?:credited\\s+(?:with|by)?|credit\\s+of)\\s*(?:KES|Ksh)?\\s*([\\d,]+\\.?\\d*)", RegexOption.IGNORE_CASE).find(text)
            ?: Regex("(?:KES|Ksh)\\s*([\\d,]+\\.?\\d*)\\s+credited", RegexOption.IGNORE_CASE).find(text)
        val balanceMatch = Regex("(?:available\\s+balance|bal(?:ance)?)\\s*(?:is)?\\s*(?:KES|Ksh)?\\s*([\\d,]+\\.?\\d*)", RegexOption.IGNORE_CASE).find(text)
        val refMatch = Regex("Ref(?:erence)?:?\\s*([A-Z0-9]+)", RegexOption.IGNORE_CASE).find(text)

        val balance = balanceMatch?.groupValues?.get(1)?.let { parseAmount(it) }
        val reference = refMatch?.groupValues?.get(1)
        val date = extractGenericDate(text, smsTimestamp)
        val fee = extractFee(text)

        if (debitMatch != null) {
            val amount = parseAmount(debitMatch.groupValues[1])
            val recipientMatch = Regex("(?:to|at)\\s+([A-Za-z0-9\\s,.-]+?)(?:\\s+on|\\.|\\s+Bal)", RegexOption.IGNORE_CASE).find(text)
            val recipient = cleanPartyName(recipientMatch?.groupValues?.get(1) ?: "Equity Payment")
            val description = "Equity: $recipient"
            return Transaction(
                id = generateId(reference, text, smsTimestamp),
                date = date,
                amount = amount,
                type = TransactionType.DEBIT,
                description = description,
                category = FinanceCategories.categorize(description, TransactionType.DEBIT),
                source = TransactionSource.EQUITY,
                rawText = text,
                balance = balance,
                reference = reference,
                fee = fee,
                partyName = recipient
            )
        }

        if (creditMatch != null) {
            val amount = parseAmount(creditMatch.groupValues[1])
            val senderMatch = Regex("(?:from|by)\\s+([A-Za-z0-9\\s,.-]+?)(?:\\s+on|\\.|\\s+Bal)", RegexOption.IGNORE_CASE).find(text)
            val sender = cleanPartyName(senderMatch?.groupValues?.get(1) ?: "Deposit")
            val description = "Equity: Received from $sender"
            return Transaction(
                id = generateId(reference, text, smsTimestamp),
                date = date,
                amount = amount,
                type = TransactionType.CREDIT,
                description = description,
                category = FinanceCategories.categorize(description, TransactionType.CREDIT),
                source = TransactionSource.EQUITY,
                rawText = text,
                balance = balance,
                reference = reference,
                fee = fee,
                partyName = sender
            )
        }

        return null
    }

    private fun parseKcb(text: String, smsTimestamp: Long? = null): Transaction? {
        val debitMatch = Regex("(?:debited\\s+with|debit\\s+of|withdrawn|transferred)\\s*(?:KES|Ksh)?\\s*([\\d,]+\\.?\\d*)", RegexOption.IGNORE_CASE).find(text)
            ?: Regex("(?:KES|Ksh)\\s*([\\d,]+\\.?\\d*)\\s+(?:debited|spent)", RegexOption.IGNORE_CASE).find(text)
        val creditMatch = Regex("(?:credited\\s+with|credit\\s+of|received)\\s*(?:KES|Ksh)?\\s*([\\d,]+\\.?\\d*)", RegexOption.IGNORE_CASE).find(text)
            ?: Regex("(?:KES|Ksh)\\s*([\\d,]+\\.?\\d*)\\s+credited", RegexOption.IGNORE_CASE).find(text)
        val balanceMatch = Regex("(?:available\\s+bal(?:ance)?|bal(?:ance)?)\\s*(?:is)?\\s*(?:KES|Ksh)?\\s*([\\d,]+\\.?\\d*)", RegexOption.IGNORE_CASE).find(text)
        val refMatch = Regex("(?:Ref(?:erence)?|Txn\\s*Id):?\\s*([A-Z0-9]+)", RegexOption.IGNORE_CASE).find(text)

        val balance = balanceMatch?.groupValues?.get(1)?.let { parseAmount(it) }
        val reference = refMatch?.groupValues?.get(1)
        val date = extractGenericDate(text, smsTimestamp)
        val fee = extractFee(text)

        if (debitMatch != null) {
            val amount = parseAmount(debitMatch.groupValues[1])
            val partyMatch = Regex("(?:to|at)\\s+([A-Za-z0-9\\s,.-]+?)(?:\\s+on|\\.|\\s+Bal)", RegexOption.IGNORE_CASE).find(text)
            val party = cleanPartyName(partyMatch?.groupValues?.get(1) ?: "KCB Outgoing")
            val description = "KCB: $party"
            return Transaction(
                id = generateId(reference, text, smsTimestamp),
                date = date,
                amount = amount,
                type = TransactionType.DEBIT,
                description = description,
                category = FinanceCategories.categorize(description, TransactionType.DEBIT),
                source = TransactionSource.KCB,
                rawText = text,
                balance = balance,
                reference = reference,
                fee = fee,
                partyName = party
            )
        }

        if (creditMatch != null) {
            val amount = parseAmount(creditMatch.groupValues[1])
            val partyMatch = Regex("(?:from|by)\\s+([A-Za-z0-9\\s,.-]+?)(?:\\s+on|\\.|\\s+Bal)", RegexOption.IGNORE_CASE).find(text)
            val party = cleanPartyName(partyMatch?.groupValues?.get(1) ?: "Deposit")
            val description = "KCB: Received from $party"
            return Transaction(
                id = generateId(reference, text, smsTimestamp),
                date = date,
                amount = amount,
                type = TransactionType.CREDIT,
                description = description,
                category = FinanceCategories.categorize(description, TransactionType.CREDIT),
                source = TransactionSource.KCB,
                rawText = text,
                balance = balance,
                reference = reference,
                fee = fee,
                partyName = party
            )
        }

        return null
    }

    private fun parseCoop(text: String, smsTimestamp: Long? = null): Transaction? {
        val debitMatch = Regex("(?:debited\\s+with|debit\\s+of|withdrawn|paid)\\s*(?:KES|Ksh)?\\s*([\\d,]+\\.?\\d*)", RegexOption.IGNORE_CASE).find(text)
            ?: Regex("(?:KES|Ksh)\\s*([\\d,]+\\.?\\d*)\\s+(?:debited|paid)", RegexOption.IGNORE_CASE).find(text)
        val creditMatch = Regex("(?:credited\\s+with|credit\\s+of|received)\\s*(?:KES|Ksh)?\\s*([\\d,]+\\.?\\d*)", RegexOption.IGNORE_CASE).find(text)
        val balanceMatch = Regex("(?:available\\s+balance|bal(?:ance)?)\\s*(?:is)?\\s*(?:KES|Ksh)?\\s*([\\d,]+\\.?\\d*)", RegexOption.IGNORE_CASE).find(text)
        val refMatch = Regex("Ref(?:erence)?:?\\s*([A-Z0-9]+)", RegexOption.IGNORE_CASE).find(text)

        val balance = balanceMatch?.groupValues?.get(1)?.let { parseAmount(it) }
        val reference = refMatch?.groupValues?.get(1)
        val date = extractGenericDate(text, smsTimestamp)
        val fee = extractFee(text)

        if (debitMatch != null) {
            val amount = parseAmount(debitMatch.groupValues[1])
            val partyMatch = Regex("(?:to|at)\\s+([A-Za-z0-9\\s,.-]+?)(?:\\s+on|\\.|\\s+Bal)", RegexOption.IGNORE_CASE).find(text)
            val party = cleanPartyName(partyMatch?.groupValues?.get(1) ?: "Co-op Payment")
            val description = "Co-op: $party"
            return Transaction(
                id = generateId(reference, text, smsTimestamp),
                date = date,
                amount = amount,
                type = TransactionType.DEBIT,
                description = description,
                category = FinanceCategories.categorize(description, TransactionType.DEBIT),
                source = TransactionSource.COOP,
                rawText = text,
                balance = balance,
                reference = reference,
                fee = fee,
                partyName = party
            )
        }

        if (creditMatch != null) {
            val amount = parseAmount(creditMatch.groupValues[1])
            val description = "Co-op: Received funds"
            return Transaction(
                id = generateId(reference, text, smsTimestamp),
                date = date,
                amount = amount,
                type = TransactionType.CREDIT,
                description = description,
                category = FinanceCategories.categorize(description, TransactionType.CREDIT),
                source = TransactionSource.COOP,
                rawText = text,
                balance = balance,
                reference = reference,
                fee = fee,
                partyName = null
            )
        }

        return null
    }

    private fun parseNcba(text: String, smsTimestamp: Long? = null): Transaction? {
        val debitMatch = Regex("(?:debited\\s+with|debit|sent|paid)\\s*(?:KES|Ksh)?\\s*([\\d,]+\\.?\\d*)", RegexOption.IGNORE_CASE).find(text)
        val creditMatch = Regex("(?:credited\\s+with|credit|received)\\s*(?:KES|Ksh)?\\s*([\\d,]+\\.?\\d*)", RegexOption.IGNORE_CASE).find(text)
        val balanceMatch = Regex("(?:balance|bal)\\s*(?:is)?\\s*(?:KES|Ksh)?\\s*([\\d,]+\\.?\\d*)", RegexOption.IGNORE_CASE).find(text)
        val refMatch = Regex("Ref(?:erence)?:?\\s*([A-Z0-9]+)", RegexOption.IGNORE_CASE).find(text)

        val balance = balanceMatch?.groupValues?.get(1)?.let { parseAmount(it) }
        val reference = refMatch?.groupValues?.get(1)
        val date = extractGenericDate(text, smsTimestamp)
        val fee = extractFee(text)

        if (debitMatch != null) {
            val amount = parseAmount(debitMatch.groupValues[1])
            val description = "NCBA: Outgoing Transaction"
            return Transaction(
                id = generateId(reference, text, smsTimestamp),
                date = date,
                amount = amount,
                type = TransactionType.DEBIT,
                description = description,
                category = FinanceCategories.categorize(description, TransactionType.DEBIT),
                source = TransactionSource.NCBA,
                rawText = text,
                balance = balance,
                reference = reference,
                fee = fee,
                partyName = null
            )
        }

        if (creditMatch != null) {
            val amount = parseAmount(creditMatch.groupValues[1])
            val description = "NCBA: Received funds"
            return Transaction(
                id = generateId(reference, text, smsTimestamp),
                date = date,
                amount = amount,
                type = TransactionType.CREDIT,
                description = description,
                category = FinanceCategories.categorize(description, TransactionType.CREDIT),
                source = TransactionSource.NCBA,
                rawText = text,
                balance = balance,
                reference = reference,
                fee = fee,
                partyName = null
            )
        }

        return null
    }

    private fun parseAbsa(text: String, smsTimestamp: Long? = null): Transaction? {
        val amountMatch = Regex("(?:KES|Ksh)\\s*([\\d,]+\\.?\\d*)", RegexOption.IGNORE_CASE).find(text)
        val isDebit = text.contains("debited", ignoreCase = true) || text.contains("purchase", ignoreCase = true) || text.contains("paid", ignoreCase = true)
        val isCredit = text.contains("credited", ignoreCase = true) || text.contains("received", ignoreCase = true)
        val balanceMatch = Regex("bal(?:ance)?\\s*(?:is)?\\s*(?:KES|Ksh)?\\s*([\\d,]+\\.?\\d*)", RegexOption.IGNORE_CASE).find(text)
        val refMatch = Regex("Ref(?:erence)?:?\\s*([A-Z0-9]+)", RegexOption.IGNORE_CASE).find(text)
        val fee = extractFee(text)

        if (amountMatch != null && (isDebit || isCredit)) {
            val amount = parseAmount(amountMatch.groupValues[1])
            val balance = balanceMatch?.groupValues?.get(1)?.let { parseAmount(it) }
            val reference = refMatch?.groupValues?.get(1)
            val type = if (isDebit) TransactionType.DEBIT else TransactionType.CREDIT
            val description = if (isDebit) "Absa: Debit" else "Absa: Credit"
            return Transaction(
                id = generateId(reference, text, smsTimestamp),
                date = extractGenericDate(text, smsTimestamp),
                amount = amount,
                type = type,
                description = description,
                category = FinanceCategories.categorize(description, type),
                source = TransactionSource.ABSA,
                rawText = text,
                balance = balance,
                reference = reference,
                fee = fee,
                partyName = null
            )
        }
        return null
    }

    private fun parseStanbic(text: String, smsTimestamp: Long? = null): Transaction? {
        val amountMatch = Regex("(?:KES|Ksh)\\s*([\\d,]+\\.?\\d*)", RegexOption.IGNORE_CASE).find(text)
        val isDebit = text.contains("debit", ignoreCase = true) || text.contains("paid", ignoreCase = true)
        val isCredit = text.contains("credit", ignoreCase = true) || text.contains("received", ignoreCase = true)
        val fee = extractFee(text)

        if (amountMatch != null && (isDebit || isCredit)) {
            val amount = parseAmount(amountMatch.groupValues[1])
            val type = if (isDebit) TransactionType.DEBIT else TransactionType.CREDIT
            val description = if (isDebit) "Stanbic: Payment" else "Stanbic: Deposit"
            return Transaction(
                id = generateId(null, text, smsTimestamp),
                date = extractGenericDate(text, smsTimestamp),
                amount = amount,
                type = type,
                description = description,
                category = FinanceCategories.categorize(description, type),
                source = TransactionSource.STANBIC,
                rawText = text,
                balance = null,
                reference = null,
                fee = fee,
                partyName = null
            )
        }
        return null
    }

    private fun parseImBank(text: String, smsTimestamp: Long? = null): Transaction? {
        // Ignore OTPs or promotional SMSes with no transaction amount
        if (text.contains("OTP", ignoreCase = true) || text.contains("one-time password", ignoreCase = true)) {
            return null
        }

        val amountMatch = Regex(
            "(?:debited\\s+(?:with|by)?|credited\\s+(?:with|by)?|debit\\s+of|credit\\s+of|transferred|sent|paid|withdrawn|used\\s+for|purchase\\s+of|amount\\s+of)\\s*(?:KES|Ksh|USD|EUR)?\\s*([\\d,]+\\.?\\d*)",
            RegexOption.IGNORE_CASE
        ).find(text)
            ?: Regex("(?:KES|Ksh|USD|EUR)\\s*([\\d,]+\\.?\\d*)", RegexOption.IGNORE_CASE).find(text)
            ?: return null

        val amount = parseAmount(amountMatch.groupValues[1])
        if (amount <= 0.0) return null

        val lower = text.lowercase()
        val isCredit = lower.contains("credited") || lower.contains("credit") || lower.contains("received") ||
                lower.contains("deposited") || lower.contains("deposit") || lower.contains("reversal") ||
                lower.contains("refund") || lower.contains("in favor of") || lower.contains("cr ")
        val isDebit = lower.contains("debited") || lower.contains("debit") || lower.contains("paid") ||
                lower.contains("sent") || lower.contains("withdrawn") || lower.contains("withdrawal") ||
                lower.contains("transferred") || lower.contains("transfer") || lower.contains("purchase") ||
                lower.contains("spent") || lower.contains("used at") || lower.contains("pos") ||
                lower.contains("atm") || lower.contains("dr ")

        if (!isDebit && !isCredit) return null

        val type = if (isCredit && !isDebit) TransactionType.CREDIT else TransactionType.DEBIT
        val balanceMatch = Regex("(?:available\\s+bal(?:ance)?|new\\s+bal(?:ance)?|bal(?:ance)?)\\s*(?:is|:)?\\s*(?:KES|Ksh|USD|EUR)?\\s*([\\d,]+\\.?\\d*)", RegexOption.IGNORE_CASE).find(text)
        val refMatch = Regex("(?:Ref(?:erence)?|Txn\\s*Id|Tran\\s*Id):?\\s*([A-Z0-9-]+)", RegexOption.IGNORE_CASE).find(text)

        val balance = balanceMatch?.groupValues?.get(1)?.let { parseAmount(it) }
        val reference = refMatch?.groupValues?.get(1)
        val date = extractGenericDate(text, smsTimestamp)
        val fee = extractFee(text)

        val partyRegex = if (type == TransactionType.DEBIT) {
            Regex("(?:to|at|merchant|beneficiary)[:\\s]+([A-Za-z0-9\\s,&.'-]+?)(?:\\s+on|\\s+ref|\\s+bal|\\s+avail|\\.|,|$)", RegexOption.IGNORE_CASE)
        } else {
            Regex("(?:from|by)[:\\s]+([A-Za-z0-9\\s,&.'-]+?)(?:\\s+on|\\s+ref|\\s+bal|\\s+avail|\\.|,|$)", RegexOption.IGNORE_CASE)
        }
        val rawParty = partyRegex.find(text)?.groupValues?.get(1)?.let { cleanPartyName(it) }
            ?.takeIf { it.length in 2..45 && !it.equals("your", ignoreCase = true) && !it.equals("account", ignoreCase = true) }

        val description = when {
            rawParty != null && type == TransactionType.DEBIT -> "I&M Bank: $rawParty"
            rawParty != null && type == TransactionType.CREDIT -> "I&M Bank: Received from $rawParty"
            type == TransactionType.DEBIT -> "I&M Bank: Debit"
            else -> "I&M Bank: Credit"
        }

        return Transaction(
            id = generateId(reference, text, smsTimestamp),
            date = date,
            amount = amount,
            type = type,
            description = description,
            category = FinanceCategories.categorize(description, type),
            source = TransactionSource.IM_BANK,
            rawText = text,
            balance = balance,
            reference = reference,
            fee = fee,
            partyName = rawParty
        )
    }

    private fun parseAirtelMoney(text: String, smsTimestamp: Long? = null): Transaction? {
        val amountMatch = Regex("(?:KES|Ksh)\\s*([\\d,]+\\.?\\d*)", RegexOption.IGNORE_CASE).find(text)
            ?: return null
        val amount = parseAmount(amountMatch.groupValues[1])
        if (amount <= 0.0) return null

        val lower = text.lowercase()
        val isCredit = lower.contains("received") || lower.contains("credited") || lower.contains("deposited")
        val isDebit = lower.contains("sent") || lower.contains("paid") || lower.contains("withdrawn") || lower.contains("debited") || lower.contains("bought")
        if (!isDebit && !isCredit) return null

        val type = if (isCredit && !isDebit) TransactionType.CREDIT else TransactionType.DEBIT
        val balanceMatch = Regex("bal(?:ance)?\\s*(?:is|:)?\\s*(?:KES|Ksh)?\\s*([\\d,]+\\.?\\d*)", RegexOption.IGNORE_CASE).find(text)
        val refMatch = Regex("(?:Ref|Txn\\s*ID|TID)[:.\\s]+([A-Z0-9]+)", RegexOption.IGNORE_CASE).find(text)
        val balance = balanceMatch?.groupValues?.get(1)?.let { parseAmount(it) }
        val reference = refMatch?.groupValues?.get(1)
        val fee = extractFee(text)

        val partyRegex = if (type == TransactionType.DEBIT) {
            Regex("(?:to|at)\\s+([A-Za-z0-9\\s,&.'-]+?)(?:\\s+on|\\s+ref|\\.|,|$)", RegexOption.IGNORE_CASE)
        } else {
            Regex("(?:from)\\s+([A-Za-z0-9\\s,&.'-]+?)(?:\\s+on|\\s+ref|\\.|,|$)", RegexOption.IGNORE_CASE)
        }
        val rawParty = partyRegex.find(text)?.groupValues?.get(1)?.let { cleanPartyName(it) }?.takeIf { it.length in 2..45 }
        val description = when {
            rawParty != null && type == TransactionType.DEBIT -> "Airtel Money: $rawParty"
            rawParty != null -> "Airtel Money: Received from $rawParty"
            type == TransactionType.DEBIT -> "Airtel Money: Debit"
            else -> "Airtel Money: Credit"
        }

        return Transaction(
            id = generateId(reference, text, smsTimestamp),
            date = extractGenericDate(text, smsTimestamp),
            amount = amount,
            type = type,
            description = description,
            category = FinanceCategories.categorize(description, type),
            source = TransactionSource.AIRTEL_MONEY,
            rawText = text,
            balance = balance,
            reference = reference,
            fee = fee,
            partyName = rawParty
        )
    }

    private fun parseGenericFinancialSms(text: String, sender: String?, smsTimestamp: Long? = null): Transaction? {
        val lower = text.lowercase()
        if (lower.contains("otp") || lower.contains("one-time password") || lower.contains("insufficient") ||
            lower.contains("failed") || lower.contains("unsuccessful") || lower.contains("promotional") ||
            (lower.contains("offer") && lower.contains("save"))) return null

        val amountMatch = Regex("(?:KES|Ksh|KSH|USD|EUR)[.]?\\s*([\\d,]+\\.?\\d*)", RegexOption.IGNORE_CASE).find(text)
            ?: Regex("(?:amount|sum)\\s+(?:of\\s+)?([\\d,]+\\.?\\d*)", RegexOption.IGNORE_CASE).find(text)
            ?: return null
        val amount = parseAmount(amountMatch.groupValues[1])
        if (amount <= 0.0) return null

        val isCredit = lower.contains("credited") || lower.contains("credit") || lower.contains("received") ||
                lower.contains("deposited") || lower.contains("deposit") || lower.contains("reversal") ||
                lower.contains("refund") || lower.contains("in favor of") || lower.contains("cr ")
        val isDebit = lower.contains("debited") || lower.contains("debit") || lower.contains("paid") ||
                lower.contains("sent") || lower.contains("withdrawn") || lower.contains("withdrawal") ||
                lower.contains("transferred") || lower.contains("transfer") || lower.contains("purchase") ||
                lower.contains("spent") || lower.contains("used at") || lower.contains("pos") ||
                lower.contains("atm") || lower.contains("dr ")
        if (!isDebit && !isCredit) return null

        val type = if (isCredit && !isDebit) TransactionType.CREDIT else TransactionType.DEBIT
        val upperSender = (sender ?: "").uppercase()
        val upperText = text.uppercase()
        val source = when {
            upperSender.contains("I&M") || upperSender.contains("IMBANK") || upperSender == "IANDMBANK" || upperSender == "OTG" || upperText.contains("I&M BANK") -> TransactionSource.IM_BANK
            upperSender.contains("DTB") || upperText.contains("DIAMOND TRUST") || upperText.contains("DTB") -> TransactionSource.DTB
            upperSender.contains("FAMILY") || upperSender.contains("FAMILY BANK") || upperText.contains("FAMILY BANK") -> TransactionSource.FAMILY_BANK
            upperSender.contains("EQUITY") || upperText.contains("EQUITY") -> TransactionSource.EQUITY
            upperSender.contains("KCB") || upperText.contains("KCB") -> TransactionSource.KCB
            upperSender.contains("COOP") || upperText.contains("CO-OP") -> TransactionSource.COOP
            upperSender.contains("NCBA") || upperText.contains("NCBA") -> TransactionSource.NCBA
            upperSender.contains("ABSA") || upperText.contains("ABSA") -> TransactionSource.ABSA
            upperSender.contains("STANBIC") || upperText.contains("STANBIC") -> TransactionSource.STANBIC
            upperSender.contains("AIRTEL") || upperText.contains("AIRTEL MONEY") -> TransactionSource.AIRTEL_MONEY
            else -> TransactionSource.OTHER
        }

        val partyRegex = if (type == TransactionType.DEBIT) {
            Regex("(?:to|at|merchant|beneficiary)[:\\s]+([A-Za-z0-9\\s,&.'-]+?)(?:\\s+on|\\s+ref|\\s+bal|\\s+avail|\\.|,|$)", RegexOption.IGNORE_CASE)
        } else {
            Regex("(?:from|by)[:\\s]+([A-Za-z0-9\\s,&.'-]+?)(?:\\s+on|\\s+ref|\\s+bal|\\s+avail|\\.|,|$)", RegexOption.IGNORE_CASE)
        }
        val rawParty = partyRegex.find(text)?.groupValues?.get(1)?.let { cleanPartyName(it) }
            ?.takeIf { it.length in 2..45 && !it.equals("your", ignoreCase = true) && !it.equals("account", ignoreCase = true) }

        val sourceLabel = when (source) {
            TransactionSource.IM_BANK -> "I&M Bank"
            TransactionSource.DTB -> "DTB"
            TransactionSource.FAMILY_BANK -> "Family Bank"
            TransactionSource.EQUITY -> "Equity"
            TransactionSource.KCB -> "KCB"
            TransactionSource.COOP -> "Co-op"
            TransactionSource.NCBA -> "NCBA"
            TransactionSource.ABSA -> "Absa"
            TransactionSource.STANBIC -> "Stanbic"
            TransactionSource.AIRTEL_MONEY -> "Airtel Money"
            else -> sender?.uppercase()?.take(20)?.ifBlank { "Bank" } ?: "Bank"
        }
        val description = when {
            rawParty != null && type == TransactionType.DEBIT -> "$sourceLabel: $rawParty"
            rawParty != null -> "$sourceLabel: Received from $rawParty"
            type == TransactionType.DEBIT -> "$sourceLabel: Debit"
            else -> "$sourceLabel: Credit"
        }

        val balanceMatch = Regex("(?:available|bal(?:ance)?)\\s*(?:is|:)?\\s*(?:KES|Ksh|USD|EUR)?\\s*([\\d,]+\\.?\\d*)", RegexOption.IGNORE_CASE).find(text)
        val balance = balanceMatch?.groupValues?.get(1)?.let { parseAmount(it) }
        val refMatch = Regex("(?:Ref(?:erence)?|Txn\\s*Id|Transaction\\s*Id|Tran\\s*Id):?\\s*([A-Z0-9-]+)", RegexOption.IGNORE_CASE).find(text)
        val reference = refMatch?.groupValues?.get(1)
        val fee = extractFee(text)

        return Transaction(
            id = generateId(reference, text, smsTimestamp),
            date = extractGenericDate(text, smsTimestamp),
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
        // 1. ISO: yyyy-MM-dd or yyyy/MM/dd (check BEFORE dd/MM/yyyy so 2025-07-12 isn't misread)
        val isoMatch = rxIsoDate.find(text)
        if (isoMatch != null) {
            val dStr = isoMatch.groupValues[1].replace("/", "-")
            val tStr = isoMatch.groupValues[2]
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
        val dmMatch = rxDmDate.find(text)
        if (dmMatch != null) {
            return parseSlashDate(dmMatch.groupValues[1], dmMatch.groupValues[2], fallbackTimestamp)
        }

        // 3. 12-May-2025, 12 May 2025, 12-May-25
        val wordMonthMatch = rxWordMonthDate.find(text)
        if (wordMonthMatch != null) {
            val yrRaw = wordMonthMatch.groupValues[3]
            val yr = if (yrRaw.length == 2) "20$yrRaw" else yrRaw
            val dStr = "${wordMonthMatch.groupValues[1]} ${wordMonthMatch.groupValues[2].take(3)} $yr"
            val tStr = wordMonthMatch.groupValues[4].trim().replace(rxMultiSpace, " ").uppercase()
            val parsed = try {
                if (tStr.isNotEmpty()) fmtMonthTime.get()?.parse("$dStr $tStr")
                else fmtMonthDate.get()?.parse(dStr)
            } catch (e: Exception) { null }
            if (parsed != null) return resolveValidDate(parsed, fallbackTimestamp)
        }

        // 4. Default to carrier SMS timestamp
        return resolveValidDate(null, fallbackTimestamp)
    }
}
