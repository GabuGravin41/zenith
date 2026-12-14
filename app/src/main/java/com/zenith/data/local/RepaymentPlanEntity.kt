package com.zenith.data.local

import androidx.room.*
import kotlinx.coroutines.flow.Flow

/**
 * Local offline repayment agreement & evidence record attached to any party in Party Ledger.
 * Tracks agreed total (e.g. KES 95,000), agreement start date (so subsequent SMS repayments
 * are counted automatically), optional installment plan, due date, notes, and local copied
 * evidence file paths (photos or PDFs/documents stored in filesDir/evidence/).
 */
@Entity(tableName = "repayment_plans")
data class RepaymentPlanEntity(
    @PrimaryKey val partyName: String,
    val direction: String = "OWES_ME", // "OWES_ME" or "I_OWE"
    val agreedAmount: Double,
    val agreementDate: Long,
    val manualPaidAmount: Double = 0.0,
    val installmentAmount: Double? = null,
    val frequency: String = "Flexible", // "One-time", "Weekly", "Bi-weekly", "Monthly", "Flexible"
    val dueDate: Long? = null,
    val notes: String = "",
    val evidencePaths: String = "",     // pipe-separated ('|') absolute local file paths
    val updatedAt: Long = System.currentTimeMillis()
) {
    fun evidenceList(): List<String> =
        evidencePaths.split("|").map { it.trim() }.filter { it.isNotBlank() }
}

@Dao
interface RepaymentPlanDao {
    @Query("SELECT * FROM repayment_plans ORDER BY updatedAt DESC")
    fun getAllPlans(): Flow<List<RepaymentPlanEntity>>

    @Query("SELECT * FROM repayment_plans WHERE LOWER(partyName) = LOWER(:name) LIMIT 1")
    fun observePlan(name: String): Flow<RepaymentPlanEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(plan: RepaymentPlanEntity)

    @Query("DELETE FROM repayment_plans WHERE LOWER(partyName) = LOWER(:name)")
    suspend fun delete(name: String)
}
