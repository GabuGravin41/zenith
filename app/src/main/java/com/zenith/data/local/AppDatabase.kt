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
        PartyOverrideEntity::class
    ],
    version = 9,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun transactionDao(): TransactionDao
    abstract fun mediaFilterDao(): MediaFilterDao
    abstract fun providerCategoryDao(): ProviderCategoryDao
    abstract fun partyOverrideDao(): PartyOverrideDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        /**
         * Purge previously parsed transactions (some had corrupted future dates from
         * SimpleDateFormat thread-safety bug & random non-deterministic IDs) so a clean
         * re-scan repopulates accurate dates/balances while PRESERVING user overrides,
         * learned provider categories, and media filters.
         */
        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("DELETE FROM transactions")
            }
        }

        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "zenith_db"
                )
                    .addMigrations(MIGRATION_8_9)
                    .fallbackToDestructiveMigration()
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
