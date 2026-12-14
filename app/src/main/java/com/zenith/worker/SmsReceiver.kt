package com.zenith.worker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.util.Log
import com.zenith.data.local.AppDatabase
import com.zenith.data.local.TransactionEntity
import com.zenith.domain.model.Category
import com.zenith.domain.parser.SmsParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Telephony.Sms.Intents.SMS_RECEIVED_ACTION) {
            val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
            // Combine multi-part SMS segments from the same sender
            if (messages.isEmpty()) return
            val address = messages[0].displayOriginatingAddress
            val timestamp = messages[0].timestampMillis
            val fullBody = messages.joinToString("") { it.displayMessageBody ?: "" }

            Log.d("SmsReceiver", "Received SMS from $address")

            val transaction = SmsParser.parseSingleSms(fullBody, address, timestamp)
            if (transaction == null) {
                val upper = fullBody.uppercase()
                val likelyBankSms = upper.contains("I&M") || upper.contains("IMBANK") || upper.contains("OTG") ||
                    upper.contains("EQUITY") || upper.contains("KCB") || upper.contains("ACCOUNT") &&
                    (upper.contains("DEBIT") || upper.contains("CREDIT") || upper.contains("BALANCE") || upper.contains("PURCHASE") || upper.contains("TRANSFER"))
                if (likelyBankSms) Log.d("ZenithSmsDiag", "LIVE_UNMATCHED address=$address body=$fullBody")
            }
            if (transaction != null) {
                saveTransaction(context, transaction)
            }
        }
    }

    private fun saveTransaction(context: Context, transaction: com.zenith.domain.model.Transaction) {
        val db = AppDatabase.getDatabase(context)

        CoroutineScope(Dispatchers.IO).launch {
            val savedCategory = db.providerCategoryDao().getCategoryForProvider(transaction.description)
            val finalCategory = savedCategory ?: transaction.category.name
            val needsReview = (finalCategory == Category.TRANSFER.name &&
                    savedCategory == null &&
                    !transaction.description.contains("bank", ignoreCase = true))

            val entity = TransactionEntity(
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
            db.transactionDao().insertTransaction(entity)
            Log.d("SmsReceiver", "Saved transaction: ${transaction.description}")
        }
    }
}
