package com.zenith.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.zenith.ui.MainViewModel
import androidx.core.content.ContextCompat

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: MainViewModel,
    onBack: () -> Unit,
    onRequestSmsPermission: () -> Unit
) {
    val aiApiKey by viewModel.aiApiKey.collectAsState()
    val aiProviderUrl by viewModel.aiProviderUrl.collectAsState()
    val userName by viewModel.userName.collectAsState()
    
    var apiKeyText by remember { mutableStateOf("") }
    var providerUrlText by remember { mutableStateOf("") }
    var userNameText by remember { mutableStateOf("") }
    
    LaunchedEffect(aiApiKey, aiProviderUrl, userName) {
        apiKeyText = aiApiKey ?: ""
        providerUrlText = aiProviderUrl ?: "https://openrouter.ai/api/v1"
        userNameText = userName
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings & AI Config") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp)
        ) {
            Text("Profile", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f))
            ) {
                Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(
                        value = userNameText,
                        onValueChange = { userNameText = it },
                        label = { Text("Display Name") },
                        placeholder = { Text("Enter your name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    )
                    Button(
                        onClick = { viewModel.saveUserName(userNameText) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Save Name")
                    }
                }
            }

            Text("AI Configuration", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f))
            ) {
                Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(
                        "Configure your AI provider (OpenRouter, OpenAI, etc.) to enable advanced financial insights and social content generation.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.Gray
                    )
                    
                    OutlinedTextField(
                        value = apiKeyText,
                        onValueChange = { apiKeyText = it },
                        label = { Text("AI API Key") },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        trailingIcon = {
                            if (apiKeyText.isNotBlank()) {
                                Icon(Icons.Default.CheckCircle, contentDescription = null, tint = Color(0xFF10B981))
                            }
                        }
                    )
                    
                    OutlinedTextField(
                        value = providerUrlText,
                        onValueChange = { providerUrlText = it },
                        label = { Text("Provider Base URL") },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        placeholder = { Text("https://openrouter.ai/api/v1") }
                    )
                    
                    Button(
                        onClick = {
                            viewModel.saveAiApiKey(apiKeyText)
                            viewModel.saveAiProviderUrl(providerUrlText)
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text("Save Config")
                    }
                }
            }

            Text("Privacy & Security", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            
            ListItem(
                headlineContent = { Text("Privacy Mode") },
                supportingContent = { Text("Mask balances and transaction amounts globally") },
                trailingContent = {
                    val isPrivacyMode by viewModel.isPrivacyModeEnabled.collectAsState()
                    Switch(checked = isPrivacyMode, onCheckedChange = { viewModel.togglePrivacyMode() })
                },
                modifier = Modifier.background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.2f), RoundedCornerShape(12.dp))
            )

            val context = androidx.compose.ui.platform.LocalContext.current
            val clipboardManager = androidx.compose.ui.platform.LocalClipboardManager.current
            val smsGranted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_SMS
            ) == PackageManager.PERMISSION_GRANTED
            val isScanning by viewModel.isScanning.collectAsState()
            val scanReport by viewModel.smsScanReport.collectAsState()
            val allTransactions by viewModel.transactions.collectAsState()
            var showSkippedDialog by remember { mutableStateOf(false) }
            var copiedToast by remember { mutableStateOf(false) }

            val dbCountsBySource = remember(allTransactions) {
                allTransactions.groupingBy { it.source }.eachCount().toList().sortedByDescending { it.second }
            }

            if (showSkippedDialog) {
                AlertDialog(
                    onDismissRequest = { showSkippedDialog = false },
                    title = { Text("Skipped Financial SMS (${scanReport.unmatchedFinancialSamples.size})", fontWeight = FontWeight.Bold) },
                    text = {
                        Column(
                            modifier = Modifier
                                .heightIn(max = 360.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (scanReport.unmatchedFinancialSamples.isEmpty()) {
                                Text("No skipped financial SMSes recorded in the last scan.", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                            } else {
                                scanReport.unmatchedFinancialSamples.forEach { sample ->
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                    ) {
                                        Column(modifier = Modifier.padding(10.dp)) {
                                            Text(
                                                "${sample.sender} • ${sample.reason}",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                            Spacer(Modifier.height(4.dp))
                                            Text(
                                                com.zenith.domain.SmsScanDiagnostics.sanitizeSample(sample.sender, sample.body)
                                                    .substringAfter("Body: "),
                                                style = MaterialTheme.typography.bodySmall,
                                                maxLines = 4
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    },
                    confirmButton = {
                        if (scanReport.unmatchedFinancialSamples.isNotEmpty()) {
                            Button(onClick = {
                                val text = scanReport.unmatchedFinancialSamples.take(15).joinToString("\n---\n") { s ->
                                    "[${s.reason}]\n" + com.zenith.domain.SmsScanDiagnostics.sanitizeSample(s.sender, s.body)
                                }
                                clipboardManager.setText(androidx.compose.ui.text.AnnotatedString(text))
                                copiedToast = true
                                showSkippedDialog = false
                            }) {
                                Text("Copy Sanitized")
                            }
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = { showSkippedDialog = false }) { Text("Close") }
                    }
                )
            }

            Text("SMS Financial Sync & Diagnostics", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f))
            ) {
                Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        if (smsGranted) "SMS permission is granted. Reads M-Pesa + all Kenyan bank alerts from your Inbox."
                        else "SMS permission is required to read M-Pesa and bank transaction alerts.",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (smsGranted) Color(0xFF10B981) else Color.Red
                    )

                    if (dbCountsBySource.isNotEmpty()) {
                        Text(
                            "Stored by account: " + dbCountsBySource.joinToString(" • ") { "${it.first}: ${it.second}" },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f)
                        )
                    }

                    if (scanReport.lastScanMillis > 0L) {
                        Text(
                            "Last scan: ${scanReport.totalSmsRead} inbox SMS read → ${scanReport.totalParsed} parsed (${scanReport.unmatchedFinancialSamples.size} skipped financial)",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.Gray
                        )
                    }

                    Button(
                        onClick = {
                            if (smsGranted) viewModel.manualScanSms(fullScan = true)
                            else onRequestSmsPermission()
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !isScanning,
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(if (isScanning) "Scanning SMS..." else if (smsGranted) "Run Full SMS Sync" else "Grant SMS Permission")
                    }

                    if (smsGranted) {
                        OutlinedButton(
                            onClick = { viewModel.manualScanSms(fullScan = true, rebuild = true) },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !isScanning,
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Rebuild & Re-Parse All SMS")
                        }
                    }

                    if (scanReport.unmatchedFinancialSamples.isNotEmpty()) {
                        TextButton(
                            onClick = { showSkippedDialog = true },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Inspect ${scanReport.unmatchedFinancialSamples.size} Skipped Bank SMSes")
                        }
                    }

                    if (copiedToast) {
                        Text(
                            "Sanitized templates copied to clipboard (amounts & account numbers redacted).",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF10B981)
                        )
                    }
                }
            }

            Spacer(Modifier.height(40.dp))
            
            Text(
                "Zenith Platform v1.0.0",
                style = MaterialTheme.typography.labelSmall,
                color = Color.Gray,
                modifier = Modifier.align(Alignment.CenterHorizontally)
            )
        }
    }
}
