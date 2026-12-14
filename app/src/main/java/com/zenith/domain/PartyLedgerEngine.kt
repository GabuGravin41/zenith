package com.zenith.domain

import com.zenith.data.local.PartyOverrideEntity
import com.zenith.data.local.TransactionEntity
import kotlin.math.abs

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

    private val SELF_BANK_KEYWORDS = listOf(
        "equity", "i&m", "i & m", "imbank", "i and m",
        "kcb", "co-op", "coop", "cooperative", "ncba", "loop",
        "absa", "stanbic", "dtb", "diamond trust", "family bank",
        "standard chartered", "stanchart", "cba", "sidian", "hf group",
        "m-shwari", "mshwari", "kcb m-pesa", "kcb mpesa", "fuliza",
        "ziidi", "mali", "hustler", "lock savings", "pesalink",
        "sacco", "mmf", "money market", "bank"
    )

    fun isLikelySelfBank(partyName: String): Boolean {
        val lower = partyName.lowercase()
        return SELF_BANK_KEYWORDS.any { kw -> lower.contains(kw) }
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
