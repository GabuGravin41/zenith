package com.zenith.domain

import com.zenith.data.local.PartyOverrideEntity
import com.zenith.data.local.RepaymentPlanEntity
import com.zenith.data.local.TransactionEntity
import kotlin.math.abs
import kotlin.math.max

enum class PartyRelationshipTag(val label: String, val colorHex: Long) {
    DEBT("Debt / Personal", 0xFF10B981),       // Green / Red based on direction
    SELF_BANK("My Own Bank", 0xFF3B82F6),      // Blue
    SALARY("Salary / Stipend", 0xFF8B5CF6),    // Purple
    GIFT("Gift / Support", 0xFFF59E0B),        // Amber
    SETTLED("Repaid / Settled", 0xFF06B6D4)    // Cyan / Teal
}

data class PartyLedgerSummary(
    val name: String,
    val sent: Double,
    val received: Double,
    val totalFees: Double,
    val cashAdjustment: Double,    // + = cash you gave them, - = cash they gave you
    val net: Double,               // (sent + cashAdjustment) - received, flipped if overridden
    val sentCount: Int,
    val receivedCount: Int,
    val relationshipTag: PartyRelationshipTag,
    val isSelfAccount: Boolean,
    val isFlipped: Boolean,
    val isDismissed: Boolean,
    val transactions: List<TransactionEntity>
)

/**
 * Pure algorithmic party, salary, gift & self-bank ledger engine (zero AI, offline-first).
 */
object PartyLedgerEngine {

    // Genuine self-bank/wallet targets (deliberately excludes merchant tills like "Lipa Na Kcb", "Boresha Sacco", "Cooperative Collection")
    private val SELF_BANK_EXACT_OR_PHRASE = listOf(
        "equity paybill", "equity bank", "equity account", "equitel",
        "i&m bank", "i & m bank", "imbank", "iandmbank",
        "kcb m-pesa", "kcb mpesa", "kcb bank",
        "co-op bank", "coop bank", "mco-op",
        "ncba", "absa bank", "stanbic bank", "dtb bank", "family bank",
        "m-shwari", "mshwari", "fuliza", "ziidi", "mali", "hustler fund",
        "lock savings", "pesalink", "money market"
    )

    private val MERCHANT_TILL_INDICATORS = listOf(
        "lipa na ", "collection", " via ", "chemist", "pharmacy", "supermarket",
        "enterprise", "shop", "stores", "hotel", "cafe", "restaurant", "sacco",
        "malimali", "hardware", "clinic", "hospital", "salon", "barber"
    )

    fun isLikelySelfBank(partyName: String): Boolean {
        val lower = partyName.lowercase().trim()
        if (MERCHANT_TILL_INDICATORS.any { lower.contains(it) }) return false
        if (lower == "equity" || lower == "i&m" || lower == "kcb") return true
        return SELF_BANK_EXACT_OR_PHRASE.any { kw -> lower.contains(kw) }
    }

    data class BankSourceSummary(
        val source: String,
        val displayName: String,
        val totalIn: Double,
        val totalOut: Double,
        val totalFees: Double,
        val txCount: Int
    )

    data class RepaymentProgress(
        val plan: RepaymentPlanEntity,
        val smsPaidSinceAgreement: Double,
        val smsPaymentCount: Int,
        val manualPaid: Double,
        val totalPaid: Double,
        val remaining: Double,
        val progressRatio: Float,
        val daysUntilDue: Long? // negative = overdue
    )

    /**
     * Automatically calculates live repayment progress against an agreement by matching
     * every SMS repayment on or after plan.agreementDate + any manual cash repaid.
     */
    fun evaluateRepaymentPlan(
        plan: RepaymentPlanEntity,
        partyTransactions: List<TransactionEntity>,
        nowMillis: Long = System.currentTimeMillis()
    ): RepaymentProgress {
        val targetType = if (plan.direction == "I_OWE") "DEBIT" else "CREDIT"
        val qualifying = partyTransactions.filter { tx ->
            tx.type == targetType && tx.date >= plan.agreementDate
        }
        val smsPaid = qualifying.sumOf { it.amount }
        val totalPaid = smsPaid + plan.manualPaidAmount
        val remaining = max(0.0, plan.agreedAmount - totalPaid)
        val ratio = if (plan.agreedAmount > 0.0) {
            (totalPaid / plan.agreedAmount).toFloat().coerceIn(0f, 1f)
        } else 0f

        val daysUntilDue = plan.dueDate?.let { due ->
            (due - nowMillis) / (24L * 60L * 60L * 1000L)
        }

        return RepaymentProgress(
            plan = plan,
            smsPaidSinceAgreement = smsPaid,
            smsPaymentCount = qualifying.size,
            manualPaid = plan.manualPaidAmount,
            totalPaid = totalPaid,
            remaining = remaining,
            progressRatio = ratio,
            daysUntilDue = daysUntilDue
        )
    }

    /**
     * Aggregates direct bank SMS activity per bank source (I&M Bank, Equity, KCB, Co-op, etc.)
     * so every detected bank ALWAYS appears in "My Banks" even when outgoing transfers went to people.
     */
    fun buildBankSourceSummaries(transactions: List<TransactionEntity>): List<BankSourceSummary> {
        val bankSources = setOf("IM_BANK", "EQUITY", "KCB", "COOP", "NCBA", "ABSA", "STANBIC", "DTB", "FAMILY_BANK", "AIRTEL_MONEY")
        val names = mapOf(
            "IM_BANK" to "I&M Bank",
            "EQUITY" to "Equity Bank",
            "KCB" to "KCB Bank",
            "COOP" to "Co-op Bank",
            "NCBA" to "NCBA / Loop",
            "ABSA" to "Absa Bank",
            "STANBIC" to "Stanbic Bank",
            "DTB" to "DTB Bank",
            "FAMILY_BANK" to "Family Bank",
            "AIRTEL_MONEY" to "Airtel Money"
        )
        return transactions
            .filter { it.source in bankSources }
            .groupBy { it.source }
            .map { (src, list) ->
                BankSourceSummary(
                    source = src,
                    displayName = names[src] ?: src,
                    totalIn = list.filter { it.type == "CREDIT" }.sumOf { it.amount },
                    totalOut = list.filter { it.type == "DEBIT" }.sumOf { it.amount },
                    totalFees = list.sumOf { it.fee },
                    txCount = list.size
                )
            }
            .sortedByDescending { it.txCount }
    }

    fun extractRawPartyName(tx: TransactionEntity): String? {
        tx.partyName?.takeIf { it.isNotBlank() }?.let { return it.trim() }
        val desc = tx.description
        return when {
            desc.startsWith("Sent to ", ignoreCase = true) -> desc.removePrefix("Sent to ").trim()
            desc.startsWith("Received from ", ignoreCase = true) -> desc.removePrefix("Received from ").trim()
            desc.startsWith("Paid to ", ignoreCase = true) -> desc.removePrefix("Paid to ").trim()
            desc.startsWith("I&M Bank: Received from ", ignoreCase = true) -> desc.removePrefix("I&M Bank: Received from ").trim()
            desc.startsWith("I&M Bank: ", ignoreCase = true) -> desc.removePrefix("I&M Bank: ").trim()
            desc.startsWith("Equity: Received from ", ignoreCase = true) -> desc.removePrefix("Equity: Received from ").trim()
            desc.startsWith("Equity: ", ignoreCase = true) -> desc.removePrefix("Equity: ").trim()
            desc.startsWith("KCB: Received from ", ignoreCase = true) -> desc.removePrefix("KCB: Received from ").trim()
            desc.startsWith("KCB: ", ignoreCase = true) -> desc.removePrefix("KCB: ").trim()
            else -> null
        }?.takeIf { it.isNotBlank() }
    }

    private fun resolveTag(canonical: String, override: PartyOverrideEntity?): PartyRelationshipTag {
        val rawTag = override?.relationshipTag
        if (!rawTag.isNullOrBlank() && rawTag != "AUTO") {
            return try {
                PartyRelationshipTag.valueOf(rawTag)
            } catch (_: Exception) {
                PartyRelationshipTag.DEBT
            }
        }
        // Backward compatibility with legacy isSelfAccount boolean
        if (override?.isSelfAccount == true) return PartyRelationshipTag.SELF_BANK
        if (override?.isSelfAccount == false) return PartyRelationshipTag.DEBT
        return if (isLikelySelfBank(canonical)) PartyRelationshipTag.SELF_BANK else PartyRelationshipTag.DEBT
    }

    fun buildLedgers(
        transactions: List<TransactionEntity>,
        overrides: List<PartyOverrideEntity>
    ): List<PartyLedgerSummary> {
        val overrideMap = overrides.associateBy { it.partyName }
        val rawMap = mutableMapOf<String, MutableList<TransactionEntity>>()

        for (tx in transactions) {
            val rawName = extractRawPartyName(tx) ?: continue
            rawMap.getOrPut(rawName) { mutableListOf() }.add(tx)
        }

        val clusters = NameMatcher.groupByCanonicalName(rawMap.keys.toList())

        return clusters.map { (canonical, variants) ->
            val allTx = variants
                .flatMap { rawMap[it] ?: emptyList() }
                .distinctBy { it.id }
                .sortedByDescending { it.date }

            var sent = 0.0
            var received = 0.0
            var totalFees = 0.0
            var sentCount = 0
            var receivedCount = 0

            for (tx in allTx) {
                if (tx.type == "DEBIT") {
                    sent += tx.amount
                    sentCount++
                } else {
                    received += tx.amount
                    receivedCount++
                }
                if (tx.fee > 0) totalFees += tx.fee
            }

            val override = overrideMap[canonical]
            val isFlipped = override?.isFlipped == true
            val isDismissed = override?.isDismissed == true
            val cashAdj = override?.cashAdjustment ?: 0.0
            val tag = resolveTag(canonical, override)

            val rawNet = (sent + cashAdj) - received
            val effectiveNet = when {
                tag == PartyRelationshipTag.SETTLED -> 0.0
                isFlipped -> -rawNet
                else -> rawNet
            }

            PartyLedgerSummary(
                name = canonical,
                sent = sent,
                received = received,
                totalFees = totalFees,
                cashAdjustment = cashAdj,
                net = effectiveNet,
                sentCount = sentCount,
                receivedCount = receivedCount,
                relationshipTag = tag,
                isSelfAccount = (tag == PartyRelationshipTag.SELF_BANK),
                isFlipped = isFlipped,
                isDismissed = isDismissed,
                transactions = allTx
            )
        }.sortedByDescending { abs(it.net) }
    }
}
