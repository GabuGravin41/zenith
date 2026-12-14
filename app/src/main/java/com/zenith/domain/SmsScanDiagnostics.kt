package com.zenith.domain

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class UnmatchedSmsSample(
    val sender: String,
    val body: String,
    val timestamp: Long,
    val reason: String
)

data class SmsScanReport(
    val lastScanMillis: Long = 0L,
    val totalSmsRead: Int = 0,
    val totalParsed: Int = 0,
    val newlyInserted: Int = 0,
    val countsBySource: Map<String, Int> = emptyMap(),
    val unmatchedFinancialSamples: List<UnmatchedSmsSample> = emptyList()
)

/**
 * On-device diagnostic tracker for SMS parsing.
 * Lets the user verify exactly which banks were detected and inspect any skipped
 * financial-looking SMSes (with one-tap sanitization to redact personal info).
 */
object SmsScanDiagnostics {
    private val _report = MutableStateFlow(SmsScanReport())
    val report: StateFlow<SmsScanReport> = _report.asStateFlow()

    fun update(report: SmsScanReport) {
        _report.value = report
    }

    /**
     * Masks amounts, account numbers, phone numbers, and reference codes so a user
     * can safely share an unmatched SMS template for parser debugging.
     */
    fun sanitizeSample(sender: String, body: String): String {
        val cleaned = body
            .replace(Regex("\\b\\d{6,16}\\b"), "XXXXXXXX")
            .replace(Regex("(?:KES|Ksh|Kshs|USD|EUR)[.]?\\s*[\\d,]+(?:\\.\\d{1,2})?", RegexOption.IGNORE_CASE), "KES 1,234.56")
            .replace(Regex("Ref(?:erence)?[.]?\\s*(?:Number[.]?\\s*)?:?\\s*[A-Z0-9-]{5,}", RegexOption.IGNORE_CASE), "Ref: SAMPLE123")
            .replace(Regex("Dear\\s+[A-Z][A-Z\\s]{2,35},"), "Dear CUSTOMER,")
        return "Sender: $sender\nBody: $cleaned"
    }
}
