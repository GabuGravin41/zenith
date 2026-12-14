package com.zenith.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        TransactionEntity::class,
        MediaFilterEntity::class,
        ProviderCategory::class,
        PartyOverrideEntity::class,
        RepaymentPlanEntity::class
    ],
    version = 14,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun transactionDao(): TransactionDao
    abstract fun mediaFilterDao(): MediaFilterDao
    abstract fun providerCategoryDao(): ProviderCategoryDao
    abstract fun partyOverrideDao(): PartyOverrideDao
    abstract fun repaymentPlanDao(): RepaymentPlanDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DELETE FROM transactions")
            }
        }

        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE party_overrides ADD COLUMN isSelfAccount INTEGER")
            }
        }

        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DELETE FROM transactions")
            }
        }

        private val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE party_overrides ADD COLUMN relationshipTag TEXT NOT NULL DEFAULT 'AUTO'")
                db.execSQL("ALTER TABLE party_overrides ADD COLUMN cashAdjustment REAL NOT NULL DEFAULT 0.0")
            }
        }

        private val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DELETE FROM transactions")
            }
        }

        private val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS repayment_plans (
                        partyName TEXT NOT NULL PRIMARY KEY,
                        direction TEXT NOT NULL DEFAULT 'OWES_ME',
                        agreedAmount REAL NOT NULL,
                        agreementDate INTEGER NOT NULL,
                        manualPaidAmount REAL NOT NULL DEFAULT 0.0,
                        installmentAmount REAL,
                        frequency TEXT NOT NULL DEFAULT 'Flexible',
                        dueDate INTEGER,
                        notes TEXT NOT NULL DEFAULT '',
                        evidencePaths TEXT NOT NULL DEFAULT '',
                        updatedAt INTEGER NOT NULL DEFAULT 0
                    )
                    """.trimIndent()
                )
            }
        }

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "zenith_db"
                )
                    .addMigrations(
                        MIGRATION_8_9,
                        MIGRATION_9_10,
                        MIGRATION_10_11,
                        MIGRATION_11_12,
                        MIGRATION_12_13,
                        MIGRATION_13_14
                    )
                    .fallbackToDestructiveMigration()
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
