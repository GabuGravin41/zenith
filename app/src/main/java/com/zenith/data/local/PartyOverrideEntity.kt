package com.zenith.data.local

import androidx.room.*
import kotlinx.coroutines.flow.Flow

/**
 * Semantic relationship tags for parties in the Ledger & Analytics:
 * - AUTO:      auto-detect (banks -> SELF_BANK, everyone else -> DEBT)
 * - DEBT:      personal/business back-and-forth (Green/Red net debt)
 * - SELF_BANK: your own bank/wallet account (Blue — excluded from debts & spending)
 * - SALARY:    salary / stipend / earned income (Purple — never shown as "you owe them")
 * - GIFT:      family support / gift / non-debt (Amber — tracked without debt pressure)
 * - SETTLED:   manually marked settled / paid off (Teal)
 */
@Entity(tableName = "party_overrides")
data class PartyOverrideEntity(
    @PrimaryKey val partyName: String,
    val isDismissed: Boolean = false,
    val isFlipped: Boolean = false,
    val isSelfAccount: Boolean? = null,
    val relationshipTag: String = "AUTO",
    val cashAdjustment: Double = 0.0
)

@Dao
interface PartyOverrideDao {
    @Query("SELECT * FROM party_overrides")
    fun getAllOverrides(): Flow<List<PartyOverrideEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(override: PartyOverrideEntity)

    @Query("DELETE FROM party_overrides WHERE partyName = :name")
    suspend fun delete(name: String)
}
