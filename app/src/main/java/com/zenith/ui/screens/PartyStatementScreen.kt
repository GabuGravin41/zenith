package com.zenith.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.zenith.data.local.TransactionEntity
import com.zenith.domain.PartyLedgerEngine
import com.zenith.domain.PartyRelationshipTag
import com.zenith.ui.MainViewModel
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.abs

private enum class StatementFilter(val label: String) {
    ALL("All"),
    RECEIVED("Received"),
    SENT("Sent"),
    WITH_FEES("With Fees")
}

/**
 * Full coin-by-coin statement for a single person, employer, or bank account.
 * Features:
 * - Custom Date Range filtering (From Date / To Date + quick presets) with live recalculation
 * - 5 color-coded relationship tags (Debt, My Own Bank, Salary/Stipend, Gift/Support, Settled)
 * - Off-app Cash Adjustment (e.g. cash you lent or received outside M-Pesa)
 * - Month-by-month subtotals + exact coin/fee breakdown
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PartyStatementScreen(
    partyName: String,
    viewModel: MainViewModel,
    onNavigateBack: () -> Unit,
    onNavigateToDetail: (String) -> Unit,
    onOpenRepaymentPlan: (String) -> Unit = {}
) {
    val transactions by viewModel.transactions.collectAsState()
    val partyOverrides by viewModel.partyOverrides.collectAsState()
    val repaymentPlans by viewModel.repaymentPlans.collectAsState()
    val isPrivacyMode by viewModel.isPrivacyModeEnabled.collectAsState()

    var activeFilter by remember { mutableStateOf(StatementFilter.ALL) }
    var startDateMillis by remember { mutableStateOf<Long?>(null) }
    var endDateMillis by remember { mutableStateOf<Long?>(null) }
    var datePickerTarget by remember { mutableStateOf<String?>(null) } // "START" | "END"
    var showTagDialog by remember { mutableStateOf(false) }
    var showCashDialog by remember { mutableStateOf(false) }

    val dateFilteredAll = remember(transactions, startDateMillis, endDateMillis) {
        transactions.filter { tx ->
            val afterStart = startDateMillis?.let { tx.date >= it } ?: true
            val beforeEnd = endDateMillis?.let { tx.date <= it } ?: true
            afterStart && beforeEnd
        }
    }

    // Build ledger for this party across the selected date window (fallback to full list if date window empties it)
    val entry = remember(dateFilteredAll, partyOverrides, partyName) {
        PartyLedgerEngine.buildLedgers(dateFilteredAll, partyOverrides)
            .find { it.name.equals(partyName, ignoreCase = true) }
    }
    val allTimeEntry = remember(transactions, partyOverrides, partyName) {
        PartyLedgerEngine.buildLedgers(transactions, partyOverrides)
            .find { it.name.equals(partyName, ignoreCase = true) }
    }
    val activeTag = entry?.relationshipTag ?: allTimeEntry?.relationshipTag ?: PartyRelationshipTag.DEBT
    val currentCashAdj = entry?.cashAdjustment ?: allTimeEntry?.cashAdjustment ?: 0.0
    val currentFlipped = entry?.isFlipped ?: allTimeEntry?.isFlipped ?: false
    val displayName = entry?.name ?: allTimeEntry?.name ?: partyName

    val activePlan = remember(repaymentPlans, displayName) {
        repaymentPlans.find { it.partyName.equals(displayName, ignoreCase = true) }
    }
    val planProgress = remember(activePlan, allTimeEntry) {
        activePlan?.let {
            PartyLedgerEngine.evaluateRepaymentPlan(it, allTimeEntry?.transactions ?: emptyList())
        }
    }

    val shortDateFmt = remember { SimpleDateFormat("dd MMM yy", Locale.getDefault()) }

    fun fmtCoins(amount: Double): String =
        if (isPrivacyMode) "••••" else "KES ${String.format("%,.2f", amount)}"

    // ── Date Picker Dialog ──
    if (datePickerTarget != null) {
        val pickerState = rememberDatePickerState(
            initialSelectedDateMillis = if (datePickerTarget == "START") startDateMillis else endDateMillis
        )
        DatePickerDialog(
            onDismissRequest = { datePickerTarget = null },
            confirmButton = {
                TextButton(onClick = {
                    pickerState.selectedDateMillis?.let { millis ->
                        if (datePickerTarget == "START") startDateMillis = millis
                        else endDateMillis = millis + (24L * 60L * 60L * 1000L - 1L)
                    }
                    datePickerTarget = null
                }) { Text("Apply") }
            },
            dismissButton = {
                TextButton(onClick = { datePickerTarget = null }) { Text("Cancel") }
            }
        ) { DatePicker(state = pickerState) }
    }

    // ── Relationship Tag Picker Dialog ──
    if (showTagDialog) {
        AlertDialog(
            onDismissRequest = { showTagDialog = false },
            title = { Text("Classify $displayName", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Tell Zenith what this relationship represents so it tracks debts, salaries, gifts, and own-bank transfers accurately:",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.Gray
                    )
                    PartyRelationshipTag.values().forEach { tag ->
                        val isSelected = tag == activeTag
                        val tagColor = Color(tag.colorHex)
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    viewModel.setPartyRelationshipTag(displayName, tag)
                                    showTagDialog = false
                                },
                            color = if (isSelected) tagColor.copy(alpha = 0.18f)
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(Modifier.size(12.dp).clip(CircleShape).background(tagColor))
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(tag.label, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        when (tag) {
                                            PartyRelationshipTag.DEBT -> "Tracks net balance (Green = owes you, Red = you owe)"
                                            PartyRelationshipTag.SELF_BANK -> "Your own bank/wallet (Blue — excluded from debts & spending)"
                                            PartyRelationshipTag.SALARY -> "Salary, stipend, or client pay (Purple — never a debt)"
                                            PartyRelationshipTag.GIFT -> "Family support or gift (Amber — tracked without debt)"
                                            PartyRelationshipTag.SETTLED -> "Paid off / settled (Teal — zero net debt)"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color.Gray
                                    )
                                }
                                if (isSelected) {
                                    Icon(Icons.Default.Check, contentDescription = null, tint = tagColor)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showTagDialog = false }) { Text("Close") }
            }
        )
    }

    // ── Cash Adjustment Dialog (for cash lent/received outside SMS) ──
    if (showCashDialog) {
        var amountInput by remember { mutableStateOf(if (currentCashAdj != 0.0) abs(currentCashAdj).toString() else "") }
        var iGaveThemCash by remember { mutableStateOf(currentCashAdj >= 0.0) }

        AlertDialog(
            onDismissRequest = { showCashDialog = false },
            title = { Text("Cash / Manual Offset", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        "Did you give or receive cash with $displayName outside M-Pesa/Bank SMS? Record it here so the net balance reflects reality.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.Gray
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = iGaveThemCash,
                            onClick = { iGaveThemCash = true },
                            label = { Text("I gave them cash") },
                            modifier = Modifier.weight(1f)
                        )
                        FilterChip(
                            selected = !iGaveThemCash,
                            onClick = { iGaveThemCash = false },
                            label = { Text("They gave me cash") },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    OutlinedTextField(
                        value = amountInput,
                        onValueChange = { amountInput = it.filter { ch -> ch.isDigit() || ch == '.' } },
                        label = { Text("Amount (KES)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val v = amountInput.toDoubleOrNull() ?: 0.0
                    val signed = if (iGaveThemCash) v else -v
                    viewModel.setPartyCashAdjustment(displayName, signed)
                    showCashDialog = false
                }) { Text("Save") }
            },
            dismissButton = {
                Row {
                    if (currentCashAdj != 0.0) {
                        TextButton(onClick = {
                            viewModel.setPartyCashAdjustment(displayName, 0.0)
                            showCashDialog = false
                        }) { Text("Clear", color = Color(0xFFEF4444)) }
                    }
                    TextButton(onClick = { showCashDialog = false }) { Text("Cancel") }
                }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            displayName,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            activeTag.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(activeTag.colorHex),
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.togglePrivacyMode() }) {
                        Icon(
                            if (isPrivacyMode) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = "Privacy"
                        )
                    }
                }
            )
        }
    ) { padding ->
        val txs = entry?.transactions ?: emptyList()
        val filteredTxs = remember(txs, activeFilter) {
            when (activeFilter) {
                StatementFilter.ALL -> txs
                StatementFilter.RECEIVED -> txs.filter { it.type == "CREDIT" }
                StatementFilter.SENT -> txs.filter { it.type == "DEBIT" }
                StatementFilter.WITH_FEES -> txs.filter { it.fee > 0 }
            }
        }

        val monthlyGroups = remember(filteredTxs) {
            val monthFmt = SimpleDateFormat("MMMM yyyy", Locale.getDefault())
            filteredTxs
                .groupBy { monthFmt.format(Date(it.date)) }
                .toList()
                .sortedByDescending { (_, list) -> list.maxOfOrNull { it.date } ?: 0L }
        }

        val feeCount = remember(txs) { txs.count { it.fee > 0 } }
        val dateTimeFmt = remember { SimpleDateFormat("dd MMM yyyy • hh:mm a", Locale.getDefault()) }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(MaterialTheme.colorScheme.surface),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // ── Date Range Filter Row ──
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        FilterChip(
                            selected = startDateMillis != null,
                            onClick = { datePickerTarget = "START" },
                            label = { Text(startDateMillis?.let { "From ${shortDateFmt.format(Date(it))}" } ?: "From Date") },
                            leadingIcon = { Icon(Icons.Default.DateRange, contentDescription = null, modifier = Modifier.size(16.dp)) }
                        )
                    }
                    item {
                        FilterChip(
                            selected = endDateMillis != null,
                            onClick = { datePickerTarget = "END" },
                            label = { Text(endDateMillis?.let { "To ${shortDateFmt.format(Date(it))}" } ?: "To Date") }
                        )
                    }
                    if (startDateMillis != null || endDateMillis != null) {
                        item {
                            AssistChip(
                                onClick = { startDateMillis = null; endDateMillis = null },
                                label = { Text("All Time") },
                                leadingIcon = { Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(14.dp)) }
                            )
                        }
                    }
                }
            }

            // ── Hero Statement Summary Card ──
            item {
                val sent = entry?.sent ?: 0.0
                val received = entry?.received ?: 0.0
                val net = entry?.net ?: 0.0
                val totalFees = entry?.totalFees ?: 0.0
                val sentCount = entry?.sentCount ?: 0
                val receivedCount = entry?.receivedCount ?: 0

                val gradientColors = when (activeTag) {
                    PartyRelationshipTag.SELF_BANK -> listOf(Color(0xFF1E3A8A), Color(0xFF0F172A))
                    PartyRelationshipTag.SALARY -> listOf(Color(0xFF5B21B6), Color(0xFF3B0764))
                    PartyRelationshipTag.GIFT -> listOf(Color(0xFFB45309), Color(0xFF78350F))
                    PartyRelationshipTag.SETTLED -> listOf(Color(0xFF0E7490), Color(0xFF164E63))
                    PartyRelationshipTag.DEBT -> when {
                        net > 0 -> listOf(Color(0xFF065F46), Color(0xFF047857))
                        net < 0 -> listOf(Color(0xFF7F1D1D), Color(0xFFB91C1C))
                        else -> listOf(Color(0xFF334155), Color(0xFF1E293B))
                    }
                }

                val heroLabel = when (activeTag) {
                    PartyRelationshipTag.SELF_BANK -> if (net >= 0) "Net Moved Into Account" else "Net Withdrawn From Account"
                    PartyRelationshipTag.SALARY -> "Total Salary / Stipend Received"
                    PartyRelationshipTag.GIFT -> if (sent >= received) "Net Support / Gifts Given" else "Net Gifts / Support Received"
                    PartyRelationshipTag.SETTLED -> "Marked Repaid / Settled"
                    PartyRelationshipTag.DEBT -> when {
                        net > 0 -> "They Owe You (You Sent More)"
                        net < 0 -> "You Owe Them (They Sent More)"
                        else -> "Settled Balance"
                    }
                }

                val heroAmount = when (activeTag) {
                    PartyRelationshipTag.SALARY -> received
                    PartyRelationshipTag.SETTLED -> 0.0
                    else -> abs(net)
                }

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(containerColor = Color.Transparent)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Brush.linearGradient(gradientColors))
                            .padding(20.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(heroLabel, style = MaterialTheme.typography.labelLarge, color = Color.White.copy(alpha = 0.8f))
                            Text(
                                fmtCoins(heroAmount),
                                style = MaterialTheme.typography.headlineMedium,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White
                            )
                            if (currentCashAdj != 0.0) {
                                Text(
                                    "Includes cash offset: ${if (currentCashAdj > 0) "You gave +" else "They gave -"}${fmtCoins(abs(currentCashAdj))}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFF67E8F9)
                                )
                            }

                            HorizontalDivider(color = Color.White.copy(alpha = 0.15f))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column {
                                    Text(
                                        if (activeTag == PartyRelationshipTag.SELF_BANK) "Pulled from Bank ($receivedCount)"
                                        else "They Sent You ($receivedCount)",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color.White.copy(alpha = 0.65f)
                                    )
                                    Text(
                                        fmtCoins(received),
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF4ADE80)
                                    )
                                }
                                Column(horizontalAlignment = Alignment.End) {
                                    Text(
                                        if (activeTag == PartyRelationshipTag.SELF_BANK) "Deposited to Bank ($sentCount)"
                                        else "You Sent Them ($sentCount)",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color.White.copy(alpha = 0.65f)
                                    )
                                    Text(
                                        fmtCoins(sent),
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFFFCA5A5)
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Color.White.copy(alpha = 0.10f))
                                    .padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column {
                                    Text(
                                        "Transaction Fees ($feeCount txs)",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color.White.copy(alpha = 0.7f)
                                    )
                                    Text(
                                        fmtCoins(totalFees),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = Color(0xFFFBBF24)
                                    )
                                }
                                Column(horizontalAlignment = Alignment.End) {
                                    Text(
                                        "Total Outflow (Sent + Fees)",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color.White.copy(alpha = 0.7f)
                                    )
                                    Text(
                                        fmtCoins(sent + totalFees),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // ── Repayment Agreement & Evidence Progress Card ──
            if (planProgress != null) {
                item {
                    val p = planProgress.plan
                    val evCount = p.evidenceList().size
                    val isDone = planProgress.remaining <= 0.0
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenRepaymentPlan(displayName) },
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = if (isDone) Color(0xFF10B981).copy(alpha = 0.14f)
                            else Color(0xFF6366F1).copy(alpha = 0.12f)
                        )
                    ) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        Icons.Default.Assignment,
                                        contentDescription = null,
                                        tint = if (isDone) Color(0xFF10B981) else Color(0xFF6366F1),
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        "Repayment Agreement (${p.frequency})",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                                Text(
                                    "${(planProgress.progressRatio * 100).toInt()}%",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = if (isDone) Color(0xFF10B981) else Color(0xFF6366F1)
                                )
                            }

                            LinearProgressIndicator(
                                progress = { planProgress.progressRatio },
                                modifier = Modifier.fillMaxWidth().height(7.dp).clip(RoundedCornerShape(4.dp)),
                                color = if (isDone) Color(0xFF10B981) else Color(0xFF6366F1)
                            )

                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(
                                    "Remaining: ${fmtCoins(planProgress.remaining)}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.ExtraBold
                                )
                                Text(
                                    "of ${fmtCoins(p.agreedAmount)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color.Gray
                                )
                            }

                            if (p.notes.isNotBlank()) {
                                Text(
                                    p.notes,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    buildString {
                                        append("Since ${shortDateFmt.format(Date(p.agreementDate))}")
                                        if (p.dueDate != null) append(" • Due ${shortDateFmt.format(Date(p.dueDate))}")
                                        if (evCount > 0) append(" • $evCount file(s)")
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.Gray
                                )
                                Text("Edit / Evidence →", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

            // ── Quick Classification & Cash Offset Controls ──
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        AssistChip(
                            onClick = { onOpenRepaymentPlan(displayName) },
                            label = {
                                Text(if (activePlan != null) "Edit Agreement" else "+ Repayment Plan")
                            },
                            leadingIcon = {
                                Icon(Icons.Default.Assignment, contentDescription = null, modifier = Modifier.size(16.dp), tint = Color(0xFF6366F1))
                            }
                        )
                    }
                    item {
                        AssistChip(
                            onClick = { showTagDialog = true },
                            label = { Text("Tag: ${activeTag.label}") },
                            leadingIcon = {
                                Box(Modifier.size(10.dp).clip(CircleShape).background(Color(activeTag.colorHex)))
                            }
                        )
                    }
                    item {
                        AssistChip(
                            onClick = { showCashDialog = true },
                            label = { Text(if (currentCashAdj != 0.0) "Edit Cash Offset" else "+ Cash Offset") },
                            leadingIcon = {
                                Icon(Icons.Default.Payments, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                        )
                    }
                    item {
                        AssistChip(
                            onClick = { viewModel.toggleFlipParty(displayName, currentFlipped) },
                            label = { Text(if (currentFlipped) "Un-flip" else "Flip") },
                            leadingIcon = {
                                Icon(Icons.Default.SwapVert, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                        )
                    }
                    item {
                        AssistChip(
                            onClick = {
                                viewModel.dismissParty(displayName)
                                onNavigateBack()
                            },
                            label = { Text("Hide", color = Color(0xFFEF4444)) },
                            leadingIcon = {
                                Icon(Icons.Default.VisibilityOff, contentDescription = null, tint = Color(0xFFEF4444), modifier = Modifier.size(16.dp))
                            }
                        )
                    }
                }
            }

            // ── Filter Chips: All / Received / Sent / With Fees ──
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(StatementFilter.values()) { filter ->
                        val count = when (filter) {
                            StatementFilter.ALL -> txs.size
                            StatementFilter.RECEIVED -> entry?.receivedCount ?: 0
                            StatementFilter.SENT -> entry?.sentCount ?: 0
                            StatementFilter.WITH_FEES -> feeCount
                        }
                        FilterChip(
                            selected = activeFilter == filter,
                            onClick = { activeFilter = filter },
                            label = { Text("${filter.label} ($count)") },
                            shape = RoundedCornerShape(20.dp)
                        )
                    }
                }
            }

            // ── Month-by-Month Coin Breakdown ──
            if (monthlyGroups.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("No transactions in this date range / filter.", color = Color.Gray)
                    }
                }
            } else {
                monthlyGroups.forEach { (monthLabel, monthTxs) ->
                    val monthIn = monthTxs.filter { it.type == "CREDIT" }.sumOf { it.amount }
                    val monthOut = monthTxs.filter { it.type == "DEBIT" }.sumOf { it.amount }
                    val monthFees = monthTxs.sumOf { it.fee }

                    item(key = "header_$monthLabel") {
                        Column(modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(monthLabel, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.ExtraBold)
                                Text("${monthTxs.size} txs", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                if (monthIn > 0) {
                                    Text("+${fmtCoins(monthIn)}", style = MaterialTheme.typography.labelSmall, color = Color(0xFF10B981), fontWeight = FontWeight.SemiBold)
                                }
                                if (monthOut > 0) {
                                    Text("-${fmtCoins(monthOut)}", style = MaterialTheme.typography.labelSmall, color = Color(0xFFEF4444), fontWeight = FontWeight.SemiBold)
                                }
                                if (monthFees > 0) {
                                    Text("Fees: ${fmtCoins(monthFees)}", style = MaterialTheme.typography.labelSmall, color = Color(0xFFF59E0B), fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }

                    items(monthTxs, key = { it.id }) { tx ->
                        StatementTxRow(
                            tx = tx,
                            dateLabel = dateTimeFmt.format(Date(tx.date)),
                            isPrivacyMode = isPrivacyMode,
                            onClick = { onNavigateToDetail(tx.id) }
                        )
                    }
                }
            }

            item { Spacer(Modifier.height(60.dp)) }
        }
    }
}

@Composable
private fun StatementTxRow(
    tx: TransactionEntity,
    dateLabel: String,
    isPrivacyMode: Boolean,
    onClick: () -> Unit
) {
    val isCredit = tx.type == "CREDIT"
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() },
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(
                        (if (isCredit) Color(0xFF10B981) else Color(0xFFEF4444)).copy(alpha = 0.14f)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isCredit) Icons.Default.SouthWest else Icons.Default.NorthEast,
                    contentDescription = null,
                    tint = if (isCredit) Color(0xFF10B981) else Color(0xFFEF4444),
                    modifier = Modifier.size(18.dp)
                )
            }

            Spacer(Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    tx.description,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(dateLabel, style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = 2.dp)
                ) {
                    Text(
                        tx.source,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Medium
                    )
                    if (!tx.reference.isNullOrBlank()) {
                        Text("• ${tx.reference}", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                    }
                }
            }

            Spacer(Modifier.width(8.dp))

            Column(horizontalAlignment = Alignment.End) {
                Text(
                    if (isPrivacyMode) "••••"
                    else "${if (isCredit) "+" else "-"}KES ${String.format("%,.2f", tx.amount)}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.ExtraBold,
                    color = if (isCredit) Color(0xFF10B981) else Color(0xFFEF4444)
                )
                if (tx.fee > 0) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = Color(0xFFF59E0B).copy(alpha = 0.16f),
                        modifier = Modifier.padding(top = 3.dp)
                    ) {
                        Text(
                            if (isPrivacyMode) "Fee •••" else "Fee KES ${String.format("%,.2f", tx.fee)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFFD97706),
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }
        }
    }
}
