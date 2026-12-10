package com.zenith.ui.screens

import androidx.compose.animation.*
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
import com.zenith.domain.PartyLedgerEngine
import com.zenith.domain.PartyLedgerSummary
import com.zenith.ui.MainViewModel
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PartyLedgerScreen(
    viewModel: MainViewModel,
    onNavigateBack: () -> Unit,
    onNavigateToDetail: (String) -> Unit,
    onOpenStatement: (String) -> Unit
) {
    val transactions by viewModel.transactions.collectAsState()
    val partyOverrides by viewModel.partyOverrides.collectAsState()
    val isPrivacyMode by viewModel.isPrivacyModeEnabled.collectAsState()

    var searchQuery by remember { mutableStateOf("") }
    var selectedParty by remember { mutableStateOf<String?>(null) }
    var showHiddenDialog by remember { mutableStateOf(false) }
    var selectedTab by remember { mutableStateOf(0) } // 0 = People & Debts, 1 = My Banks (Self-Transfers)

    val timelineOptions = listOf("3M", "6M", "1Y", "All")
    var selectedTimeline by remember { mutableStateOf("All") }

    val timeFilteredTransactions = remember(transactions, selectedTimeline) {
        val now = System.currentTimeMillis()
        val cutoff = when (selectedTimeline) {
            "3M" -> now - 90L * 24 * 60 * 60 * 1000
            "6M" -> now - 180L * 24 * 60 * 60 * 1000
            "1Y" -> now - 365L * 24 * 60 * 60 * 1000
            else -> 0L
        }
        if (selectedTimeline == "All") transactions else transactions.filter { it.date >= cutoff }
    }

    val allLedgers = remember(timeFilteredTransactions, partyOverrides) {
        PartyLedgerEngine.buildLedgers(timeFilteredTransactions, partyOverrides)
    }

    val dismissedNames = remember(partyOverrides) {
        partyOverrides.filter { it.isDismissed }.map { it.partyName }.sorted()
    }

    val peopleLedgers = remember(allLedgers) {
        allLedgers.filter { !it.isDismissed && !it.isSelfAccount }
    }
    val bankLedgers = remember(allLedgers) {
        allLedgers.filter { !it.isDismissed && it.isSelfAccount }
    }

    val activeSourceList = if (selectedTab == 0) peopleLedgers else bankLedgers
    val displayList = remember(activeSourceList, searchQuery) {
        if (searchQuery.isBlank()) activeSourceList
        else activeSourceList.filter { it.name.contains(searchQuery, ignoreCase = true) }
    }

    fun fmt(amount: Double): String =
        if (isPrivacyMode) "••••" else "KES ${String.format("%,.2f", amount)}"

    if (showHiddenDialog) {
        AlertDialog(
            onDismissRequest = { showHiddenDialog = false },
            title = { Text("Hidden Parties (${dismissedNames.size})", fontWeight = FontWeight.Bold) },
            text = {
                if (dismissedNames.isEmpty()) {
                    Text("No hidden parties.", color = Color.Gray)
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(dismissedNames) { hiddenName ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    hiddenName,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                TextButton(onClick = { viewModel.restoreParty(hiddenName) }) {
                                    Text("Restore")
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showHiddenDialog = false }) { Text("Done") }
            }
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Ledger & Transfers", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onNavigateBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (dismissedNames.isNotEmpty()) {
                        TextButton(onClick = { showHiddenDialog = true }) {
                            Icon(Icons.Default.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Hidden (${dismissedNames.size})", style = MaterialTheme.typography.labelMedium)
                        }
                    }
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
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 16.dp)
        ) {
            // ── Segmented Tabs: People vs My Banks (Self-Transfers) ──
            TabRow(
                selectedTabIndex = selectedTab,
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
            ) {
                Tab(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0; selectedParty = null },
                    text = { Text("People (${peopleLedgers.size})", fontWeight = FontWeight.Bold) }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1; selectedParty = null },
                    text = { Text("My Banks (${bankLedgers.size})", fontWeight = FontWeight.Bold) }
                )
            }

            Spacer(Modifier.height(12.dp))

            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                label = { Text(if (selectedTab == 0) "Search person or business..." else "Search your bank or wallet...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Default.Close, contentDescription = "Clear")
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                singleLine = true
            )

            Spacer(Modifier.height(8.dp))

            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                items(timelineOptions) { opt ->
                    FilterChip(
                        selected = selectedTimeline == opt,
                        onClick = { selectedTimeline = opt },
                        label = {
                            Text(
                                when (opt) {
                                    "3M" -> "3 Months"
                                    "6M" -> "6 Months"
                                    "1Y" -> "1 Year"
                                    else -> "All Time"
                                },
                                style = MaterialTheme.typography.labelMedium
                            )
                        },
                        shape = RoundedCornerShape(20.dp)
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            if (displayList.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        if (selectedTab == 0) "No person transactions in this period."
                        else "No self-bank transfers detected yet. Tap any entry in People and choose 'Mark as My Bank'.",
                        color = Color.Gray,
                        modifier = Modifier.padding(24.dp)
                    )
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    // ── Summary Banner for My Banks (Self-Transfers) ──
                    if (selectedTab == 1) {
                        item(key = "self_bank_summary") {
                            val totalToBanks = bankLedgers.sumOf { it.sent }
                            val totalFromBanks = bankLedgers.sumOf { it.received }
                            val netInBanks = totalToBanks - totalFromBanks
                            val bankFees = bankLedgers.sumOf { it.totalFees }

                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(22.dp),
                                colors = CardDefaults.cardColors(containerColor = Color.Transparent)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(
                                            Brush.linearGradient(listOf(Color(0xFF1E3A8A), Color(0xFF0F172A)))
                                        )
                                        .padding(18.dp)
                                ) {
                                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Text(
                                            "Own-Bank Transfer Summary",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = Color.White.copy(alpha = 0.75f)
                                        )
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Column {
                                                Text("Moved To Banks", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.6f))
                                                Text(fmt(totalToBanks), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = Color(0xFF60A5FA))
                                            }
                                            Column(horizontalAlignment = Alignment.End) {
                                                Text("Pulled From Banks", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.6f))
                                                Text(fmt(totalFromBanks), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = Color(0xFF4ADE80))
                                            }
                                        }
                                        HorizontalDivider(color = Color.White.copy(alpha = 0.15f))
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Column {
                                                Text("Net Retained in Banks", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.6f))
                                                Text(fmt(netInBanks), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.ExtraBold, color = Color.White)
                                            }
                                            Column(horizontalAlignment = Alignment.End) {
                                                Text("Transfer Fees Paid", style = MaterialTheme.typography.labelSmall, color = Color.White.copy(alpha = 0.6f))
                                                Text(fmt(bankFees), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = Color(0xFFFBBF24))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    items(displayList, key = { it.name }) { entry ->
                        PartyLedgerCard(
                            entry = entry,
                            isExpanded = selectedParty == entry.name,
                            isPrivacyMode = isPrivacyMode,
                            onToggleExpand = {
                                selectedParty = if (selectedParty == entry.name) null else entry.name
                            },
                            onOpenStatement = { onOpenStatement(entry.name) },
                            onNavigateToDetail = onNavigateToDetail,
                            onFlip = { viewModel.toggleFlipParty(entry.name, entry.isFlipped) },
                            onToggleSelfBank = {
                                viewModel.setPartySelfAccount(entry.name, !entry.isSelfAccount)
                                selectedParty = null
                            },
                            onRemove = {
                                viewModel.dismissParty(entry.name)
                                selectedParty = null
                            }
                        )
                    }
                    item { Spacer(Modifier.height(60.dp)) }
                }
            }
        }
    }
}

@Composable
private fun PartyLedgerCard(
    entry: PartyLedgerSummary,
    isExpanded: Boolean,
    isPrivacyMode: Boolean,
    onToggleExpand: () -> Unit,
    onOpenStatement: () -> Unit,
    onNavigateToDetail: (String) -> Unit,
    onFlip: () -> Unit,
    onToggleSelfBank: () -> Unit,
    onRemove: () -> Unit
) {
    val netAbs = abs(entry.net)
    val accentColor = when {
        entry.isSelfAccount -> Color(0xFF3B82F6)
        entry.net > 0 -> Color(0xFF10B981)
        entry.net < 0 -> Color(0xFFEF4444)
        else -> Color.Gray
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onToggleExpand() },
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isExpanded)
                MaterialTheme.colorScheme.surfaceVariant
            else
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        )
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Surface(
                        modifier = Modifier.size(42.dp),
                        shape = CircleShape,
                        color = accentColor.copy(alpha = 0.15f)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = when {
                                    entry.isSelfAccount -> Icons.Default.AccountBalance
                                    entry.net > 0 -> Icons.Default.CallMade
                                    entry.net < 0 -> Icons.Default.CallReceived
                                    else -> Icons.Default.SyncAlt
                                },
                                contentDescription = null,
                                tint = accentColor,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    Spacer(Modifier.width(12.dp))

                    Column {
                        Text(
                            text = entry.name,
                            fontWeight = FontWeight.Bold,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val statusLabel = when {
                            entry.isSelfAccount && entry.net >= 0 -> "Net moved in • ${entry.transactions.size} txs"
                            entry.isSelfAccount -> "Net pulled out • ${entry.transactions.size} txs"
                            entry.net > 0 -> "Owes you • ${entry.transactions.size} txs"
                            entry.net < 0 -> "You owe them • ${entry.transactions.size} txs"
                            else -> "Settled • ${entry.transactions.size} txs"
                        }
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = accentColor,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }

                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = if (isPrivacyMode) "••••" else "KES ${String.format("%,.2f", netAbs)}",
                        fontWeight = FontWeight.ExtraBold,
                        style = MaterialTheme.typography.titleSmall,
                        color = accentColor
                    )
                    if (entry.totalFees > 0) {
                        Text(
                            text = if (isPrivacyMode) "Fees •••" else "Fees: KES ${String.format("%,.0f", entry.totalFees)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFFD97706),
                            fontWeight = FontWeight.SemiBold
                        )
                    } else {
                        Text("Net Balance", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                    }
                }
            }

            AnimatedVisibility(visible = isExpanded) {
                Column(modifier = Modifier.padding(top = 14.dp)) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            Text(
                                if (entry.isSelfAccount) "Deposited (${entry.sentCount})" else "You Sent (${entry.sentCount})",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.Gray
                            )
                            Text(
                                text = if (isPrivacyMode) "••••" else "KES ${String.format("%,.2f", entry.sent)}",
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFEF4444)
                            )
                        }
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("Fees", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                            Text(
                                text = if (isPrivacyMode) "••••" else "KES ${String.format("%,.2f", entry.totalFees)}",
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFFD97706)
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                if (entry.isSelfAccount) "Pulled (${entry.receivedCount})" else "They Sent (${entry.receivedCount})",
                                style = MaterialTheme.typography.labelSmall,
                                color = Color.Gray
                            )
                            Text(
                                text = if (isPrivacyMode) "••••" else "KES ${String.format("%,.2f", entry.received)}",
                                fontWeight = FontWeight.Bold,
                                color = Color(0xFF10B981)
                            )
                        }
                    }

                    Spacer(Modifier.height(12.dp))

                    // Prominent Full Statement button
                    Button(
                        onClick = onOpenStatement,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.ReceiptLong, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("View Full Statement (${entry.transactions.size} transactions)")
                    }

                    Spacer(Modifier.height(10.dp))

                    val sdf = remember { SimpleDateFormat("dd MMM yyyy • hh:mm a", Locale.getDefault()) }
                    entry.transactions.take(4).forEach { tx ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp)
                                .clickable { onNavigateToDetail(tx.id) },
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(sdf.format(Date(tx.date)), style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                                Text(
                                    tx.category + if (tx.fee > 0) " • Fee ${if (isPrivacyMode) "••" else "KES ${String.format("%,.0f", tx.fee)}"}" else "",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            val sign = if (tx.type == "CREDIT") "+" else "-"
                            val amtStr = if (isPrivacyMode) "••••" else "KES ${String.format("%,.2f", tx.amount)}"
                            Text(
                                text = "$sign$amtStr",
                                color = if (tx.type == "CREDIT") Color(0xFF10B981) else Color(0xFFEF4444),
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onToggleSelfBank,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                if (entry.isSelfAccount) Icons.Default.Person else Icons.Default.AccountBalance,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                if (entry.isSelfAccount) "Not My Bank" else "My Bank",
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1
                            )
                        }
                        OutlinedButton(
                            onClick = onFlip,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Default.SwapVert, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                if (entry.isFlipped) "Un-flip" else "Flip",
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                        OutlinedButton(
                            onClick = onRemove,
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFEF4444))
                        ) {
                            Icon(Icons.Default.Delete, contentDescription = "Hide", modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }
    }
}
