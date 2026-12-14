package com.zenith.domain

import com.zenith.data.local.PartyOverrideEntity
import com.zenith.data.local.TransactionEntity
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.max
import kotlin.math.pow

data class MonthlyPoint(
    val label: String,       // e.g. "Oct 26"
    val yearMonth: Int,      // e.g. 202610
    val expense: Double,
    val income: Double,
    val isProjected: Boolean = false
)

data class ForecastResult(
    val lookbackMonths: Int,
    val historicalPoints: List<MonthlyPoint>,
    val projectedPoints: List<MonthlyPoint>,
    val avgMonthlyExpense: Double,
    val avgMonthlyIncome: Double,
    val expenseSlopePerMonth: Double,   // + = rising spending, - = falling spending
    val incomeSlopePerMonth: Double,
    val nextMonthExpense: Double,
    val nextMonthIncome: Double,
    val projected12MonthExpense: Double,
    val projected12MonthIncome: Double,
    val rSquared: Double,               // 0..1 goodness of fit
    val confidenceLabel: String
)

/**
 * Lightweight, 100% offline Ordinary Least Squares (OLS) linear regression engine
 * for 6M / 1Y / 2Y / 3Y spending & income projections. Zero external ML dependencies.
 */
object ForecastEngine {

    fun computeForecast(
        transactions: List<TransactionEntity>,
        overrides: List<PartyOverrideEntity>,
        lookbackMonths: Int = 12,
        horizonMonths: Int = 6
    ): ForecastResult {
        val selfBankParties = overrides
            .filter { it.relationshipTag == PartyRelationshipTag.SELF_BANK.name || it.isSelfAccount == true }
            .map { it.partyName.lowercase() }
            .toSet()

        val cal = Calendar.getInstance()
        val currentYear = cal.get(Calendar.YEAR)
        val currentMonth = cal.get(Calendar.MONTH) // 0-based
        val currentYM = currentYear * 12 + currentMonth
        val currentDay = cal.get(Calendar.DAY_OF_MONTH)
        val daysInCurrentMonth = cal.getActualMaximum(Calendar.DAY_OF_MONTH)

        // Exclude self-bank transfers so moving money between own accounts doesn't inflate spending
        val startYM = currentYM - lookbackMonths + 1
        val expenseByYM = mutableMapOf<Int, Double>()
        val incomeByYM = mutableMapOf<Int, Double>()

        for (tx in transactions) {
            val rawParty = PartyLedgerEngine.extractRawPartyName(tx)
            if (rawParty != null) {
                val lowerParty = rawParty.lowercase()
                if (lowerParty in selfBankParties || PartyLedgerEngine.isLikelySelfBank(rawParty)) {
                    continue
                }
            }
            cal.timeInMillis = tx.date
            val ym = cal.get(Calendar.YEAR) * 12 + cal.get(Calendar.MONTH)
            if (ym in startYM..currentYM) {
                if (tx.type == "DEBIT") {
                    expenseByYM[ym] = (expenseByYM[ym] ?: 0.0) + tx.amount + tx.fee
                } else {
                    incomeByYM[ym] = (incomeByYM[ym] ?: 0.0) + tx.amount
                }
            }
        }

        // Only start from the earliest month inside the lookback that actually has data
        val activeMonths = (expenseByYM.keys + incomeByYM.keys).sorted()
        if (activeMonths.isEmpty()) {
            return ForecastResult(
                lookbackMonths = lookbackMonths,
                historicalPoints = emptyList(),
                projectedPoints = emptyList(),
                avgMonthlyExpense = 0.0,
                avgMonthlyIncome = 0.0,
                expenseSlopePerMonth = 0.0,
                incomeSlopePerMonth = 0.0,
                nextMonthExpense = 0.0,
                nextMonthIncome = 0.0,
                projected12MonthExpense = 0.0,
                projected12MonthIncome = 0.0,
                rSquared = 0.0,
                confidenceLabel = "Not enough data"
            )
        }

        val firstActiveYM = activeMonths.first()
        val lastActiveYM = activeMonths.last()
        // Never include trailing zero-activity months (e.g. before syncing this month),
        // and exclude early in-progress current month (< day 10) from the regression fit.
        val lastFitYM = if (lastActiveYM == currentYM && currentDay < 10 && currentYM > firstActiveYM) {
            currentYM - 1
        } else {
            lastActiveYM
        }

        val monthFmt = SimpleDateFormat("MMM yy", Locale.US)
        fun ymToLabel(ym: Int): String {
            val c = Calendar.getInstance()
            c.set(Calendar.YEAR, ym / 12)
            c.set(Calendar.MONTH, ym % 12)
            c.set(Calendar.DAY_OF_MONTH, 1)
            return monthFmt.format(c.time)
        }

        val historical = mutableListOf<MonthlyPoint>()
        for (ym in firstActiveYM..lastFitYM) {
            var exp = expenseByYM[ym] ?: 0.0
            var inc = incomeByYM[ym] ?: 0.0
            // Pro-rate current month if >= day 10 and not yet end of month
            if (ym == currentYM && currentDay in 10 until daysInCurrentMonth) {
                val scale = daysInCurrentMonth.toDouble() / currentDay.toDouble()
                exp *= scale
                inc *= scale
            }
            historical.add(
                MonthlyPoint(
                    label = ymToLabel(ym),
                    yearMonth = ym,
                    expense = exp,
                    income = inc,
                    isProjected = false
                )
            )
        }

        val expReg = olsRegression(historical.map { it.expense })
        val incReg = olsRegression(historical.map { it.income })

        val n = historical.size
        val projected = (1..horizonMonths).map { step ->
            val x = (n - 1 + step).toDouble()
            val projExp = max(0.0, expReg.intercept + expReg.slope * x)
            val projInc = max(0.0, incReg.intercept + incReg.slope * x)
            MonthlyPoint(
                label = ymToLabel(lastFitYM + step),
                yearMonth = lastFitYM + step,
                expense = projExp,
                income = projInc,
                isProjected = true
            )
        }

        val proj12Exp = (1..12).sumOf { step ->
            max(0.0, expReg.intercept + expReg.slope * (n - 1 + step))
        }
        val proj12Inc = (1..12).sumOf { step ->
            max(0.0, incReg.intercept + incReg.slope * (n - 1 + step))
        }

        val confidence = when {
            n < 3 -> "Building baseline (${n}mo)"
            expReg.rSquared >= 0.55 -> "Steady trend"
            expReg.rSquared >= 0.20 -> "Moderate variance"
            else -> "Variable spending"
        }

        return ForecastResult(
            lookbackMonths = lookbackMonths,
            historicalPoints = historical,
            projectedPoints = projected,
            avgMonthlyExpense = historical.map { it.expense }.average(),
            avgMonthlyIncome = historical.map { it.income }.average(),
            expenseSlopePerMonth = expReg.slope,
            incomeSlopePerMonth = incReg.slope,
            nextMonthExpense = projected.firstOrNull()?.expense ?: 0.0,
            nextMonthIncome = projected.firstOrNull()?.income ?: 0.0,
            projected12MonthExpense = proj12Exp,
            projected12MonthIncome = proj12Inc,
            rSquared = expReg.rSquared,
            confidenceLabel = confidence
        )
    }

    private data class LinearFit(val intercept: Double, val slope: Double, val rSquared: Double)

    private fun olsRegression(ys: List<Double>): LinearFit {
        val n = ys.size
        if (n == 0) return LinearFit(0.0, 0.0, 0.0)
        if (n == 1) return LinearFit(ys[0], 0.0, 0.0)

        val meanX = (n - 1) / 2.0
        val meanY = ys.average()

        var num = 0.0
        var den = 0.0
        for (i in 0 until n) {
            val dx = i - meanX
            num += dx * (ys[i] - meanY)
            den += dx * dx
        }

        val slope = if (den > 0.0) num / den else 0.0
        val intercept = meanY - slope * meanX

        var ssTot = 0.0
        var ssRes = 0.0
        for (i in 0 until n) {
            val pred = intercept + slope * i
            ssTot += (ys[i] - meanY).pow(2)
            ssRes += (ys[i] - pred).pow(2)
        }
        val r2 = if (ssTot > 1e-9) (1.0 - ssRes / ssTot).coerceIn(0.0, 1.0) else 0.0

        return LinearFit(intercept, slope, r2)
    }
}
