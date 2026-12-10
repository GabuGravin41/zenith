package com.zenith.domain

import com.zenith.data.local.PartyOverrideEntity
import com.zenith.data.local.TransactionEntity
import kotlin.math.abs

data class PartyLedgerSummary(
    val name: String,
    val sent: Double,
    val received: Double,
    val totalFees: Double,
    val net: Double,               // positive = they owe you (or net moved into bank), negative = you owe them
    val sentCount: Int,
    val receivedCount: Int,
    val isSelfAccount: Boolean,
    val isFlipped: Boolean,
    val isDismissed: Boolean,
    val transactions: List<TransactionEntity>
)

/**
 * Pure algorithmic party & self-bank ledger engine (zero AI, offline-first).
 * Separates personal/business debts from transfers to/from your own bank accounts,
 * while tracking every shilling and transaction fee.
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
            val isSelfAccount = override?.isSelfAccount ?: isLikelySelfBank(canonical)

            val rawNet = sent - received
            val effectiveNet = if (isFlipped) -rawNet else rawNet

            PartyLedgerSummary(
                name = canonical,
                sent = sent,
                received = received,
                totalFees = totalFees,
                net = effectiveNet,
                sentCount = sentCount,
                receivedCount = receivedCount,
                isSelfAccount = isSelfAccount,
                isFlipped = isFlipped,
                isDismissed = isDismissed,
                transactions = allTx
            )
        }.sortedByDescending { abs(it.net) }
    }
}
