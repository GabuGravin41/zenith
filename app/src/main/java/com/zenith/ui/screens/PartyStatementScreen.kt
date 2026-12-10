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
 * Full coin-by-coin statement for a single person or one of your own bank accounts.
 * Shows every transaction (date, time, exact cents, M-Pesa/bank fee, ref),
 * monthly subtotals, and quick controls to Flip / Mark as My Bank / Hide.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PartyStatementScreen(
    partyName: String,
    viewModel: MainViewModel,
    onNavigateBack: () -> Unit,
    onNavigateToDetail: (String) -> Unit
) {
    val transactions by viewModel.transactions.collectAsState()
    val partyOverrides by viewModel.partyOverrides.collectAsState()
    val isPrivacyMode by viewModel.isPrivacyModeEnabled.collectAsState()

    var activeFilter by remember { mutableStateOf(StatementFilter.ALL) }

    val entry = remember(transactions, partyOverrides, partyName) {
        PartyLedgerEngine.buildLedgers(transactions, partyOverrides)
            .find { it.name.equals(partyName, ignoreCase = true) }
    }

    fun fmtCoins(amount: Double): String =
        if (isPrivacyMode) "••••" else "KES ${String.format("%,.2f", amount)}"

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            entry?.name ?: partyName,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (entry != null) {
                            Text(
                                if (entry.isSelfAccount) "My Own Bank / Self-Transfer" else "Individual / Party Statement",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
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
        if (entry == null) {
            Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center
            ) {
                Text("No transactions found for $partyName.", color = Color.Gray)
            }
            return@Scaffold
        }

        val filteredTxs = remember(entry.transactions, activeFilter) {
            when (activeFilter) {
                StatementFilter.ALL -> entry.transactions
                StatementFilter.RECEIVED -> entry.transactions.filter { it.type == "CREDIT" }
                StatementFilter.SENT -> entry.transactions.filter { it.type == "DEBIT" }
                StatementFilter.WITH_FEES -> entry.transactions.filter { it.fee > 0 }
            }
        }

        val monthlyGroups = remember(filteredTxs) {
            val monthFmt = SimpleDateFormat("MMMM yyyy", Locale.getDefault())
            filteredTxs
                .groupBy { monthFmt.format(Date(it.date)) }
                .toList()
                .sortedByDescending { (_, list) -> list.maxOfOrNull { it.date } ?: 0L }
        }

        val feeCount = remember(entry.transactions) { entry.transactions.count { it.fee > 0 } }
        val dateTimeFmt = remember { SimpleDateFormat("dd MMM yyyy • hh:mm a", Locale.getDefault()) }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .background(MaterialTheme.colorScheme.surface),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // ── Hero Statement Summary Card ──
            item {
                val gradientColors = when {
                    entry.isSelfAccount -> listOf(Color(0xFF1E3A8A), Color(0xFF0F172A))
                    entry.net > 0 -> listOf(Color(0xFF065F46), Color(0xFF047857))
                    entry.net < 0 -> listOf(Color(0xFF7F1D1D), Color(0xFFB91C1C))
                    else -> listOf(Color(0xFF334155), Color(0xFF1E293B))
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
                            Text(
                                when {
                                    entry.isSelfAccount && entry.net >= 0 -> "Net Moved Into Account"
                                    entry.isSelfAccount -> "Net Withdrawn From Account"
                                    entry.net > 0 -> "They Owe You (Net)"
                                    entry.net < 0 -> "You Owe Them (Net)"
                                    else -> "Settled Balance"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White.copy(alpha = 0.75f)
                            )

                            Text(
                                fmtCoins(abs(entry.net)),
                                style = MaterialTheme.typography.headlineMedium,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White
                            )

                            HorizontalDivider(color = Color.White.copy(alpha = 0.15f))

                            // Row 1: Received vs Sent
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column {
                                    Text(
                                        if (entry.isSelfAccount) "Pulled from Bank (${entry.receivedCount})"
                                        else "They Sent You (${entry.receivedCount})",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color.White.copy(alpha = 0.65f)
                                    )
                                    Text(
                                        fmtCoins(entry.received),
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF4ADE80)
                                    )
                                }
                                Column(horizontalAlignment = Alignment.End) {
                                    Text(
                                        if (entry.isSelfAccount) "Deposited to Bank (${entry.sentCount})"
                                        else "You Sent Them (${entry.sentCount})",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color.White.copy(alpha = 0.65f)
                                    )
                                    Text(
                                        fmtCoins(entry.sent),
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFFFCA5A5)
                                    )
                                }
                            }

                            // Row 2: Exact Transaction Costs + Total Outflow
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
                                        fmtCoins(entry.totalFees),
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
                                        fmtCoins(entry.sent + entry.totalFees),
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

            // ── Quick Override Controls ──
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        AssistChip(
                            onClick = { viewModel.setPartySelfAccount(entry.name, !entry.isSelfAccount) },
                            label = {
                                Text(if (entry.isSelfAccount) "Move to People" else "Mark as My Bank")
                            },
                            leadingIcon = {
                                Icon(
                                    if (entry.isSelfAccount) Icons.Default.Person else Icons.Default.AccountBalance,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        )
                    }
                    item {
                        AssistChip(
                            onClick = { viewModel.toggleFlipParty(entry.name, entry.isFlipped) },
                            label = { Text(if (entry.isFlipped) "Un-flip Direction" else "Flip Direction") },
                            leadingIcon = {
                                Icon(Icons.Default.SwapVert, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                        )
                    }
                    item {
                        AssistChip(
                            onClick = {
                                viewModel.dismissParty(entry.name)
                                onNavigateBack()
                            },
                            label = { Text("Hide", color = Color(0xFFEF4444)) },
                            leadingIcon = {
                                Icon(
                                    Icons.Default.VisibilityOff,
                                    contentDescription = null,
                                    tint = Color(0xFFEF4444),
                                    modifier = Modifier.size(16.dp)
                                )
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
                            StatementFilter.ALL -> entry.transactions.size
                            StatementFilter.RECEIVED -> entry.receivedCount
                            StatementFilter.SENT -> entry.sentCount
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
                        Text("No transactions in this filter.", color = Color.Gray)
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
                                Text(
                                    monthLabel,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.ExtraBold
                                )
                                Text(
                                    "${monthTxs.size} txs",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.Gray
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                if (monthIn > 0) {
                                    Text(
                                        "+${fmtCoins(monthIn)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color(0xFF10B981),
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                if (monthOut > 0) {
                                    Text(
                                        "-${fmtCoins(monthOut)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color(0xFFEF4444),
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                                if (monthFees > 0) {
                                    Text(
                                        "Fees: ${fmtCoins(monthFees)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = Color(0xFFF59E0B),
                                        fontWeight = FontWeight.SemiBold
                                    )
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
                Text(
                    dateLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.Gray
                )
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
                        Text(
                            "• ${tx.reference}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.Gray
                        )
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
