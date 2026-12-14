package com.zenith.worker

import android.content.Context
import android.provider.Telephony
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.zenith.data.local.AppDatabase
import com.zenith.data.local.TransactionEntity
import com.zenith.domain.SmsScanDiagnostics
import com.zenith.domain.SmsScanReport
import com.zenith.domain.UnmatchedSmsSample
import com.zenith.domain.model.Category
import com.zenith.domain.parser.SmsParser
import com.zenith.util.NotificationHelper
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class SmsScanWorker(
    context: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(context, workerParams) {

    companion object {
        // Prevent periodic_sms_scan and manual_sms_scan from running concurrently
        private val scanMutex = Mutex()
    }

    override suspend fun doWork(): Result = scanMutex.withLock {
        val isFullScan = inputData.getBoolean("full_scan", false)
        val isRebuild = inputData.getBoolean("rebuild", false)
        val maxMessages = if (isFullScan || isRebuild) Int.MAX_VALUE else 200

        // Read ONLY Inbox SMSes (never outgoing sent chats or drafts)
        val cursor = try {
            applicationContext.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                arrayOf(Telephony.Sms.BODY, Telephony.Sms.ADDRESS, Telephony.Sms.DATE),
                null,
                null,
                "${Telephony.Sms.DATE} DESC"
            )
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }

        val db = AppDatabase.getDatabase(applicationContext)
        val dao = db.transactionDao()
        val providerDao = db.providerCategoryDao()

        if (isRebuild) {
            dao.clearAllTransactions()
        }

        // 1. Pre-load all learned provider categories into memory ONCE
        val savedCategories = try {
            providerDao.getAllCategoriesList().associate { it.providerName to it.category }
        } catch (e: Exception) {
            emptyMap()
        }

        val pendingEntities = mutableListOf<TransactionEntity>()
        val sourceCounts = mutableMapOf<String, Int>()
        val unmatchedSamples = mutableListOf<UnmatchedSmsSample>()
        var totalRead = 0

        cursor?.use {
            val bodyIndex = it.getColumnIndex(Telephony.Sms.BODY)
            val addressIndex = it.getColumnIndex(Telephony.Sms.ADDRESS)
            val dateIndex = it.getColumnIndex(Telephony.Sms.DATE)

            while (it.moveToNext() && ((isFullScan || isRebuild) || totalRead < maxMessages)) {
                val body = it.getString(bodyIndex) ?: ""
                val address = if (addressIndex >= 0) it.getString(addressIndex) else null
                val smsDate = if (dateIndex >= 0 && !it.isNull(dateIndex)) it.getLong(dateIndex) else null

                val transaction = SmsParser.parseSingleSms(body, address, smsDate)

                if (transaction != null) {
                    val savedCategory = savedCategories[transaction.description]
                    val finalCategory = savedCategory ?: transaction.category.name

                    val needsReview = (finalCategory == Category.TRANSFER.name &&
                            savedCategory == null &&
                            !transaction.description.contains("bank", ignoreCase = true))

                    pendingEntities.add(
                        TransactionEntity(
                            id = transaction.id,
                            date = transaction.date.time,
                            amount = transaction.amount,
                            type = transaction.type.name,
                            description = transaction.description,
                            category = finalCategory,
                            source = transaction.source.name,
                            rawText = transaction.rawText,
                            balance = transaction.balance,
                            reference = transaction.reference,
                            needsReview = needsReview,
                            fee = transaction.fee,
                            partyName = transaction.partyName
                        )
                    )
                    sourceCounts[transaction.source.name] = (sourceCounts[transaction.source.name] ?: 0) + 1
                } else {
                    val reason = SmsParser.diagnoseSkippedReason(body, address)
                    if (reason != null && reason != "OTP / Security code" && reason != "Promotional") {
                        Log.d("ZenithSmsDiag", "SKIPPED ($reason) sender=$address body=$body")
                        if (unmatchedSamples.size < 30) {
                            unmatchedSamples.add(
                                UnmatchedSmsSample(
                                    sender = address ?: "Unknown",
                                    body = body,
                                    timestamp = smsDate ?: 0L,
                                    reason = reason
                                )
                            )
                        }
                    }
                }
                totalRead++
            }
        }

        // 2. High-performance batch insert in 500-item chunks
        var newTransactionsCount = 0
        if (pendingEntities.isNotEmpty()) {
            pendingEntities.chunked(500).forEach { chunk ->
                val insertedIds = dao.insertTransactions(chunk)
                newTransactionsCount += insertedIds.count { it != -1L }
            }
        }

        SmsScanDiagnostics.update(
            SmsScanReport(
                lastScanMillis = System.currentTimeMillis(),
                totalSmsRead = totalRead,
                totalParsed = pendingEntities.size,
                newlyInserted = newTransactionsCount,
                countsBySource = sourceCounts.toMap(),
                unmatchedFinancialSamples = unmatchedSamples.toList()
            )
        )

        if (newTransactionsCount > 0) {
            NotificationHelper.showNotification(
                applicationContext,
                "Sync Complete",
                "Found $newTransactionsCount new transactions across ${sourceCounts.size} account(s)."
            )
        }

        Result.success()
    }
}
