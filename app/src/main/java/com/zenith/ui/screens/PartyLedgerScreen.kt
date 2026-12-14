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
import com.zenith.domain.PartyRelationshipTag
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
    val repaymentPlans by viewModel.repaymentPlans.collectAsState()
    val isPrivacyMode by viewModel.isPrivacyModeEnabled.collectAsState()

    val planByParty = remember(repaymentPlans) {
        repaymentPlans.associateBy { it.partyName.lowercase() }
    }

    var searchQuery by remember { mutableStateOf("") }
    var selectedParty by remember { mutableStateOf<String?>(null) }
    var showHiddenDialog by remember { mutableStateOf(false) }
    var tagTargetEntry by remember { mutableStateOf<PartyLedgerSummary?>(null) }
    // 0 = Debts (Personal), 1 = Income / Gifts / Settled, 2 = My Banks (Self-Transfers)
    var selectedTab by remember { mutableStateOf(0) }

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

    val debtLedgers = remember(allLedgers) {
        allLedgers.filter { !it.isDismissed && it.relationshipTag == PartyRelationshipTag.DEBT }
    }
    val nonDebtLedgers = remember(allLedgers) {
        allLedgers.filter {
            !it.isDismissed && it.relationshipTag in setOf(
                PartyRelationshipTag.SALARY,
                PartyRelationshipTag.GIFT,
                PartyRelationshipTag.SETTLED
            )
        }
    }
    val bankLedgers = remember(allLedgers) {
        allLedgers.filter { !it.isDismissed && it.relationshipTag == PartyRelationshipTag.SELF_BANK }
    }
    val bankSourceSummaries = remember(timeFilteredTransactions) {
        PartyLedgerEngine.buildBankSourceSummaries(timeFilteredTransactions)
    }

    val activeSourceList = when (selectedTab) {
        0 -> debtLedgers
        1 -> nonDebtLedgers
        else -> bankLedgers
    }
    val displayList = remember(activeSourceList, searchQuery) {
        if (searchQuery.isBlank()) activeSourceList
        else activeSourceList.filter { it.name.contains(searchQuery, ignoreCase = true) }
    }

    fun fmt(amount: Double): String =
        if (isPrivacyMode) "••••" else "KES ${String.format("%,.2f", amount)}"

    // ── Tag Selector Dialog ──
    tagTargetEntry?.let { target ->
        AlertDialog(
            onDismissRequest = { tagTargetEntry = null },
            title = { Text("Tag ${target.name}", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PartyRelationshipTag.values().forEach { tag ->
                        val isSelected = tag == target.relationshipTag
                        val tagColor = Color(tag.colorHex)
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable {
                                    viewModel.setPartyRelationshipTag(target.name, tag)
                                    tagTargetEntry = null
                                    selectedParty = null
                                },
                            color = if (isSelected) tagColor.copy(alpha = 0.18f)
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(Modifier.size(12.dp).clip(CircleShape).background(tagColor))
                                Spacer(Modifier.width(12.dp))
                                Text(tag.label, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                if (isSelected) Icon(Icons.Default.Check, contentDescription = null, tint = tagColor)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { tagTargetEntry = null }) { Text("Close") } }
        )
    }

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
                                Text(hiddenName, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                TextButton(onClick = { viewModel.restoreParty(hiddenName) }) { Text("Restore") }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showHiddenDialog = false }) { Text("Done") } }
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
            // ── 3 Tabs: Debts / Salary & Gifts / My Banks ──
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
                    text = { Text("Debts (${debtLedgers.size})", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold) }
                )
                Tab(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1; selectedParty = null },
                    text = { Text("Income/Gifts (${nonDebtLedgers.size})", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, maxLines = 1) }
                )
                Tab(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2; selectedParty = null },
                    text = { Text("My Banks (${bankLedgers.size})", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold) }
                )
            }

            Spacer(Modifier.height(12.dp))

            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                label = {
                    Text(
                        when (selectedTab) {
                            0 -> "Search person or business..."
                            1 -> "Search salary, gift, or settled..."
                            else -> "Search your bank or wallet..."
                        }
                    )
                },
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

            if (displayList.isEmpty() && !(selectedTab == 2 && bankSourceSummaries.isNotEmpty())) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        when (selectedTab) {
                            0 -> "No personal/debt entries in this period."
                            1 -> "No tagged Salary, Gift, or Settled entries yet. Tap any entry in Debts → Tag to classify salaries, stipends, or gifts."
                            else -> "No self-bank transfers detected yet. Tap any entry → Tag → My Own Bank."
                        },
                        color = Color.Gray,
                        modifier = Modifier.padding(24.dp)
                    )
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    // ── Direct Bank Accounts Detected (I&M Bank, Equity, KCB, etc.) ──
                    if (selectedTab == 2 && bankSourceSummaries.isNotEmpty()) {
                        item(key = "detected_bank_accounts_header") {
                            Text(
                                "Detected Bank Accounts (${bankSourceSummaries.size})",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.ExtraBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        items(bankSourceSummaries, key = { "src_${it.source}" }) { bank ->
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(containerColor = Color(0xFF1E3A8A).copy(alpha = 0.10f))
                            ) {
                                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(Icons.Default.AccountBalance, contentDescription = null, tint = Color(0xFF3B82F6), modifier = Modifier.size(20.dp))
                                            Spacer(Modifier.width(8.dp))
                                            Text(bank.displayName, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                        }
                                        Text("${bank.txCount} SMS txs", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                                    }
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Column {
                                            Text("Money In", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                                            Text(fmt(bank.totalIn), fontWeight = FontWeight.Bold, color = Color(0xFF10B981))
                                        }
                                        Column(horizontalAlignment = Alignment.End) {
                                            Text("Money Out", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                                            Text(fmt(bank.totalOut), fontWeight = FontWeight.Bold, color = Color(0xFFEF4444))
                                        }
                                    }
                                }
                            }
                        }
                        if (displayList.isNotEmpty()) {
                            item(key = "self_transfer_channels_header") {
                                Text(
                                    "Own-Bank Transfer Channels (${displayList.size})",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.ExtraBold,
                                    modifier = Modifier.padding(top = 6.dp)
                                )
                            }
                        }
                    }

                    // ── Summary Banner for My Banks ──
                    if (selectedTab == 2 && displayList.isNotEmpty()) {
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
                                        .background(Brush.linearGradient(listOf(Color(0xFF1E3A8A), Color(0xFF0F172A))))
                                        .padding(18.dp)
                                ) {
                                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Text("Own-Bank Transfer Summary", style = MaterialTheme.typography.labelLarge, color = Color.White.copy(alpha = 0.75f))
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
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
                                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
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
                        val activePlan = planByParty[entry.name.lowercase()]
                        val planProg = remember(activePlan, entry.transactions) {
                            activePlan?.let { PartyLedgerEngine.evaluateRepaymentPlan(it, entry.transactions) }
                        }
                        PartyLedgerCard(
                            entry = entry,
                            planProgress = planProg,
                            isExpanded = selectedParty == entry.name,
                            isPrivacyMode = isPrivacyMode,
                            onToggleExpand = { selectedParty = if (selectedParty == entry.name) null else entry.name },
                            onOpenStatement = { onOpenStatement(entry.name) },
                            onNavigateToDetail = onNavigateToDetail,
                            onFlip = { viewModel.toggleFlipParty(entry.name, entry.isFlipped) },
                            onOpenTagPicker = { tagTargetEntry = entry },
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
    planProgress: PartyLedgerEngine.RepaymentProgress?,
    isExpanded: Boolean,
    isPrivacyMode: Boolean,
    onToggleExpand: () -> Unit,
    onOpenStatement: () -> Unit,
    onNavigateToDetail: (String) -> Unit,
    onFlip: () -> Unit,
    onOpenTagPicker: () -> Unit,
    onRemove: () -> Unit
) {
    val accentColor = when (entry.relationshipTag) {
        PartyRelationshipTag.SELF_BANK -> Color(0xFF3B82F6) // Blue
        PartyRelationshipTag.SALARY -> Color(0xFF8B5CF6)    // Purple
        PartyRelationshipTag.GIFT -> Color(0xFFF59E0B)      // Amber
        PartyRelationshipTag.SETTLED -> Color(0xFF06B6D4)   // Cyan
        PartyRelationshipTag.DEBT -> when {
            entry.net > 0 -> Color(0xFF10B981)              // Green
            entry.net < 0 -> Color(0xFFEF4444)              // Red
            else -> Color.Gray
        }
    }

    val icon = when (entry.relationshipTag) {
        PartyRelationshipTag.SELF_BANK -> Icons.Default.AccountBalance
        PartyRelationshipTag.SALARY -> Icons.Default.Work
        PartyRelationshipTag.GIFT -> Icons.Default.Favorite
        PartyRelationshipTag.SETTLED -> Icons.Default.CheckCircle
        PartyRelationshipTag.DEBT -> when {
            entry.net > 0 -> Icons.Default.CallMade
            entry.net < 0 -> Icons.Default.CallReceived
            else -> Icons.Default.SyncAlt
        }
    }

    val statusLabel = when (entry.relationshipTag) {
        PartyRelationshipTag.SELF_BANK -> if (entry.net >= 0) "My Bank • Net moved in" else "My Bank • Net pulled out"
        PartyRelationshipTag.SALARY -> "Salary / Stipend (Not a debt)"
        PartyRelationshipTag.GIFT -> "Gift / Support (Non-debt)"
        PartyRelationshipTag.SETTLED -> "Repaid / Settled"
        PartyRelationshipTag.DEBT -> when {
            entry.net > 0 -> "Owes you • ${entry.transactions.size} txs"
            entry.net < 0 -> "You owe them • ${entry.transactions.size} txs"
            else -> "Settled • ${entry.transactions.size} txs"
        }
    }

    val headlineValue = when (entry.relationshipTag) {
        PartyRelationshipTag.SALARY -> entry.received
        PartyRelationshipTag.SETTLED -> 0.0
        else -> abs(entry.net)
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
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                    Surface(
                        modifier = Modifier.size(42.dp),
                        shape = CircleShape,
                        color = accentColor.copy(alpha = 0.15f)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(imageVector = icon, contentDescription = null, tint = accentColor, modifier = Modifier.size(20.dp))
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
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = accentColor,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (planProgress != null) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = Color(0xFF6366F1).copy(alpha = 0.14f),
                                modifier = Modifier.padding(top = 3.dp)
                            ) {
                                Text(
                                    text = if (isPrivacyMode) "Plan active •••"
                                    else "Agreed: KES ${String.format("%,.0f", planProgress.remaining)} left / ${String.format("%,.0f", planProgress.plan.agreedAmount)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFF4F46E5),
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                }

                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = if (isPrivacyMode) "••••" else "KES ${String.format("%,.2f", headlineValue)}",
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
                        Text("${entry.transactions.size} txs", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                    }
                }
            }

            AnimatedVisibility(visible = isExpanded) {
                Column(modifier = Modifier.padding(top = 14.dp)) {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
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

                    Button(
                        onClick = onOpenStatement,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Default.ReceiptLong, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Full Statement & Date Filter (${entry.transactions.size})")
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

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = onOpenTagPicker,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Default.Label, contentDescription = null, modifier = Modifier.size(15.dp), tint = accentColor)
                            Spacer(Modifier.width(4.dp))
                            Text("Tag", style = MaterialTheme.typography.labelSmall)
                        }
                        OutlinedButton(
                            onClick = onFlip,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Icon(Icons.Default.SwapVert, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (entry.isFlipped) "Un-flip" else "Flip", style = MaterialTheme.typography.labelSmall)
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
